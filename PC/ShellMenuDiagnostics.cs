using System.Text;
using System.Windows;

namespace WushiZip;

/// <summary>Records launches and failures raised by the Explorer context menu.</summary>
public static class ShellMenuDiagnostics
{
    private static readonly object Gate = new();
    private static string action = "unknown";
    private static string input = "";

    public static bool IsShellLaunch { get; private set; }
    public static string LogPath => Path.Combine(AppDataPaths.DataDirectory, "logs", "right-click-errors.log");

    public static void Begin(string[] args)
    {
        bool install = args.Contains("--install-context-menu", StringComparer.OrdinalIgnoreCase);
        bool remove = args.Contains("--remove-context-menu", StringComparer.OrdinalIgnoreCase);
        IsShellLaunch = install || remove || args.Contains("--right-click", StringComparer.OrdinalIgnoreCase);
        if (!IsShellLaunch) return;

        action = install ? "register-context-menu" : remove ? "unregister-context-menu"
            : args.Contains("--compress-ui", StringComparer.OrdinalIgnoreCase) ? "compress"
            : args.Contains("--password-book", StringComparer.OrdinalIgnoreCase) ? "extract-password-book"
            : args.Contains("--source-output", StringComparer.OrdinalIgnoreCase) ? "extract-beside"
            : args.Contains("--nanazip-open", StringComparer.OrdinalIgnoreCase) ? "nanazip-open"
            : args.Contains("--nanazip-test", StringComparer.OrdinalIgnoreCase) ? "nanazip-test"
            : args.Contains("--checksum-view", StringComparer.OrdinalIgnoreCase) ? "checksum-view"
            : "extract";

        input = args.FirstOrDefault(value => !value.StartsWith("--", StringComparison.Ordinal) &&
            (File.Exists(value) || Directory.Exists(value))) ?? "";
        Write("START", "user=" + Environment.UserName + " executable=\"" + Environment.ProcessPath + "\"");
    }

    public static void Attach(Application application)
    {
        if (!IsShellLaunch) return;
        application.DispatcherUnhandledException += (_, e) => Error("unhandled-ui-exception", e.Exception);
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
        {
            if (e.ExceptionObject is Exception error) Error("unhandled-process-exception", error);
            else Write("ERROR", "unhandled-process-exception: " + e.ExceptionObject);
        };
        TaskScheduler.UnobservedTaskException += (_, e) => Error("unobserved-task-exception", e.Exception);
    }

    public static void Error(string stage, Exception error)
    {
        if (!IsShellLaunch) return;
        Write("ERROR", stage + ": " + error.GetType().FullName + ": " + error.Message + Environment.NewLine + error.StackTrace);
    }

    public static void Error(string stage, string message)
    {
        if (IsShellLaunch) Write("ERROR", stage + ": " + message);
    }

    private static void Write(string kind, string message)
    {
        try
        {
            lock (Gate)
            {
                string path = LogPath;
                Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                if (File.Exists(path) && new FileInfo(path).Length > 4 * 1024 * 1024)
                    File.Move(path, path + ".1", true);
                string safeMessage = message.Replace('\r', ' ').Replace('\n', ' ');
                string safeInput = input.Replace('\r', ' ').Replace('\n', ' ');
                string line = "[" + DateTimeOffset.Now.ToString("yyyy-MM-dd HH:mm:ss.fff zzz") + "] " + kind +
                    " pid=" + Environment.ProcessId + " action=" + action + " input=\"" + safeInput + "\" " + safeMessage + Environment.NewLine;
                File.AppendAllText(path, line, new UTF8Encoding(false));
            }
        }
        catch
        {
            // Diagnostics must never stop an archive operation.
        }
    }
}
