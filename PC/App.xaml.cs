using System.Text;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace WushiZip;

public partial class App : Application
{
    protected override async void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        Console.InputEncoding = new UTF8Encoding(false);
        int dataIndex=Array.IndexOf(e.Args,"--data-dir");
        if(dataIndex>=0&&dataIndex+1<e.Args.Length)Environment.SetEnvironmentVariable("WUSHIZIP_DATA_DIR",Path.GetFullPath(e.Args[dataIndex+1]));
        _=EncodingCatalog.All;
        string[] bookActions=["--password-book-add-stdin","--password-book-import","--password-book-export","--password-book-restore","--password-book-info"];
        if(e.Args.Any(bookActions.Contains))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            int reportIndex=Array.IndexOf(e.Args,"--report");string? reportPath=reportIndex>=0&&reportIndex+1<e.Args.Length?e.Args[reportIndex+1]:null;
            try
            {
                var settings=Settings.Load();int encodingIndex=Array.IndexOf(e.Args,"--password-encoding");
                if(encodingIndex>=0)settings.PasswordCodePage=EncodingCatalog.Resolve(e.Args[encodingIndex+1]);
                if(e.Args.Contains("--auto-encoding"))settings.TryCommonPasswordEncodings=true;
                if(e.Args.Contains("--no-auto-encoding"))settings.TryCommonPasswordEncodings=false;
                int entryIndex=Array.IndexOf(e.Args,"--entry-encoding");int entryEncoding=entryIndex>=0?EncodingCatalog.Resolve(e.Args[entryIndex+1]):0;
                bool protect=!e.Args.Contains("--plain-password-book");
                if(e.Args.Contains("--password-book-add-stdin") || e.Args.Contains("--password-book-import"))
                {
                    var entries=PasswordBookStore.Load();
                    if(e.Args.Contains("--password-book-add-stdin"))
                    {
                        string text=await Console.In.ReadToEndAsync();
                        foreach(string raw in text.Replace("\r\n","\n").Split('\n'))
                        {
                            if(raw.Length==0||raw.StartsWith('#'))continue;
                            string[] parts=raw.Split('|',2);entries.Add(new(){Password=parts[0],Note=parts.Length>1?parts[1]:"",CodePage=entryEncoding});
                        }
                    }
                    int importIndex=Array.IndexOf(e.Args,"--password-book-import");
                    if(importIndex>=0)
                    {
                        var imported=PasswordBookStore.ImportText(e.Args[importIndex+1],EncodingCatalog.Get(settings.PasswordCodePage));
                        foreach(var entry in imported){entry.CodePage=entryEncoding;entries.Add(entry);}
                    }
                    PasswordBookStore.Save(entries,protect);settings.ProtectPasswordBook=protect;settings.Save();
                }
                int restoreIndex=Array.IndexOf(e.Args,"--password-book-restore");if(restoreIndex>=0)PasswordBookStore.RestoreBackup(e.Args[restoreIndex+1]);
                int exportIndex=Array.IndexOf(e.Args,"--password-book-export");if(exportIndex>=0)PasswordBookStore.ExportBackup(e.Args[exportIndex+1]);
                var stored=PasswordBookStore.Load();
                if(reportPath!=null)Engine.WriteReport(reportPath,new {Success=true,Count=stored.Count,EnabledCount=stored.Count(p=>p.Enabled),Protected=PasswordBookStore.IsProtected,PasswordEncoding=settings.PasswordCodePage,AvailableEncodings=EncodingCatalog.All.Count,FilePath=PasswordBookStore.FilePath});
                Shutdown(0);
            }
            catch(Exception error){if(reportPath!=null)Engine.WriteReport(reportPath,new{Success=false,Error=error.Message});Shutdown(2);}
            return;
        }
        if(e.Args.Contains("--install-context-menu") || e.Args.Contains("--remove-context-menu"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            int reportIndex=Array.IndexOf(e.Args,"--report");
            string? reportPath=reportIndex>=0 && reportIndex+1<e.Args.Length?e.Args[reportIndex+1]:null;
            try
            {
                bool install=e.Args.Contains("--install-context-menu");
                if(install)ShellIntegration.Install();else ShellIntegration.Remove();
                if(reportPath!=null)Engine.WriteReport(reportPath,new { Success=true,Installed=install,Menu=ShellIntegration.MenuLabel,PasswordBookMenu=ShellIntegration.PasswordBookMenuLabel,Executable=ShellIntegration.Executable,Command=ShellIntegration.Command,PasswordBookCommand=ShellIntegration.PasswordBookCommand,Registry=ShellIntegration.RegistryPath });
                Shutdown(0);
            }
            catch(Exception error)
            {
                if(reportPath!=null)Engine.WriteReport(reportPath,new { Success=false,Error=error.Message });
                Shutdown(2);
            }
            return;
        }
        if(e.Args.Contains("--extract"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            string? report=null;
            try
            {
                var settings=Settings.Load();string? input=null;var passwords=new List<string>();string? enc=null;bool readPassword=false,readEnc=false,useBook=false;
                for(int i=0;i<e.Args.Length;i++)
                {
                    string arg=e.Args[i];
                    switch(arg)
                    {
                        case "--extract":input=e.Args[++i];break;
                        case "--output":settings.OutputDirectory=e.Args[++i];break;
                        case "--report":report=e.Args[++i];break;
                        case "--paranoia":settings.ParanoiaDirectory=e.Args[++i];break;
                        case "--no-recursive":settings.Recursive=false;break;
                        case "--max-depth":settings.MaxDepth=int.Parse(e.Args[++i]);break;
                        case "--password-stdin":readPassword=true;break;
                        case "--enc-password-stdin":readEnc=true;break;
                        case "--password-book":useBook=true;break;
                        case "--password-encoding":settings.PasswordCodePage=EncodingCatalog.Resolve(e.Args[++i]);break;
                        case "--auto-encoding":settings.TryCommonPasswordEncodings=true;break;
                        case "--no-auto-encoding":settings.TryCommonPasswordEncodings=false;break;
                        case "--data-dir":i++;break;
                        case "--no-save-passwords":settings.AutoSaveSuccessfulPasswords=false;break;
                        default:throw new ArgumentException("未知参数："+arg);
                    }
                }
                if(input==null)throw new ArgumentException("--extract 需要输入路径");
                if(readPassword || readEnc)
                {
                    string[] lines=(await Console.In.ReadToEndAsync()).Replace("\r\n","\n").Split('\n');
                    int line=0;
                    if(readPassword)passwords.Add(lines[line++]);
                    if(readEnc)enc=line<lines.Length?lines[line]:"";
                }
                var entries=useBook?PasswordBookStore.Load().Where(p=>p.Enabled).ToArray():[];
                var log=new List<string>();var engine=new Engine(new RunOptions { Settings=settings,Passwords=passwords,PasswordEntries=entries,EncPassword=enc },new ImmediateProgress(p=>log.Add(p.Message)));
                var result=await engine.ExtractAsync(input);
                int saved=0;string? saveError=null;
                if(result.Success&&settings.AutoSaveSuccessfulPasswords)
                {try{saved=SuccessfulPasswordLearner.Remember(engine.SuccessfulPasswords,settings.ProtectPasswordBook);}catch(Exception error){saveError=error.Message;log.Add("解压成功，但密码本保存失败："+error.Message);}}
                if(report!=null)Engine.WriteReport(report,new { Result=result,Log=log,PasswordBookCount=entries.Length,PasswordEncoding=settings.PasswordCodePage,PasswordsAdded=saved,PasswordSaveError=saveError });
                Shutdown(result.Success?0:2);
            }
            catch(Exception error)
            { if(report!=null)Engine.WriteReport(report,new { Error=error.Message });Shutdown(3); }
            return;
        }
        var files=new List<string>();
        for(int i=0;i<e.Args.Length;i++)
        { if(e.Args[i] is "--snapshot" or "--settings-snapshot" or "--data-dir" or "--password-encoding"){i++;continue;}if(!e.Args[i].StartsWith("--"))files.Add(e.Args[i]); }
        int settingsSnapshot=Array.IndexOf(e.Args,"--settings-snapshot");
        if(settingsSnapshot>=0&&settingsSnapshot+1<e.Args.Length)
        {
            var dialog=new PasswordSettingsWindow(Settings.Load(),e.Args.Contains("--encoding-tab")?1:0);MainWindow=dialog;dialog.Show();
            await dialog.Dispatcher.InvokeAsync(()=>dialog.UpdateLayout());
            SaveSnapshot(dialog,e.Args[settingsSnapshot+1]);Shutdown(0);return;
        }
        var window=new MainWindow(files,e.Args.Contains("--auto"),e.Args.Contains("--password-book"));MainWindow=window;window.Show();
        int snapshotIndex=Array.IndexOf(e.Args,"--snapshot");
        if(snapshotIndex>=0 && snapshotIndex+1<e.Args.Length)
        {
            await window.Dispatcher.InvokeAsync(()=>window.UpdateLayout());
            SaveSnapshot(window,e.Args[snapshotIndex+1]);
            Shutdown(0);
        }
    }
    private static void SaveSnapshot(Window window,string path)
    {
        var visual=window.Content as FrameworkElement ?? window;
        int width=(int)Math.Ceiling(visual.ActualWidth+visual.Margin.Left+visual.Margin.Right),height=(int)Math.Ceiling(visual.ActualHeight+visual.Margin.Top+visual.Margin.Bottom);
        var bitmap=new RenderTargetBitmap(width,height,96,96,PixelFormats.Pbgra32);
        var background=new DrawingVisual();using(var drawing=background.RenderOpen())drawing.DrawRectangle(window.Background??Brushes.White,null,new Rect(0,0,width,height));
        bitmap.Render(background);bitmap.Render(visual);
        var encoder=new PngBitmapEncoder();encoder.Frames.Add(BitmapFrame.Create(bitmap));using(var stream=File.Create(path))encoder.Save(stream);
    }
    private sealed class ImmediateProgress(Action<ProgressUpdate> action):IProgress<ProgressUpdate>
    { public void Report(ProgressUpdate value)=>action(value); }
}
