using System.Text.Json;

namespace WushiZip;

/// <summary>Indexed TAR virtual folders backed by ratarmountcore. No kernel mount is installed.</summary>
public static class RatarmountService
{
    private static readonly string Root = Path.Combine(AppContext.BaseDirectory, "tools", "ratarmount");
    private static readonly JsonSerializerOptions Json = new() { PropertyNameCaseInsensitive = true };
    public static bool Supports(string path) => new[] { ".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tar.xz", ".txz" }.Any(suffix => path.EndsWith(suffix, StringComparison.OrdinalIgnoreCase));
    private static async Task<JsonElement> Call(string operation, string archive, string? output, string[]? selected, CancellationToken cancel)
    {
        string cache = Path.Combine(AppDataPaths.DataDirectory, "archive-indexes");
        string request = JsonSerializer.Serialize(new { operation, archive, cache, output, selected });
        var result = await ProcessRunner.RunAsync(Path.Combine(Root, "python.exe"), ["-I", "-X", "utf8", Path.Combine(Root, "ratarmount_bridge.py")], Root, cancel, request);
        try
        {
            using var document = JsonDocument.Parse(result.Output);
            if (result.Code != 0 || !document.RootElement.TryGetProperty("ok", out var ok))
                throw new IOException(document.RootElement.TryGetProperty("error", out var error) ? error.GetString() : "ratarmount 索引读取失败");
            return ok.Clone();
        }
        catch (JsonException error) { throw new IOException("ratarmount 组件输出异常：" + result.Error, error); }
    }
    public static async Task<IReadOnlyList<ArchiveItem>> ListAsync(string archive, CancellationToken cancel)
    {
        var entries = (await Call("list", archive, null, null, cancel)).Deserialize<ArchiveItem[]>(Json) ?? [];
        foreach (var entry in entries) ArchiveCatalog.SafePath(entry.Path);
        return entries;
    }
    public static async Task ExtractAsync(string archive, ArchiveItem[] selected, string output, CancellationToken cancel) => await Call("extract", archive, output, selected.Select(item => item.Path).ToArray(), cancel);
}
