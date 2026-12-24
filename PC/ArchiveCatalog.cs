using System.Diagnostics;
using System.Text;

namespace WushiZip;

public sealed record ArchiveItem(string Path, bool Directory, long Size, bool Encrypted, bool Link = false)
{
    public string Name => System.IO.Path.GetFileName(Path.TrimEnd('/'));
    public string Kind => Link ? "链接（不预览）" : Directory ? "文件夹" : Encrypted ? "加密文件" : "文件";
    public string DisplaySize => Directory ? "" : Size < 1048576 ? $"{Size / 1024.0:F1} KiB" : $"{Size / 1048576.0:F1} MiB";
}

/// <summary>Lists metadata and extracts selected entries; never expands the whole archive to browse it.</summary>
public static class ArchiveCatalog
{
    private static bool SpecialEntry(Dictionary<string, string> fields) => fields.ContainsKey("Symbolic Link") || fields.ContainsKey("Hard Link") || fields.GetValueOrDefault("Attributes", "").Split(' ', StringSplitOptions.RemoveEmptyEntries).Any(mode => mode.Length >= 10 && mode[0] is 'l' or 'b' or 'c' or 'p' or 's');
    public static string SafePath(string path)
    {
        string normalized = path.Replace('\\', '/');
        if (normalized.StartsWith('/') || normalized.Contains(':') || normalized.Split('/').Any(part => part is ".." or ".") || normalized.IndexOfAny(['\r', '\n', '\0']) >= 0)
            throw new IOException("压缩包包含不安全路径，已拒绝：" + path);
        foreach (string part in normalized.TrimEnd('/').Split('/'))
        {
            string stem = part.Split('.')[0].ToUpperInvariant();
            if (part.Length == 0 || part.EndsWith(' ') || part.EndsWith('.') || part.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0 || stem is "CON" or "PRN" or "AUX" or "NUL" || stem.Length == 4 && (stem.StartsWith("COM") || stem.StartsWith("LPT")) && stem[3] is >= '1' and <= '9')
                throw new IOException("归档条目不能安全写入 Windows：" + path);
        }
        return normalized.TrimEnd('/');
    }

    public static async Task<IReadOnlyList<ArchiveItem>> ListAsync(string tool, string archive, string password, CancellationToken cancel)
    {
        if (RatarmountService.Supports(archive)) return await RatarmountService.ListAsync(archive, cancel);
        var start = new ProcessStartInfo(tool) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true, RedirectStandardInput = true, StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8 };
        foreach (string value in new[] { "l", "-slt", "-ba", "-sccUTF-8", "-p" + password, "--", System.IO.Path.GetFullPath(archive) }) start.ArgumentList.Add(value);
        using var process = Process.Start(start) ?? throw new IOException("无法启动归档组件");
        await using var job = ProcessJob.Attach(process);
        void Stop() { job?.Stop(); try { if (!process.HasExited) process.Kill(true); } catch (InvalidOperationException) { } }
        using var registration = cancel.Register(Stop);
        process.StandardInput.Close();
        // Drain both pipes while bounding diagnostics, even for a malicious input.
        async Task<string> Errors() { var error = new StringBuilder(); char[] buffer = new char[2048]; int count; while ((count = await process.StandardError.ReadAsync(buffer.AsMemory(), cancel)) > 0) { if (error.Length + count > 65536) { Stop(); throw new IOException("归档组件错误输出过多"); } error.Append(buffer, 0, count); } return error.ToString(); }
        Task<string> errors = Errors();
        var entries = new List<ArchiveItem>();
        var fields = new Dictionary<string, string>(StringComparer.Ordinal);
        void Commit()
        {
            if (fields.TryGetValue("Path", out string? path))
            {
                path = SafePath(path);
                if (path.Length > 0) { bool directory = fields.GetValueOrDefault("Folder") == "+" || fields.GetValueOrDefault("Attributes", "").StartsWith('D'); long.TryParse(fields.GetValueOrDefault("Size"), out long size); entries.Add(new(path, directory, size, fields.GetValueOrDefault("Encrypted") == "+", SpecialEntry(fields))); }
                if (entries.Count > 100000) throw new IOException("压缩包条目超过 100,000，无法浏览");
            }
            fields.Clear();
        }
        try
        {
            string? line;
            while ((line = await process.StandardOutput.ReadLineAsync(cancel)) != null)
            {
                if (line.Length > 32768) throw new IOException("压缩包条目名称过长");
                if (line.Length == 0) { Commit(); continue; }
                int separator = line.IndexOf(" = ", StringComparison.Ordinal);
                if (separator > 0 && fields.Count < 100) fields[line[..separator]] = line[(separator + 3)..];
            }
            Commit(); await process.WaitForExitAsync(cancel); string error = await errors; cancel.ThrowIfCancellationRequested();
            if (process.ExitCode != 0) throw new IOException("无法读取归档目录，请检查格式、完整性或输入正确密码。\n" + error);
            return entries;
        }
        finally { Stop(); try { await errors; } catch { } }
    }

    public static async Task<string> ExtractSelectionAsync(string tool, string archive, IEnumerable<ArchiveItem> chosen, string password, string parent, CancellationToken cancel)
    {
        ArchiveItem[] items = chosen.ToArray();
        if (items.Length == 0) throw new IOException("请先选择文件或文件夹");
        if (items.Any(item => item.Link)) throw new IOException("链接不能预览或按需提取");
        foreach (var item in items) SafePath(item.Path);
        var catalog = await ListAsync(tool, archive, password, cancel);
        if (catalog.Any(entry => entry.Link && items.Any(item => entry.Path == item.Path || item.Directory && entry.Path.StartsWith(item.Path + "/", StringComparison.Ordinal))))
            throw new IOException("所选文件夹包含链接，已拒绝提取");
        string output = System.IO.Path.Combine(parent, "归档选择-" + Guid.NewGuid().ToString("N"));
        System.IO.Directory.CreateDirectory(output);
        string list = System.IO.Path.Combine(parent, Guid.NewGuid().ToString("N") + ".entries");
        try
        {
            if (RatarmountService.Supports(archive)) { await RatarmountService.ExtractAsync(archive, items, output, cancel); return output; }
            await File.WriteAllLinesAsync(list, items.Select(item => item.Path), new UTF8Encoding(false), cancel);
            ProcessResult result = await ProcessRunner.RunAsync(tool, ["x", "-y", "-spd", "-scsUTF-8", "-sccUTF-8", "-p" + password, "-o" + output, "-i@" + list, "--", System.IO.Path.GetFullPath(archive)], output, cancel);
            if (result.Code != 0) throw new IOException("按需提取失败：" + result.Error);
            var pending = new Stack<string>(); pending.Push(output);
            while (pending.Count > 0)
                foreach (string path in System.IO.Directory.EnumerateFileSystemEntries(pending.Pop()))
                {
                    var attributes = File.GetAttributes(path);
                    if ((attributes & FileAttributes.ReparsePoint) != 0) throw new IOException("已拒绝归档中的链接");
                    if ((attributes & FileAttributes.Directory) != 0) pending.Push(path);
                }
            return output;
        }
        catch { try { System.IO.Directory.Delete(output, true); } catch (IOException) { } throw; }
        finally { File.Delete(list); }
    }
}
