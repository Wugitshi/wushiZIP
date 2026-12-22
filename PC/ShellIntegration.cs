using Microsoft.Win32;
using System.Runtime.InteropServices;

namespace WushiZip;

/// <summary>Installs a fresh Windows Explorer menu using a local static cascade.
/// All old wushiZIP registrations are removed before the new menu is written.
/// </summary>
public static class ShellIntegration
{
    public const string RegistryPath = @"Software\Classes\*\shell\wushiZIP";
    public const string FolderRegistryPath = @"Software\Classes\Directory\shell\wushiZIP";
    public const string CommandStorePath = @"Software\Microsoft\Windows\CurrentVersion\Explorer\CommandStore\shell";
    public const string MenuLabel = "wushiZIP";
    public const string PasswordBookRegistryPath = @"Software\Classes\*\shell\wushiZIP.PasswordBook";
    public const string PasswordBookMenuLabel = "根据密码本解压";
    public const string CompressRegistryPath = @"Software\Classes\*\shell\wushiZIP.Compress";
    public const string CompressFolderRegistryPath = @"Software\Classes\Directory\shell\wushiZIP.Compress";
    public const string CompressMenuLabel = "压缩 / 加密";
    public const string NanaZipOpenMenuLabel = "用 NanaZip 兼容文件管理器打开";
    public const string NanaZipTestMenuLabel = "用 NanaZip 兼容后端测试";
    public const string ChecksumMenuLabel = "快速查看校验码";

    private const string ExtractKey = "WushiZIP.Extract";
    private const string ExtractBesideKey = "WushiZIP.ExtractBeside";
    private const string PasswordBookKey = "WushiZIP.PasswordBook";
    private const string CompressKey = "WushiZIP.Compress";
    private const string NanaZipOpenKey = "WushiZIP.NanaZipOpen";
    private const string NanaZipTestKey = "WushiZIP.NanaZipTest";
    private const string ChecksumKey = "WushiZIP.Checksum";
    private const string FolderCompressKey = "WushiZIP.FolderCompress";

    private readonly record struct MenuAction(string Key, string Label, string Command);

    private static IReadOnlyList<MenuAction> FileActions =>
    [
        new(ExtractKey, "一键解压", Command),
        new(ExtractBesideKey, "解压到压缩包旁", SourceOutputCommand),
        new(PasswordBookKey, PasswordBookMenuLabel, PasswordBookCommand),
        new(CompressKey, CompressMenuLabel, CompressCommand),
        new(NanaZipOpenKey, NanaZipOpenMenuLabel, $"\"{Executable}\" --right-click --nanazip-open \"%1\""),
        new(NanaZipTestKey, NanaZipTestMenuLabel, $"\"{Executable}\" --right-click --nanazip-test \"%1\""),
        new(ChecksumKey, ChecksumMenuLabel, $"\"{Executable}\" --right-click --checksum-view \"%1\"")
    ];

    private static IReadOnlyList<MenuAction> FolderActions =>
    [new(FolderCompressKey, CompressMenuLabel, CompressCommand)];

    public static string Executable => Path.GetFullPath(Environment.ProcessPath ?? throw new IOException("无法定位 wushiZIP 程序。"));
    public static string Command => $"\"{Executable}\" --right-click --auto \"%1\"";
    public static string SourceOutputCommand => $"\"{Executable}\" --right-click --auto --source-output \"%1\"";
    public static string PasswordBookCommand => $"\"{Executable}\" --right-click --auto --password-book \"%1\"";
    public static string CompressCommand => $"\"{Executable}\" --right-click --compress-ui \"%1\"";

    public static void Install()
    {
        // Start from a blank wushiZIP registration. This also removes the old
        // local-shell and malformed ExtendedSubCommandsKey layouts that caused Explorer
        // to treat the parent item as a command.
        RemoveKnownRegistrations();
        InstallRoot(RegistryPath, FileActions);
        InstallRoot(FolderRegistryPath, FolderActions);
        VerifyRoot(RegistryPath, FileActions);
        VerifyRoot(FolderRegistryPath, FolderActions);
        NotifyExplorer();
    }

    private static void InstallRoot(string path, IReadOnlyList<MenuAction> actions)
    {
        using RegistryKey root = Registry.CurrentUser.CreateSubKey(path, true)
            ?? throw new IOException("无法创建右键菜单主项：" + path);
        root.DeleteValue(string.Empty, false);
        root.DeleteValue("ExtendedSubCommandsKey", false);
        root.DeleteValue("SubCommands", false);
        root.DeleteSubKeyTree("command", false);
        root.DeleteSubKeyTree("shell", false);
        root.DeleteSubKeyTree("ExtendedSubCommandsKey", false);
        root.SetValue("MUIVerb", MenuLabel, RegistryValueKind.String);
        root.SetValue("Icon", $"\"{Executable}\",0", RegistryValueKind.String);
        root.SetValue("MultiSelectModel", "Single", RegistryValueKind.String);
        root.SetValue("SubCommands", string.Empty, RegistryValueKind.String);
        using RegistryKey shell = root.CreateSubKey("shell", true)
            ?? throw new IOException("无法创建右键菜单子项。");
        foreach (MenuAction action in actions) InstallVerb(shell, action);
        root.Flush();
    }

    private static void VerifyRoot(string path, IReadOnlyList<MenuAction> actions)
    {
        using RegistryKey root = Registry.CurrentUser.OpenSubKey(path, false)
            ?? throw new IOException($"右键菜单主项不存在：HKCU\\{path}");
        if (root.GetValue(string.Empty, null, RegistryValueOptions.DoNotExpandEnvironmentNames) is not null ||
            root.OpenSubKey("command", false) is not null ||
            root.GetValue("ExtendedSubCommandsKey", null, RegistryValueOptions.DoNotExpandEnvironmentNames) is not null)
            throw new IOException($"右键菜单主项仍包含旧版启动结构：HKCU\\{path}");
        if (root.GetValue("SubCommands") is not string subcommands || subcommands.Length != 0 ||
            root.GetValueKind("SubCommands") != RegistryValueKind.String)
            throw new IOException($"右键菜单级联标记不正确：HKCU\\{path}");
        using RegistryKey shell = root.OpenSubKey("shell", false)
            ?? throw new IOException($"右键菜单子项缺失：HKCU\\{path}");
        if (shell.SubKeyCount != actions.Count) throw new IOException("右键子菜单数量不正确。");
        foreach (MenuAction action in actions)
        {
            using RegistryKey menu = shell.OpenSubKey(action.Key, false)
                ?? throw new IOException("右键菜单命令缺失：" + action.Label);
            if (!string.Equals(menu.GetValue("MUIVerb") as string, action.Label, StringComparison.Ordinal))
                throw new IOException("右键菜单名称缺失：" + action.Label);
            using RegistryKey command = menu.OpenSubKey("command", false)
                ?? throw new IOException("右键菜单启动命令缺失：" + action.Label);
            if (!string.Equals(command.GetValue(string.Empty) as string, action.Command, StringComparison.Ordinal))
                throw new IOException("右键菜单启动路径不正确：" + action.Label);
        }
    }

    private static void InstallVerb(RegistryKey shell, MenuAction action)
    {
        using RegistryKey menu = shell.CreateSubKey(action.Key, true)
            ?? throw new IOException("无法创建右键菜单命令：" + action.Label);
        menu.SetValue("MUIVerb", action.Label, RegistryValueKind.String);
        menu.SetValue("Icon", $"\"{Executable}\",0", RegistryValueKind.String);
        menu.SetValue("MultiSelectModel", "Single", RegistryValueKind.String);
        using RegistryKey command = menu.CreateSubKey("command", true)
            ?? throw new IOException("无法创建右键菜单启动命令：" + action.Label);
        command.SetValue(string.Empty, action.Command, RegistryValueKind.String);
        command.Flush();
        menu.Flush();
    }

    public static void Remove()
    {
        RemoveKnownRegistrations();
        NotifyExplorer();
    }

    private static void RemoveKnownRegistrations()
    {
        TryCleanHive(Registry.CurrentUser);
        // A previous elevated build may have written machine-wide entries.
        // Remove them when permitted; normal per-user installation remains
        // fully usable without administrator rights.
        try { TryCleanHive(Registry.LocalMachine); } catch { }
    }

    private static void TryCleanHive(RegistryKey hive)
    {
        string[] classParents =
        [@"Software\Classes\*\shell", @"Software\Classes\Directory\shell"];
        foreach (string parentPath in classParents)
        {
            using RegistryKey? parent = hive.OpenSubKey(parentPath, writable: true);
            if (parent is null) continue;
            foreach (string name in parent.GetSubKeyNames().Where(IsWushiZipName).ToArray())
                try { parent.DeleteSubKeyTree(name, false); } catch { }
        }

        using RegistryKey? store = hive.OpenSubKey(CommandStorePath, writable: true);
        if (store is not null)
            foreach (string name in store.GetSubKeyNames().Where(IsWushiZipName).ToArray())
                try { store.DeleteSubKeyTree(name, false); } catch { }
    }

    private static bool IsWushiZipName(string name) =>
        name.StartsWith("wushiZIP", StringComparison.OrdinalIgnoreCase);

    private static void NotifyExplorer() => SHChangeNotify(0x08000000, 0, IntPtr.Zero, IntPtr.Zero);

    [DllImport("shell32.dll")]
    private static extern void SHChangeNotify(uint eventId, uint flags, IntPtr item1, IntPtr item2);
}
