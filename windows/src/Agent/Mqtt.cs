using System.Text;
using MQTTnet;
using MQTTnet.Client;
using MQTTnet.Protocol;

namespace RelapseGuard.Agent;

/// <summary>E06 — transporte MQTT. Só move envelopes; as decisões ficam em <see cref="AgentHost"/>.</summary>
public sealed class Mqtt(AgentHost host, SyncConfig cfg, string deviceId) : IDisposable
{
    private readonly IMqttClient client = new MqttFactory().CreateMqttClient();
    private string Base => $"rg/v1/{deviceId}/";
    public bool Connected => client.IsConnected;
    public string LastError { get; private set; } = "";

    public async Task RunAsync(CancellationToken ct)
    {
        client.ApplicationMessageReceivedAsync += e =>
        {
            if (!e.ApplicationMessage.Topic.StartsWith(Base, StringComparison.Ordinal)) return Task.CompletedTask;
            var raw = Encoding.UTF8.GetString(e.ApplicationMessage.PayloadSegment);
            lock (host.Gate) host.OnMessage(raw);
            return Task.CompletedTask;
        };
        var b = new MqttClientOptionsBuilder().WithTcpServer(cfg.Host, cfg.Port).WithClientId("rg-" + deviceId)
            .WithCredentials(cfg.User, cfg.Password).WithCleanSession(false).WithKeepAlivePeriod(TimeSpan.FromSeconds(60));
        if (cfg.Tls) b = b.WithTlsOptions(o => o.UseTls());
        var opts = b.Build();
        while (!ct.IsCancellationRequested)
        {
            if (!client.IsConnected)
            {
                try
                {
                    await client.ConnectAsync(opts, ct);
                    var sub = new MqttFactory().CreateSubscribeOptionsBuilder();
                    foreach (var t in new[] { "state", "receipt", "recovery" })
                        sub = sub.WithTopicFilter(f => f.WithTopic(Base + t).WithQualityOfServiceLevel(MqttQualityOfServiceLevel.AtLeastOnce));
                    await client.SubscribeAsync(sub.Build(), ct);
                    LastError = "";
                    lock (host.Gate) host.Flush();
                }
                catch (Exception e) when (e is not OperationCanceledException)
                {
                    LastError = e.GetType().Name;
                }
            }
            try { await Task.Delay(TimeSpan.FromSeconds(30), ct); } catch (OperationCanceledException) { break; }
        }
    }

    public bool PublishUp(string raw)
    {
        if (!client.IsConnected) return false;
        var msg = new MqttApplicationMessageBuilder().WithTopic(Base + "up").WithPayload(raw)
            .WithQualityOfServiceLevel(MqttQualityOfServiceLevel.AtLeastOnce).Build();
        _ = client.PublishAsync(msg).ContinueWith(t => { if (t.IsFaulted) LastError = "publish"; }, TaskScheduler.Default);
        return true;
    }

    public void Dispose() => client.Dispose();
}
