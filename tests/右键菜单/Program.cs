using System.Runtime.InteropServices;
using System.Text.Json;
using Microsoft.Win32;
using WushiZip;

// All registration is redirected to a private hive copied into the test folder.
// The interactive user's registry and Explorer process are never modified.
internal static class Program
{
    private static readonly IntPtr CurrentUser = new(unchecked((int)0x80000001));

    [STAThread]
    private static int Main(string[] args)
    {
        string output = Path.GetFullPath(args[0]);
        Directory.CreateDirectory(output);
        string hiveFile = Path.Combine(output, Guid.NewGuid().ToString("N") + ".hiv");
        int loaded = RegLoadAppKey(hiveFile, out IntPtr hive, 0xF003F, 1, 0);
        if (loaded != 0) throw new System.ComponentModel.Win32Exception(loaded, "Cannot load private test hive");
        try
        {
            int redirected = RegOverridePredefKey(CurrentUser, hive);
            if (redirected != 0) throw new System.ComponentModel.Win32Exception(redirected);
            try
            {
                ShellIntegration.Install();
                var file = ReadMenu(ShellIntegration.RegistryPath);
                var folder = ReadMenu(ShellIntegration.FolderRegistryPath);
                if (file.Count != 7 || folder.Count != 1) throw new Exception("Missing registered actions");
                string sample = Path.Combine(output, "普通文件.txt");
                File.WriteAllText(sample, "wushiZIP shell integration test");
                var shellActions = NativeShellMenu.Read(sample);
                if (shellActions.Count != 7 || !shellActions.Contains(ShellIntegration.ChecksumMenuLabel))
                    throw new Exception("Windows Shell did not construct the expected cascade: " + string.Join(", ", shellActions));
                string sampleFolder = Path.Combine(output, "普通文件夹");
                Directory.CreateDirectory(sampleFolder);
                var folderShellActions = NativeShellMenu.Read(sampleFolder, true);
                if (folderShellActions.Count != 1 || folderShellActions[0] != ShellIntegration.CompressMenuLabel)
                    throw new Exception("Windows Shell did not construct the folder cascade");
                ShellIntegration.Install(); // Upgrade must replace legacy layouts rather than merge them.
                using (var key = Registry.CurrentUser.OpenSubKey(ShellIntegration.RegistryPath, true)!)
                {
                    key.DeleteSubKeyTree("ExtendedSubCommandsKey", false);
                    key.DeleteValue("SubCommands", false);
                    key.CreateSubKey(@"command").Dispose();
                }
                bool reproduced = false;
                using (var broken = Registry.CurrentUser.OpenSubKey(ShellIntegration.RegistryPath, false))
                    reproduced = broken is not null && broken.GetValue("SubCommands") is null && broken.OpenSubKey("command") is not null;
                if (!reproduced) throw new Exception("Regression check did not reproduce the old non-cascading parent");
                ShellIntegration.Install();
                ReadMenu(ShellIntegration.RegistryPath);
                if (NativeShellMenu.Read(sample).Count != 7) throw new Exception("Upgrade did not restore the native submenu");
                bool launchVerified = false;
                if (args.Length > 1)
                {
                    string executable = Path.GetFullPath(args[1]);
                    string launchReport = Path.Combine(output, "shell-launch-" + Guid.NewGuid().ToString("N") + ".json");
                    using (var root = Registry.CurrentUser.OpenSubKey(ShellIntegration.RegistryPath, true)!)
                    using (var shell = root.OpenSubKey("shell", true)!)
                    {
                        string checksumKey = shell.GetSubKeyNames().First(name =>
                            string.Equals(shell.OpenSubKey(name)?.GetValue("MUIVerb") as string, ShellIntegration.ChecksumMenuLabel, StringComparison.Ordinal));
                        using var command = shell.OpenSubKey(checksumKey + @"\command", true)!;
                        command.SetValue("", $"\"{executable}\" --right-click --checksum-view \"%1\" --algorithm CRC32 --report \"{launchReport}\"");
                    }
                    NativeShellMenu.Read(sample, invokeAction: ShellIntegration.ChecksumMenuLabel);
                    for (int attempt = 0; attempt < 100 && !File.Exists(launchReport); attempt++) Thread.Sleep(100);
                    using var report = JsonDocument.Parse(File.ReadAllText(launchReport));
                    launchVerified = report.RootElement.GetProperty("Success").GetBoolean() &&
                        report.RootElement.GetProperty("Path").GetString() == sample;
                    if (!launchVerified) throw new Exception("Windows Shell could not launch the installed application");
                }
                ShellIntegration.Remove();
                using (var removed = Registry.CurrentUser.OpenSubKey(ShellIntegration.RegistryPath))
                    if (removed != null) throw new Exception("Remove left registered menu behind");
                File.WriteAllText(Path.Combine(output, "registry-test.json"), JsonSerializer.Serialize(new
                { Success = true, PrivateHive = true, FileActions = file, FolderActions = folder, WindowsShellActions = shellActions, WindowsShellFolderActions = folderShellActions, OldFailureReproduced = reproduced, UpgradeRepairsLegacy = true, RemoveVerified = true, InstalledAppLaunchVerified = launchVerified }, new JsonSerializerOptions { WriteIndented = true }));
                Console.WriteLine("PASS: Windows Shell created all seven submenu items; file/folder registration, legacy upgrade and removal passed in a private hive.");
            }
            finally { RegOverridePredefKey(CurrentUser, IntPtr.Zero); }
        }
        finally { RegCloseKey(hive); }
        return 0;
    }

    private static List<string> ReadMenu(string path)
    {
        using var key = Registry.CurrentUser.OpenSubKey(path)!;
        if (key.GetValue("") != null || key.OpenSubKey("command") != null || key.GetValue("ExtendedSubCommandsKey") != null) throw new Exception("Legacy parent command remains");
        if (key.GetValue("SubCommands") is not string value || value.Length != 0) throw new Exception("No local cascade marker");
        using var shell = key.OpenSubKey("shell") ?? throw new Exception("No local cascade shell");
        var result = new List<string>();
        foreach (string name in shell.GetSubKeyNames())
        {
            using var action = shell.OpenSubKey(name)!;
            using var command = action.OpenSubKey("command")!;
            string text = (string)command.GetValue("")!;
            if (!text.StartsWith("\"" + Environment.ProcessPath + "\" --right-click ", StringComparison.Ordinal) || !text.EndsWith("\"%1\"", StringComparison.Ordinal)) throw new Exception("Invalid command quoting");
            result.Add((string)action.GetValue("MUIVerb")!);
        }
        return result;
    }

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int RegLoadAppKey(string file, out IntPtr key, int access, int options, int reserved);
    [DllImport("advapi32.dll")]
    private static extern int RegOverridePredefKey(IntPtr key, IntPtr replacement);
    [DllImport("advapi32.dll")]
    private static extern int RegCloseKey(IntPtr key);
}
