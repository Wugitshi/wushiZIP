using Microsoft.Win32;
using System.Runtime.InteropServices;

namespace WushiZip;

public static class ShellIntegration
{
    public const string RegistryPath = @"Software\Classes\*\shell\wushiZIP";
    public const string MenuLabel = "wushiZIP 一键解压";
    public const string PasswordBookRegistryPath = @"Software\Classes\*\shell\wushiZIP.PasswordBook";
    public const string PasswordBookMenuLabel = "根据密码本解压";
    public static string Executable => Path.GetFullPath(Environment.ProcessPath ?? throw new IOException("无法定位 wushiZIP 程序。"));
    public static string Command => $"\"{Executable}\" --auto \"%1\"";
    public static string PasswordBookCommand => $"\"{Executable}\" --auto --password-book \"%1\"";

    public static void Install()
    {
        InstallVerb(RegistryPath,MenuLabel,Command);
        InstallVerb(PasswordBookRegistryPath,PasswordBookMenuLabel,PasswordBookCommand);
        NotifyExplorer();
    }
    private static void InstallVerb(string path,string label,string commandText)
    {
        using var menu = Registry.CurrentUser.CreateSubKey(path, true);
        menu.SetValue("", label, RegistryValueKind.String);
        menu.SetValue("MUIVerb", label, RegistryValueKind.String);
        menu.SetValue("Icon", $"\"{Executable}\",0", RegistryValueKind.String);
        // This verb accepts one file; Explorer must not silently pass only the
        // first item of a multiple selection to a single-file command.
        menu.SetValue("MultiSelectModel", "Single", RegistryValueKind.String);
        using var command = menu.CreateSubKey("command", true);
        command.SetValue("", commandText, RegistryValueKind.String);
        command.Flush(); menu.Flush();
    }

    public static void Remove()
    {
        Registry.CurrentUser.DeleteSubKeyTree(RegistryPath, false);
        Registry.CurrentUser.DeleteSubKeyTree(PasswordBookRegistryPath, false);
        NotifyExplorer();
    }

    private static void NotifyExplorer() => SHChangeNotify(0x08000000, 0, IntPtr.Zero, IntPtr.Zero);
    [DllImport("shell32.dll")]
    private static extern void SHChangeNotify(uint eventId, uint flags, IntPtr item1, IntPtr item2);
}
