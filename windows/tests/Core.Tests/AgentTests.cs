using System.Text.Json;
using RelapseGuard.Core;
using Xunit;

namespace RelapseGuard.Core.Tests;

public class AgentTests
{
    private static readonly JsonDocument Doc = JsonDocument.Parse(SharedCasesTests.Fixture("sync-cases.json"));
    private static string P(string k) => Doc.RootElement.GetProperty(k).GetString()!;
    private static readonly long Now = Doc.RootElement.GetProperty("now_ms").GetInt64();
    private readonly Clock clock = new(Now, 1_000_000, "boot-1");
    private int n;
    private AgentEngine Eng() => new(() => $"id-{++n:00000000}");
    private static SyncCore Core() => new(P("device_id"), EnvelopeCodec.Hmac(Convert.FromHexString(P("key_hex"))));
    private static AgentState NewState() => new() { DeviceId = P("device_id") };

    private static RecoveryRequest Req()
    {
        var r = Doc.RootElement.GetProperty("request");
        return new RecoveryRequest(r.GetProperty("request_id").GetString()!, r.GetProperty("device_id").GetString()!,
            r.GetProperty("action").GetString()!, r.GetProperty("created_at").GetString()!, r.GetProperty("expires_at").GetString()!);
    }

    [Fact]
    public void StateFromPythonCoordinatorAddsSessionAndPinsCustodian()
    {
        var s = NewState();
        var st = Assert.IsType<Inbound.State>(Core().Open(s, P("state"), Now));
        Core().ApplyState(s, st, Eng(), clock);
        Assert.Single(s.Sessions);
        Assert.Equal("pc-bbbbbbbb", s.Sessions[0].Origin);
        Assert.Contains("instagram", Eng().Blocked(s, clock));
        Assert.NotNull(s.Sync.Custodian);
        Assert.Equal(new Inbound.Invalid("replay"), Core().Open(s, P("state"), Now));
        Assert.Equal(new Inbound.Invalid("window"), Core().Open(NewState(), P("state"), Now + 11 * 60_000));
    }

    [Fact]
    public void LocalTriggerOutboxReceiptAndNoExtension()
    {
        var s = NewState();
        var e = Eng();
        Assert.True(e.StartLocal(s, clock, "voluntary", "voluntary"));
        var left = e.Remaining(s, clock);
        Assert.False(e.StartLocal(s, clock with { ElapsedMs = clock.ElapsedMs + 60_000 }, "risk_trigger", "known_profile"));
        Assert.True(e.Remaining(s, clock with { ElapsedMs = clock.ElapsedMs + 60_000 }) < left);   // não reinicia
        var out1 = Core().Outgoing(s, Now);
        Assert.Single(out1);
        var ev = SessionEventCodec.Decode(s.Outbox[0]).Event!;
        Core().ApplyReceipt(s, new Inbound.Receipt(ev.EventId, "accepted"));
        Assert.Empty(s.Outbox);
        Assert.Single(s.Sessions);
    }

    [Fact]
    public void ClockForwardDoesNotShortenAcrossBoots()
    {
        var s = NewState();
        var e = Eng();
        e.StartLocal(s, clock, "voluntary", "voluntary");
        var other = new Clock(Now + 30 * Limits.Hour, 5, "boot-2");   // relógio adiantado + reboot
        e.Tick(s, other);
        Assert.Single(s.Sessions);
    }

    [Fact]
    public void GrantVerifiedSingleUseAndUninstallGate()
    {
        var s = NewState();
        var core = Core();
        core.ApplyState(s, (Inbound.State)core.Open(s, P("state"), Now), Eng(), clock);
        var e = Eng();
        Assert.False(e.UninstallAllowed(s, clock));                       // sessão remota ativa
        s.Sync.Pending[Req().RequestId] = Req();
        var g = Assert.IsType<Inbound.Grant>(core.Open(s, P("grant"), Now));
        Assert.Equal(("", "end_sessions"), core.ApplyGrant(s, g.Value, Now));
        e.ApplyRecovery(s, "end_sessions");
        Assert.Empty(s.Sessions);
        // Estado remoto repetido não reativa a sessão encerrada (event_id já visto).
        var st = (Inbound.State)Core().Open(NewState(), P("state"), Now);
        core.ApplyState(s, st with { Seq = st.Seq + 1 }, e, clock);
        Assert.Empty(s.Sessions);
        s.Sync.Pending[Req().RequestId] = Req();
        Assert.Equal("reused", core.ApplyGrant(s, g.Value, Now).Reason);
        Assert.True(e.UninstallAllowed(s, clock));
    }

    [Fact]
    public void PolicyReductionWaitsGrace()
    {
        var s = NewState();
        var e = Eng();
        Assert.Equal("applied", e.ProposePolicy(s, clock, new PolicyDto { SessionMs = 6 * Limits.Hour, DatingAlwaysBlocked = true }));
        Assert.Equal("scheduled", e.ProposePolicy(s, clock, new PolicyDto { SessionMs = 6 * Limits.Hour, DatingAlwaysBlocked = false }));
        Assert.True(s.Policy.DatingAlwaysBlocked);
        Assert.False(e.UninstallAllowed(s, clock));
        e.Tick(s, clock with { ElapsedMs = clock.ElapsedMs + 49 * Limits.Hour });
        Assert.False(s.Policy.DatingAlwaysBlocked);
    }

    [Fact]
    public void CustodianChangeNeedsGrantOrGrace()
    {
        var s = NewState();
        var core = Core();
        core.ApplyState(s, (Inbound.State)core.Open(s, P("state"), Now), Eng(), clock);
        var c1 = s.Sync.Custodian!;
        var c2 = c1 with { CredentialId = "b3RoZXI" };
        core.ApplyState(s, new Inbound.State(10, [], c2), Eng(), clock);
        Assert.Equal(c1, s.Sync.Custodian);
        core.ApplyState(s, new Inbound.State(11, [], c2), Eng(), clock with { ElapsedMs = clock.ElapsedMs + 49 * Limits.Hour });
        Assert.Equal(c2, s.Sync.Custodian);
    }

    [Fact]
    public void HostsBlockPreservesOtherLines()
    {
        var orig = new List<string> { "# comentário", "127.0.0.1 localhost", "10.0.0.5 nas.local", "" };
        var merged = HostsBlock.Merge(orig, HostsBlock.Build(["instagram.com"]));
        Assert.Contains("0.0.0.0 www.instagram.com", merged);
        Assert.Equal(orig, HostsBlock.Merge(merged, []));
        Assert.Equal(HostsBlock.Build(["instagram.com"]), HostsBlock.Current(merged));
    }

    [Fact]
    public void ChromePolicyNeverTouchesThirdParty()
    {
        var existing = new Dictionary<string, string> { ["1"] = "example.org", ["7701"] = "terceiro.example" };
        var p = ChromePolicy.Compute(existing, [], ["instagram.com", "ig.me"]);
        Assert.DoesNotContain("7701", p.Writes.Keys);
        Assert.DoesNotContain("1", p.Writes.Keys);
        Assert.Equal(["7702", "7703"], p.Owned);
        var after = new Dictionary<string, string>(existing) { ["7702"] = "instagram.com", ["7703"] = "ig.me" };
        var clear = ChromePolicy.Compute(after, p.Owned, []);
        Assert.Equal(["7702", "7703"], clear.Deletes);
        after.Remove("7702");                                              // apagado à mão
        Assert.True(ChromePolicy.Compute(after, p.Owned, ["instagram.com", "ig.me"]).Tampered);
    }

    [Fact]
    public void CatalogOfficialOnlyAndProfiles()
    {
        var d = Catalog.Domains(SharedCasesTests.Fixture("../../../catalog/services.json"), new HashSet<string> { "instagram" });
        Assert.Contains("instagram.com", d);
        Assert.DoesNotContain("cdninstagram.com", d);
        Assert.Equal("perfil.teste", Profiles.Normalize(" @Perfil.Teste "));
        Assert.Null(Profiles.Normalize("nome com espaço"));
    }

    [Theory]
    [InlineData("risk_trigger", "known_profile")]
    [InlineData("voluntary", "voluntary")]
    public void RealTriggerAlwaysStartsFullSession(string type, string risk)
    {
        var s = NewState();
        var e = Eng();
        Assert.True(e.StartTest(s, clock, "example.net", 2));
        Assert.True(e.StartLocal(s, clock, type, risk));
        Assert.Single(s.Sessions);
        Assert.Empty(e.TestDomains(s, clock));
        Assert.Equal(6 * Limits.Hour, e.Remaining(s, clock));
        Assert.Contains("instagram", e.Blocked(s, clock));
        Assert.False(e.StartTest(s, clock, "example.net", 2));
    }

    [Fact]
    public void FirstSyncConfigurationAllowedUnderPermanentBlockOnly()
    {
        var s = NewState();
        var e = Eng();
        Assert.True(e.SyncConfigAllowed(s, clock, true, true));
        s.Policy.DatingAlwaysBlocked = true;
        Assert.True(e.SyncConfigAllowed(s, clock, false, false));
        Assert.False(e.SyncConfigAllowed(s, clock, true, false));
        Assert.False(e.SyncConfigAllowed(s, clock, true, true));
        e.StartLocal(s, clock, "voluntary", "voluntary");
        Assert.False(e.SyncConfigAllowed(s, clock, false, false));
    }

    [Fact]
    public void FirstCustodianUnderRestrictionWaits48h()
    {
        var s = NewState();
        s.Policy.DatingAlwaysBlocked = true;
        var core = Core();
        var st = (Inbound.State)core.Open(s, P("state"), Now);
        core.ApplyState(s, st, Eng(), clock);
        Assert.Null(s.Sync.Custodian);
        core.ApplyState(s, st, Eng(), clock with { ElapsedMs = clock.ElapsedMs + Limits.GraceMs });
        Assert.Equal(st.Custodian, s.Sync.Custodian);
    }
}
