using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Microsoft.Win32;

namespace WushiZip;
public partial class CompressionWindow : Window
{
    private readonly ObservableCollection<string> files = [];
    private CancellationTokenSource? cancellation;
    private string previousExtension = ".7z";

    public CompressionWindow(IEnumerable<string>? input = null)
    {
        InitializeComponent();
        Inputs.ItemsSource = files;
        PasswordEncoding.ItemsSource = EncodingCatalog.All;
        PasswordEncoding.SelectedValue = 65001;
        SolidSize.ItemsSource = CompressionRules.SolidChoices;
        SolidSize.SelectedIndex = 0;
        Filter.ItemsSource = CompressionCatalog.Filters;
        Filter.SelectedIndex = 0;
        Level.ItemsSource = Enumerable.Range(0, 10);
        Level.SelectedIndex = 5;
        Format.ItemsSource = CompressionEngine.Formats;
        Format.SelectedIndex = 0;
        AddInputPaths(input ?? []);
        FormatHelp.Text = NanaZipIntegration.BackendDescription;
    }

    private void AddFiles(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        var dialog = new OpenFileDialog { Multiselect = true, Title = "选择要压缩的文件" };
        if (dialog.ShowDialog(this) == true) AddInputPaths(dialog.FileNames);
    }
    private void AddFolder(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        var dialog = new OpenFolderDialog { Title = "选择要压缩的整个文件夹" };
        if (dialog.ShowDialog(this) == true) AddInputPaths([dialog.FolderName]);
    }
    private void RemoveInput(object sender, RoutedEventArgs e)
    {
        if (cancellation == null)
            foreach (string file in Inputs.SelectedItems.Cast<string>().ToArray()) files.Remove(file);
    }
    private void AddInputPaths(IEnumerable<string> paths)
    {
        if (cancellation != null) return;
        foreach (string path in paths)
            if ((File.Exists(path) || Directory.Exists(path)) && !files.Any(file => file.Equals(path, StringComparison.OrdinalIgnoreCase)))
                files.Add(path);
    }
    private void DragInputs(object sender, DragEventArgs e)
    {
        if (!e.Data.GetDataPresent(DataFormats.FileDrop)) return;
        e.Effects = cancellation == null ? DragDropEffects.Copy : DragDropEffects.None;
        e.Handled = true;
    }
    private void DropInputs(object sender, DragEventArgs e)
    {
        if (e.Data.GetData(DataFormats.FileDrop) is string[] paths) { AddInputPaths(paths); e.Handled = true; }
    }
    private void InputKeyDown(object sender, KeyEventArgs e)
    {
        if ((e.Key is Key.Delete or Key.Back) && cancellation == null) { RemoveInput(sender, new()); e.Handled = true; }
    }

    private void SetRowVisible(int row, bool visible)
    {
        foreach (UIElement child in OptionsGrid.Children)
            if (Grid.GetRow(child) == row) child.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
    }
    private void MethodChanged(object sender, SelectionChangedEventArgs e) => UpdateRanges();
    private void UpdateRanges()
    {
        if (QualityRange == null || Method.SelectedItem is not string method || Format.SelectedItem is not ArchiveFormat format) return;
        bool seven = format.Id == "7z";
        string native = CompressionRules.NativeMethod(method);
        var range = CompressionRules.QualityRange(method);
        int dictionaryMax = CompressionRules.DictionaryMaximum(method);
        SetRowVisible(2, native != "Copy" && (seven || format.Id == "upx" || (!seven && format.NativeType is not (null or "tar"))));
        SetRowVisible(6, seven && range.Max > 0);
        SetRowVisible(7, seven && native is "LZMA" or "LZMA2" or "FLZMA2");
        SetRowVisible(8, seven && native is "LZMA" or "LZMA2" or "FLZMA2" or "BZip2" or "ZSTD" or "LZ4" or "LZ5" or "LIZARD");
        SetRowVisible(9, seven && dictionaryMax > 0);
        SetRowVisible(12, seven);
        QualityRange.Text = $"{range.Min}–{range.Max}；留空默认";
        DictionaryRange.Text = $"1–{dictionaryMax}；0 默认";
        if (CodecQuality.Visibility != Visibility.Visible) CodecQuality.Clear();
        if (Dictionary.Visibility != Visibility.Visible) Dictionary.Text = "0";
        if (Threads.Visibility != Visibility.Visible) Threads.Text = "0";
        if (Filter.Visibility != Visibility.Visible) Filter.SelectedIndex = 0;
    }

    private void FormatChanged(object sender, SelectionChangedEventArgs? e)
    {
        if (Format.SelectedItem is not ArchiveFormat format) return;
        string? previous = Method.SelectedItem as string;
        IReadOnlyList<string> methods = format.Id == "7z" ? CompressionRules.SevenZipLabels : CompressionCatalog.Methods(format);
        Method.ItemsSource = methods;
        Method.SelectedItem = previous != null && methods.Contains(previous) ? previous : methods[0];
        Method.Visibility = methods.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        Encryption.ItemsSource = CompressionCatalog.Encryption(format);
        Encryption.SelectedIndex = 0;
        bool seven = format.Id == "7z";
        SetRowVisible(3, format.Password);
        SetRowVisible(4, format.Password && (seven || Encryption.Items.Count > 1));
        EncryptNames.Visibility = seven ? Visibility.Visible : Visibility.Collapsed;
        if (!seven) SelfExtract.IsChecked = false;
        SetRowVisible(5, format.Id != "upx");
        SelfExtract.Visibility = seven ? Visibility.Visible : Visibility.Collapsed;
        bool media = format.Id is "mp4" or "mp4zarchive" or "mkv" or "apate";
        SetRowVisible(10, media);
        bool passwordEncoding = format.Id is "zip" or "zipx" or "mp4" or "mp4zarchive" or "mkv" or "apate";
        SetRowVisible(11, passwordEncoding);
        if (!passwordEncoding) PasswordEncoding.SelectedValue = 65001;
        string suffix = SelfExtract.IsChecked == true ? ".exe" : format.Extension;
        if (Output.Text.EndsWith(previousExtension, StringComparison.OrdinalIgnoreCase)) Output.Text = Output.Text[..^previousExtension.Length] + suffix;
        previousExtension = suffix;
        FormatHelp.Text = format.Id switch
        {
            "mp4" => "Steganographier MP4：完整视频后追加 free 原子，ZIP 保持原字节，支持改后缀后直接解压。",
            "mp4zarchive" => "MP4 ZArchiver：ZIP 位于 ftyp 后的 free 原子，并同步调整视频 stco/co64 偏移。",
            "mkv" => "Steganographier MKV：压缩包作为 Matroska 附件，视频轨道保留。",
            "apate" => "Apate：保存被面具替换的原文件头；属于格式伪装，密码用于内层 ZIP 加密。",
            "7z" => "加密文件头需设置密码：整体保护文件名、目录结构、大小与头部校验信息；不提供单独的 hash 加密开关。可生成自解压 EXE 或普通分卷。",
            "upx" => "UPX 只压缩一个受支持的可执行文件；保留附加数据，不作为文件夹归档格式。",
            "pea" => "使用 PeaZip PEA 后端，可选择压缩与加密。HMAC 仅提供完整性认证，内容不会加密。",
            _ => format.Stream ? "先以 TAR 保存文件和目录，再使用所选流编码。" : CompressionCatalog.IsExtra(format.Id) ? "使用 PeaZip 官方独立后端；文件先打包为 TAR，保持中文文件名与目录结构。" : "只显示当前格式与编码器适用的设置。"
        };
        if (CompressionCatalog.IsExtra(format.Id) && !File.Exists(PeaZipBackends.Executable(Path.Combine(AppContext.BaseDirectory, "tools"), format.Id)))
            FormatHelp.Text += " 当前缺少此格式的独立后端组件。";
        SfxChanged(this, new());
        UpdateRanges();
    }

    private void SfxChanged(object sender, RoutedEventArgs e)
    {
        if (Output == null || Format?.SelectedItem is not ArchiveFormat format) return;
        string suffix = SelfExtract.IsChecked == true ? ".exe" : format.Extension;
        if (Output.Text.EndsWith(previousExtension, StringComparison.OrdinalIgnoreCase)) Output.Text = Output.Text[..^previousExtension.Length] + suffix;
        previousExtension = suffix;
        SplitSize.IsEnabled = SelfExtract.IsChecked != true;
        SplitSize.Visibility = SelfExtract.IsChecked == true || format.Id == "upx" ? Visibility.Collapsed : Visibility.Visible;
        foreach (UIElement child in OptionsGrid.Children)
            if (Grid.GetRow(child) == 5 && Grid.GetColumn(child) == 0) child.Visibility = SplitSize.Visibility;
        if (!SplitSize.IsEnabled) SplitSize.Clear();
    }
    private void ChooseOutput(object sender, RoutedEventArgs e)
    {
        if (Format.SelectedItem is not ArchiveFormat format) return;
        string suffix = SelfExtract.IsChecked == true ? ".exe" : format.Extension;
        var dialog = new SaveFileDialog { Title = "压缩文件保存位置", FileName = "压缩结果" + suffix, Filter = "所选格式|*" + suffix, OverwritePrompt = true };
        if (dialog.ShowDialog(this) == true) Output.Text = dialog.FileName;
    }
    private void ChooseCover(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFileDialog { Filter = "MP4 / MKV 视频|*.mp4;*.mkv" };
        if (dialog.ShowDialog(this) == true) Cover.Text = dialog.FileName;
    }

    private async void StartCompression(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        if (files.Count == 0) { AddFiles(sender, e); if (files.Count == 0) return; }
        if (Output.Text.Length == 0) { ChooseOutput(sender, e); if (Output.Text.Length == 0) return; }
        cancellation = new();
        OptionsPanel.IsEnabled = false;
        Start.IsEnabled = false;
        Cancel.Visibility = Visibility.Visible;
        Progress.Value = 0;
        Progress.IsIndeterminate = true;
        ProgressText.Text = "正在准备";
        string? lastMessage = null;
        bool success = false;
        try
        {
            var format = (ArchiveFormat)Format.SelectedItem;
            bool seven = format.Id == "7z";
            var options = new CompressionOptions(files.ToArray(), Output.Text, format, format.Password ? Password.Password : "",
                (string)Method.SelectedItem, (int)Level.SelectedItem, Cover.Visibility == Visibility.Visible ? Cover.Text : null,
                (string)Encryption.SelectedItem, seven && EncryptNames.IsChecked == true, seven && SelfExtract.IsChecked == true,
                SplitSize.Visibility == Visibility.Visible && SplitSize.IsEnabled ? ArchiveParts.ParseSize(SplitSize.Text) : 0,
                Filter.Visibility == Visibility.Visible ? (string)Filter.SelectedItem : "Auto",
                CodecQuality.Visibility == Visibility.Visible && !string.IsNullOrWhiteSpace(CodecQuality.Text) ? int.Parse(CodecQuality.Text) : null,
                Threads.Visibility == Visibility.Visible ? int.Parse(Threads.Text) : 0,
                Dictionary.Visibility == Visibility.Visible ? int.Parse(Dictionary.Text) : 0,
                PasswordEncoding.SelectedValue is int codePage ? codePage : 65001, seven ? SolidSize.Text : "Auto");
            var engine = new CompressionEngine(new Progress<ProgressUpdate>(update =>
            {
                if (lastMessage != update.Message) { Log.AppendText(update.Message + "\n"); Log.ScrollToEnd(); lastMessage = update.Message; }
                Progress.IsIndeterminate = update.Percent == null;
                if (update.Percent is int percent) Progress.Value = Math.Clamp(percent, 0, 100);
                ProgressText.Text = update.Percent is int value ? $"{update.Message} {value}%" : update.Message;
            }), cancellation.Token);
            var result = await Task.Run(() => engine.CreateAsync(options));
            success = result.Success;
            Log.AppendText(result.Message + "\n");
            if (!result.Success && !result.Cancelled) ShellMenuDiagnostics.Error("compress", result.Message);
            if (result.Success && SavePassword.IsChecked == true && options.Password.Length > 0)
            {
                try
                {
                    int added = await Task.Run(() => SuccessfulPasswordLearner.Remember([new(options.Password, options.PasswordCodePage)],
                        Settings.Load().ProtectPasswordBook, "压缩成功保存"));
                    Log.AppendText(added > 0 ? "已将压缩密码保存到密码本。\n" : "密码本中已有此密码，已跳过重复记录。\n");
                }
                catch (Exception error) { Log.AppendText("压缩成功，但密码本保存失败：" + error.Message + "\n"); }
            }
            ProgressText.Text = result.Success ? "压缩完成 · 100%" : result.Cancelled ? "已取消" : "压缩失败";
            if (!result.Success && !result.Cancelled) MessageBox.Show(this, result.Message, "压缩失败");
        }
        catch (Exception error)
        {
            ShellMenuDiagnostics.Error("compress", error);
            Log.AppendText(error.Message + "\n");
            ProgressText.Text = "压缩未完成";
            MessageBox.Show(this, error.Message, "压缩设置");
        }
        finally
        {
            OptionsPanel.IsEnabled = true;
            cancellation.Dispose();
            cancellation = null;
            Start.IsEnabled = true;
            Cancel.Visibility = Visibility.Collapsed;
            Progress.IsIndeterminate = false;
            if (success) Progress.Value = 100;
            Log.ScrollToEnd();
        }
    }
    private void CancelRun(object sender, RoutedEventArgs e) => cancellation?.Cancel();
    private void OnClosing(object? sender, CancelEventArgs e)
    {
        if (cancellation == null) return;
        cancellation.Cancel();
        e.Cancel = true;
        Log.AppendText("正在取消；清理完成后可关闭窗口。\n");
    }
}
