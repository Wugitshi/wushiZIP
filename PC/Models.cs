using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Text.Json;

namespace WushiZip;

public sealed class Settings
{
    public static string BundledParanoia => Path.Combine(AppContext.BaseDirectory, "tools", "enc", "paranoia");
    public string ParanoiaDirectory { get; set; } = Directory.Exists(BundledParanoia) ? BundledParanoia : @"D:\jiebao\解压\Paranoia File & Text Encryption";
    public string OutputDirectory { get; set; } = "";
    public bool Recursive { get; set; } = true;
    public bool OpenAfter { get; set; } = true;
    public int MaxDepth { get; set; } = 12;
    public bool UsePasswordBook { get; set; } = true;
    public int PasswordCodePage { get; set; } = 65001;
    public bool TryCommonPasswordEncodings { get; set; }
    public bool ProtectPasswordBook { get; set; } = true;
    public bool AutoSaveSuccessfulPasswords { get; set; } = true;
    public static string SettingsFile => Path.Combine(AppDataPaths.DataDirectory, "settings.json");
    public static Settings Load()
    {
        try
        {
            string file=File.Exists(SettingsFile)?SettingsFile:Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "wushiZIP", "settings.json");
            return JsonSerializer.Deserialize<Settings>(File.ReadAllText(file)) ?? new();
        }
        catch { return new(); }
    }
    public void Save()
    {
        Directory.CreateDirectory(Path.GetDirectoryName(SettingsFile)!);
        File.WriteAllText(SettingsFile, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
    }
}

public sealed record JobResult(string Input, bool Success, string? Output, string Message, int Stages, bool Cancelled = false);
public sealed record ProgressUpdate(string Message, int? Percent = null);
public sealed class RunOptions
{
    public required Settings Settings { get; init; }
    public IReadOnlyList<string> Passwords { get; init; } = [""];
    public string? EncPassword { get; init; }
    public IReadOnlyList<PasswordBookEntry> PasswordEntries { get; init; } = [];
}
public sealed class FileRow : INotifyPropertyChanged
{
    public required string FullPath { get; init; }
    public string Name => Path.GetFileName(FullPath);
    public string Kind => Engine.Describe(FullPath);
    public string Size => new FileInfo(FullPath).Length < 1048576 ? $"{new FileInfo(FullPath).Length / 1024.0:F1} KB" : $"{new FileInfo(FullPath).Length / 1048576.0:F1} MB";
    private string status = "等待处理";
    public string Status { get => status; set { status = value; OnPropertyChanged(); } }
    public string? Output { get; set; }
    public event PropertyChangedEventHandler? PropertyChanged;
    private void OnPropertyChanged([CallerMemberName] string? name = null) => PropertyChanged?.Invoke(this, new(name));
}
