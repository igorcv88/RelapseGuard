using System.Diagnostics;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text.Json;
using Microsoft.Win32;
using RelapseGuard.Core;

namespace RelapseGuard.Agent;

/// <summary>Configuração do transporte (E06). A chave HMAC fica protegida por DPAPI em keys.bin.</summary>
public sealed class SyncConfig
{
    public string Host { get; set; } = "";
    public int Port { get; set; } = 8883;
    public bool Tls { get; set; } = true;
    public string User { get; set; } = "";
    public string Password { get; set; } = "";
}

/// <summary>
/// Estado e enforcement do agente Windows (E02/E03). Tudo serializado por [Gate]. Arquivos em
/// %ProgramData%\RelapseGuard com ACL: SYSTEM controle total, Administradores só leitura.
/// </summary>
public sealed class AgentHost
{
    public static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "RelapseGuard");
    private static readonly string StateFile = Path.Combine(Dir, "state.json");
    private static readonly string KeysFile = Path.Combine(Dir, "keys.bin");
    private static readonly string ConfigFile = Path.Combine(Dir, "sync.json");
    private static readonly string StatusFile = Path.Combine(Dir, "status.json");
    private static readonly string Hosts = Path.Combine(Environment.SystemDirectory, "drivers", "etc", "hosts");
    private const string ChromeKey = @"SOFTWARE\Policies\Google\Chrome\URLBlocklist";
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };
    private static readonly byte[] Entropy = "relapseguard-agent-v1"u8.ToArray();

    public readonly object Gate = new();
    public AgentState State { get; private set; } = new();
    public readonly AgentEngine Engine = new(() => Guid.NewGuid().ToString());
    private readonly string catalog;
    private byte[] deviceKey = [];
    private byte[] profileKey = [];
    public Mqtt? Transport { get; set; }
    public long? LastExtensionContactMs { get; set; }
    public string LastEnforce { get; private set; } = "";
    public string? LastIpcError { get; set; }
    public Dictionary<string, string> Coverage { get; private set; } = [];
    private static readonly string BootId = "boot-" + (DateTime.UtcNow - TimeSpan.FromMilliseconds(Environment.TickCount64)).ToString("yyyyMMddHHmm");

    public AgentHost()
    {
        using var s = typeof(AgentHost).Assembly.GetManifestResourceStream("services.json")!;
        catalog = new StreamReader(s).ReadToEnd();
    }

    public static Clock Now() => new(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), Environment.TickCount64, BootId);

    // ---------------- armazenamento ----------------

    public static void SecureDir()
    {
        var di = Directory.CreateDirectory(Dir);
        var sec = new DirectorySecurity();
        sec.SetAccessRuleProtection(true, false);
        var inherit = InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit;
        sec.AddAccessRule(new FileSystemAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
        sec.AddAccessRule(new FileSystemAccessRule(new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null), FileSystemRights.ReadAndExecute, inherit, PropagationFlags.None, AccessControlType.Allow));
        di.SetAccessControl(sec);
    }

    public void Load()
    {
        SecureDir();
        State = File.Exists(StateFile) ? JsonSerializer.Deserialize<AgentState>(File.ReadAllText(StateFile)) ?? new() : new();
        if (State.DeviceId == "") State.DeviceId = "pc-" + Guid.NewGuid().ToString("N")[..16];
        if (File.Exists(KeysFile))
        {
            var raw = ProtectedData.Unprotect(File.ReadAllBytes(KeysFile), Entropy, DataProtectionScope.LocalMachine);
            profileKey = raw[..32];
            deviceKey = raw.Length >= 64 ? raw[32..64] : [];
        }
        else
        {
            profileKey = RandomNumberGenerator.GetBytes(32);
            SaveKeys();
        }
        Save();
    }

    private void SaveKeys() => Atomic(KeysFile, ProtectedData.Protect(profileKey.Concat(deviceKey).ToArray(), Entropy, DataProtectionScope.LocalMachine));

    public void Save() => Atomic(StateFile, JsonSerializer.SerializeToUtf8Bytes(State, Json));

    private static void Atomic(string path, byte[] data)
    {
        var tmp = path + ".tmp";
        File.WriteAllBytes(tmp, data);
        File.Move(tmp, path, true);
    }

    public SyncConfig? Config() => File.Exists(ConfigFile) && deviceKey.Length == 32 ? JsonSerializer.Deserialize<SyncConfig>(File.ReadAllText(ConfigFile)) : null;

    public SyncCore? Sync() => deviceKey.Length == 32 ? new SyncCore(State.DeviceId, EnvelopeCodec.Hmac(deviceKey)) : null;

    /// <summary>Durante restrição só a primeira configuração é aceita: desligar a propagação não encerra proteção.</summary>
    public string Configure(SyncConfig? cfg, string? keyHex)
    {
        var c = Now();
        Engine.Tick(State, c);
        if (!Engine.SyncConfigAllowed(State, c, Config() != null, cfg == null)) return "refused: restriction active";
        if (cfg == null) { File.Delete(ConfigFile); deviceKey = []; SaveKeys(); return "removed"; }
        if (keyHex != null)
        {
            if (keyHex.Length != 64 || !keyHex.All(Uri.IsHexDigit)) return "invalid key";
            deviceKey = Convert.FromHexString(keyHex);
            SaveKeys();
        }
        if (deviceKey.Length != 32) return "missing key";
        Atomic(ConfigFile, JsonSerializer.SerializeToUtf8Bytes(cfg, Json));
        return "ok";
    }

    // ---------------- perfis ----------------

    public string AddProfile(string raw, bool isTest = false)
    {
        var h = Profiles.Normalize(raw);
        if (h == null) return "invalid";
        if (isTest && !h.StartsWith("rg_lab_", StringComparison.Ordinal)) return "test handle must start with rg_lab_";
        var d = Profiles.Digest(profileKey, h);
        if (State.Profiles.Any(p => p.Digest == d)) return "exists";
        State.Profiles.Add(new ProfileDto { Id = Guid.NewGuid().ToString("N")[..12], Digest = d, Label = Profiles.Label(h), IsTest = isTest });
        return "added";
    }

    /// <summary>C04 no desktop: correspondência exata do nome do caminho com perfil cadastrado.</summary>
    public ProfileDto? MatchProfile(string candidate)
    {
        var h = Profiles.Normalize(candidate);
        if (State.DetectorDisabled || h == null || Profiles.Reserved.Contains(h)) return null;
        var d = Profiles.Digest(profileKey, h);
        return State.Profiles.FirstOrDefault(p => p.Digest == d);
    }

    // ---------------- enforcement ----------------

    public ISet<string> DesiredDomains(Clock c)
    {
        var d = Catalog.Domains(catalog, Engine.Blocked(State, c));
        d.UnionWith(Engine.TestDomains(State, c));
        return d;
    }

    /// <summary>Reaplica hosts e política do Chrome; alteração externa do bloco é revertida e contada.</summary>
    public void Enforce(string reason)
    {
        var c = Now();
        Engine.Tick(State, c);
        var domains = DesiredDomains(c).ToList();
        var cov = new Dictionary<string, string>();
        try
        {
            var lines = File.ReadAllLines(Hosts).ToList();
            var want = HostsBlock.Build(domains);
            var have = HostsBlock.Current(lines);
            if (!have.SequenceEqual(want))
            {
                if (State.LastHostsBlock != null && string.Join("\n", have) != State.LastHostsBlock) State.Count("tamper_hosts");
                File.WriteAllLines(Hosts, HostsBlock.Merge(lines, want));
                FlushDns();
            }
            State.LastHostsBlock = string.Join("\n", want);
            cov["hosts"] = domains.Count == 0 ? "idle" : "applied";
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            State.Count("hosts_error");
            cov["hosts"] = "failed";
        }
        try
        {
            using var k = Registry.LocalMachine.CreateSubKey(ChromeKey, true);
            var existing = k.GetValueNames().ToDictionary(n => n, n => k.GetValue(n)?.ToString() ?? "");
            var plan = ChromePolicy.Compute(existing, State.ChromeOwned, domains);
            if (plan.Tampered) State.Count("tamper_chrome_policy");
            foreach (var (n, v) in plan.Writes) k.SetValue(n, v, RegistryValueKind.String);
            foreach (var n in plan.Deletes) k.DeleteValue(n, false);
            State.ChromeOwned = plan.Owned;
            cov["chrome_policy"] = domains.Count == 0 ? "idle" : "applied";
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or System.Security.SecurityException)
        {
            State.Count("chrome_policy_error");
            cov["chrome_policy"] = "failed";
        }
        cov["extension"] = LastExtensionContactMs is { } t && c.WallMs - t < 5 * 60_000 ? "connected" : "unknown";
        Coverage = cov;
        LastEnforce = reason;
        Save();
        WriteStatus(c);
    }

    private static void FlushDns()
    {
        try { Process.Start(new ProcessStartInfo("ipconfig", "/flushdns") { CreateNoWindow = true, UseShellExecute = false })?.WaitForExit(5000); }
        catch (System.ComponentModel.Win32Exception) { /* sem efeito na proteção; só no cache */ }
    }

    public Dictionary<string, object?> Status(Clock c) => new()
    {
        ["app_version"] = typeof(AgentHost).Assembly.GetName().Version?.ToString(),
        ["device_id"] = State.DeviceId,
        ["flow"] = State.Sessions.Count > 0 ? "LOCKED" : "READY",
        ["remaining_ms"] = Engine.Remaining(State, c),
        ["blocked"] = Engine.Blocked(State, c).OrderBy(x => x).ToArray(),
        ["test_domains"] = Engine.TestDomains(State, c).ToArray(),
        ["dating_always_blocked"] = State.Policy.DatingAlwaysBlocked,
        ["pending_policy"] = State.PendingPolicy != null,
        ["profiles"] = State.Profiles.Select(p => p.Label).ToArray(),
        ["coverage"] = Coverage,
        ["counters"] = State.Counters,
        ["sync"] = new Dictionary<string, object?>
        {
            ["configured"] = Config() != null, ["connected"] = Transport?.Connected ?? false, ["last_error"] = Transport?.LastError,
            ["custodian_pinned"] = State.Sync.Custodian != null, ["pending_recovery"] = State.Sync.Pending.Values.Select(r => r.Action).ToArray(),
            ["uninstall_authorized"] = State.Sync.UninstallAuthorized,
        },
        ["uninstall_allowed"] = Engine.UninstallAllowed(State, c),
        ["last_enforce"] = LastEnforce,
        ["last_ipc_error"] = LastIpcError,
    };

    private void WriteStatus(Clock c) => Atomic(StatusFile, JsonSerializer.SerializeToUtf8Bytes(Status(c), Json));

    /// <summary>Remove apenas o que o agente criou (hosts e valores próprios do Chrome).</summary>
    public void Cleanup()
    {
        try { var l = File.ReadAllLines(Hosts).ToList(); File.WriteAllLines(Hosts, HostsBlock.Merge(l, [])); FlushDns(); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { State.Count("hosts_error"); }
        using var k = Registry.LocalMachine.OpenSubKey(ChromeKey, true);
        foreach (var n in State.ChromeOwned) k?.DeleteValue(n, false);
        State.ChromeOwned = [];
        Save();
    }

    // ---------------- sincronização ----------------

    public void Flush()
    {
        var sync = Sync();
        if (sync == null || Transport == null) return;
        foreach (var raw in sync.Outgoing(State, Now().WallMs)) Transport.PublishUp(raw);
        Save();
    }

    public void OnMessage(string raw)
    {
        var sync = Sync();
        if (sync == null) return;
        var c = Now();
        switch (sync.Open(State, raw, c.WallMs))
        {
            case Inbound.State st:
                sync.ApplyState(State, st, Engine, c);
                Enforce("remote");
                Transport?.PublishUp(sync.Ack(State, st.Seq, Coverage, c.WallMs));
                break;
            case Inbound.Receipt r:
                sync.ApplyReceipt(State, r);
                break;
            case Inbound.Grant g:
                var (why, action) = sync.ApplyGrant(State, g.Value, c.WallMs);
                if (why == "") Engine.ApplyRecovery(State, action);
                Enforce("recovery");
                break;
        }
        Save();
    }

    public string RequestRecovery(string action)
    {
        var sync = Sync();
        if (sync == null || Transport == null) return "no coordinator: wait for expiry / 48 h grace";
        if (State.Sync.Custodian == null) return "no custodian pinned: wait for expiry / 48 h grace";
        var raw = sync.RequestRecovery(State, action, "req-" + Guid.NewGuid().ToString("N")[..20], Now().WallMs);
        if (raw == null) return "invalid action";
        Save();
        return Transport.PublishUp(raw) ? "sent" : "offline: not sent";
    }
}
