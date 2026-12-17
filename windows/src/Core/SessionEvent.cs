using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace RelapseGuard.Core;

/// <summary>Evento de sessão v1 (protocol/session-event.v1.schema.json). Sem handle, mensagem ou URL.</summary>
public sealed record SessionEvent(
    string EventId, string SessionId, string DeviceId, string EventType, string RiskCode,
    int PolicyVersion, int CatalogVersion, IReadOnlySet<string> Scope, long StartedAtMs, long ExpiresAtMs)
{
    public long DurationMs => ExpiresAtMs - StartedAtMs;
}

public static partial class SessionEventCodec
{
    private static readonly HashSet<string> AllowedKeys = new()
    {
        "protocol_version", "event_id", "session_id", "device_id", "event_type", "risk_code",
        "policy_version", "catalog_version", "scope", "started_at", "expires_at", "duration_s",
    };
    private static readonly HashSet<string> EventTypes = new() { "risk_trigger", "voluntary" };
    private static readonly HashSet<string> RiskCodes = new() { "known_profile", "contextual_intent", "voluntary", "synthetic_test" };
    public static readonly IReadOnlySet<string> Categories = new HashSet<string> { "instagram", "dating" };
    private static readonly HashSet<long> AllowedS = new[] { 4L, 6, 8, 12, 24 }.Select(h => h * 3600).ToHashSet();
    private static readonly HashSet<long> TestS = new[] { 2L, 5, 15 }.Select(m => m * 60).ToHashSet();

    [GeneratedRegex(@"^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(\.\d{1,9})?Z$")] private static partial Regex Instant();

    public static long? InstantMs(string? s)
    {
        if (s is null) return null;
        var m = Instant().Match(s);
        if (!m.Success) return null;
        if (!DateTime.TryParseExact(m.Groups[1].Value, "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture,
                DateTimeStyles.AdjustToUniversal | DateTimeStyles.AssumeUniversal, out var dt)) return null;
        var frac = m.Groups[2].Success ? m.Groups[2].Value[1..] : "";
        var millis = frac.Length == 0 ? 0 : int.Parse((frac + "000")[..3], CultureInfo.InvariantCulture);
        return new DateTimeOffset(dt, TimeSpan.Zero).ToUnixTimeSeconds() * 1000 + millis;
    }

    public static string Iso(long ms)
    {
        var s = DateTimeOffset.FromUnixTimeMilliseconds(ms - ms % 1000).UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture);
        return ms % 1000 != 0 ? $"{s}.{ms % 1000:000}Z" : s + "Z";
    }

    /// <summary>Decodifica e valida. (evento, "") ou (null, código de motivo do contrato).</summary>
    public static (SessionEvent? Event, string Reason) Decode(string raw)
    {
        using var doc = StrictJson.Parse(raw);
        if (doc is null || doc.RootElement.ValueKind != JsonValueKind.Object) return (null, "not json");
        var o = doc.RootElement;
        if (o.EnumerateObject().Any(p => !AllowedKeys.Contains(p.Name))) return (null, "unknown fields");
        if (StrictJson.Int(o, "protocol_version") != 1) return (null, "protocol version");
        var ids = new[] { "event_id", "session_id", "device_id" }.Select(k => StrictJson.Str(o, k)).ToArray();
        if (ids.Any(i => i is null || !EnvelopeCodec.Id().IsMatch(i))) return (null, "id format");
        var et = StrictJson.Str(o, "event_type");
        if (et is null || !EventTypes.Contains(et)) return (null, "event_type");
        var risk = StrictJson.Str(o, "risk_code");
        if (risk is null || !RiskCodes.Contains(risk)) return (null, "risk_code");
        if (!o.TryGetProperty("scope", out var sc) || sc.ValueKind != JsonValueKind.Array) return (null, "scope");
        var scope = new List<string>();
        foreach (var c in sc.EnumerateArray())
        {
            if (c.ValueKind != JsonValueKind.String || !Categories.Contains(c.GetString()!)) return (null, "scope code");
            scope.Add(c.GetString()!);
        }
        if (scope.Count != scope.Distinct().Count()) return (null, "scope");
        if (!scope.Contains("instagram")) return (null, "scope must include instagram");
        var started = InstantMs(StrictJson.Str(o, "started_at"));
        if (started is null) return (null, "started_at");
        var expires = InstantMs(StrictJson.Str(o, "expires_at"));
        if (expires is null) return (null, "expires_at");
        var dur = StrictJson.Int(o, "duration_s");
        if (dur is null || dur * 1000 != expires - started) return (null, "duration mismatch");
        var allowed = risk == "synthetic_test" ? TestS : AllowedS;
        if ((expires - started) % 1000 != 0 || !allowed.Contains((expires.Value - started.Value) / 1000)) return (null, "duration not allowed");
        var pv = StrictJson.Int(o, "policy_version") ?? 0;
        var cv = StrictJson.Int(o, "catalog_version") ?? 0;
        if (pv is < 1 or > int.MaxValue || cv is < 1 or > int.MaxValue) return (null, "versions");
        return (new SessionEvent(ids[0]!, ids[1]!, ids[2]!, et, risk, (int)pv, (int)cv, scope.ToHashSet(), started.Value, expires.Value), "");
    }

    public static string Encode(SessionEvent e) => JsonSerializer.Serialize(new Dictionary<string, object>
    {
        ["protocol_version"] = 1, ["event_id"] = e.EventId, ["session_id"] = e.SessionId, ["device_id"] = e.DeviceId,
        ["event_type"] = e.EventType, ["risk_code"] = e.RiskCode, ["policy_version"] = e.PolicyVersion,
        ["catalog_version"] = e.CatalogVersion, ["scope"] = e.Scope.OrderBy(x => x, StringComparer.Ordinal).ToArray(),
        ["started_at"] = Iso(e.StartedAtMs), ["expires_at"] = Iso(e.ExpiresAtMs), ["duration_s"] = e.DurationMs / 1000,
    }, EnvelopeCodec.Opts);
}
