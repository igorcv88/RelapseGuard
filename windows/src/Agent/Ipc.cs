using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using RelapseGuard.Core;

namespace RelapseGuard.Agent;

/// <summary>
/// IPC local autenticado pelo Windows (E04): pipe nomeado com ACL (SYSTEM, Administradores, usuários
/// autenticados). Comandos que só ampliam ou consultam a proteção são abertos a qualquer usuário
/// local; configuração exige token de administrador elevado. Nenhum comando libera proteção: isso
/// exige concessão do custodiante (A07) ou o fim dos prazos.
/// </summary>
public static class Ipc
{
    public const string PipeName = "relapseguard-agent";
    private const int MaxRequest = 4096;
    private static readonly HashSet<string> AdminOnly = ["test", "profile_add", "profile_add_test", "profile_remove", "policy", "sync_config", "uninstall"];

    public static async Task ServeAsync(AgentHost host, CancellationToken ct)
    {
        var sec = new PipeSecurity();
        sec.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
        sec.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null), PipeAccessRights.ReadWrite, AccessControlType.Allow));
        sec.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.AuthenticatedUserSid, null), PipeAccessRights.ReadWrite, AccessControlType.Allow));
        sec.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.NetworkSid, null), PipeAccessRights.FullControl, AccessControlType.Deny));
        while (!ct.IsCancellationRequested)
        {
            var pipe = NamedPipeServerStreamAcl.Create(PipeName, PipeDirection.InOut, NamedPipeServerStream.MaxAllowedServerInstances,
                PipeTransmissionMode.Byte, PipeOptions.Asynchronous, 0, 0, sec);
            try { await pipe.WaitForConnectionAsync(ct); }
            catch (OperationCanceledException) { await pipe.DisposeAsync(); break; }
            _ = Task.Run(() => Handle(host, pipe), ct);
        }
    }

    private static async Task Handle(AgentHost host, NamedPipeServerStream pipe)
    {
        await using var _ = pipe;
        try
        {
            var buf = new byte[MaxRequest];
            var n = 0;
            while (n < buf.Length)
            {
                var r = await pipe.ReadAsync(buf.AsMemory(n));
                if (r == 0 || buf[n + r - 1] == (byte)'\n') { n += r; break; }
                n += r;
            }
            var admin = false;
            try
            {
                pipe.RunAsClient(() =>
                {
                    using var id = WindowsIdentity.GetCurrent(ifImpersonating: true);
                    admin = id != null && new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator);
                });
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException or InvalidOperationException)
            {
                admin = false;
                host.LastIpcError = $"impersonate:{ex.GetType().Name}:0x{ex.HResult:x8}";
            }
            var reply = Dispatch(host, Encoding.UTF8.GetString(buf, 0, n).Trim(), admin);
            var payload = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(reply) + "\n");
            await pipe.WriteAsync(payload);
            await pipe.FlushAsync();
            try { pipe.WaitForPipeDrain(); } catch (IOException) { /* cliente encerrou após ler */ }
        }
        catch (IOException) { /* cliente desconectou */ }
        catch (Exception ex)
        {
            host.LastIpcError = $"handle:{ex.GetType().Name}:0x{ex.HResult:x8}";
        }
    }

    public static Dictionary<string, object?> Dispatch(AgentHost host, string raw, bool admin)
    {
        JsonDocument doc;
        try { doc = JsonDocument.Parse(raw); } catch (JsonException) { return Err("not json"); }
        using var _ = doc;
        var o = doc.RootElement;
        if (o.ValueKind != JsonValueKind.Object || !o.TryGetProperty("cmd", out var cmdEl) || cmdEl.ValueKind != JsonValueKind.String) return Err("cmd");
        var cmd = cmdEl.GetString()!;
        if (AdminOnly.Contains(cmd) && !admin) return Err("administrator required");
        string? S(string k) => o.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;
        lock (host.Gate)
        {
            var c = AgentHost.Now();
            var e = host.Engine;
            var s = host.State;
            Dictionary<string, object?> res;
            switch (cmd)
            {
                case "status":
                    return host.Status(c);
                case "blocked":
                    host.LastExtensionContactMs = c.WallMs;
                    return new() { ["ok"] = true, ["domains"] = host.DesiredDomains(c).ToArray(), ["locked"] = s.Sessions.Count > 0 };
                case "context":
                    host.LastExtensionContactMs = c.WallMs;
                    var h = S("handle");
                    var matched = h == null ? null : host.MatchProfile(h);
                    if (matched == null) return new() { ["ok"] = true, ["trigger"] = false };
                    if (matched.IsTest)
                    {
                        var testStarted = e.StartTest(s, c, "example.net", 2);
                        s.Count("trigger_test_profile");
                        res = new() { ["ok"] = true, ["trigger"] = true, ["test"] = true, ["started"] = testStarted };
                    }
                    else
                    {
                        var started = e.StartLocal(s, c, "risk_trigger", "known_profile");
                        s.Count("trigger_known_profile");
                        res = new() { ["ok"] = true, ["trigger"] = true, ["started"] = started };
                    }
                    break;
                case "trigger":
                    res = new() { ["ok"] = true, ["started"] = e.StartLocal(s, c, "voluntary", "voluntary") };
                    break;
                case "test":
                    var mins = o.TryGetProperty("minutes", out var m) && m.TryGetInt32(out var mi) ? mi : 0;
                    res = new() { ["ok"] = e.StartTest(s, c, S("domain") ?? "", mins) };
                    break;
                case "profile_add":
                    res = new() { ["ok"] = true, ["result"] = host.AddProfile(S("handle") ?? "", false) };
                    break;
                case "profile_add_test":
                    var addTestRes = host.AddProfile(S("handle") ?? "", true);
                    var testId = addTestRes == "added" ? s.Profiles.LastOrDefault(x => x.IsTest)?.Id : null;
                    res = new() { ["ok"] = addTestRes == "added", ["result"] = addTestRes, ["id"] = testId };
                    break;
                case "profile_remove":
                    var p = s.Profiles.FirstOrDefault(x => x.Id == S("id"));
                    if (p != null && p.IsTest)
                    {
                        s.Profiles.Remove(p);
                        res = new() { ["ok"] = true, ["result"] = "removed (test)" };
                    }
                    else
                    {
                        if (p != null && p.RemovalAnchor == null) p.RemovalAnchor = Anchor.Start(c, Limits.GraceMs);
                        res = new() { ["ok"] = p != null, ["result"] = "scheduled after 48 h" };
                    }
                    break;
                case "policy":
                    var hours = o.TryGetProperty("session_hours", out var sh) && sh.TryGetInt32(out var hv) ? hv : 6;
                    var dating = o.TryGetProperty("dating_always_blocked", out var da) && da.ValueKind == JsonValueKind.True;
                    res = new() { ["ok"] = true, ["result"] = e.ProposePolicy(s, c, new PolicyDto { SessionMs = hours * Limits.Hour, DatingAlwaysBlocked = dating }) };
                    break;
                case "sync_config":
                    var cfg = S("host") == null ? null : new SyncConfig
                    {
                        Host = S("host")!, Port = o.TryGetProperty("port", out var po) && po.TryGetInt32(out var pv) ? pv : 8883,
                        Tls = !o.TryGetProperty("tls", out var tl) || tl.ValueKind != JsonValueKind.False, User = S("user") ?? "", Password = S("password") ?? "",
                    };
                    res = new() { ["ok"] = true, ["result"] = host.Configure(cfg, S("key")) };
                    break;
                case "recover":
                    var action = S("action") ?? "";
                    res = new() { ["ok"] = RecoveryVerifier.Actions.Contains(action), ["result"] = host.RequestRecovery(action) };
                    break;
                case "uninstall":
                    e.Tick(s, c);
                    if (!e.UninstallAllowed(s, c)) return Err("refused: restriction active; ask the trusted person (recover uninstall_agent) or wait");
                    host.Cleanup();
                    Install.Unharden();
                    return new() { ["ok"] = true, ["result"] = "cleaned; service may be removed" };
                default:
                    return Err("unknown cmd");
            }
            host.Enforce("ipc-" + cmd);
            host.Flush();
            return res;
        }
    }

    private static Dictionary<string, object?> Err(string why) => new() { ["ok"] = false, ["error"] = why };

    /// <summary>Cliente: CLI e host de Native Messaging.</summary>
    public static string Call(string json, int timeoutMs = 5000)
    {
        using var c = new NamedPipeClientStream(".", PipeName, PipeDirection.InOut, PipeOptions.None, TokenImpersonationLevel.Impersonation);
        c.Connect(timeoutMs);
        c.Write(Encoding.UTF8.GetBytes(json + "\n"));
        c.Flush();
        using var r = new StreamReader(c, Encoding.UTF8);
        return r.ReadLine() ?? "";
    }
}
