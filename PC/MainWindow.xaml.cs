using Microsoft.Win32;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;

namespace WushiZip;

public partial class MainWindow : Window
{
    private readonly ObservableCollection<FileRow> rows = [];
    private readonly Settings settings = Settings.Load();
    private readonly List<PasswordBookEntry> passwordBook = [];
    private readonly List<JobResult> lastResults = [];
    private CancellationTokenSource? cancellation;
    private string? lastOutput;
    private bool busy;
    private readonly bool outputBesideSource;
    public MainWindow(IEnumerable<string>? input = null, bool auto = false, bool fromPasswordBook = false,bool outputBesideSource=false)
    {
        this.outputBesideSource=outputBesideSource;
        InitializeComponent(); FilesGrid.ItemsSource = rows;
        string version = typeof(MainWindow).Assembly.GetName().Version?.ToString(3) ?? "";
        VersionLabel.Text = "v" + version;
        Title = $"wushiZIP {version} · 一键解压";
        OutputBox.Text = settings.OutputDirectory; RecursiveBox.IsChecked = settings.Recursive; OpenAfterBox.IsChecked = settings.OpenAfter;
        UseBookBox.IsChecked=fromPasswordBook||settings.UsePasswordBook;
        SavePasswordsBox.IsChecked=settings.AutoSaveSuccessfulPasswords;
        DeleteOriginalBox.IsChecked=settings.DeleteOriginalAfterExtraction;FinalFilesOnlyBox.IsChecked=settings.FinalFilesOnly;
        ReloadPasswordBook();
        if(fromPasswordBook)Title=$"wushiZIP {version} · 根据密码本解压";
        AddInputs(input ?? []);
        AppendLog("支持 7-Zip ZS 的全部解压格式；隐写和 ENC 解密会自动接入后续解压。");
        AppendLog(NanaZipIntegration.BackendDescription + "；右键菜单中可直接打开文件管理器或测试压缩包。");
        if(outputBesideSource){StatusText.Text="本次右键操作将结果保存到压缩包旁。";AppendLog("本次任务已指定将结果保存到每个压缩包所在目录。");}
        if (auto && rows.Count > 0) Loaded += async (_, _) =>
        {
            if(fromPasswordBook&&!passwordBook.Any(p=>p.Enabled))
            {StatusText.Text="密码本为空或没有启用的密码，请先点击“管理密码本”添加常用密码。";AppendLog(StatusText.Text);return;}
            await RunAll();
        };
    }
    private void AppendLog(string message)
    { LogBox.AppendText($"[{DateTime.Now:HH:mm:ss}] {message}\n"); LogBox.ScrollToEnd(); }
    private void AddInputs(IEnumerable<string> inputs)
    {
        if (busy) return;
        foreach (string input in inputs)
        {
            if (Directory.Exists(input))
            {
                try { AddInputs(Directory.EnumerateFiles(input).Where(Engine.IsCandidate)); } catch (Exception e) { AppendLog(e.Message); }
                continue;
            }
            if (!File.Exists(input)) continue;
            string first=Engine.FirstVolume(input);
            if (!rows.Any(r=>r.FullPath.Equals(first,StringComparison.OrdinalIgnoreCase))) rows.Add(new FileRow { FullPath=first });
        }
        UpdateCount();
    }
    private void UpdateCount() { FileCount.Text=$"共 {rows.Count} 个文件 · 选中文件可设单独密码 · 双击结果打开 · Delete / Backspace 移除"; EmptyHint.Visibility=rows.Count==0?Visibility.Visible:Visibility.Collapsed; }
    internal static bool IsCompanionVolume(string path)
    {
        string name = Path.GetFileName(path);
        if (name.EndsWith(".enc", StringComparison.OrdinalIgnoreCase)) name = name[..^4];
        if (name.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase)) name = name[..^4];
        var match = Regex.Match(name, @"\.(\d{3,})$");
        return match.Success && !Regex.IsMatch(match.Groups[1].Value, @"^0*1$");
    }
    private void ConfigureFilePasswords(object sender,RoutedEventArgs e)
    {
        if(busy)return;var selected=FilesGrid.SelectedItems.Cast<FileRow>().ToArray();
        if(selected.Length==0){StatusText.Text="请先选中需要单独设置密码的文件；也可把文件拖到上方列表添加。";FilesGrid.AllowDrop=true;FilesGrid.Focus();return;}
        var dialog=new FilePasswordWindow(selected.Length==1?selected[0].Name:$"已选 {selected.Length} 个文件",selected[0].PasswordOptions){Owner=this};
        if(dialog.ShowDialog()==true)foreach(var row in selected){row.PasswordOptions=dialog.PasswordOptions;row.Status="等待处理";}
    }
    private void AddFiles(object sender,RoutedEventArgs e) { var dialog=new OpenFileDialog { Multiselect=true,Title="选择压缩包、隐写文件或 ENC",Filter="所有文件|*.*" }; if(dialog.ShowDialog(this)==true)AddInputs(dialog.FileNames); }
    private void AddFolder(object sender,RoutedEventArgs e) { var dialog=new OpenFolderDialog { Title="选择文件夹（添加该目录中的压缩及隐写文件）" }; if(dialog.ShowDialog(this)==true)AddInputs([dialog.FolderName]); }
    private void ClearFiles(object sender,RoutedEventArgs e) { if(!busy){ rows.Clear();UpdateCount(); } }
    private void FileKeyDown(object sender,KeyEventArgs e) { if((e.Key is Key.Delete or Key.Back)&&!busy){ foreach(var row in FilesGrid.SelectedItems.Cast<FileRow>().ToArray())rows.Remove(row);UpdateCount();e.Handled=true; } }
    private void OnDragOver(object sender,DragEventArgs e) { e.Effects=!busy&&e.Data.GetDataPresent(DataFormats.FileDrop)?DragDropEffects.Copy:DragDropEffects.None;e.Handled=true; }
    private void OnDrop(object sender,DragEventArgs e) { if(e.Data.GetData(DataFormats.FileDrop) is string[] files)AddInputs(files); }
    private void ChooseOutput(object sender,RoutedEventArgs e) { if(busy)return;var dialog=new OpenFolderDialog { Title="选择输出目录" };if(dialog.ShowDialog(this)==true)OutputBox.Text=dialog.FolderName; }
    private void ChooseParanoia(object sender,RoutedEventArgs e)
    {
        if(busy)return;
        var dialog=new OpenFolderDialog { Title="选择 Paranoia File & Text Encryption 安装目录（包含 app 和 runtime）",InitialDirectory=Directory.Exists(settings.ParanoiaDirectory)?settings.ParanoiaDirectory:"" };
        if(dialog.ShowDialog(this)!=true)return;
        if(!File.Exists(Path.Combine(dialog.FolderName,"app","pfte.jar")) || !File.Exists(Path.Combine(dialog.FolderName,"runtime","bin","java.exe"))) { MessageBox.Show(this,"此目录缺少 app\\pfte.jar 或 runtime\\bin\\java.exe，请选择完整的 Paranoia 安装目录。","ENC 组件");return; }
        settings.ParanoiaDirectory=dialog.FolderName;settings.Save();AppendLog("ENC 组件目录已设置："+dialog.FolderName);
    }
    private void ImportPasswords(object sender,RoutedEventArgs e)
    {
        OpenPasswordSettings(0);
    }
    private void OpenEncodingSettings(object sender,RoutedEventArgs e)=>OpenPasswordSettings(1);
    private void OpenPasswordSettings(int tab)
    {
        if(busy)return;
        try
        {
            var dialog=new PasswordSettingsWindow(settings,tab,Password.Password){Owner=this};
            if(dialog.ShowDialog()==true){ReloadPasswordBook();AppendLog("密码本和编码设置已保存，下次启动及右键解压会自动读取。");}
        }
        catch(Exception error){MessageBox.Show(this,error.Message,"无法打开密码本");}
    }
    private void ReloadPasswordBook()
    {
        try
        {passwordBook.Clear();passwordBook.AddRange(PasswordBookStore.Load());PasswordBookLabel.Text=$"密码本：{passwordBook.Count(p=>p.Enabled)} 条启用 · {EncodingCatalog.Name(settings.PasswordCodePage)}";}
        catch(Exception error){PasswordBookLabel.Text="密码本读取失败";AppendLog(error.Message);}
    }
    private async void StartRun(object sender,RoutedEventArgs e)=>await RunAll();
    private async Task RunAll()
    {
        if(busy)return;
        if(rows.Count==0){AddFiles(this,new());if(rows.Count==0)return;}
        settings.OutputDirectory=OutputBox.Text.Trim();settings.Recursive=RecursiveBox.IsChecked==true;settings.OpenAfter=OpenAfterBox.IsChecked==true;
        settings.UsePasswordBook=UseBookBox.IsChecked==true;
        settings.AutoSaveSuccessfulPasswords=SavePasswordsBox.IsChecked==true;
        settings.DeleteOriginalAfterExtraction=DeleteOriginalBox.IsChecked==true;settings.FinalFilesOnly=FinalFilesOnlyBox.IsChecked==true;
        try { settings.Save(); } catch(Exception e){AppendLog("设置未保存："+e.Message);}
        var passwords=new List<string>();if(Password.Password.Length>0)passwords.Add(Password.Password);passwords.Add("");
        var entries=settings.UsePasswordBook?passwordBook.Where(p=>p.Enabled).Select(p=>p.Clone()).ToArray():[];
        var inputPaths=rows.Select(row=>row.FullPath).ToArray();
        var inputPasswords=rows.Where(row=>row.PasswordOptions?.HasOverride==true).ToDictionary(row=>row.FullPath,row=>row.PasswordOptions!,StringComparer.OrdinalIgnoreCase);
        RunOptions CreateOptions()=>new() { Settings=settings,OutputBesideSource=outputBesideSource,Passwords=passwords,PasswordEntries=settings.UsePasswordBook?passwordBook.Where(p=>p.Enabled).Select(p=>p.Clone()).ToArray():[],EncPassword=EncPassword.Password.Length>0?EncPassword.Password:null,FilePasswords=inputPasswords,CompanionInputs=inputPaths };
        if(entries.Length>0)AppendLog($"正在自动尝试已保存密码本的 {entries.Length} 条启用记录；密码不会写入任务日志。");
        cancellation=new();SetBusy(true);lastResults.Clear();int done=0;
        var pending=rows.Where(r=>!r.Status.StartsWith("已完成",StringComparison.Ordinal)).ToArray();
        if(pending.Length==0)pending=rows.ToArray();
        pending=pending.OrderBy(row=>IsCompanionVolume(row.FullPath)?1:0).ToArray();
        var pairedResults=new Dictionary<string,JobResult>(StringComparer.OrdinalIgnoreCase);
        try
        {
            foreach(var row in pending)
            {
                if(cancellation.IsCancellationRequested)break;
                if(pairedResults.TryGetValue(row.FullPath,out var paired))
                {row.Output=paired.Output;row.Status=paired.Partial?"部分完成（分卷已配对）":"已完成（分卷已配对）";lastResults.Add(paired with{Input=row.FullPath,Message="分卷已与其他输入配对处理"});done++;continue;}
                row.Status="正在处理";
                var observer=new Progress<ProgressUpdate>(p=>{StatusText.Text=$"{done+1}/{pending.Length} · {p.Message}";if(p.Percent.HasValue){ProgressBar.IsIndeterminate=false;ProgressBar.Value=p.Percent.Value;}else {ProgressBar.IsIndeterminate=true;AppendLog(p.Message);}});
                var engine=new Engine(CreateOptions(),observer,cancellation.Token);
                JobResult result=await Task.Run(()=>engine.ExtractAsync(row.FullPath));
                lastResults.Add(result);row.Output=result.Output;row.Status=result.Success?(result.Partial?"部分完成":"已完成"):result.Cancelled?"已取消":"失败："+result.Message;
                if(!result.Success&&!result.Cancelled)ShellMenuDiagnostics.Error("extract",result.Message);
                else if(result.Partial)ShellMenuDiagnostics.Error("extract-partial",string.Join(" | ",result.Warnings!.Select(w=>w.Message)));
                if(result.Success)
                {
                    foreach(string source in engine.ConsumedInputs)pairedResults[source]=result;
                    if(engine.RenamedInput!=null)row.FullPath=engine.RenamedInput;
                    lastOutput=result.Output;
                    if(settings.AutoSaveSuccessfulPasswords)
                    {
                        try{int added=SuccessfulPasswordLearner.Remember(engine.PasswordsToRemember,settings.ProtectPasswordBook);if(added>0){AppendLog($"已将 {added} 个成功密码自动保存到密码本，重复密码已跳过。");ReloadPasswordBook();}}
                        catch(Exception error){AppendLog("解压成功，但密码本保存失败："+error.Message);}
                    }
                }
                done++;
            }
            string logDir=Path.Combine(AppDataPaths.DataDirectory,"logs");
            string report=Path.Combine(logDir,DateTime.Now.ToString("yyyyMMdd-HHmmss")+"-"+Guid.NewGuid().ToString("N")[..6]+".json");
            Engine.WriteReport(report,lastResults);
            int success=lastResults.Count(r=>r.Success),failed=lastResults.Count(r=>!r.Success&&!r.Cancelled);
            int partial=lastResults.Count(result=>result.Partial);
            StatusText.Text=$"处理结束：{success} 个完成（{partial} 个部分完成），{failed} 个失败"+(cancellation.IsCancellationRequested?" · 已取消":"");
            AppendLog(StatusText.Text);AppendLog("任务报告："+report);
            ProgressBar.Value=success==lastResults.Count&&lastResults.Count>0?100:0;
            if(settings.OpenAfter&&lastResults.Any(r=>r.Success))OpenFolder(lastResults.First(r=>r.Success).Output!);
        }
        catch(Exception e){ShellMenuDiagnostics.Error("extract-run",e);AppendLog(e.Message);StatusText.Text="处理停止："+e.Message;}
        finally { SetBusy(false);cancellation.Dispose();cancellation=null;passwords.Clear(); }
    }
    private void OpenCompression(object sender,RoutedEventArgs e){if(!busy)new CompressionWindow(rows.Select(row=>row.FullPath)){Owner=this}.ShowDialog();}
    private void OpenChecksum(object sender,RoutedEventArgs e)
    {
        if(busy)return;
        var selected=FilesGrid.SelectedItems.Cast<FileRow>().Select(row=>row.FullPath).ToArray();
        var inputs=selected.Length>0?selected:rows.Select(row=>row.FullPath).ToArray();
        new ChecksumWindow(inputs){Owner=this}.ShowDialog();
    }
    private void ConfigureRename(object sender,RoutedEventArgs e){if(!busy)new RenameSettingsWindow(settings){Owner=this}.ShowDialog();}
    private void SetBusy(bool value)
    {
        busy=value;CompressButton.IsEnabled=ChecksumButton.IsEnabled=FilePasswordButton.IsEnabled=!value;AddButton.IsEnabled=FolderButton.IsEnabled=ClearButton.IsEnabled=StartButton.IsEnabled=!value;
        OutputBox.IsEnabled=Password.IsEnabled=EncPassword.IsEnabled=RecursiveBox.IsEnabled=OpenAfterBox.IsEnabled=UseBookBox.IsEnabled=SavePasswordsBox.IsEnabled=!value;
        DeleteOriginalBox.IsEnabled=FinalFilesOnlyBox.IsEnabled=!value;
        CancelButton.Visibility=value?Visibility.Visible:Visibility.Collapsed;
        if(!value)ProgressBar.IsIndeterminate=false;
    }
    private void CancelRun(object sender,RoutedEventArgs e) { cancellation?.Cancel();StatusText.Text="正在取消并清理临时文件…"; }
    private void OnClosing(object? sender,CancelEventArgs e)
    { if(busy){cancellation?.Cancel();e.Cancel=true;StatusText.Text="正在取消；清理完成后可关闭窗口。";} }
    private void OpenSelected(object sender,MouseButtonEventArgs e) { if(busy)return;if(FilesGrid.SelectedItem is FileRow row&&row.Output!=null)OpenFolder(row.Output);else OpenArchiveTools(sender,new()); }
    private void OpenArchiveTools(object sender,RoutedEventArgs e) { if(busy)return;var selected=FilesGrid.SelectedItems.Cast<FileRow>().ToArray();var inputs=selected.Length>0?selected.Select(row=>row.FullPath):rows.Select(row=>row.FullPath);new ArchiveToolsWindow(inputs,selected.FirstOrDefault()?.PasswordOptions?.UnifiedPassword??Password.Password,OutputBox.Text){Owner=this}.ShowDialog(); }
    private void OpenOutput(object sender,RoutedEventArgs e) { if(lastOutput!=null)OpenFolder(lastOutput);else if(OutputBox.Text.Length>0&&Directory.Exists(OutputBox.Text))OpenFolder(OutputBox.Text); }
    private void OpenFolder(string path) { try{Process.Start(new ProcessStartInfo("explorer.exe"){ArgumentList={path},UseShellExecute=true});}catch(Exception e){AppendLog(e.Message);} }
    private void OpenHelp(object sender,RoutedEventArgs e)
    {
        string file=Path.Combine(AppContext.BaseDirectory,"使用说明.txt");
        if(File.Exists(file))Process.Start(new ProcessStartInfo(file){UseShellExecute=true});
    }
    private void ShowContextOptions(object sender,RoutedEventArgs e)
    {
        if(busy)return;
        var menu=new ContextMenu();
        var install=new MenuItem { Header="安装到当前用户右键菜单" };install.Click+=(_,_)=>SetContextMenu(true);
        var remove=new MenuItem { Header="移除 wushiZIP 右键菜单" };remove.Click+=(_,_)=>SetContextMenu(false);
        menu.Items.Add(install);menu.Items.Add(remove);menu.PlacementTarget=(Button)sender;menu.IsOpen=true;
    }
    private void SetContextMenu(bool install)
    {
        try
        {
            if(install)
            {
                ShellIntegration.Install();
                AppendLog("右键菜单已生效：右键文件 → wushiZIP，可选择解压、压缩 / 加密，以及 NanaZip 兼容文件管理器和完整性测试。");
            }else {ShellIntegration.Remove();AppendLog("已移除右键菜单。");}
        }catch(Exception error){MessageBox.Show(this,error.Message,"右键菜单");}
    }
}
