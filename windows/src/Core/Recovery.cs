using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace RelapseGuard.Core;

/// <summary>A07 — mesmas regras de core/Recovery.kt e coordinator/relapseguard/recovery.py.</summary>
public sealed record RecoveryRequest(string RequestId, string DeviceId, string Action, string CreatedAt, string ExpiresAt)
{
    public byte[] Canonical() => Encoding.UTF8.GetBytes(string.Join("\n", "relapseguard-recovery-v1", RequestId, DeviceId, Action, CreatedAt, ExpiresAt));
    public byte[] Challenge() => SHA256.HashData(Canonical());
}

public sealed record Custodian(string CredentialId, string PublicKeySpki, string RpId, string Origin);

public sealed record RecoveryGrant(string RequestId, string CredentialId, string AuthenticatorData, string ClientDataJson, string Signature);

public static class RecoveryVerifier
{
    public static readonly IReadOnlySet<string> Actions = new HashSet<string>
        { "end_sessions", "cancel_permanent", "reduce_policy_now", "disable_detector", "uninstall_agent", "change_custodian" };
    private const long MaxValidityMs = 24 * 3_600_000L;

    public static string B64u(byte[] b) => Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    public static byte[]? Unb64u(string s)
    {
        if (s.Any(c => !(char.IsAsciiLetterOrDigit(c) || c is '-' or '_'))) return null;
        var t = s.Replace('-', '+').Replace('_', '/');
        t += (t.Length % 4) switch { 2 => "==", 3 => "=", 0 => "", _ => "!" };
        try { return Convert.FromBase64String(t); } catch (FormatException) { return null; }
    }

    private static long? Ms(string s) =>
        System.Text.RegularExpressions.Regex.IsMatch(s, @"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$") ? SessionEventCodec.InstantMs(s) : null;

    public static string CheckRequest(RecoveryRequest r)
    {
        if (!EnvelopeCodec.Id().IsMatch(r.RequestId) || !EnvelopeCodec.Id().IsMatch(r.DeviceId)) return "request id";
        if (!Actions.Contains(r.Action)) return "action";
        var c = Ms(r.CreatedAt);
        var e = Ms(r.ExpiresAt);
        if (c is null || e is null || e - c < 1 || e - c > MaxValidityMs) return "validity";
        return "";
    }

    /// <summary>("", contador) se válido; (motivo, 0) caso contrário.</summary>
    public static (string Reason, long Counter) Verify(RecoveryRequest r, RecoveryGrant g, Custodian c, long nowMs, IReadOnlySet<string> used, long lastCounter = 0)
    {
        var chk = CheckRequest(r);
        if (chk != "") return (chk, 0);
        if (g.RequestId != r.RequestId) return ("request mismatch", 0);
        if (used.Contains(r.RequestId)) return ("reused", 0);
        if (nowMs < Ms(r.CreatedAt) || nowMs >= Ms(r.ExpiresAt)) return ("expired", 0);
        if (g.CredentialId != c.CredentialId) return ("credential", 0);
        var cdj = Unb64u(g.ClientDataJson);
        var ad = Unb64u(g.AuthenticatorData);
        var sig = Unb64u(g.Signature);
        JsonDocument? cd = null;
        try { if (cdj != null) cd = JsonDocument.Parse(cdj); } catch (JsonException) { cd = null; }
        using var cdDoc = cd;
        if (cdj is null || ad is null || sig is null || cd is null || cd.RootElement.ValueKind != JsonValueKind.Object) return ("encoding", 0);
        var o = cd.RootElement;
        if (StrictJson.Str(o, "type") != "webauthn.get") return ("type", 0);
        if (StrictJson.Str(o, "challenge") != B64u(r.Challenge())) return ("challenge", 0);
        if (StrictJson.Str(o, "origin") != c.Origin) return ("origin", 0);
        if (ad.Length < 37 || !CryptographicOperations.FixedTimeEquals(ad.AsSpan(0, 32), SHA256.HashData(Encoding.UTF8.GetBytes(c.RpId)))) return ("rp", 0);
        if ((ad[32] & 0x01) == 0) return ("user_presence", 0);
        if ((ad[32] & 0x04) == 0) return ("user_verification", 0);
        long counter = ((long)ad[33] << 24) | ((long)ad[34] << 16) | ((long)ad[35] << 8) | ad[36];
        if (counter != 0 && lastCounter != 0 && counter <= lastCounter) return ("counter", 0);
        var spki = Unb64u(c.PublicKeySpki);
        if (spki is null) return ("key", 0);
        using var key = ECDsa.Create();
        try { key.ImportSubjectPublicKeyInfo(spki, out _); } catch (CryptographicException) { return ("key", 0); }
        if (key.KeySize != 256) return ("key", 0);
        var signed = ad.Concat(SHA256.HashData(cdj)).ToArray();
        bool ok;
        try { ok = key.VerifyData(signed, sig, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence); }
        catch (CryptographicException) { ok = false; }
        return ok ? ("", Math.Max(counter, lastCounter)) : ("signature", 0);
    }
}
