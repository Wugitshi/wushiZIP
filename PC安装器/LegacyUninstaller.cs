using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

internal static class LegacyUninstaller
{
    private const string ManifestName = "wushiZIP-install-manifest.txt";
    private static string Separator { get { return new string((char)92, 1); } }

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            if (args.Length > 0 && args[0] == "--cleanup")
            {
                if (args.Length < 4) throw new ArgumentException("卸载参数不完整。");
                Cleanup(args[1], int.Parse(args[2]), args[3]);
                return 0;
            }
            if (args.Length > 0 && args[0] == "--cleanup-test")
            {
                if (args.Length < 2) throw new ArgumentException("缺少测试目录。");
                BeginCleanup(args[1], true);
                return 0;
            }
            string root = Path.GetDirectoryName(Application.ExecutablePath);
            if (MessageBox.Show("将移除 wushiZIP 程序文件、快捷方式与当前用户右键菜单。密码本和设置数据会保留。", "卸载 wushiZIP", MessageBoxButtons.OKCancel, MessageBoxIcon.Warning) != DialogResult.OK) return 0;
            RemoveUserRegistration();
            BeginCleanup(root, false);
            return 0;
        }
        catch (Exception error)
        {
            MessageBox.Show(error.Message, "卸载 wushiZIP", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    private static string Key(params string[] parts) { return string.Join(Separator, parts); }

    private static void RemoveUserRegistration()
    {
        string[][] keys = new string[][]
        {
            new string[] { "Software", "Classes", "*", "shell", "wushiZIP" },
            new string[] { "Software", "Classes", "*", "shell", "wushiZIP.PasswordBook" },
            new string[] { "Software", "Classes", "*", "shell", "wushiZIP.Compress" },
            new string[] { "Software", "Classes", "Directory", "shell", "wushiZIP" },
            new string[] { "Software", "Classes", "Directory", "shell", "wushiZIP.Compress" },
            new string[] { "Software", "Microsoft", "Windows", "CurrentVersion", "Uninstall", "wushiZIP" }
        };
        foreach (string[] parts in keys) try { Registry.CurrentUser.DeleteSubKeyTree(Key(parts), false); } catch { }
        string startFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "wushiZIP");
        try { if (Directory.Exists(startFolder)) Directory.Delete(startFolder, true); } catch { }
        string desktop = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "wushiZIP.lnk");
        try { if (File.Exists(desktop)) File.Delete(desktop); } catch { }
    }

    private static void BeginCleanup(string root, bool test)
    {
        string helper = Path.Combine(Path.GetTempPath(), "wushiZIP-cleanup-" + Guid.NewGuid().ToString("N") + ".exe");
        File.Copy(Application.ExecutablePath, helper);
        ProcessStartInfo start = new ProcessStartInfo(helper);
        start.UseShellExecute = false;
        start.Arguments = "--cleanup " + Quote(Path.GetFullPath(root)) + " " + Process.GetCurrentProcess().Id + " " + Quote(helper) + (test ? " --test" : "");
        if (Process.Start(start) == null) throw new IOException("无法启动卸载清理程序。");
    }

    private static string Quote(string value) { string quote = new string((char)34, 1); return quote + value + quote; }

    private static void Cleanup(string root, int parentPid, string helper)
    {
        try
        {
            if (parentPid > 0)
            {
                for (int i = 0; i < 200; i++)
                {
                    try { Process process = Process.GetProcessById(parentPid); bool done = process.HasExited; process.Dispose(); if (done) break; }
                    catch (ArgumentException) { break; }
                    Thread.Sleep(100);
                }
            }
            root = Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            string manifest = Path.Combine(root, ManifestName);
            if (File.Exists(manifest))
            {
                string[] files = File.ReadAllLines(manifest, Encoding.UTF8);
                foreach (string relative in files)
                {
                    if (relative.Length == 0 || relative.StartsWith("data" + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) continue;
                    string full = Path.GetFullPath(Path.Combine(root, relative));
                    string prefix = root + Path.DirectorySeparatorChar;
                    if (!full.StartsWith(prefix, StringComparison.OrdinalIgnoreCase)) throw new IOException("安装清单中包含越界路径。");
                    if (File.Exists(full)) File.Delete(full);
                }
                File.Delete(manifest);
            }
            foreach (string directory in Directory.Exists(root) ? Directory.GetDirectories(root, "*", SearchOption.AllDirectories) : new string[0])
            {
                try { if (!Path.GetFileName(directory).Equals("data", StringComparison.OrdinalIgnoreCase) && Directory.Exists(directory) && Directory.GetFileSystemEntries(directory).Length == 0) Directory.Delete(directory); } catch { }
            }
            try { if (Directory.Exists(root) && Directory.GetFileSystemEntries(root).Length == 0) Directory.Delete(root); } catch { }
        }
        finally { try { if (File.Exists(helper)) File.Delete(helper); } catch { } }
    }
}
