using System.Text.Json;
using RelapseGuard.Core;
using Xunit;

namespace RelapseGuard.Core.Tests;

/// <summary>Mesmos casos usados por Kotlin (core/) e Python (coordinator/).</summary>
public class SharedCasesTests
{
    internal static string Fixture(string name)
    {
        var dir = AppContext.BaseDirectory;
        while (dir != null && !Directory.Exists(Path.Combine(dir, "protocol"))) dir = Path.GetDirectoryName(dir);
        return File.ReadAllText(Path.Combine(dir ?? throw new FileNotFoundException("protocol/"), "protocol", "fixtures", "v1", name));
    }

    [Fact]
    public void SessionEventCases()
    {
        using var doc = JsonDocument.Parse(Fixture("cases.json"));
        var n = 0;
        foreach (var c in doc.RootElement.GetProperty("cases").EnumerateArray())
        {
            var raw = c.TryGetProperty("raw", out var r) ? r.GetString()! : c.GetProperty("event").GetRawText();
            var (ev, reason) = SessionEventCodec.Decode(raw);
            var name = c.GetProperty("name").GetString();
            if (c.GetProperty("valid").GetBoolean())
            {
                Assert.True(ev != null, $"{name}: {reason}");
                var (again, _) = SessionEventCodec.Decode(SessionEventCodec.Encode(ev!));
                Assert.Equal(SessionEventCodec.Encode(ev!), SessionEventCodec.Encode(again!));
            }
            else
            {
                Assert.True(c.GetProperty("reason").GetString() == reason, $"{name}: esperado {c.GetProperty("reason").GetString()}, obtido {reason}");
            }
            n++;
        }
        Assert.True(n >= 38);
    }

    [Fact]
    public void EnvelopeCases()
    {
        using var doc = JsonDocument.Parse(Fixture("envelope-cases.json"));
        var mac = EnvelopeCodec.Hmac(Convert.FromHexString(doc.RootElement.GetProperty("key_hex").GetString()!));
        foreach (var c in doc.RootElement.GetProperty("cases").EnumerateArray())
        {
            var (env, reason) = EnvelopeCodec.Open(mac, c.GetProperty("raw").GetString()!);
            var name = c.GetProperty("name").GetString();
            if (c.GetProperty("valid").GetBoolean())
            {
                Assert.True(env != null, $"{name}: {reason}");
                if (c.TryGetProperty("mac", out var m)) Assert.Equal(m.GetString(), Convert.ToHexString(mac(env!.Canonical())).ToLowerInvariant());
            }
            else
            {
                Assert.True(c.GetProperty("reason").GetString() == reason, $"{name}: esperado {c.GetProperty("reason").GetString()}, obtido {reason}");
            }
        }
    }

    [Fact]
    public void RecoveryCases()
    {
        using var doc = JsonDocument.Parse(Fixture("recovery-cases.json"));
        var cj = doc.RootElement.GetProperty("custodian");
        var cust = new Custodian(cj.GetProperty("credential_id").GetString()!, cj.GetProperty("public_key_spki").GetString()!,
            cj.GetProperty("rp_id").GetString()!, cj.GetProperty("origin").GetString()!);
        foreach (var c in doc.RootElement.GetProperty("cases").EnumerateArray())
        {
            var rq = c.GetProperty("request");
            var r = new RecoveryRequest(rq.GetProperty("request_id").GetString()!, rq.GetProperty("device_id").GetString()!,
                rq.GetProperty("action").GetString()!, rq.GetProperty("created_at").GetString()!, rq.GetProperty("expires_at").GetString()!);
            var gj = c.GetProperty("grant");
            var g = new RecoveryGrant(gj.GetProperty("request_id").GetString()!, gj.GetProperty("credential_id").GetString()!,
                gj.GetProperty("authenticator_data").GetString()!, gj.GetProperty("client_data_json").GetString()!, gj.GetProperty("signature").GetString()!);
            var used = c.TryGetProperty("used", out var u) ? u.EnumerateArray().Select(x => x.GetString()!).ToHashSet() : new HashSet<string>();
            var last = c.TryGetProperty("last_counter", out var lc) ? lc.GetInt64() : 0;
            var (reason, counter) = RecoveryVerifier.Verify(r, g, cust, c.GetProperty("now_ms").GetInt64(), used, last);
            var name = c.GetProperty("name").GetString();
            Assert.True(c.GetProperty("reason").GetString() == reason, $"{name}: esperado '{c.GetProperty("reason").GetString()}', obtido '{reason}'");
            if (reason == "" && c.TryGetProperty("counter", out var ec)) Assert.Equal(ec.GetInt64(), counter);
        }
    }
}
