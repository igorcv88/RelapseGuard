using System.Text.Json;

namespace RelapseGuard.Core;

public sealed class SyncDto
{
    public long OutSeq { get; set; }
    public Dictionary<string, long> InSeq { get; set; } = [];
    public Custodian? Custodian { get; set; }
    public Custodian? Candidate { get; set; }
    public Anchor? CandidateAnchor { get; set; }
    public bool ChangeAuthorized { get; set; }
    public bool UninstallAuthorized { get; set; }
    public Dictionary<string, RecoveryRequest> Pending { get; set; } = [];
    public Dictionary<string, long> Used { get; set; } = [];
    public long LastCounter { get; set; }
    public long LastStateSeq { get; set; }
}

public abstract record Inbound
{
    public sealed record State(long Seq, List<SessionDto> Sessions, Custodian? Custodian) : Inbound;
    public sealed record Receipt(string EventId, string Result) : Inbound;
    public sealed record Grant(RecoveryGrant Value) : Inbound;
    public sealed record Invalid(string Reason) : Inbound;
}

/// <summary>D05/E06 — mesmas regras do SyncCore Kotlin, sobre o estado do agente Windows.</summary>
public sealed class SyncCore(string deviceId, Func<byte[], byte[]> mac)
{
    public const long WindowMs = 10 * 60_000L;
    private static readonly HashSet<string> InboundKinds = ["state", "receipt", "recovery_grant"];

    private static string Iso(long ms) => SessionEventCodec.Iso(ms - ms % 1000);

    private string Seal(AgentState s, string kind, string body, long now)
    {
        s.Sync.OutSeq = Math.Max(s.Sync.OutSeq + 1, now);
        return EnvelopeCodec.Seal(mac, new Envelope(kind, deviceId, s.Sync.OutSeq, Iso(now), body));
    }

    public List<string> Outgoing(AgentState s, long now) =>
        s.Outbox.Where(e => SessionEventCodec.Decode(e).Event is { RiskCode: not "synthetic_test" } ev && ev.DeviceId == deviceId)
            .Select(e => Seal(s, "event", e, now)).ToList();

    public string Ack(AgentState s, long stateSeq, IDictionary<string, string> coverage, long now) =>
        Seal(s, "ack", JsonSerializer.Serialize(new Dictionary<string, object> { ["state_seq"] = stateSeq, ["coverage"] = coverage }), now);

    public string? RequestRecovery(AgentState s, string action, string requestId, long now, long validityMs = 12 * Limits.Hour)
    {
        var r = new RecoveryRequest(requestId, deviceId, action, Iso(now), Iso(now + validityMs));
        if (RecoveryVerifier.CheckRequest(r) != "") return null;
        s.Sync.Pending[requestId] = r;
        var body = JsonSerializer.Serialize(new Dictionary<string, string>
        {
            ["request_id"] = r.RequestId, ["device_id"] = r.DeviceId, ["action"] = r.Action, ["created_at"] = r.CreatedAt, ["expires_at"] = r.ExpiresAt,
        });
        return Seal(s, "recovery_request", body, now);
    }

    public Inbound Open(AgentState s, string raw, long now)
    {
        var (e, why) = EnvelopeCodec.Open(mac, raw);
        if (e is null) { s.Count("sync_invalid"); return new Inbound.Invalid(why); }
        if (e.DeviceId != deviceId || !InboundKinds.Contains(e.Kind)) { s.Count("sync_invalid"); return new Inbound.Invalid("kind"); }
        if (e.Seq <= s.Sync.InSeq.GetValueOrDefault(e.Kind)) { s.Count("sync_replay"); return new Inbound.Invalid("replay"); }
        var sent = SessionEventCodec.InstantMs(e.SentAt);
        if (sent is null || Math.Abs(sent.Value - now) > WindowMs) { s.Count("sync_window"); return new Inbound.Invalid("window"); }
        Inbound? parsed;
        try { parsed = Parse(e); } catch (Exception x) when (x is JsonException or KeyNotFoundException or InvalidOperationException) { parsed = null; }
        if (parsed is null) { s.Count("sync_invalid"); return new Inbound.Invalid("body"); }
        s.Sync.InSeq[e.Kind] = e.Seq;
        return parsed;
    }

    private static Inbound? Parse(Envelope e)
    {
        using var doc = JsonDocument.Parse(e.Body);
        var b = doc.RootElement;
        string S(JsonElement o, string k) => o.GetProperty(k).GetString() ?? throw new InvalidOperationException(k);
        switch (e.Kind)
        {
            case "state":
                var list = new List<SessionDto>();
                foreach (var j in b.GetProperty("sessions").EnumerateArray())
                {
                    var st = SessionEventCodec.InstantMs(S(j, "started_at"));
                    var ex = SessionEventCodec.InstantMs(S(j, "expires_at"));
                    if (st is null || ex is null) return null;
                    list.Add(new SessionDto
                    {
                        EventId = S(j, "event_id"), SessionId = S(j, "session_id"), Origin = S(j, "origin"), RiskCode = S(j, "risk_code"),
                        Scope = j.GetProperty("scope").EnumerateArray().Select(x => x.GetString()!).Where(SessionEventCodec.Categories.Contains).ToArray(),
                        StartedAtMs = st.Value, ExpiresAtMs = ex.Value,
                    });
                }
                Custodian? cust = null;
                if (b.TryGetProperty("custodian", out var c) && c.ValueKind == JsonValueKind.Object)
                    cust = new Custodian(S(c, "credential_id"), S(c, "public_key_spki"), S(c, "rp_id"), S(c, "origin"));
                return new Inbound.State(e.Seq, list, cust);
            case "receipt":
                return new Inbound.Receipt(S(b, "event_id"), S(b, "result"));
            default:
                return new Inbound.Grant(new RecoveryGrant(S(b, "request_id"), S(b, "credential_id"), S(b, "authenticator_data"),
                    S(b, "client_data_json"), S(b, "signature")));
        }
    }

    public void ApplyState(AgentState s, Inbound.State st, AgentEngine eng, Clock c)
    {
        s.Sync.LastStateSeq = st.Seq;
        var restricted = eng.Blocked(s, c).Count > 0;
        foreach (var r in st.Sessions) s.Count("remote_" + eng.AcceptRemote(s, c, r));
        var y = s.Sync;
        var offered = st.Custodian;
        if (offered is null || offered == y.Custodian) { y.Candidate = null; y.CandidateAnchor = null; }
        else if (y.Custodian is null && !restricted) { y.Custodian = offered; y.Candidate = null; y.CandidateAnchor = null; s.Count("custodian_pinned"); }
        else if (y.ChangeAuthorized) { y.Custodian = offered; y.ChangeAuthorized = false; y.Candidate = null; y.CandidateAnchor = null; s.Count("custodian_changed"); }
        else if (offered != y.Candidate) { y.Candidate = offered; y.CandidateAnchor = Anchor.Start(c, Limits.GraceMs); s.Count("custodian_candidate"); }
        else if (y.CandidateAnchor!.Remaining(c) <= 0) { y.Custodian = offered; y.Candidate = null; y.CandidateAnchor = null; s.Count("custodian_changed_grace"); }
        else y.CandidateAnchor = y.CandidateAnchor.Reanchor(c);
    }

    public void ApplyReceipt(AgentState s, Inbound.Receipt r)
    {
        s.Outbox = s.Outbox.Where(e => SessionEventCodec.Decode(e).Event?.EventId != r.EventId).ToList();
        s.Count("receipt_" + (r.Result.Length > 24 ? r.Result[..24] : r.Result));
    }

    /// <summary>("", ação) se a concessão do custodiante fixado é válida; (motivo, "") caso contrário.</summary>
    public (string Reason, string Action) ApplyGrant(AgentState s, RecoveryGrant g, long now)
    {
        var y = s.Sync;
        y.Used = y.Used.Where(kv => kv.Value > now).ToDictionary(kv => kv.Key, kv => kv.Value);
        if (!y.Pending.TryGetValue(g.RequestId, out var req)) { s.Count("grant_unknown"); return ("unknown request", ""); }
        if (y.Custodian is null) { s.Count("grant_no_custodian"); return ("no custodian", ""); }
        var (why, counter) = RecoveryVerifier.Verify(req, g, y.Custodian, now, y.Used.Keys.ToHashSet(), y.LastCounter);
        if (why != "") { s.Count("grant_invalid"); return (why, ""); }
        y.Pending.Remove(g.RequestId);
        y.Used[g.RequestId] = SessionEventCodec.InstantMs(req.ExpiresAt)!.Value + WindowMs;
        y.LastCounter = counter;
        if (req.Action == "change_custodian") y.ChangeAuthorized = true;
        s.Count("grant_valid");
        return ("", req.Action);
    }
}
