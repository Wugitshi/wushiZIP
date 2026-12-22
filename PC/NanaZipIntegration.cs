using System.Diagnostics;
using System.Text;

namespace WushiZip;

/// <summary>
/// NanaZip-compatible integration for the bundled 7-Zip ZS backend.
/// NanaZip itself is a Windows GUI project; wushiZIP reuses the compatible
/// 7-Zip/ZS engine and keeps its own extraction, password-book and media layers.
/// </summary>
public static class NanaZipIntegration
{
    public static string ToolsDirectory => Path.Combine(AppContext.BaseDirectory, "tools", "7zip");
    public static string SevenZipExecutable => Path.Combine(ToolsDirectory, "7z.exe");
    public static string FileManagerExecutable => Path.Combine(ToolsDirectory, "7zFM.exe");
    public static bool IsAvailable => File.Exists(SevenZipExecutable);
    public static bool HasFileManager => File.Exists(FileManagerExecutable);

    public static string BackendDescription
    {
        get
        {
            if (!IsAvailable) return "NanaZip 兼容后端不可用";
            try
            {
                var info = ReadInfo();
                string first = info.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries).FirstOrDefault() ?? "7-Zip ZS";
                return HasFileManager ? $"NanaZip 兼容后端 · {first}" : $"NanaZip 兼容后端 · {first} · 文件管理器未随包提供";
            }
            catch { return HasFileManager ? "NanaZip 兼容后端 · 7-Zip ZS" : "NanaZip 兼容后端 · 7-Zip ZS（无文件管理器）"; }
        }
    }

    private static string ReadInfo()
    {
        var start = new ProcessStartInfo(SevenZipExecutable, "i")
        { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true, StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8 };
        using var process = Process.Start(start) ?? throw new IOException("无法启动 7-Zip ZS 后端。");
        string output = process.StandardOutput.ReadToEnd();
        process.WaitForExit(5000);
        return output;
    }

    public static void OpenInFileManager(IEnumerable<string> paths)
    {
        string[] files = paths.Where(File.Exists).Select(Path.GetFullPath).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        if (files.Length == 0) throw new IOException("没有可打开的文件。");
        if (!HasFileManager) throw new IOException("缺少 PC/tools/7zip/7zFM.exe，无法打开 NanaZip 兼容文件管理器。");
        var start = new ProcessStartInfo(FileManagerExecutable) { UseShellExecute = false, WorkingDirectory = ToolsDirectory };
        foreach (string file in files) start.ArgumentList.Add(file);
        Process.Start(start);
    }

    public static async Task<ProcessResult> TestArchiveAsync(string file, CancellationToken cancellation = default)
    {
        if (!IsAvailable) throw new IOException("缺少 PC/tools/7zip/7z.exe。");
        if (!File.Exists(file)) throw new FileNotFoundException("找不到待测试的文件。", file);
        string working = Path.Combine(Path.GetTempPath(), "wushizip-nanazip-test-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(working);
        try
        {
            return await ProcessRunner.RunAsync(SevenZipExecutable, ["t", "-y", "-sccUTF-8", "-bb0", "--", Path.GetFullPath(file)], working, cancellation);
        }
        finally
        {
            try { Directory.Delete(working, true); } catch { }
        }
    }
}
