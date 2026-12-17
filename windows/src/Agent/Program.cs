using System.Text;
using System.Text.Json;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using RelapseGuard.Agent;

// rg-agent.exe
//   service                         (executado pelo SCM)
//   install <extension-id> | uninstall
//   status | trigger | recover <ação> | test <dominio.example> <2|5|15>
//   profile-add <nome> | profile-remove <id> | policy <horas> <dating:true|false>
//   sync-config <host> <porta> <tls> <usuário>   (senha e chave lidas da entrada padrão)
//   chrome-extension://<id>/        (host de Native Messaging, iniciado pelo Chrome)
if (args.Length > 0 && args[0].StartsWith("chrome-extension://", StringComparison.Ordinal)) return NativeHost.Run();
var cmd = args.Length > 0 ? args[0] : "status";
switch (cmd)
{
    case "service":
        var b = Host.CreateApplicationBuilder();
        b.Services.AddWindowsService(o => o.ServiceName = Install.ServiceName);
        b.Services.AddHostedService<Worker>();
        b.Build().Run();
        return 0;
    case "install":
        if (args.Length < 2) { Console.Error.WriteLine("uso: rg-agent install <extension-id>"); return 2; }
        return Install.Run(Environment.ProcessPath!, args[1]);
    case "uninstall":
        var r = Call(new() { ["cmd"] = "uninstall" });
        if (!r.Contains("\"ok\":true", StringComparison.Ordinal)) return 3;
        return Install.Remove();
}
var req = cmd switch
{
    "status" or "trigger" => new Dictionary<string, object?> { ["cmd"] = cmd },
    "recover" when args.Length > 1 => new() { ["cmd"] = "recover", ["action"] = args[1] },
    "test" when args.Length > 2 => new() { ["cmd"] = "test", ["domain"] = args[1], ["minutes"] = int.Parse(args[2]) },
    "profile-add" when args.Length > 1 => new() { ["cmd"] = "profile_add", ["handle"] = args[1] },
    "profile-add-test" when args.Length > 1 => new() { ["cmd"] = "profile_add_test", ["handle"] = args[1] },
    "profile-remove" when args.Length > 1 => new() { ["cmd"] = "profile_remove", ["id"] = args[1] },
    "policy" when args.Length > 2 => new() { ["cmd"] = "policy", ["session_hours"] = int.Parse(args[1]), ["dating_always_blocked"] = args[2] == "true" },
    "sync-config" when args.Length > 4 => new() { ["cmd"] = "sync_config", ["host"] = args[1], ["port"] = int.Parse(args[2]),
        ["tls"] = args[3] == "true", ["user"] = args[4], ["password"] = Console.ReadLine(), ["key"] = Console.ReadLine() },
    "sync-remove" => new() { ["cmd"] = "sync_config" },
    _ => null,
};
if (req == null) { Console.Error.WriteLine("comando desconhecido"); return 2; }
Call(req);
return 0;

static string Call(Dictionary<string, object?> req)
{
    var r = RelapseGuard.Agent.Ipc.Call(JsonSerializer.Serialize(req));
    Console.WriteLine(r);
    return r;
}

namespace RelapseGuard.Agent
{
    public sealed class Worker : BackgroundService
    {
        protected override async Task ExecuteAsync(CancellationToken ct)
        {
            var host = new AgentHost();
            lock (host.Gate) { host.Load(); host.Enforce("start"); }
            _ = Ipc.ServeAsync(host, ct);
            Mqtt? mqtt = null;
            Task? mqttTask = null;
            while (!ct.IsCancellationRequested)
            {
                SyncConfig? cfg;
                lock (host.Gate) cfg = host.Config();
                if (cfg != null && mqtt == null)
                {
                    mqtt = new Mqtt(host, cfg, host.State.DeviceId);
                    host.Transport = mqtt;
                    mqttTask = mqtt.RunAsync(ct);
                }
                lock (host.Gate) host.Enforce("periodic");
                try { await Task.Delay(TimeSpan.FromSeconds(30), ct); } catch (OperationCanceledException) { break; }
            }
            if (mqttTask != null) await mqttTask;
        }
    }

    /// <summary>
    /// Host de Native Messaging (E04): mensagens com prefixo de 4 bytes, JSON. Só repassa comandos
    /// não administrativos ao serviço; o nome do perfil nunca é gravado nem registrado.
    /// </summary>
    public static class NativeHost
    {
        private static readonly HashSet<string> Allowed = ["blocked", "context", "trigger"];

        public static int Run()
        {
            var stdin = Console.OpenStandardInput();
            var stdout = Console.OpenStandardOutput();
            var len = new byte[4];
            while (stdin.ReadAtLeast(len, 4, false) == 4)
            {
                var n = BitConverter.ToInt32(len);
                if (n is <= 0 or > 4096) return 1;
                var buf = new byte[n];
                if (stdin.ReadAtLeast(buf, n, false) != n) return 1;
                string reply;
                try
                {
                    using var doc = JsonDocument.Parse(buf);
                    var cmd = doc.RootElement.TryGetProperty("cmd", out var c) ? c.GetString() : null;
                    reply = cmd != null && Allowed.Contains(cmd) ? Ipc.Call(Encoding.UTF8.GetString(buf)) : "{\"ok\":false,\"error\":\"cmd\"}";
                }
                catch (Exception e) when (e is JsonException or IOException or TimeoutException)
                {
                    reply = "{\"ok\":false,\"error\":\"agent unavailable\"}";
                }
                var outb = Encoding.UTF8.GetBytes(reply);
                stdout.Write(BitConverter.GetBytes(outb.Length));
                stdout.Write(outb);
                stdout.Flush();
            }
            return 0;
        }
    }
}
