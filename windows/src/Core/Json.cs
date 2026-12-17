using System.Text.Json;

namespace RelapseGuard.Core;

/// <summary>Leitura estrita: chave duplicada é recusada (mesma regra de Kotlin e Python).</summary>
internal static class StrictJson
{
    public static JsonDocument? Parse(string raw)
    {
        try
        {
            var doc = JsonDocument.Parse(raw);
            if (HasDuplicates(doc.RootElement)) { doc.Dispose(); return null; }
            return doc;
        }
        catch (JsonException) { return null; }
    }

    private static bool HasDuplicates(JsonElement e)
    {
        switch (e.ValueKind)
        {
            case JsonValueKind.Object:
                var seen = new HashSet<string>(StringComparer.Ordinal);
                foreach (var p in e.EnumerateObject())
                    if (!seen.Add(p.Name) || HasDuplicates(p.Value)) return true;
                return false;
            case JsonValueKind.Array:
                return e.EnumerateArray().Any(HasDuplicates);
            default:
                return false;
        }
    }

    public static long? Int(JsonElement o, string k) =>
        o.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.Number && !v.GetRawText().Contains('.') &&
        !v.GetRawText().Contains('e') && !v.GetRawText().Contains('E') && v.TryGetInt64(out var n) ? n : null;

    public static string? Str(JsonElement o, string k) =>
        o.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;
}
