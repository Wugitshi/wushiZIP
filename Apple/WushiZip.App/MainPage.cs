using WushiZip.Core;

namespace WushiZip.App;

public sealed class MainPage : ContentPage
{
    private readonly List<string> inputs = new();
    private readonly List<string> results = new();
    private readonly List<Button> operationButtons = new();
    private readonly VerticalStackLayout fileList = new() { Spacing = 8 };
    private readonly Picker formatPicker = new() { Title = "压缩格式" };
    private readonly Entry outputName = new() { Text = "wushiZIP-archive", Placeholder = "压缩包名称" };
    private readonly Entry extractionPassword = new() { Placeholder = "7Z / RAR 密码（支持中文、日文等）", IsPassword = true, ClearButtonVisibility = ClearButtonVisibility.WhileEditing };
    private readonly ProgressBar progress = new() { Progress = 0 };
    private readonly Button cancelButton = MakeButton("取消任务", "#E8EAF3");
    private CancellationTokenSource? activeOperation;
    private readonly Label status = new() { Text = "可解压 ZIP、TAR、7Z、RAR 和常见压缩 TAR；可创建 ZIP、TAR、TAR.GZ、TAR.BZ2。结果可通过分享导出。" };

    public MainPage()
    {
        Title = "wushiZIP";
        BackgroundColor = Color.FromArgb("#F5F6FA");
        formatPicker.Items.Add("ZIP");
        formatPicker.Items.Add("TAR");
        formatPicker.Items.Add("TAR.GZ");
        formatPicker.Items.Add("TAR.BZ2");
        formatPicker.SelectedIndex = 0;

        var heading = new Label { Text = "wushiZIP", FontSize = 30, FontAttributes = FontAttributes.Bold, TextColor = Color.FromArgb("#202548") };
        var subtitle = new Label { Text = "Apple 端预览版 · iOS / Mac Catalyst", FontSize = 14, TextColor = Color.FromArgb("#626985") };
        var addButton = MakeButton("添加文件", "#5A66E8");
        var removeButton = MakeButton("清空列表", "#E8EAF3");
        removeButton.TextColor = Color.FromArgb("#303750");
        addButton.Clicked += async (_, _) => await AddFilesAsync();
        removeButton.Clicked += (_, _) => { inputs.Clear(); RefreshFileList(); SetStatus("文件列表已清空。"); };

        var actionRow = new HorizontalStackLayout { Spacing = 10, Children = { addButton, removeButton } };
        var extractButton = MakeButton("解压所选文件", "#313C70");
        var compressButton = MakeButton("创建压缩包", "#5A66E8");
        var shareButton = MakeButton("分享最近结果", "#E8EAF3");
        var passwordVisibilityButton = new Button { Text = "显示", FontSize = 12, Padding = new Thickness(10, 6), BackgroundColor = Color.FromArgb("#E8EAF3"), TextColor = Color.FromArgb("#303750"), CornerRadius = 8, VerticalOptions = LayoutOptions.Center };
        passwordVisibilityButton.Clicked += (_, _) =>
        {
            extractionPassword.IsPassword = !extractionPassword.IsPassword;
            passwordVisibilityButton.Text = extractionPassword.IsPassword ? "显示" : "隐藏";
        };
        var passwordRow = new Grid { ColumnSpacing = 8, ColumnDefinitions = { new ColumnDefinition(GridLength.Star), new ColumnDefinition(GridLength.Auto) } };
        passwordRow.Add(extractionPassword, 0); passwordRow.Add(passwordVisibilityButton, 1);
        shareButton.TextColor = Color.FromArgb("#303750");
        operationButtons.AddRange(new[] { addButton, removeButton, compressButton, extractButton, shareButton });
        cancelButton.TextColor = Color.FromArgb("#303750");
        cancelButton.IsVisible = false;
        cancelButton.Clicked += (_, _) => activeOperation?.Cancel();
        extractButton.Clicked += async (_, _) => await ExtractAsync();
        compressButton.Clicked += async (_, _) => await CompressAsync();
        shareButton.Clicked += async (_, _) => await ShareResultsAsync();

        var card = new VerticalStackLayout
        {
            Spacing = 14, Padding = 18, BackgroundColor = Colors.White,
            Children =
            {
                new Label { Text = "待处理文件", FontSize = 18, FontAttributes = FontAttributes.Bold, TextColor = Color.FromArgb("#262B45") },
                actionRow, fileList,
                new BoxView { HeightRequest = 1, Color = Color.FromArgb("#E9EAF1") },
                new Label { Text = "压缩设置", FontAttributes = FontAttributes.Bold, TextColor = Color.FromArgb("#262B45") },
                formatPicker, outputName, compressButton,
                new Label { Text = "解压密码（用于加密的 7Z / RAR）", FontSize = 13, TextColor = Color.FromArgb("#626985") },
                passwordRow, extractButton, progress, cancelButton, status, shareButton
            }
        };
        Content = new ScrollView
        {
            Content = new VerticalStackLayout
            {
                Padding = new Thickness(20, 28), Spacing = 8,
                Children = { heading, subtitle, new BoxView { HeightRequest = 10, Opacity = 0 }, card }
            }
        };
        RefreshFileList();
    }

    private static Button MakeButton(string text, string background) => new()
    {
        Text = text, BackgroundColor = Color.FromArgb(background), TextColor = Colors.White,
        CornerRadius = 12, Padding = new Thickness(14, 11), FontAttributes = FontAttributes.Bold
    };

    private async Task AddFilesAsync()
    {
        try
        {
            var picked = await FilePicker.Default.PickMultipleAsync(new PickOptions { PickerTitle = "选择压缩包或待压缩文件" });
            if (picked is null) return;
            string inbox = Path.Combine(FileSystem.CacheDirectory, "inbox");
            Directory.CreateDirectory(inbox);
            int added = 0;
            foreach (var file in picked)
            {
                string safeName = Path.GetFileName(file.FileName);
                string fileFolder = Path.Combine(inbox, Guid.NewGuid().ToString("N"));
                Directory.CreateDirectory(fileFolder);
                string target = Path.Combine(fileFolder, safeName);
                await using var source = await file.OpenReadAsync();
                await using var destination = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1024 * 1024, true);
                await source.CopyToAsync(destination);
                inputs.Add(target);
                added++;
            }
            RefreshFileList();
            SetStatus($"已添加 {added} 个文件。");
        }
        catch (Exception error) { SetStatus("添加文件失败：" + error.Message); }
    }

    private void RefreshFileList()
    {
        fileList.Children.Clear();
        foreach (string path in inputs.ToArray())
        {
            string captured = path;
            var row = new Grid { ColumnSpacing = 8, VerticalOptions = LayoutOptions.Center, ColumnDefinitions = { new ColumnDefinition(GridLength.Star), new ColumnDefinition(GridLength.Auto) } };
            row.Add(new Label { Text = Path.GetFileName(path), TextColor = Color.FromArgb("#414761"), LineBreakMode = LineBreakMode.MiddleTruncation, VerticalOptions = LayoutOptions.Center }, 0);
            var remove = new Button { Text = "移除", FontSize = 12, Padding = new Thickness(8, 3), BackgroundColor = Color.FromArgb("#F0F1F7"), TextColor = Color.FromArgb("#424865"), CornerRadius = 8 };
            remove.Clicked += (_, _) => { inputs.Remove(captured); RefreshFileList(); };
            row.Add(remove, 1);
            fileList.Children.Add(row);
        }
        if (inputs.Count == 0) fileList.Children.Add(new Label { Text = "还没有添加文件。", TextColor = Color.FromArgb("#8A8FA2") });
    }

    private async Task ExtractAsync()
    {
        if (inputs.Count == 0) { SetStatus("请先添加支持的压缩文件。"); return; }
        CancellationTokenSource operation = BeginOperation();
        string? extractionRoot = null;
        try
        {
            results.Clear(); progress.Progress = 0;
            extractionRoot = Path.Combine(FileSystem.AppDataDirectory, "Extracted",
                DateTime.Now.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(extractionRoot);
            for (int i = 0; i < inputs.Count; i++)
            {
                string source = inputs[i];
                string target = Path.Combine(extractionRoot, Path.GetFileNameWithoutExtension(source) + "-" + (i + 1));
                var reporter = new Progress<ArchiveProgress>(value => { progress.Progress = value.Percent / 100.0; SetStatus(value.Message); });
                results.AddRange(await ArchiveService.ExtractAsync(source, target, reporter,
                    cancellationToken: operation.Token, password: extractionPassword.Text));
            }
            if (results.Count == 0) SetStatus("解压完成，压缩包里没有可分享的普通文件。");
            else SetStatus($"解压完成：{results.Count} 个文件。点“分享最近结果”保存或打开。");
        }
        catch (OperationCanceledException)
        {
            if (extractionRoot is not null) try { if (Directory.Exists(extractionRoot)) Directory.Delete(extractionRoot, recursive: true); } catch { }
            results.Clear();
            SetStatus("解压已取消，临时结果已清理。");
        }
        catch (Exception error)
        {
            if (extractionRoot is not null) try { if (Directory.Exists(extractionRoot)) Directory.Delete(extractionRoot, recursive: true); } catch { }
            results.Clear();
            string detail = !string.IsNullOrEmpty(extractionPassword.Text)
                || error is System.Security.Cryptography.CryptographicException
                ? "（密码错误、缺失或压缩包损坏）" : string.Empty;
            SetStatus("解压失败" + detail + "：" + error.Message);
        }
        finally { EndOperation(operation); }
    }

    private async Task CompressAsync()
    {
        if (inputs.Count == 0) { SetStatus("请先添加待压缩文件。"); return; }
        CancellationTokenSource operation = BeginOperation();
        try
        {
            progress.Progress = 0;
            ArchiveKind kind = formatPicker.SelectedIndex switch { 1 => ArchiveKind.Tar, 2 => ArchiveKind.TarGzip, 3 => ArchiveKind.TarBzip2, _ => ArchiveKind.Zip };
            string ext = ArchiveService.Extension(kind);
            string name = string.IsNullOrWhiteSpace(outputName.Text) ? "wushiZIP-archive" : Path.GetFileName(outputName.Text.Trim());
            if (name.EndsWith(ext, StringComparison.OrdinalIgnoreCase)) name = name[..^ext.Length];
            string folder = Path.Combine(FileSystem.AppDataDirectory, "Archives");
            Directory.CreateDirectory(folder);
            string output = Path.Combine(folder, name + "-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ext);
            var reporter = new Progress<ArchiveProgress>(value => { progress.Progress = value.Percent / 100.0; SetStatus(value.Message); });
            string result = await ArchiveService.CreateAsync(inputs, output, kind, reporter, operation.Token);
            results.Clear(); results.Add(result);
            SetStatus("压缩完成：" + Path.GetFileName(result));
        }
        catch (OperationCanceledException) { SetStatus("压缩已取消。"); }
        catch (Exception error) { SetStatus("压缩失败：" + error.Message); }
        finally { EndOperation(operation); }
    }

    private CancellationTokenSource BeginOperation()
    {
        var operation = new CancellationTokenSource();
        activeOperation = operation;
        foreach (Button button in operationButtons) button.IsEnabled = false;
        formatPicker.IsEnabled = false;
        outputName.IsEnabled = false;
        extractionPassword.IsEnabled = false;
        cancelButton.IsVisible = true;
        cancelButton.IsEnabled = true;
        return operation;
    }

    private void EndOperation(CancellationTokenSource operation)
    {
        if (ReferenceEquals(activeOperation, operation)) activeOperation = null;
        foreach (Button button in operationButtons) button.IsEnabled = true;
        formatPicker.IsEnabled = true;
        outputName.IsEnabled = true;
        extractionPassword.IsEnabled = true;
        cancelButton.IsVisible = false;
        operation.Dispose();
    }

    private async Task ShareResultsAsync()
    {
        string[] existing = results.Where(File.Exists).ToArray();
        if (existing.Length == 0) { SetStatus("还没有可分享的结果。"); return; }
        try
        {
            await Share.Default.RequestAsync(new ShareMultipleFilesRequest
            {
                Title = "分享 wushiZIP 处理结果",
                Files = existing.Select(path => new ShareFile(path)).ToList()
            });
        }
        catch (Exception error) { SetStatus("打开分享面板失败：" + error.Message); }
    }

    private void SetStatus(string message) => MainThread.BeginInvokeOnMainThread(() => status.Text = message);
}
