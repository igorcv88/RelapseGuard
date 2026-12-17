using System.Diagnostics;
using Microsoft.Win32;

namespace RelapseGuard.Agent;

/// <summary>
/// E02 — instalação como serviço do Windows (Windows 11 Home, sem recursos Pro/Enterprise).
/// Endurecimento proporcional ao modelo de ameaça: Administradores podem consultar e iniciar, mas
/// não parar, reconfigurar nem excluir o serviço; ações de falha reiniciam o processo morto.
/// Quem assumir a posse do objeto do serviço consegue desfazer isso (limite declarado).
/// </summary>
public static class Install
{
    public const string ServiceName = "RelapseGuard";
    // SYSTEM: total. Administradores: consulta, enumeração, início, interrogação, leitura (sem stop/config/delete/WRITE_DAC).
    private const string HardenedSddl = "D:(A;;CCLCSWRPWPDTLOCRSDRCWDWO;;;SY)(A;;CCLCSWRPLOCRRC;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWLOCRRC;;;SU)";
    // Padrão do Windows para serviços.
    private const string DefaultSddl = "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWLOCRRC;;;SU)";
    public const string NativeHostName = "io.github.igorcv88.relapseguard";
    private static readonly string NativeHostKey = $@"SOFTWARE\Google\Chrome\NativeMessagingHosts\{NativeHostName}";

    private static int Sc(string args)
    {
        using var p = Process.Start(new ProcessStartInfo("sc.exe", args) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true })!;
        p.WaitForExit(15_000);
        return p.ExitCode;
    }

    public static int Run(string exe, string extensionId)
    {
        AgentHost.SecureDir();
        var rc = Sc($"create {ServiceName} binPath= \"\\\"{exe}\\\" service\" start= auto DisplayName= \"RelapseGuard\"");
        if (rc != 0 && rc != 1073) return rc;   // 1073 = já existe
        Sc($"description {ServiceName} \"RelapseGuard: aplica sessões de proteção (hosts e política do Chrome).\"");
        Sc($"failure {ServiceName} reset= 86400 actions= restart/5000/restart/5000/restart/30000");
        Sc($"failureflag {ServiceName} 1");
        Sc($"start {ServiceName}");
        // Manifesto do host de Native Messaging, só para a extensão do RelapseGuard.
        var dir = Path.GetDirectoryName(exe)!;
        var manifest = Path.Combine(dir, "native-host.json");
        File.WriteAllText(manifest, System.Text.Json.JsonSerializer.Serialize(new Dictionary<string, object>
        {
            ["name"] = NativeHostName, ["description"] = "RelapseGuard", ["path"] = exe, ["type"] = "stdio",
            ["allowed_origins"] = new[] { $"chrome-extension://{extensionId}/" },
        }));
        using (var k = Registry.LocalMachine.CreateSubKey(NativeHostKey)) k.SetValue("", manifest);
        return Sc($"sdset {ServiceName} {HardenedSddl}");
    }

    /// <summary>Chamado pelo próprio serviço (SYSTEM) só quando a desinstalação é permitida.</summary>
    public static void Unharden()
    {
        Sc($"sdset {ServiceName} {DefaultSddl}");
        Sc($"failure {ServiceName} reset= 0 actions= \"\"");
        Registry.LocalMachine.DeleteSubKeyTree(NativeHostKey, false);
    }

    public static int Remove()
    {
        Sc($"stop {ServiceName}");
        return Sc($"delete {ServiceName}");
    }
}
