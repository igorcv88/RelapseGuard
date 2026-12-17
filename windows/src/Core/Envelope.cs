using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace RelapseGuard.Core;

/// <summary>D03 envelope v1 — mesmas regras de core/Envelope.kt e coordinator/relapseguard/envelope.py.</summary>
public sealed record Envelope(string Kind, string DeviceId, long Seq, string SentAt, string Body)
{
    public byte[] Canonical() =>
        Encoding.UTF8.GetBytes(string.Join("\n", "relapseguard-envelope-v1", Kind, DeviceId, Seq.ToString(), SentAt, Body));
}

public static partial class EnvelopeCodec
{
    public const int Version = 1;
    public static readonly IReadOnlySet<string> Kinds = new HashSet<string> { "event", "ack", "state", "receipt", "recovery_request", "recovery_grant" };
    private static readonly HashSet<string> Keys = new() { "v", "kind", "device_id", "seq", "sent_at", "body", "mac" };
    private const int MaxBody = 16 * 1024;
    private const long MaxSeq = 1L << 53;

    [GeneratedRegex("^[A-Za-z0-9-]{8,64}$")] internal static partial Regex Id();
    [GeneratedRegex(@"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?Z$")] internal static partial Regex Utc();
    [GeneratedRegex("^[0-9a-f]{64}$")] private static partial Regex MacHex();

    public static Func<byte[], byte[]> Hmac(byte[] key) => c => HMACSHA256.HashData(key, c);

    public static string Seal(Func<byte[], byte[]> mac, Envelope e) => JsonSerializer.Serialize(new Dictionary<string, object>
    {
        ["v"] = Version, ["kind"] = e.Kind, ["device_id"] = e.DeviceId, ["seq"] = e.Seq, ["sent_at"] = e.SentAt, ["body"] = e.Body,
        ["mac"] = Convert.ToHexString(mac(e.Canonical())).ToLowerInvariant(),
    }, Opts);

    internal static readonly JsonSerializerOptions Opts = new() { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    /// <summary>Valida forma e MAC. Devolve (envelope, "") ou (null, motivo).</summary>
    public static (Envelope? Env, string Reason) Open(Func<byte[], byte[]> mac, string raw)
    {
        using var doc = StrictJson.Parse(raw);
        if (doc is null) return (null, "not json");
        var o = doc.RootElement;
        if (o.ValueKind != JsonValueKind.Object) return (null, "fields");
        var names = o.EnumerateObject().Select(p => p.Name).ToHashSet();
        if (!names.SetEquals(Keys)) return (null, "fields");
        if (StrictJson.Int(o, "v") != Version) return (null, "version");
        var kind = StrictJson.Str(o, "kind");
        if (kind is null || !Kinds.Contains(kind)) return (null, "kind");
        var dev = StrictJson.Str(o, "device_id");
        if (dev is null || !Id().IsMatch(dev)) return (null, "device_id");
        var seq = StrictJson.Int(o, "seq");
        if (seq is null || seq < 1 || seq > MaxSeq) return (null, "seq");
        var sent = StrictJson.Str(o, "sent_at");
        if (sent is null || !Utc().IsMatch(sent)) return (null, "sent_at");
        var body = StrictJson.Str(o, "body");
        if (body is null || Encoding.UTF8.GetByteCount(body) > MaxBody) return (null, "body");
        var given = StrictJson.Str(o, "mac");
        if (given is null || !MacHex().IsMatch(given)) return (null, "mac format");
        var e = new Envelope(kind, dev, seq.Value, sent, body);
        return CryptographicOperations.FixedTimeEquals(mac(e.Canonical()), Convert.FromHexString(given)) ? (e, "") : (null, "mac");
    }
}
