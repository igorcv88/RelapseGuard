using System.Text.Json;
using System.Text.RegularExpressions;

namespace RelapseGuard.Core;

/// <summary>Domínios do catálogo (só evidência official) por categoria bloqueada.</summary>
public static partial class Catalog
{
    [GeneratedRegex(@"^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")] private static partial Regex Host();

    public static SortedSet<string> Domains(string catalogJson, ISet<string> categories)
    {
        using var doc = JsonDocument.Parse(catalogJson);
        var out_ = new SortedSet<string>(StringComparer.Ordinal);
        foreach (var s in doc.RootElement.GetProperty("services").EnumerateArray())
        {
            if (!categories.Contains(s.GetProperty("category").GetString()!)) continue;
            foreach (var d in s.GetProperty("domains").EnumerateArray())
            {
                var h = d.GetProperty("host").GetString()!.ToLowerInvariant();
                if (d.GetProperty("evidence").GetString() == "official" && Host().IsMatch(h)) out_.Add(h);
            }
        }
        return out_;
    }
}

/// <summary>
/// Bloco gerenciado no arquivo hosts. Preserva todas as outras linhas. O hosts não tem curinga:
/// cobre o domínio e "www."; subdomínios ficam com a política do Chrome e a extensão.
/// </summary>
public static class HostsBlock
{
    public const string Begin = "# relapseguard:begin";
    public const string End = "# relapseguard:end";

    public static List<string> Build(IEnumerable<string> domains)
    {
        var d = domains.ToList();
        if (d.Count == 0) return [];
        var lines = new List<string> { Begin, "# gerado pelo RelapseGuard durante restrição; não editar" };
        foreach (var h in d) { lines.Add($"0.0.0.0 {h}"); lines.Add($"0.0.0.0 www.{h}"); }
        lines.Add(End);
        return lines;
    }

    public static List<string> Current(IList<string> lines)
    {
        var i = lines.Select(l => l.Trim()).ToList().IndexOf(Begin);
        if (i < 0) return [];
        var j = lines.Select(l => l.Trim()).ToList().IndexOf(End, i);
        return j < 0 ? lines.Skip(i).ToList() : lines.Skip(i).Take(j - i + 1).ToList();
    }

    public static List<string> Merge(IList<string> lines, List<string> block)
    {
        var out_ = new List<string>();
        var inside = false;
        foreach (var l in lines)
        {
            if (l.Trim() == Begin) { inside = true; continue; }
            if (inside) { if (l.Trim() == End) inside = false; continue; }
            out_.Add(l);
        }
        out_.AddRange(block);
        return out_;
    }
}

/// <summary>
/// Política URLBlocklist do Chrome (HKLM\SOFTWARE\Policies\Google\Chrome\URLBlocklist): valores
/// numerados. O agente usa só nomes da faixa 7701–7899 e preserva os demais.
/// </summary>
public static class ChromePolicy
{
    public const int First = 7701;
    public const int Last = 7899;

    public sealed record Plan(Dictionary<string, string> Writes, List<string> Deletes, List<string> Owned, bool Tampered);

    public static Plan Compute(IReadOnlyDictionary<string, string> existing, IReadOnlyCollection<string> owned, IReadOnlyList<string> desired)
    {
        // Nomes livres da faixa (ou já nossos); um valor de terceiros na faixa nunca é sobrescrito.
        var free = Enumerable.Range(First, Last - First + 1).Select(n => n.ToString())
            .Where(n => owned.Contains(n) || !existing.ContainsKey(n)).ToList();
        var want = new Dictionary<string, string>();
        for (var i = 0; i < desired.Count && i < free.Count; i++) want[free[i]] = desired[i];
        var tampered = owned.Any(n => want.TryGetValue(n, out var v) && existing.GetValueOrDefault(n) != v);
        var writes = want.Where(kv => existing.GetValueOrDefault(kv.Key) != kv.Value).ToDictionary(kv => kv.Key, kv => kv.Value);
        // Remove só o que é nosso (registrado) ou está na nossa faixa com valor nosso; nada de terceiros.
        var deletes = owned.Where(n => !want.ContainsKey(n) && existing.ContainsKey(n)).ToList();
        return new Plan(writes, deletes, want.Keys.ToList(), tampered);
    }
}
