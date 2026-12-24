using System.Text.Json;

namespace WushiZip;

public sealed record ResumableArchive(string Input, string Output, bool Reclaim, bool SkipDamaged);

public static class HatchZipService
{
    public static string Tool => Path.Combine(AppContext.BaseDirectory, "tools", "hatchzip", "hatchzip.exe");
    private static string Records => Path.Combine(AppDataPaths.DataDirectory, "archive-sessions");
    public static IReadOnlyList<ResumableArchive> Pending()
    {
        if (!Directory.Exists(Records)) return [];
        var records = new List<ResumableArchive>();
        foreach (string path in Directory.EnumerateFiles(Records, "*.json"))
            try { var record = JsonSerializer.Deserialize<ResumableArchive>(File.ReadAllText(path)); if (record != null) records.Add(record); } catch (Exception error) when (error is IOException or JsonException) { }
        return records;
    }
    private static string RecordPath(string input) => Path.Combine(Records, Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(Path.GetFullPath(input).ToUpperInvariant()))).ToLowerInvariant() + ".json");
    public static async Task<ProcessResult> CheckAsync(ResumableArchive session, string password, CancellationToken cancel)
    {
        var args = new List<string> { "check", session.Input, "--json", "-o", session.Output, "--keep-free", "256MB", PasswordOption(password) };
        if (!session.Reclaim) args.Add("--keep-archive");
        return await ProcessRunner.RunAsync(Tool, args, Path.GetDirectoryName(session.Input)!, cancel, password);
    }
    public static async Task<ProcessResult> RunAsync(ResumableArchive session, string password, bool salvage, IProgress<ProgressUpdate>? progress, CancellationToken cancel)
    {
        if (salvage && session.Reclaim) throw new IOException("损坏 ZIP 恢复必须保留原文件");
        Directory.CreateDirectory(Records);
        string record = RecordPath(session.Input), temporary = record + ".new";
        await File.WriteAllTextAsync(temporary, JsonSerializer.Serialize(session), cancel); File.Move(temporary, record, true);
        var args = new List<string> { "extract", Path.GetFullPath(session.Input), "-o", Path.GetFullPath(session.Output), "--yes", "--keep-free", "256MB" };
        if (salvage) args.Add("--salvage");
        else { args.Add(PasswordOption(password)); if (!session.Reclaim) args.Add("--keep-archive"); if (session.SkipDamaged) args.Add("--skip-damaged"); }
        progress?.Report(new("HatchZip 正在处理；暂停后保留进度，可用相同任务继续"));
        var result = await ProcessRunner.RunAsync(Tool, args, Path.GetDirectoryName(session.Input)!, cancel, salvage ? null : password);
        if (result.Code is 0 or 6 || salvage) File.Delete(record);
        return result;
    }
    public static async Task<ProcessResult> RestoreAsync(ResumableArchive session, string password, CancellationToken cancel)
    {
        var result = await ProcessRunner.RunAsync(Tool, ["restore", session.Input, "-o", session.Output, PasswordOption(password)], Path.GetDirectoryName(session.Input)!, cancel, password);
        if (result.Code == 0) File.Delete(RecordPath(session.Input));
        return result;
    }
    private static string PasswordOption(string password)
    {
        if (password.IndexOfAny(['\r', '\n']) >= 0) throw new IOException("此续解压组件的密码不能包含换行符");
        // The upstream CLI rejects an empty stdin password. An explicit empty
        // option also prevents it from falling back to an interactive prompt.
        return password.Length == 0 ? "--password=" : "--password-stdin";
    }
}
