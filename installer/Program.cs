using System.Diagnostics;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Microsoft.Win32;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace WushiZip.Setup;

internal static class Program
{
    [STAThread]
    private static int Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
        int reportIndex = Array.IndexOf(args, "--report");
        string? report = reportIndex >= 0 && reportIndex + 1 < args.Length ? args[reportIndex + 1] : null;
        try
        {
            if (args.Length > 0 && args[0].Equals("--install-to", StringComparison.OrdinalIgnoreCase))
            {
                if (args.Length < 2) throw new ArgumentException("缺少安装目录。");
                bool shell = !args.Contains("--no-shell", StringComparer.OrdinalIgnoreCase);
                InstallerCore.Install(Path.GetFullPath(args[1]), shell, !args.Contains("--no-start-menu", StringComparer.OrdinalIgnoreCase), !args.Contains("--no-desktop", StringComparer.OrdinalIgnoreCase), !args.Contains("--no-uninstall-entry", StringComparer.OrdinalIgnoreCase), _ => { });
                if (report != null) WriteReport(report, new { Success = true, InstallDirectory = Path.GetFullPath(args[1]), ContextMenu = shell, Standalone = true });
                return 0;
            }
            if (args.Length > 0 && args[0].Equals("--uninstall", StringComparison.OrdinalIgnoreCase))
            {
                string path = args.Length > 1 ? Path.GetFullPath(args[1]) : AppContext.BaseDirectory;
                bool quiet = args.Contains("--quiet", StringComparer.OrdinalIgnoreCase);
                if (!quiet && MessageBox.Show("将移除 wushiZIP 程序文件、快捷方式与当前用户右键菜单。密码本和设置数据会保留。", "卸载 wushiZIP", MessageBoxButtons.OKCancel, MessageBoxIcon.Warning) != DialogResult.OK) return 0;
                InstallerCore.BeginUninstall(path);
                return 0;
            }
            if (args.Length > 0 && args[0].Equals("--uninstall-to", StringComparison.OrdinalIgnoreCase))
            {
                if (args.Length < 2) throw new ArgumentException("缺少卸载目录。");
                InstallerCore.BeginCleanup(Path.GetFullPath(args[1]));
                return 0;
            }
            if (args.Length > 0 && args[0].Equals("--cleanup", StringComparison.OrdinalIgnoreCase))
            {
                if (args.Length < 4) throw new ArgumentException("卸载清理参数不完整。");
                InstallerCore.CleanupAfterExit(Path.GetFullPath(args[1]), int.Parse(args[2], System.Globalization.CultureInfo.InvariantCulture), args[3]);
                return 0;
            }
            Application.Run(new SetupWizard());
            return 0;
        }
        catch (Exception error)
        {
            if (report != null)
            {
                WriteReport(report, new { Success = false, Error = error.ToString() });
                return 1;
            }
            MessageBox.Show(error.Message, "wushiZIP 安装程序", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    private static void WriteReport(string path, object value)
    {
        path = Path.GetFullPath(path);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllText(path, JsonSerializer.Serialize(value, new JsonSerializerOptions { WriteIndented = true }), new UTF8Encoding(false));
    }
}

internal sealed class SetupWizard : Form
{
    private readonly TextBox destination = new();
    private readonly CheckBox startMenu = new();
    private readonly CheckBox desktop = new();
    private readonly CheckBox contextMenu = new();
    private readonly CheckBox launch = new();
    private readonly Button install = new();
    private readonly Label status = new();

    public SetupWizard()
    {
        Text = "wushiZIP 1.7.0 安装向导";
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        MinimizeBox = true;
        ClientSize = new Size(620, 405);
        Font = new Font("Microsoft YaHei UI", 9F);

        var title = new Label { Text = "安装 wushiZIP", Font = new Font(Font.FontFamily, 20F, FontStyle.Bold), AutoSize = true, Location = new Point(28, 24) };
        var subtitle = new Label { Text = "1.7.0 · 当前 Windows 用户安装", AutoSize = true, ForeColor = Color.DimGray, Location = new Point(30, 66) };
        Controls.Add(title); Controls.Add(subtitle);
        Controls.Add(new Label { Text = "安装位置", AutoSize = true, Location = new Point(30, 112) });
        destination.SetBounds(30, 137, 465, 30);
        destination.Text = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "wushiZIP");
        Controls.Add(destination);
        var browse = new Button { Text = "浏览…", Bounds = new Rectangle(505, 135, 84, 32) };
        browse.Click += (_, _) => Browse(); Controls.Add(browse);

        startMenu.Text = "创建开始菜单快捷方式"; startMenu.Checked = true; startMenu.AutoSize = true; startMenu.Location = new Point(30, 187);
        desktop.Text = "创建桌面快捷方式"; desktop.Checked = false; desktop.AutoSize = true; desktop.Location = new Point(30, 217);
        contextMenu.Text = "添加 wushiZIP 右键菜单（当前用户）"; contextMenu.Checked = true; contextMenu.AutoSize = true; contextMenu.Location = new Point(30, 247);
        launch.Text = "安装完成后启动 wushiZIP"; launch.Checked = true; launch.AutoSize = true; launch.Location = new Point(30, 277);
        Controls.AddRange(new Control[] { startMenu, desktop, contextMenu, launch });

        status.SetBounds(30, 320, 560, 24); status.Text = "安装程序将创建卸载入口，保留已有密码本与设置。"; status.ForeColor = Color.DimGray; Controls.Add(status);
        install.Text = "安装"; install.Font = new Font(Font.FontFamily, 10F, FontStyle.Bold); install.SetBounds(443, 356, 146, 36); install.Click += Install; Controls.Add(install);
        var cancel = new Button { Text = "取消", Bounds = new Rectangle(350, 356, 82, 36), DialogResult = DialogResult.Cancel };
        Controls.Add(cancel); CancelButton = cancel; AcceptButton = install;
    }

    private void Browse()
    {
        using var dialog = new FolderBrowserDialog { Description = "选择 wushiZIP 安装目录", UseDescriptionForTitle = true, SelectedPath = destination.Text };
        if (dialog.ShowDialog(this) == DialogResult.OK) destination.Text = Path.Combine(dialog.SelectedPath, "wushiZIP");
    }

    private async void Install(object? sender, EventArgs e)
    {
        string path;
        try { path = Path.GetFullPath(destination.Text.Trim()); }
        catch (Exception error) { MessageBox.Show(this, error.Message, Text, MessageBoxButtons.OK, MessageBoxIcon.Error); return; }
        if (string.IsNullOrWhiteSpace(destination.Text) || path.TrimEnd(Path.DirectorySeparatorChar) == Path.GetPathRoot(path))
        { MessageBox.Show(this, "请选择一个专用安装文件夹。", Text, MessageBoxButtons.OK, MessageBoxIcon.Warning); return; }
        install.Enabled = false; status.Text = "正在安装程序文件…";
        try
        {
            bool shell = contextMenu.Checked, start = startMenu.Checked, desktopLink = desktop.Checked;
            await Task.Run(() => InstallerCore.Install(path, shell, start, desktopLink, true, _ => { }));
            status.Text = "安装完成。";
            if (launch.Checked)
            {
                Process.Start(new ProcessStartInfo(Path.Combine(path, "wushiZIP.exe")) { UseShellExecute = true });
            }
            MessageBox.Show(this, "wushiZIP 已安装。可从开始菜单启动，也可在文件右键菜单中使用。", Text, MessageBoxButtons.OK, MessageBoxIcon.Information);
            Close();
        }
        catch (Exception error)
        {
            status.Text = "安装失败。";
            MessageBox.Show(this, error.Message, Text, MessageBoxButtons.OK, MessageBoxIcon.Error);
            install.Enabled = true;
        }
    }
}

internal static class InstallerCore
{
    private const string PayloadResource = "wushiZIP.SetupPayload.zip";
    private const string ManifestName = "wushiZIP-install-manifest.txt";
    private static readonly string UninstallKey = "Software" + (char)92 + "Microsoft" + (char)92 + "Windows" + (char)92 + "CurrentVersion" + (char)92 + "Uninstall" + (char)92 + "wushiZIP";
    private static readonly string[] MenuKeys =
    [
        "Software" + (char)92 + "Classes" + (char)92 + "*" + (char)92 + "shell" + (char)92 + "wushiZIP",
        "Software" + (char)92 + "Classes" + (char)92 + "*" + (char)92 + "shell" + (char)92 + "wushiZIP.PasswordBook",
        "Software" + (char)92 + "Classes" + (char)92 + "*" + (char)92 + "shell" + (char)92 + "wushiZIP.Compress",
        "Software" + (char)92 + "Classes" + (char)92 + "Directory" + (char)92 + "shell" + (char)92 + "wushiZIP",
        "Software" + (char)92 + "Classes" + (char)92 + "Directory" + (char)92 + "shell" + (char)92 + "wushiZIP.Compress"
    ];

    public static void Install(string installDirectory, bool registerContextMenu, bool startMenuShortcut, bool desktopShortcut, bool registerUninstaller, Action<int> progress)
    {
        installDirectory = Path.GetFullPath(installDirectory).TrimEnd(Path.DirectorySeparatorChar);
        if (installDirectory.Length < 8 || installDirectory == Path.GetPathRoot(installDirectory)?.TrimEnd(Path.DirectorySeparatorChar)) throw new IOException("安装目录无效。");
        foreach (Process process in Process.GetProcessesByName("wushiZIP"))
        {
            try { if (!process.HasExited) throw new IOException("请先关闭正在运行的 wushiZIP，再重新安装或更新。"); }
            finally { process.Dispose(); }
        }
        string stage = Path.Combine(Path.GetTempPath(), "wushiZIP-setup-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(stage);
        try
        {
            var files = ExtractPayload(stage);
            Directory.CreateDirectory(installDirectory);
            RemoveStaleFiles(installDirectory, files);
            foreach (string relative in files)
            {
                string source = SafeCombine(stage, relative), target = SafeCombine(installDirectory, relative);
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                File.Copy(source, target, true);
            }
            File.WriteAllLines(Path.Combine(installDirectory, ManifestName), files, new UTF8Encoding(false));
            if (!File.Exists(Path.Combine(installDirectory, "wushiZIP-卸载程序.exe"))) throw new IOException("安装包里缺少卸载程序。");
            if (startMenuShortcut || desktopShortcut) CreateShortcuts(installDirectory, startMenuShortcut, desktopShortcut);
            if (registerUninstaller) RegisterUninstaller(installDirectory);
            if (registerContextMenu) RunContextMenuCommand(installDirectory, "--install-context-menu");
        }
        finally { if (Directory.Exists(stage)) Directory.Delete(stage, true); }
    }

    private static List<string> ExtractPayload(string stage)
    {
        using Stream resource = typeof(InstallerCore).Assembly.GetManifestResourceStream(PayloadResource) ?? throw new IOException("安装包内容缺失。");
        using var archive = new ZipArchive(resource, ZipArchiveMode.Read);
        var files = new List<string>();
        foreach (ZipArchiveEntry entry in archive.Entries)
        {
            if (entry.FullName.EndsWith('/')) continue;
            string relative = entry.FullName.Replace('/', Path.DirectorySeparatorChar);
            string output = SafeCombine(stage, relative);
            Directory.CreateDirectory(Path.GetDirectoryName(output)!);
            using Stream input = entry.Open(); using FileStream file = new(output, FileMode.CreateNew, FileAccess.Write, FileShare.None); input.CopyTo(file);
            files.Add(relative);
        }
        if (!files.Contains("wushiZIP.exe", StringComparer.OrdinalIgnoreCase)) throw new IOException("安装包里缺少 wushiZIP.exe。");
        return files;
    }

    private static string SafeCombine(string root, string relative)
    {
        string fullRoot = Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
        string full = Path.GetFullPath(Path.Combine(root, relative));
        if (!full.StartsWith(fullRoot, StringComparison.OrdinalIgnoreCase)) throw new IOException("安装包包含越界路径。");
        return full;
    }

    private static void RemoveStaleFiles(string root, IReadOnlyCollection<string> current)
    {
        string manifest = Path.Combine(root, ManifestName);
        if (!File.Exists(manifest)) return;
        foreach (string old in File.ReadAllLines(manifest, Encoding.UTF8))
        {
            if (old.Length == 0 || old.StartsWith("data" + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase) || current.Contains(old, StringComparer.OrdinalIgnoreCase)) continue;
            string path = SafeCombine(root, old);
            if (File.Exists(path)) File.Delete(path);
        }
    }

    private static void CreateShortcuts(string root, bool startMenuShortcut, bool desktopShortcut)
    {
        string target = Path.Combine(root, "wushiZIP.exe");
        if (startMenuShortcut)
        {
            string startFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "wushiZIP");
            Directory.CreateDirectory(startFolder);
            CreateShortcut(Path.Combine(startFolder, "wushiZIP.lnk"), target, "", root);
            CreateShortcut(Path.Combine(startFolder, "卸载 wushiZIP.lnk"), Path.Combine(root, "wushiZIP-卸载程序.exe"), "", root);
        }
        if (desktopShortcut)
        {
            string desktop = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "wushiZIP.lnk");
            CreateShortcut(desktop, target, "", root);
        }
    }

    private static void CreateShortcut(string shortcutPath, string target, string arguments, string workingDirectory)
    {
        Type shellType = Type.GetTypeFromProgID("WScript.Shell") ?? throw new IOException("Windows 快捷方式组件不可用。");
        object shell = Activator.CreateInstance(shellType) ?? throw new IOException("无法创建快捷方式组件。");
        try
        {
            dynamic shortcut = shellType.InvokeMember("CreateShortcut", System.Reflection.BindingFlags.InvokeMethod, null, shell, new object[] { shortcutPath })!;
            shortcut.TargetPath = target; shortcut.Arguments = arguments; shortcut.WorkingDirectory = workingDirectory; shortcut.IconLocation = target + ",0"; shortcut.Save();
            if (Marshal.IsComObject(shortcut)) Marshal.FinalReleaseComObject(shortcut);
        }
        finally { if (Marshal.IsComObject(shell)) Marshal.FinalReleaseComObject(shell); }
    }

    private static void RegisterUninstaller(string root)
    {
        string uninstaller = Path.Combine(root, "wushiZIP-卸载程序.exe");
        using RegistryKey key = Registry.CurrentUser.CreateSubKey(UninstallKey, true) ?? throw new IOException("无法写入当前用户卸载注册表项。");
        key.SetValue("DisplayName", "wushiZIP 1.7.0"); key.SetValue("DisplayVersion", "1.7.0"); key.SetValue("Publisher", "wushiZIP");
        key.SetValue("InstallLocation", root); key.SetValue("DisplayIcon", Path.Combine(root, "wushiZIP.exe"));
        string quote = new string((char)34, 1);
        key.SetValue("UninstallString", quote + uninstaller + quote);
        key.SetValue("NoModify", 1, RegistryValueKind.DWord); key.SetValue("NoRepair", 1, RegistryValueKind.DWord);
    }

    private static void RunContextMenuCommand(string root, string command)
    {
        string app = Path.Combine(root, "wushiZIP.exe");
        string report = Path.Combine(Path.GetTempPath(), "wushiZIP-installer-rightclick-" + Guid.NewGuid().ToString("N") + ".json");
        try
        {
            using Process process = Process.Start(new ProcessStartInfo(app) { UseShellExecute = false, ArgumentList = { command, "--report", report } }) ?? throw new IOException("无法启动右键菜单注册。");
            if (!process.WaitForExit(30000)) { process.Kill(true); throw new IOException("右键菜单注册超时。"); }
            if (process.ExitCode != 0)
            {
                string detail = File.Exists(report) ? File.ReadAllText(report) : "未生成注册报告。";
                string savedReport = Path.Combine(root, "wushiZIP-shell-registration.json");
                File.WriteAllText(savedReport, detail, new UTF8Encoding(false));
                throw new IOException("右键菜单注册失败：" + detail + "\n诊断报告：" + savedReport);
            }
        }
        finally { if (File.Exists(report)) File.Delete(report); }
    }

    public static void BeginUninstall(string root)
    {
        root = Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar);
        try { RunContextMenuCommand(root, "--remove-context-menu"); } catch { }
        foreach (string key in MenuKeys) Registry.CurrentUser.DeleteSubKeyTree(key, false);
        Registry.CurrentUser.DeleteSubKeyTree(UninstallKey, false);
        string startFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "wushiZIP");
        if (Directory.Exists(startFolder)) Directory.Delete(startFolder, true);
        string desktop = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "wushiZIP.lnk");
        if (File.Exists(desktop)) File.Delete(desktop);
        BeginCleanup(root);
    }

    public static void BeginCleanup(string root)
    {
        string cleanup = Path.Combine(Path.GetTempPath(), "wushiZIP-cleanup-" + Guid.NewGuid().ToString("N") + ".exe");
        File.Copy(Environment.ProcessPath ?? throw new IOException("无法定位卸载程序。"), cleanup);
        var start = new ProcessStartInfo(cleanup) { UseShellExecute = false };
        start.ArgumentList.Add("--cleanup"); start.ArgumentList.Add(root); start.ArgumentList.Add(Environment.ProcessId.ToString(System.Globalization.CultureInfo.InvariantCulture)); start.ArgumentList.Add(cleanup);
        if (Process.Start(start) == null) throw new IOException("无法启动卸载清理程序。");
    }

    public static void CleanupAfterExit(string root, int waitForPid, string selfPath)
    {
        if (waitForPid > 0)
        {
            for (int attempt = 0; attempt < 200; attempt++)
            {
                try { using Process process = Process.GetProcessById(waitForPid); if (process.HasExited) break; }
                catch (ArgumentException) { break; }
                Thread.Sleep(100);
            }
        }
        root = Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar);
        string manifest = Path.Combine(root, ManifestName);
        if (File.Exists(manifest))
        {
            foreach (string relative in File.ReadAllLines(manifest, Encoding.UTF8))
            {
                if (relative.Length == 0 || relative.StartsWith("data" + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) continue;
                string path = SafeCombine(root, relative);
                if (File.Exists(path)) File.Delete(path);
            }
            File.Delete(manifest);
        }
        string installedUninstaller = Path.Combine(root, "wushiZIP-卸载程序.exe");
        if (File.Exists(installedUninstaller)) File.Delete(installedUninstaller);
        PruneEmptyDirectories(root);
        try { if (File.Exists(selfPath)) File.Delete(selfPath); } catch { }
    }

    private static void PruneEmptyDirectories(string root)
    {
        if (!Directory.Exists(root)) return;
        foreach (string directory in Directory.GetDirectories(root, "*", SearchOption.AllDirectories).OrderByDescending(path => path.Length))
            if (!Path.GetFileName(directory).Equals("data", StringComparison.OrdinalIgnoreCase) && Directory.Exists(directory) && !Directory.EnumerateFileSystemEntries(directory).Any()) Directory.Delete(directory);
        if (!Directory.EnumerateFileSystemEntries(root).Any()) Directory.Delete(root);
    }
}
