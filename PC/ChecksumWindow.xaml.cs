using Microsoft.Win32;
using System.Collections.ObjectModel;
using System.Windows;
using System.Windows.Input;

namespace WushiZip;

public partial class ChecksumWindow : Window
{
    private readonly ObservableCollection<string> files = [];
    private readonly ObservableCollection<ChecksumItem> results = [];
    private CancellationTokenSource? cancellation;

    public ChecksumWindow(IEnumerable<string>? input = null, bool calculateOnOpen = false)
    {
        InitializeComponent();
        Inputs.ItemsSource = files;
        ResultsGrid.ItemsSource = results;
        Algorithm.ItemsSource = ChecksumService.Algorithms;
        Algorithm.SelectedValue = "SHA256";
        AddInputPaths(input ?? []);
        if (calculateOnOpen) Loaded += async (_, _) => await ViewResultsAsync();
    }

    private void AddFiles(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        var dialog = new OpenFileDialog { Multiselect = true, Title = "选择要计算校验码的文件" };
        if (dialog.ShowDialog(this) == true) AddInputPaths(dialog.FileNames);
    }

    private void AddFolder(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        var dialog = new OpenFolderDialog { Title = "选择文件夹" };
        if (dialog.ShowDialog(this) == true) AddInputPaths([dialog.FolderName]);
    }

    private void AddInputPaths(IEnumerable<string> paths)
    {
        bool changed = false;
        foreach (string path in paths)
        {
            if (File.Exists(path))
            {
                if (!files.Any(item => item.Equals(path, StringComparison.OrdinalIgnoreCase))) { files.Add(path); changed = true; }
                continue;
            }
            if (!Directory.Exists(path)) continue;
            try
            {
                foreach (string file in Directory.EnumerateFiles(path, "*", SearchOption.AllDirectories))
                    if (!files.Any(item => item.Equals(file, StringComparison.OrdinalIgnoreCase))) { files.Add(file); changed = true; }
            }
            catch (Exception error) { Status.Text = error.Message; }
        }
        if (changed) ClearResults();
    }

    private void RemoveInput(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        bool changed = false;
        foreach (string file in Inputs.SelectedItems.Cast<string>().ToArray()) changed |= files.Remove(file);
        if (changed) ClearResults();
    }

    private void InputKeyDown(object sender, KeyEventArgs e)
    {
        if ((e.Key is Key.Delete or Key.Back) && cancellation == null) { RemoveInput(sender, new()); e.Handled = true; }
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

    private void ViewResults(object sender, RoutedEventArgs e) => _ = ViewResultsAsync();

    private async Task ViewResultsAsync()
    {
        if (cancellation != null) return;
        string[] inputs = GetSelectedOrAllFiles();
        if (inputs.Length == 0) { Status.Text = "请先添加文件。"; return; }
        string algorithm = (string?)Algorithm.SelectedValue ?? "SHA256";
        cancellation = new();
        SetBusy(true);
        Progress.Value = 0;
        ClearResults();
        try
        {
            var progress = new Progress<(int Index, int Total, long Read, long Length, string Path)>(value =>
            {
                Progress.Value = Math.Clamp((value.Index - 1) * 100.0 / value.Total + (value.Length == 0 ? 100 : value.Read * 100.0 / value.Length / value.Total), 0, 100);
                Status.Text = $"正在计算 {value.Index}/{value.Total}：{Path.GetFileName(value.Path)}";
            });
            var token = cancellation.Token;
            var computed = await Task.Run(() => ChecksumService.ComputeManyAsync(inputs, algorithm, token, progress), token);
            foreach (ChecksumItem item in computed) results.Add(item);
            Progress.Value = 100;
            Status.Text = $"已显示 {computed.Count} 条 {algorithm} 校验码；没有生成校验码文件。";
            CopyResultsButton.IsEnabled = results.Count > 0;
        }
        catch (OperationCanceledException) { Status.Text = "已取消。"; }
        catch (Exception error) { ShellMenuDiagnostics.Error("checksum-view",error);Status.Text = error.Message; MessageBox.Show(this, error.Message, "查看校验码失败", MessageBoxButton.OK, MessageBoxImage.Error); }
        finally { cancellation.Dispose(); cancellation = null; SetBusy(false); }
    }

    private void CopyResults(object sender, RoutedEventArgs e)
    {
        if (results.Count == 0) return;
        try
        {
            Clipboard.SetText(string.Join(Environment.NewLine, results.Select(item => $"{item.Hash}  *{item.Path}")));
            Status.Text = $"已复制 {results.Count} 条校验码。";
        }
        catch (Exception error) { Status.Text = "无法访问剪贴板：" + error.Message; }
    }

    private void AlgorithmChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (results.Count > 0)
        {
            ClearResults();
            Status.Text = "算法已更改，点击“仅查看结果”重新计算。";
        }
    }

    private async void Generate(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        string[] inputs = GetSelectedOrAllFiles();
        if (inputs.Length == 0) { Status.Text = "请先添加文件。"; return; }
        string algorithm = (string?)Algorithm.SelectedValue ?? "SHA256";
        string suffix = "." + algorithm.ToLowerInvariant();
        var dialog = new SaveFileDialog { Title = "保存校验码清单", FileName = inputs.Length == 1 ? Path.GetFileName(inputs[0]) + suffix : "checksums" + suffix, Filter = "校验码文件|*" + suffix + ";*.txt|所有文件|*.*" };
        if (dialog.ShowDialog(this) != true) return;
        if (inputs.Any(path => Path.GetFullPath(path).Equals(Path.GetFullPath(dialog.FileName), StringComparison.OrdinalIgnoreCase))) { Status.Text = "校验码清单不能覆盖输入文件。"; return; }
        cancellation = new();
        SetBusy(true);
        ClearResults();
        Progress.Value = 0;
        try
        {
            var progress = new Progress<(int Index, int Total, long Read, long Length, string Path)>(value =>
            {
                Progress.Value = Math.Clamp((value.Index - 1) * 100.0 / value.Total + (value.Length == 0 ? 100 : value.Read * 100.0 / value.Length / value.Total), 0, 100);
                Status.Text = $"正在计算 {value.Index}/{value.Total}：{Path.GetFileName(value.Path)}";
            });
            var token = cancellation.Token;
            var computed = await Task.Run(() => ChecksumService.ComputeManyAsync(inputs, algorithm, token, progress), token);
            await Task.Run(() => ChecksumService.WriteManifestAsync(computed, algorithm, dialog.FileName, token), token);
            foreach (ChecksumItem item in computed) results.Add(item);
            Progress.Value = 100;
            Status.Text = $"已生成 {computed.Count} 条 {algorithm} 校验码：{dialog.FileName}";
            CopyResultsButton.IsEnabled = results.Count > 0;
            try { Clipboard.SetText(string.Join(Environment.NewLine, computed.Select(item => $"{item.Hash}  *{item.Path}"))); } catch { }
        }
        catch (OperationCanceledException) { Status.Text = "已取消。"; }
        catch (Exception error) { Status.Text = error.Message; MessageBox.Show(this, error.Message, "生成校验码失败", MessageBoxButton.OK, MessageBoxImage.Error); }
        finally { cancellation.Dispose(); cancellation = null; SetBusy(false); }
    }

    private async void VerifyManifest(object sender, RoutedEventArgs e)
    {
        if (cancellation != null) return;
        var dialog = new OpenFileDialog { Title = "选择校验码文件", Filter = "校验码文件|*.txt;*.sha*;*.md*;*.blake*;*.xxh*;*.crc*;*.adler*;*.shake*;*.tiger*;*.tth;*.ed2k;*.aich;*.btih;*.gost*;*.sm3;*.edonr*|所有文件|*.*" };
        if (dialog.ShowDialog(this) != true) return;
        string algorithm = (string?)Algorithm.SelectedValue ?? "SHA256";
        cancellation = new();
        SetBusy(true);
        try
        {
            var progress = new Progress<(int Index, int Total, string Path)>(value => { Progress.Value = value.Total == 0 ? 100 : value.Index * 100.0 / value.Total; Status.Text = $"正在校验 {value.Index}/{value.Total}：{Path.GetFileName(value.Path)}"; });
            var token = cancellation.Token;
            var result = await Task.Run(() => ChecksumService.VerifyManifestAsync(dialog.FileName, algorithm, token, progress), token);
            Progress.Value = 100;
            Status.Text = result.Success ? $"校验通过：{result.Passed}/{result.Total}" : $"校验失败：{result.Passed}/{result.Total}";
            MessageBox.Show(this, result.Success ? $"全部校验通过（{result.Passed} 个文件）。" : string.Join(Environment.NewLine, result.Errors.Take(12)), "校验码验证", MessageBoxButton.OK, result.Success ? MessageBoxImage.Information : MessageBoxImage.Warning);
        }
        catch (OperationCanceledException) { Status.Text = "已取消。"; }
        catch (Exception error) { Status.Text = error.Message; MessageBox.Show(this, error.Message, "校验码验证失败", MessageBoxButton.OK, MessageBoxImage.Error); }
        finally { cancellation.Dispose(); cancellation = null; SetBusy(false); }
    }

    private string[] GetSelectedOrAllFiles()
    {
        string[] selected = Inputs.SelectedItems.Cast<string>().ToArray();
        return selected.Length == 0 ? files.ToArray() : selected;
    }

    private void ClearResults()
    {
        results.Clear();
        CopyResultsButton.IsEnabled = false;
    }

    private void SetBusy(bool busy)
    {
        InputToolbar.IsEnabled = Inputs.IsEnabled = Algorithm.IsEnabled = !busy;
        ViewButton.IsEnabled = GenerateButton.IsEnabled = !busy;
        CopyResultsButton.IsEnabled = !busy && results.Count > 0;
        Cancel.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
    }

    private void CancelRun(object sender, RoutedEventArgs e) => cancellation?.Cancel();

    private void OnClosing(object? sender, System.ComponentModel.CancelEventArgs e)
    {
        if (cancellation != null) { cancellation.Cancel(); e.Cancel = true; }
    }
}
