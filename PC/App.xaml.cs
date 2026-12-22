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
        ShellMenuDiagnostics.Begin(e.Args);
        ShellMenuDiagnostics.Attach(this);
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
                if(reportPath!=null)Engine.WriteReport(reportPath,new { Success=true,Installed=install,Menu=ShellIntegration.MenuLabel,PasswordBookMenu=ShellIntegration.PasswordBookMenuLabel,CompressMenu=ShellIntegration.CompressMenuLabel,ChecksumMenu=ShellIntegration.ChecksumMenuLabel,NanaZipOpenMenu=ShellIntegration.NanaZipOpenMenuLabel,NanaZipTestMenu=ShellIntegration.NanaZipTestMenuLabel,NanaZipBackend=NanaZipIntegration.BackendDescription,Executable=ShellIntegration.Executable,Command=ShellIntegration.Command,PasswordBookCommand=ShellIntegration.PasswordBookCommand,CompressCommand=ShellIntegration.CompressCommand,CompressRegistry=ShellIntegration.CompressRegistryPath,CompressFolderRegistry=ShellIntegration.CompressFolderRegistryPath,Registry=ShellIntegration.RegistryPath });
                Shutdown(0);
            }
            catch(Exception error)
            {
                ShellMenuDiagnostics.Error("context-menu-registration", error);
                if(reportPath!=null)Engine.WriteReport(reportPath,new { Success=false,Error=error.Message });
                Shutdown(2);
            }
            return;
        }
        if(e.Args.Contains("--nanazip-open"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            try
            {
                var paths=e.Args.SkipWhile(arg=>arg!="--nanazip-open").Skip(1).Where(arg=>!arg.StartsWith("--")&&File.Exists(arg)).ToArray();
                NanaZipIntegration.OpenInFileManager(paths);
                Shutdown(0);
            }
            catch(Exception error)
            { ShellMenuDiagnostics.Error("nanazip-open", error);MessageBox.Show(error.Message,"NanaZip 兼容功能",MessageBoxButton.OK,MessageBoxImage.Error);Shutdown(2); }
            return;
        }
        if(e.Args.Contains("--nanazip-test"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            try
            {
                int index=Array.IndexOf(e.Args,"--nanazip-test");
                if(index<0||index+1>=e.Args.Length)throw new ArgumentException("缺少待测试的文件。");
                var result=await NanaZipIntegration.TestArchiveAsync(e.Args[index+1]);
                if(result.Code>1)ShellMenuDiagnostics.Error("nanazip-test",result.Error.Length>0?result.Error:result.Output);
                string message=result.Code<=1?"完整性测试通过。":"完整性测试失败：\n"+(result.Error.Length>0?result.Error:result.Output).Trim();
                MessageBox.Show(message,"NanaZip 兼容后端测试",MessageBoxButton.OK,result.Code<=1?MessageBoxImage.Information:MessageBoxImage.Warning);
                Shutdown(result.Code<=1?0:2);
            }
            catch(Exception error)
            { ShellMenuDiagnostics.Error("nanazip-test", error);MessageBox.Show(error.Message,"NanaZip 兼容后端测试",MessageBoxButton.OK,MessageBoxImage.Error);Shutdown(2); }
            return;
        }
        if(e.Args.Contains("--checksum-view"))
        {
            int index=Array.IndexOf(e.Args,"--checksum-view");
            int reportIndex=Array.IndexOf(e.Args,"--report");string? report=reportIndex>=0&&reportIndex+1<e.Args.Length?e.Args[reportIndex+1]:null;
            if(index<0 || index+1>=e.Args.Length || !File.Exists(e.Args[index+1]))
            {
                const string missing="找不到要查看校验码的文件。";ShellMenuDiagnostics.Error("checksum-view",missing);
                if(report!=null){ShutdownMode=ShutdownMode.OnExplicitShutdown;Engine.WriteReport(report,new{Success=false,Error=missing});Shutdown(2);return;}
                MessageBox.Show(missing,"wushiZIP 校验码",MessageBoxButton.OK,MessageBoxImage.Error);Shutdown(2);return;
            }
            string inputPath=e.Args[index+1],algorithm="SHA256";
            int algorithmIndex=Array.IndexOf(e.Args,"--algorithm");if(algorithmIndex>=0&&algorithmIndex+1<e.Args.Length)algorithm=ChecksumService.Resolve(e.Args[algorithmIndex+1]).Id;
            if(report!=null)
            {
                ShutdownMode=ShutdownMode.OnExplicitShutdown;
                try { string hash=await ChecksumService.ComputeAsync(inputPath,algorithm);Engine.WriteReport(report,new{Success=true,Path=Path.GetFullPath(inputPath),Algorithm=algorithm,Hash=hash,ManifestCreated=false});Shutdown(0); }
                catch(Exception error) { ShellMenuDiagnostics.Error("checksum-view",error);Engine.WriteReport(report,new{Success=false,Path=inputPath,Algorithm=algorithm,ManifestCreated=false,Error=error.Message});Shutdown(2); }
                return;
            }
            var checksumWindow=new ChecksumWindow([inputPath],calculateOnOpen:true);MainWindow=checksumWindow;checksumWindow.Show();return;
        }
        if(e.Args.Contains("--checksum") || e.Args.Contains("--verify-checksum"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            try
            {
                bool verify=e.Args.Contains("--verify-checksum");string action=verify?"--verify-checksum":"--checksum";int index=Array.IndexOf(e.Args,action);if(index<0||index+1>=e.Args.Length)throw new ArgumentException("缺少校验码输入文件。");
                string path=e.Args[index+1];string algorithm="SHA256",output=path+".sha256",report="";bool explicitOutput=false;
                for(int i=0;i<e.Args.Length;i++)switch(e.Args[i]){case "--algorithm":algorithm=ChecksumService.Resolve(e.Args[++i]).Id;break;case "--output":output=e.Args[++i];explicitOutput=true;break;case "--report":report=e.Args[++i];break;case "--data-dir":i++;break;}
                if(!verify&&!explicitOutput&&report.Length==0)
                { ShutdownMode=ShutdownMode.OnMainWindowClose;var checksumWindow=new ChecksumWindow([path],calculateOnOpen:true);MainWindow=checksumWindow;checksumWindow.Show();return; }
                if(verify){var result=await ChecksumService.VerifyManifestAsync(path,algorithm);if(report.Length>0)Engine.WriteReport(report,new{Success=result.Success,Algorithm=algorithm,Result=result});else MessageBox.Show(result.Success?$"全部校验通过（{result.Passed}/{result.Total}）。":string.Join(Environment.NewLine,result.Errors.Take(12)),"wushiZIP 校验码验证",MessageBoxButton.OK,result.Success?MessageBoxImage.Information:MessageBoxImage.Warning);Shutdown(result.Success?0:2);}
                else{string hash=await ChecksumService.ComputeAsync(path,algorithm);await ChecksumService.WriteManifestAsync([new(path,hash)],algorithm,output);if(report.Length>0)Engine.WriteReport(report,new{Success=true,Algorithm=algorithm,Path=path,Hash=hash,Manifest=output});else{try{Clipboard.SetText(hash);}catch{}MessageBox.Show($"{algorithm}：{hash}\n\n校验码文件：{output}\n\n校验码已尝试复制到剪贴板。","wushiZIP 校验码",MessageBoxButton.OK,MessageBoxImage.Information);}Shutdown(0);}
            }
            catch(Exception error) { ShellMenuDiagnostics.Error("checksum",error);int reportIndex=Array.IndexOf(e.Args,"--report");if(reportIndex>=0&&reportIndex+1<e.Args.Length)Engine.WriteReport(e.Args[reportIndex+1],new{Success=false,Error=error.Message});else MessageBox.Show(error.Message,"wushiZIP 校验码",MessageBoxButton.OK,MessageBoxImage.Error);Shutdown(2); }
            return;
        }
        if(e.Args.Contains("--compress-ui"))
        {
            var inputs=new List<string>();for(int i=0;i<e.Args.Length;i++){if(e.Args[i] is "--compress-ui" or "--right-click")continue;if(e.Args[i]=="--data-dir"){i++;continue;}inputs.Add(e.Args[i]);}
            var compressionWindow=new CompressionWindow(inputs);MainWindow=compressionWindow;compressionWindow.Show();return;
        }
        if(e.Args.Contains("--compress"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;string? report=null;
            try{
                var inputs=new List<string>();string output="",format="7z",method="LZMA2",password="",cover="",solid="Auto";int level=5,threads=0,dictionary=0,passwordCodePage=65001;int? quality=null;long volume=0;string encryption="AES256",filter="Auto";bool sfx=false,encryptNames=true,readPassword=false,savePassword=false;
                for(int i=0;i<e.Args.Length;i++)switch(e.Args[i]){
                    case "--compress":inputs.Add(e.Args[++i]);break;case "--output":output=e.Args[++i];break;case "--format":format=e.Args[++i];break;
                    case "--method":method=e.Args[++i];break;case "--level":level=int.Parse(e.Args[++i]);break;case "--cover":cover=e.Args[++i];break;
                    case "--password-encoding":passwordCodePage=EncodingCatalog.Resolve(e.Args[++i]);break;case "--solid":solid=e.Args[++i];break;
                    case "--volume-size":volume=ArchiveParts.ParseSize(e.Args[++i]);break;case "--sfx":sfx=true;break;case "--encryption":encryption=e.Args[++i];break;case "--no-encrypt-names":encryptNames=false;break;case "--filter":filter=e.Args[++i];break;case "--codec-level":quality=int.Parse(e.Args[++i]);break;case "--threads":threads=int.Parse(e.Args[++i]);break;case "--dictionary":dictionary=int.Parse(e.Args[++i]);break;
                    case "--password-stdin":readPassword=true;break;case "--save-password":savePassword=true;break;case "--report":report=e.Args[++i];break;case "--data-dir":i++;break;default:throw new ArgumentException("未知参数："+e.Args[i]);}
                if(readPassword)password=(await Console.In.ReadToEndAsync()).TrimEnd('\r','\n');
                var selected=CompressionEngine.Formats.SingleOrDefault(item=>item.Id.Equals(format,StringComparison.OrdinalIgnoreCase))??throw new ArgumentException("不支持的压缩格式");
                var logs=new List<ProgressUpdate>();var engine=new CompressionEngine(new ImmediateProgress(logs.Add));var result=await engine.CreateAsync(new(inputs,output,selected,password,method,level,cover,encryption,encryptNames,sfx,volume,filter,quality,threads,dictionary,passwordCodePage,solid));
                int saved=0;string? saveError=null;
                if(result.Success&&savePassword&&password.Length>0)
                {try{saved=SuccessfulPasswordLearner.Remember([new(password,passwordCodePage)],Settings.Load().ProtectPasswordBook,"压缩成功保存");}catch(Exception error){saveError=error.Message;}}
                if(report!=null)Engine.WriteReport(report,new{Result=result,Log=logs,PasswordsAdded=saved,PasswordSaveError=saveError});Shutdown(result.Success?0:2);
            }catch(Exception error){if(report!=null)Engine.WriteReport(report,new{Error=error.Message});Shutdown(3);}return;
        }
        if(e.Args.Contains("--extract"))
        {
            ShutdownMode=ShutdownMode.OnExplicitShutdown;
            string? report=null;
            try
            {
                var settings=Settings.Load();settings.DeleteOriginalAfterExtraction=false;settings.FinalFilesOnly=false;string? input=null;var passwords=new List<string>();var companions=new List<string>();string? enc=null;bool readPassword=false,readEnc=false,useBook=false;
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
                        case "--delete-original":settings.DeleteOriginalAfterExtraction=true;break;
                        case "--final-files-only":settings.FinalFilesOnly=true;break;
                        case "--companion":companions.Add(e.Args[++i]);break;
                        case "--rename-after":settings.RenameAfterExtraction=true;break;case "--rename-template":settings.RenameTemplate=e.Args[++i];break;case "--rename-time-format":settings.RenameTimeFormat=e.Args[++i];break;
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
                var log=new List<string>();var engine=new Engine(new RunOptions { Settings=settings,Passwords=passwords,PasswordEntries=entries,EncPassword=enc,CompanionInputs=companions },new ImmediateProgress(p=>log.Add(p.Message)));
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
        int compressionSnapshot=Array.IndexOf(e.Args,"--compression-snapshot");
        int renameSnapshot=Array.IndexOf(e.Args,"--rename-snapshot");if(renameSnapshot>=0&&renameSnapshot+1<e.Args.Length){var dialog=new RenameSettingsWindow(Settings.Load());MainWindow=dialog;dialog.Show();await dialog.Dispatcher.InvokeAsync(()=>dialog.UpdateLayout());SaveSnapshot(dialog,e.Args[renameSnapshot+1]);Shutdown(0);return;}
        if(compressionSnapshot>=0&&compressionSnapshot+1<e.Args.Length){var dialog=new CompressionWindow();MainWindow=dialog;dialog.Show();await dialog.Dispatcher.InvokeAsync(()=>dialog.UpdateLayout());SaveSnapshot(dialog,e.Args[compressionSnapshot+1]);Shutdown(0);return;}
        if(settingsSnapshot>=0&&settingsSnapshot+1<e.Args.Length)
        {
            var dialog=new PasswordSettingsWindow(Settings.Load(),e.Args.Contains("--encoding-tab")?1:0);MainWindow=dialog;dialog.Show();
            await dialog.Dispatcher.InvokeAsync(()=>dialog.UpdateLayout());
            SaveSnapshot(dialog,e.Args[settingsSnapshot+1]);Shutdown(0);return;
        }
        var window=new MainWindow(files,e.Args.Contains("--auto"),e.Args.Contains("--password-book"),e.Args.Contains("--source-output"));MainWindow=window;window.Show();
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
