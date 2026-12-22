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
    /// <summary>0 lets wushiZIP choose a conservative processor based default.</summary>
    public int PasswordMatchThreads { get; set; }
    public int PasswordCodePage { get; set; } = 65001;
    public bool TryCommonPasswordEncodings { get; set; }
    public bool ProtectPasswordBook { get; set; } = true;
    public bool AutoSaveSuccessfulPasswords { get; set; } = true;
    public bool RenameAfterExtraction { get; set; }
    public bool DeleteOriginalAfterExtraction { get; set; }
    public bool FinalFilesOnly { get; set; }
    public string RenameTemplate { get; set; } = "{}（）";
    public string RenameTimeFormat { get; set; } = "yyyy-MM-dd HH-mm-ss";
    [System.Text.Json.Serialization.JsonIgnore]
    public int EffectivePasswordMatchThreads => PasswordMatchThreads <= 0
        ? Math.Clamp(Environment.ProcessorCount / 2, 1, 8)
        : Math.Clamp(PasswordMatchThreads, 1, 32);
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

public sealed record JobWarning(string Input,string Message);
public sealed record JobResult(string Input, bool Success, string? Output, string Message, int Stages, bool Cancelled = false, IReadOnlyList<JobWarning>? Warnings = null)
{ public bool Partial => Warnings?.Count > 0; }
public sealed record ProgressUpdate(string Message, int? Percent = null);
public sealed class RunOptions
{
    public required Settings Settings { get; init; }
    public bool OutputBesideSource { get; init; }
    public IReadOnlyList<string> Passwords { get; init; } = [""];
    public string? EncPassword { get; init; }
    public IReadOnlyList<PasswordBookEntry> PasswordEntries { get; init; } = [];
    public IReadOnlyDictionary<string, FilePasswordOptions> FilePasswords { get; init; } = new Dictionary<string, FilePasswordOptions>(StringComparer.OrdinalIgnoreCase);
    public IReadOnlyList<string> CompanionInputs { get; init; } = [];
}
public sealed record FilePasswordOptions(string? UnifiedPassword = null, string? EncPassword = null, bool SaveSuccessfulPasswords = true)
{
    public bool HasOverride => !string.IsNullOrEmpty(UnifiedPassword) || !string.IsNullOrEmpty(EncPassword);
    public bool CanRemember(string password) => SaveSuccessfulPasswords ||
        !(UnifiedPassword == password || EncPassword == password);
}
public sealed class FileRow : INotifyPropertyChanged
{
    private string fullPath="";
    public required string FullPath { get=>fullPath;set{fullPath=value;OnPropertyChanged();OnPropertyChanged(nameof(Name));OnPropertyChanged(nameof(Kind));OnPropertyChanged(nameof(Size));} }
    public string Name => Path.GetFileName(FullPath);
    public string Kind => Engine.Describe(FullPath);
    private FilePasswordOptions? passwordOptions;
    public FilePasswordOptions? PasswordOptions { get => passwordOptions; set { passwordOptions=value;OnPropertyChanged();OnPropertyChanged(nameof(PasswordMode)); } }
    public string PasswordMode => PasswordOptions?.HasOverride == true ? "单独设置" : "全局 / 密码本";
    public string Size { get { try { long bytes=new FileInfo(FullPath).Length;return bytes<1048576?$"{bytes/1024.0:F1} KB":$"{bytes/1048576.0:F1} MB"; } catch(IOException) { return "—"; } catch(UnauthorizedAccessException) { return "—"; } } }
    private string status = "等待处理";
    public string Status { get => status; set { status = value; OnPropertyChanged(); } }
    public string? Output { get; set; }
    public event PropertyChangedEventHandler? PropertyChanged;
    private void OnPropertyChanged([CallerMemberName] string? name = null) => PropertyChanged?.Invoke(this, new(name));
}
