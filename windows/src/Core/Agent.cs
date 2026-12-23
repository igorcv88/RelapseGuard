using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace RelapseGuard.Core;

/// <summary>Instante: monotônico por boot + relógio de parede (só para eventos entre dispositivos).</summary>
public sealed record Clock(long WallMs, long ElapsedMs, string BootId);

/// <summary>
/// Contagem regressiva sem fonte de hora confiável (Windows): conta tempo monotônico no boot atual;
/// tempo desligado não é creditado. Adiantar o relógio não encurta; a sessão pode durar mais, nunca menos.
/// </summary>
public sealed record Anchor(string BootId, long ElapsedMs, long RemainingMs)
{
    public static Anchor Start(Clock c, long ms) => new(c.BootId, c.ElapsedMs, ms);
    public long Remaining(Clock c) =>
        Math.Clamp(BootId == c.BootId ? RemainingMs - Math.Max(0, c.ElapsedMs - ElapsedMs) : RemainingMs, 0, RemainingMs);
    public Anchor Reanchor(Clock c) => new(c.BootId, c.ElapsedMs, Remaining(c));
}

public sealed class SessionDto
{
    public string EventId { get; set; } = "";
    public string SessionId { get; set; } = "";
    public string Origin { get; set; } = "";
    public string RiskCode { get; set; } = "";
    public string[] Scope { get; set; } = [];
    public long StartedAtMs { get; set; }
    public long ExpiresAtMs { get; set; }
    public bool Local { get; set; }
    public string[] Applied { get; set; } = [];
    public Anchor Anchor { get; set; } = new("", 0, 0);
    /// <summary>Só no modo de teste: domínio reservado (RFC 2606/6761) bloqueado no lugar das categorias reais.</summary>
    public string? TestDomain { get; set; }
}

public sealed class PolicyDto
{
    public int Version { get; set; } = 1;
    public long SessionMs { get; set; } = 6 * 3_600_000L;
    public bool DatingAlwaysBlocked { get; set; }
}

public sealed class ProfileDto
{
    public string Id { get; set; } = "";
    public string Digest { get; set; } = "";
    public string Label { get; set; } = "";
    public Anchor? RemovalAnchor { get; set; }
    public bool IsTest { get; set; }
}

/// <summary>Estado persistido do agente Windows. Sem handles em claro, mensagens ou URLs.</summary>
public sealed class AgentState
{
    public string DeviceId { get; set; } = "";
    public List<SessionDto> Sessions { get; set; } = [];
    public Dictionary<string, long> Seen { get; set; } = [];
    public List<string> Outbox { get; set; } = [];          // eventos locais codificados (v1), até o recibo
    public PolicyDto Policy { get; set; } = new();
    public PolicyDto? PendingPolicy { get; set; }
    public Anchor? PendingAnchor { get; set; }
    public List<ProfileDto> Profiles { get; set; } = [];
    public SyncDto Sync { get; set; } = new();
    public List<string> ChromeOwned { get; set; } = [];     // nomes de valores URLBlocklist criados pelo agente
    public string? LastHostsBlock { get; set; }
    public Dictionary<string, int> Counters { get; set; } = [];
    /// <summary>Só por concessão `disable_detector` do custodiante; perfis cadastrados são preservados.</summary>
    public bool DetectorDisabled { get; set; }

    public void Count(string k) => Counters[k] = Counters.GetValueOrDefault(k) + 1;
}

public static class Limits
{
    public const long Hour = 3_600_000L;
    public const long GraceMs = 48 * Hour;
    public const long SkewMs = 5 * 60_000L;
    public static readonly long[] AllowedSessionMs = [4 * Hour, 6 * Hour, 8 * Hour, 12 * Hour, 24 * Hour];
}

/// <summary>Regras de sessão e política do agente (mesmas invariantes do SessionEngine Kotlin).</summary>
public sealed class AgentEngine(Func<string> newId)
{
    public void Tick(AgentState s, Clock c)
    {
        s.Sessions = s.Sessions.Where(x => x.Anchor.Remaining(c) > 0).ToList();
        foreach (var x in s.Sessions) x.Anchor = x.Anchor.Reanchor(c);
        s.Seen = s.Seen.Where(kv => kv.Value >= c.WallMs).ToDictionary(kv => kv.Key, kv => kv.Value);
        var live = s.Sessions.Select(x => x.SessionId).ToHashSet();
        s.Outbox = s.Outbox.Where(e => SessionEventCodec.Decode(e).Event is { } ev && live.Contains(ev.SessionId)).ToList();
        if (s.PendingPolicy != null && s.PendingAnchor != null)
        {
            if (s.PendingAnchor.Remaining(c) <= 0) { s.Policy = s.PendingPolicy; s.PendingPolicy = null; s.PendingAnchor = null; }
            else s.PendingAnchor = s.PendingAnchor.Reanchor(c);
        }
        foreach (var p in s.Profiles.Where(p => p.RemovalAnchor != null).ToList())
        {
            if (p.RemovalAnchor!.Remaining(c) <= 0) s.Profiles.Remove(p);
            else p.RemovalAnchor = p.RemovalAnchor.Reanchor(c);
        }
    }

    public ISet<string> Blocked(AgentState s, Clock c)
    {
        var b = new HashSet<string>();
        if (s.Policy.DatingAlwaysBlocked) b.Add("dating");
        foreach (var x in s.Sessions.Where(x => x.Anchor.Remaining(c) > 0)) b.UnionWith(x.Applied);
        return b;
    }

    public long Remaining(AgentState s, Clock c) => s.Sessions.Select(x => x.Anchor.Remaining(c)).DefaultIfEmpty(0).Max();

    private static bool IsTest(SessionDto x) => x.RiskCode == "synthetic_test";

    /// <summary>Gatilho local. Durante sessão protetora nada é reiniciado ou prolongado; sessão de teste cede lugar.</summary>
    public bool StartLocal(AgentState s, Clock c, string eventType, string risk)
    {
        Tick(s, c);
        s.Sessions.RemoveAll(IsTest);
        if (s.Sessions.Any(x => x.Applied.Any())) return false;
        var ev = new SessionEvent(newId(), newId(), s.DeviceId, eventType, risk, s.Policy.Version, 1,
            new HashSet<string> { "instagram", "dating" }, c.WallMs - c.WallMs % 1000, c.WallMs - c.WallMs % 1000 + s.Policy.SessionMs);
        s.Sessions.Add(new SessionDto
        {
            EventId = ev.EventId, SessionId = ev.SessionId, Origin = s.DeviceId, RiskCode = risk, Scope = ["dating", "instagram"],
            StartedAtMs = ev.StartedAtMs, ExpiresAtMs = ev.ExpiresAtMs, Local = true, Applied = ["dating", "instagram"],
            Anchor = Anchor.Start(c, s.Policy.SessionMs),
        });
        s.Seen[ev.EventId] = ev.ExpiresAtMs + Limits.SkewMs;
        s.Outbox.Add(SessionEventCodec.Encode(ev));
        return true;
    }

    public static bool ValidTestDomain(string d) =>
        d is "example.net" || System.Text.RegularExpressions.Regex.IsMatch(d, @"^[a-z0-9-]{1,40}\.(example|test)$");

    /// <summary>Teste do harness: só um domínio reservado, 2–15 min, nunca publicado ao coordenador.</summary>
    public bool StartTest(AgentState s, Clock c, string domain, int minutes)
    {
        Tick(s, c);
        if (s.Sessions.Count > 0 || !ValidTestDomain(domain) || minutes is not (2 or 5 or 15)) return false;
        s.Sessions.Add(new SessionDto
        {
            EventId = newId(), SessionId = newId(), Origin = s.DeviceId, RiskCode = "synthetic_test", Scope = ["instagram"],
            StartedAtMs = c.WallMs, ExpiresAtMs = c.WallMs + minutes * 60_000L, Local = true, Applied = [],
            Anchor = Anchor.Start(c, minutes * 60_000L), TestDomain = domain,
        });
        return true;
    }

    public ISet<string> TestDomains(AgentState s, Clock c) =>
        s.Sessions.Where(x => x.TestDomain != null && x.Anchor.Remaining(c) > 0).Select(x => x.TestDomain!).ToHashSet();

    /// <summary>Sessão vinda do coordenador: só acrescenta; nunca encurta, prolonga ou reativa.</summary>
    public string AcceptRemote(AgentState s, Clock c, SessionDto r)
    {
        Tick(s, c);
        if (s.Seen.ContainsKey(r.EventId)) return "duplicate";
        var keep = r.ExpiresAtMs + Limits.SkewMs;
        if (s.Sessions.Any(x => x.SessionId == r.SessionId)) { s.Seen[r.EventId] = keep; return "duplicate"; }
        var dur = r.ExpiresAtMs - r.StartedAtMs;
        if (dur < 4 * Limits.Hour || dur > 24 * Limits.Hour) return "rejected";
        if (r.StartedAtMs > c.WallMs + Limits.SkewMs) return "rejected";
        var left = r.ExpiresAtMs - c.WallMs;
        if (left <= 0) { s.Seen[r.EventId] = keep; return "expired"; }
        s.Seen[r.EventId] = keep;
        if (s.Sessions.Any(x => x.Origin == r.Origin && !IsTest(x))) return "same_origin";
        r.Local = r.Origin == s.DeviceId;
        r.Applied = r.Scope.Intersect(["instagram", "dating"]).ToArray();
        r.Anchor = Anchor.Start(c, Math.Min(left, dur));
        s.Sessions.Add(r);
        return "accepted";
    }

    /// <summary>Política: ampliação imediata; redução só após 48 h (ou concessão do custodiante).</summary>
    public string ProposePolicy(AgentState s, Clock c, PolicyDto p)
    {
        if (!Limits.AllowedSessionMs.Contains(p.SessionMs)) return "rejected";
        var reduction = p.SessionMs < s.Policy.SessionMs || (s.Policy.DatingAlwaysBlocked && !p.DatingAlwaysBlocked);
        p.Version = s.Policy.Version + 1;
        if (!reduction) { s.Policy = p; s.PendingPolicy = null; s.PendingAnchor = null; return "applied"; }
        s.PendingPolicy = p;
        s.PendingAnchor = Anchor.Start(c, Limits.GraceMs);
        return "scheduled";
    }

    /// <summary>Mesma regra do SyncConfigRule Kotlin: com bloqueio permanente, só a primeira configuração; em sessão, nunca.</summary>
    public bool SyncConfigAllowed(AgentState s, Clock c, bool hasConfig, bool removing) =>
        s.Sessions.Count == 0 && (Blocked(s, c).Count == 0 || (!hasConfig && !removing));

    /// <summary>A07: efeito local de uma concessão já verificada.</summary>
    public void ApplyRecovery(AgentState s, string action)
    {
        void EndAll() { s.Sessions.Clear(); s.Outbox.Clear(); }   // Seen mantido: estado remoto não reativa
        void NoPermanent() { s.Policy = new PolicyDto { Version = s.Policy.Version + 1, SessionMs = s.Policy.SessionMs }; s.PendingPolicy = null; s.PendingAnchor = null; }
        switch (action)
        {
            case "end_sessions": EndAll(); break;
            case "cancel_permanent": NoPermanent(); break;
            case "reduce_policy_now":
                if (s.PendingPolicy != null) { s.Policy = s.PendingPolicy; s.PendingPolicy = null; s.PendingAnchor = null; }
                break;
            case "disable_detector": s.DetectorDisabled = true; break;
            case "uninstall_agent": EndAll(); NoPermanent(); s.Sync.UninstallAuthorized = true; break;
        }
        s.Count("recovery_" + action);
    }

    /// <summary>Desinstalar/parar é permitido sem custodiante só sem nenhuma restrição ativa ou agendada.</summary>
    public bool UninstallAllowed(AgentState s, Clock c) =>
        s.Sync.UninstallAuthorized || (Blocked(s, c).Count == 0 && s.PendingPolicy == null && s.Sessions.Count == 0);
}

/// <summary>C02 no Windows: resumo HMAC do nome normalizado com chave local (protegida por DPAPI no serviço).</summary>
public static partial class Profiles
{
    [GeneratedRegex("^[a-z0-9._]{1,30}$")] private static partial Regex Handle();

    public static string? Normalize(string raw)
    {
        var h = raw.Trim().TrimStart('@').ToLowerInvariant();
        return Handle().IsMatch(h) ? h : null;
    }

    public static string Digest(byte[] key, string normalized) =>
        Convert.ToHexString(HMACSHA256.HashData(key, Encoding.UTF8.GetBytes(normalized))).ToLowerInvariant();

    public static string Label(string normalized) => normalized[0] + new string('•', Math.Min(normalized.Length - 1, 8)) + $" ({normalized.Length})";

    /// <summary>Caminhos do Instagram que não são perfis.</summary>
    public static readonly IReadOnlySet<string> Reserved = new HashSet<string>
    {
        "explore", "direct", "accounts", "p", "reel", "reels", "stories", "about", "legal", "developer", "web", "challenge", "emails", "privacy", "session",
    };
}
