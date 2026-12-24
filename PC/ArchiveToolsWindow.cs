using Microsoft.Win32;
using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;

namespace WushiZip;

public sealed class ArchiveToolsWindow : Window
{
    private readonly TextBox source = new(), destination = new(), filter = new(), detail = new() { IsReadOnly = true, TextWrapping = TextWrapping.Wrap, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Height = 115 };
    private readonly PasswordInput secret = new();
    private readonly ComboBox mode = new() { ItemsSource = new[] { "保留原包，可暂停后继续", "边解压边回收空间（会消耗原包）", "损坏 ZIP 恢复（保留原包）", "跳过损坏条目（保留原包）" }, SelectedIndex = 0 };
    private readonly DataGrid files = new() { AutoGenerateColumns = false, IsReadOnly = true, CanUserAddRows = false, SelectionMode = DataGridSelectionMode.Extended };
    private readonly TextBlock location = new() { Text = "/", TextWrapping = TextWrapping.Wrap };
    private readonly List<Button> actions = [];
    private readonly Button pause = new() { Content = "暂停任务", IsEnabled = false };
    private readonly ProgressBar progress = new() { Height = 5 };
    private IReadOnlyList<ArchiveItem> entries = [];
    private string folder = "";
    private CancellationTokenSource? cancellation;
    private readonly string sevenZip = Path.Combine(AppContext.BaseDirectory, "tools", "7zip", "7z.exe");
    public ArchiveToolsWindow(IEnumerable<string> inputs, string password, string output)
    {
        Title = "归档浏览 · 空间回收 · 恢复与续解压"; Width = 940; Height = 770; MinWidth = 760; MinHeight = 620; WindowStartupLocation = WindowStartupLocation.CenterOwner; Background = System.Windows.Media.Brushes.WhiteSmoke;
        source.Text = inputs.FirstOrDefault() ?? ""; destination.Text = output; secret.Password = password;
        var root = new Grid { Margin = new Thickness(18) }; Content = root;
        foreach (var height in new[] { GridLength.Auto, GridLength.Auto, GridLength.Auto, GridLength.Auto, GridLength.Auto, new GridLength(1, GridUnitType.Star), GridLength.Auto, GridLength.Auto }) root.RowDefinitions.Add(new() { Height = height });
        void Row(UIElement view, int row) { Grid.SetRow(view, row); root.Children.Add(view); }
        var inputRow = new DockPanel(); var choose = Action("选择归档", () => { var dialog = new OpenFileDialog { Filter = "所有文件|*.*" }; if (dialog.ShowDialog(this) == true) { source.Text = dialog.FileName; entries = []; folder = ""; Refresh(); } return Task.CompletedTask; }); DockPanel.SetDock(choose, Dock.Right); inputRow.Children.Add(choose); inputRow.Children.Add(source); Row(inputRow, 0);
        var outputRow = new DockPanel { Margin = new Thickness(0, 8, 0, 0) }; var chooseOutput = Action("选择输出位置", () => { var dialog = new OpenFolderDialog(); if (dialog.ShowDialog(this) == true) destination.Text = dialog.FolderName; return Task.CompletedTask; }); DockPanel.SetDock(chooseOutput, Dock.Right); outputRow.Children.Add(chooseOutput); outputRow.Children.Add(destination); destination.ToolTip = "输出文件夹；留空时在归档旁新建，暂停后应使用原位置继续"; Row(outputRow, 1);
        var settings = new Grid { Margin = new Thickness(0, 8, 0, 0) }; settings.ColumnDefinitions.Add(new() { Width = new GridLength(1, GridUnitType.Star) }); settings.ColumnDefinitions.Add(new() { Width = new GridLength(1, GridUnitType.Star) }); settings.Children.Add(secret); Grid.SetColumn(mode, 1); settings.Children.Add(mode); Row(settings, 2); secret.ToolTip = "仅使用此处输入的已知密码，不自动尝试密码本；密码不写入恢复记录";
        var commands = new WrapPanel { Margin = new Thickness(0, 8, 0, 8) }; commands.Children.Add(Action("读取归档目录", Load)); commands.Children.Add(Action("提取所选", () => ExtractSelected(false))); commands.Children.Add(Action("打开所选文件", () => ExtractSelected(true))); commands.Children.Add(Action("开始 / 继续解压", Run)); commands.Children.Add(Action("恢复剩余压缩包", Restore)); commands.Children.Add(Action("未完成任务", Pending)); commands.Children.Add(pause); pause.Click += (_, _) => cancellation?.Cancel(); Row(commands, 3);
        var navigation = new DockPanel { Margin = new Thickness(0, 0, 0, 8) }; var up = Action("上级", () => { int at = folder.TrimEnd('/').LastIndexOf('/'); folder = at < 0 ? "" : folder[..(at + 1)]; Refresh(); return Task.CompletedTask; }); DockPanel.SetDock(up, Dock.Left); navigation.Children.Add(up); filter.Width = 220; filter.ToolTip = "输入文件名过滤当前目录；双击文件夹进入"; filter.TextChanged += (_, _) => Refresh(); DockPanel.SetDock(filter, Dock.Right); navigation.Children.Add(filter); navigation.Children.Add(location); Row(navigation, 4);
        files.Columns.Add(new DataGridTextColumn { Header = "名称", Binding = new System.Windows.Data.Binding("Name"), Width = new DataGridLength(1, DataGridLengthUnitType.Star) }); files.Columns.Add(new DataGridTextColumn { Header = "类型", Binding = new System.Windows.Data.Binding("Kind"), Width = 130 }); files.Columns.Add(new DataGridTextColumn { Header = "大小", Binding = new System.Windows.Data.Binding("DisplaySize"), Width = 120 });
        files.MouseDoubleClick += async (_, _) => { if (cancellation != null || files.SelectedItem is not ArchiveItem item) return; if (item.Directory) { folder = item.Path.TrimEnd('/') + "/"; filter.Clear(); Refresh(); } else await Guard(() => ExtractSelected(true)); }; Row(files, 5); Row(progress, 6); Row(detail, 7);
        detail.Text = "浏览只读取目录；打开文件时只提取所选项。空间回收模式默认关闭，会逐步消耗原包。请保留 .hatchzip 进度文件；暂停或意外退出后可继续。损坏恢复只能保住仍可读取的数据。";
        source.TextChanged += (_, _) => { entries = []; folder = ""; Refresh(); };
        Closing += (_, e) => { if (cancellation != null) { cancellation.Cancel(); e.Cancel = true; detail.Text = "正在暂停并保留恢复记录，请等待任务停止。"; } };
    }
    private Button Action(string text, Func<Task> action) { var button = new Button { Content = text, Margin = new Thickness(0, 0, 6, 0), Padding = new Thickness(9, 5, 9, 5) }; button.Click += async (_, _) => await Guard(action); actions.Add(button); return button; }
    private async Task Guard(Func<Task> action) { try { await action(); } catch (OperationCanceledException) { detail.Text = "已暂停。续解压任务和进度文件已保留，请在“未完成任务”选择原任务继续。"; } catch (Exception error) { detail.Text = error.Message; } }
    private async Task Busy(Func<CancellationToken, Task> action) { if (cancellation != null) return; cancellation = new(); foreach (var button in actions) button.IsEnabled = false; source.IsEnabled = destination.IsEnabled = mode.IsEnabled = secret.IsEnabled = false; pause.IsEnabled = true; progress.IsIndeterminate = true; try { await action(cancellation.Token); } finally { cancellation.Dispose(); cancellation = null; foreach (var button in actions) button.IsEnabled = true; source.IsEnabled = destination.IsEnabled = mode.IsEnabled = secret.IsEnabled = true; pause.IsEnabled = false; progress.IsIndeterminate = false; } }
    private string Input() { string path = Path.GetFullPath(source.Text); if (!File.Exists(path)) throw new IOException("请选择存在的压缩包"); return path; }
    private async Task Load() { string input = Input(), password = secret.Password; await Busy(async cancel => { entries = await ArchiveCatalog.ListAsync(sevenZip, input, password, cancel); folder = ""; Refresh(); detail.Text = $"目录已读取：{entries.Count} 个条目。没有完整解压到磁盘。"; }); }
    private void Refresh()
    {
        var rows = new Dictionary<string, ArchiveItem>(StringComparer.Ordinal);
        foreach (var entry in entries) { if (!entry.Path.StartsWith(folder, StringComparison.Ordinal)) continue; string tail = entry.Path[folder.Length..]; if (tail.Length == 0) continue; int slash = tail.IndexOf('/'); var row = slash < 0 ? entry : new ArchiveItem(folder + tail[..slash], true, 0, false); rows.TryAdd(row.Path, row); }
        files.ItemsSource = rows.Values.Where(item => item.Name.Contains(filter.Text, StringComparison.OrdinalIgnoreCase)).OrderBy(item => !item.Directory).ThenBy(item => item.Name, StringComparer.CurrentCultureIgnoreCase).ToArray(); location.Text = "/" + folder;
    }
    private async Task ExtractSelected(bool open)
    {
        var selected = files.SelectedItems.Cast<ArchiveItem>().ToArray(); if (selected.Length == 0) throw new IOException("请选择归档内的条目");
        if (open && (selected.Length != 1 || selected[0].Directory)) throw new IOException("请选择一个普通文件；文件夹请用“提取所选”");
        if (selected.Any(item => item.Link)) throw new IOException("不打开归档内的链接");
        if (open && !".txt .md .json .xml .csv .log .pdf .png .jpg .jpeg .gif .bmp .webp .mp3 .mp4 .mkv .wav .flac .ogg .mov".Split(' ').Contains(Path.GetExtension(selected[0].Path).ToLowerInvariant())) throw new IOException("此文件类型请先“提取所选”，再从系统文件管理器打开。");
        if (open && selected[0].Size > 512L * 1024 * 1024 && MessageBox.Show(this, "此文件大于 512 MiB，打开会临时占用对应空间。继续？", "按需打开", MessageBoxButton.YesNo) != MessageBoxResult.Yes) return;
        string parent;
        if (open) { parent = ArchivePreviewCache.Prepare(); }
        else { var dialog = new OpenFolderDialog { Title = "选择提取位置" }; if (dialog.ShowDialog(this) != true) return; parent = dialog.FolderName; }
        string input = Input(), password = secret.Password;
        await Busy(async cancel => { string output = await ArchiveCatalog.ExtractSelectionAsync(sevenZip, input, selected, password, parent, cancel); detail.Text = "所选内容已提取：" + output; string path = open ? Path.Combine(output, selected[0].Path.Replace('/', Path.DirectorySeparatorChar)) : output; Process.Start(new ProcessStartInfo(path) { UseShellExecute = true }); });
    }
    private ResumableArchive Session(bool allowMissing = false)
    {
        string input = allowMissing ? Path.GetFullPath(source.Text) : Input(); var pending = HatchZipService.Pending().FirstOrDefault(item => item.Input.Equals(input, StringComparison.OrdinalIgnoreCase));
        if (pending != null) { destination.Text = pending.Output; return pending; }
        string output = string.IsNullOrWhiteSpace(destination.Text) ? Path.Combine(Path.GetDirectoryName(input)!, Path.GetFileNameWithoutExtension(input) + "_续解压") : Path.GetFullPath(destination.Text);
        destination.Text = output; return new(input, output, mode.SelectedIndex == 1, mode.SelectedIndex == 3);
    }
    private async Task Run()
    {
        bool salvage = mode.SelectedIndex == 2; var session = Session(); string password = secret.Password;
        if (session.Reclaim && MessageBox.Show(this, "此模式会在解压过程中永久回收原包及分卷的数据。完成后只保留解压文件。中断时务必保留 .hatchzip 进度文件，可继续或恢复剩余压缩包。确认对这份文件启用？", "空间回收：请确认", MessageBoxButton.YesNo, MessageBoxImage.Warning) != MessageBoxResult.Yes) return;
        await Busy(async cancel => {
            if (!salvage) { var plan = await HatchZipService.CheckAsync(session, password, cancel); detail.Text = plan.Output + "\n" + plan.Error; if (plan.Code != 0) throw new IOException(detail.Text); }
            var result = await HatchZipService.RunAsync(session, password, salvage, null, cancel); detail.Text = (result.Code == 0 ? "已完成。" : result.Code == 6 ? "部分恢复；未恢复条目详见输出目录中的报告。" : "尚未完成，进度已保留。") + "\n" + result.Output + "\n" + result.Error;
        });
    }
    private async Task Restore() { var session = Session(true); string password = secret.Password; if (MessageBox.Show(this, "终止这项续解压，并把尚未取出的内容恢复成标准压缩包？已取出的文件保留。此操作不能找回已损坏的数据。", "恢复剩余归档", MessageBoxButton.YesNo) != MessageBoxResult.Yes) return; await Busy(async cancel => { var result = await HatchZipService.RestoreAsync(session, password, cancel); detail.Text = result.Output + "\n" + result.Error; }); }
    private Task Pending() { var pending = HatchZipService.Pending(); if (pending.Count == 0) { detail.Text = "没有未完成的续解压任务。"; return Task.CompletedTask; } var menu = new ContextMenu(); foreach (var item in pending) { var row = new MenuItem { Header = item.Input }; row.Click += (_, _) => { source.Text = item.Input; destination.Text = item.Output; mode.SelectedIndex = item.Reclaim ? 1 : item.SkipDamaged ? 3 : 0; }; menu.Items.Add(row); } menu.PlacementTarget = this; menu.IsOpen = true; return Task.CompletedTask; }
}
