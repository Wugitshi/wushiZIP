global using System.IO;
using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Automation.Peers;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using WushiZip;

Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
string root = Path.GetFullPath(Environment.GetEnvironmentVariable("WUSHIZIP_TEST_FIXTURES") ?? Path.Combine(AppContext.BaseDirectory, "../../../../fixtures"));
Directory.CreateDirectory(root);
var results = new List<object>();
int failures = 0;
async Task Check(string name, Func<Task> test)
{
    var watch = Stopwatch.StartNew();
    try { await test(); results.Add(new { name, passed = true, seconds = watch.Elapsed.TotalSeconds }); Console.WriteLine("PASS " + name); }
    catch (Exception error) { failures++; results.Add(new { name, passed = false, error = error.ToString() }); Console.WriteLine("FAIL " + name + ": " + error.Message); }
}
void Assert(bool condition, string reason) { if (!condition) throw new Exception(reason); }
uint SlowCrc(uint crc, ReadOnlySpan<byte> data)
{
    foreach (byte value in data) { crc ^= value; for (int bit = 0; bit < 8; bit++) crc = (crc >> 1) ^ ((crc & 1) == 0 ? 0 : 0xedb88320u); }
    return crc;
}
byte[] data = new byte[128 * 1024 + 7]; new Random(42).NextBytes(data);
await Check("CRC-known-vector-and-empty", () => {
    Assert(~ZipAuthentication.UpdateCrc(uint.MaxValue, "123456789"u8) == 0xcbf43926, "CRC reference vector");
    Assert(ZipAuthentication.UpdateCrc(0x12345678, []) == 0x12345678, "Empty incremental CRC"); return Task.CompletedTask;
});
await Check("CRC-slices-and-incremental-chunks", () => {
    for (int length = 0; length < 70; length++) Assert(ZipAuthentication.UpdateCrc(0xaabbccdd, data.AsSpan(3, length)) == SlowCrc(0xaabbccdd, data.AsSpan(3, length)), "CRC slice " + length);
    uint crc = uint.MaxValue; int offset = 0; var random = new Random(5);
    while (offset < data.Length) { int size = Math.Min(random.Next(1, 2033), data.Length - offset); crc = ZipAuthentication.UpdateCrc(crc, data.AsSpan(offset, size)); offset += size; }
    Assert(crc == SlowCrc(uint.MaxValue, data), "Chunked CRC differs"); return Task.CompletedTask;
});
string Write(string name, byte[] bytes) { string path = Path.Combine(root, name); File.WriteAllBytes(path, bytes); return path; }
byte[] Wrap(byte[] zip, byte[]? trailer = null)
{
    byte[] cover = new byte[7 * 1024 * 1024 + 3]; new Random(7).NextBytes(cover);
    BinaryPrimitives.WriteUInt32BigEndian(cover, 32); "ftyp"u8.CopyTo(cover.AsSpan(4));
    return [..cover, ..zip, ..(trailer ?? new byte[17429])];
}
byte[] MakeZip(byte[] payload, string key, string? password = null, Encoding? encoding = null, bool deflate = false, ushort aesVersion = 1, bool zip64 = false, bool symlink = false, bool crypto = false)
{
    byte[] packed = payload;
    if (deflate) { using var compressed = new MemoryStream(); using (var deflater = new DeflateStream(compressed, CompressionLevel.Fastest, true)) deflater.Write(payload); packed = compressed.ToArray(); }
    ushort actualMethod = (ushort)(deflate ? 8 : 0), method = password == null || crypto ? actualMethod : (ushort)99;
    byte[] extra = password == null || crypto ? [] : [1, 0x99, 7, 0, (byte)aesVersion, 0, (byte)'A', (byte)'E', 3, (byte)actualMethod, 0];
    uint crc = ~SlowCrc(uint.MaxValue, payload);
    if (password != null && !crypto)
    {
        byte[] salt = Enumerable.Range(1, 16).Select(i => (byte)i).ToArray();
        byte[] derived = Rfc2898DeriveBytes.Pbkdf2((encoding ?? Encoding.UTF8).GetBytes(password), salt, 1000, HashAlgorithmName.SHA1, 66);
        byte[] cipher = new byte[packed.Length];
        using var aes = Aes.Create(); aes.Mode = CipherMode.ECB; aes.Padding = PaddingMode.None; aes.Key = derived[..32];
        using var transform = aes.CreateEncryptor(); byte[] counter = new byte[16], block = new byte[16];
        for (int offset = 0; offset < packed.Length; offset += 16)
        { BinaryPrimitives.WriteUInt32LittleEndian(counter, (uint)(offset / 16 + 1)); transform.TransformBlock(counter, 0, 16, block, 0); for (int index = 0; index < Math.Min(16, packed.Length - offset); index++) cipher[offset + index] = (byte)(packed[offset + index] ^ block[index]); }
        using var mac = new HMACSHA1(derived[32..64]);
        packed = [..salt, ..derived[64..66], ..cipher, ..mac.ComputeHash(cipher)[..10]];
        if (aesVersion == 2) crc = 0;
    }
    if (password != null && crypto)
    {
        uint first = 0x12345678, second = 0x23456789, third = 0x34567890;
        void Update(byte value)
        { first = SlowCrc(first, new byte[] { value }); second = unchecked((second + (byte)first) * 134775813u + 1); third = SlowCrc(third, new byte[] { (byte)(second >> 24) }); }
        foreach (byte value in (encoding ?? Encoding.UTF8).GetBytes(password)) Update(value);
        byte[] plain = [..new byte[11], (byte)(crc >> 24), ..packed];
        byte[] cipher = new byte[plain.Length];
        for (int at = 0; at < plain.Length; at++) { uint temp = (third & 0xffff) | 2; cipher[at] = (byte)(plain[at] ^ ((temp * (temp ^ 1)) >> 8)); Update(plain[at]); }
        packed = cipher;
    }
    byte[] name = Encoding.UTF8.GetBytes(key);
    using var output = new MemoryStream(); using var writer = new BinaryWriter(output, Encoding.UTF8, true);
    ushort flags = (ushort)(0x800 | (password == null ? 0 : 1));
    writer.Write(0x04034b50u); writer.Write((ushort)20); writer.Write(flags); writer.Write(method); writer.Write(0u); writer.Write(crc);
    writer.Write((uint)packed.Length); writer.Write((uint)payload.Length); writer.Write((ushort)name.Length); writer.Write((ushort)extra.Length); writer.Write(name); writer.Write(extra); writer.Write(packed);
    long central = output.Position;
    writer.Write(0x02014b50u); writer.Write((ushort)(symlink ? 0x314 : 20)); writer.Write((ushort)20); writer.Write(flags); writer.Write(method); writer.Write(0u); writer.Write(crc);
    writer.Write((uint)packed.Length); writer.Write((uint)payload.Length); writer.Write((ushort)name.Length); writer.Write((ushort)extra.Length); writer.Write((ushort)0); writer.Write((ushort)0); writer.Write((ushort)0); writer.Write(symlink ? 0xa1ff0000u : 0u); writer.Write(0u); writer.Write(name); writer.Write(extra);
    long centralSize = output.Position - central;
    if (zip64)
    {
        long wide = output.Position;
        writer.Write(0x06064b50u); writer.Write(60ul); writer.Write((ushort)45); writer.Write((ushort)45); writer.Write(0u); writer.Write(0u);
        writer.Write(1ul); writer.Write(1ul); writer.Write((ulong)centralSize); writer.Write((ulong)central); writer.Write(new byte[16]);
        writer.Write(0x07064b50u); writer.Write(0u); writer.Write((ulong)wide); writer.Write(1u);
    }
    byte[] comment = Encoding.UTF8.GetBytes("ZIP regression comment");
    writer.Write(0x06054b50u); writer.Write((ushort)0); writer.Write((ushort)0); writer.Write(zip64 ? ushort.MaxValue : (ushort)1); writer.Write(zip64 ? ushort.MaxValue : (ushort)1);
    writer.Write(zip64 ? uint.MaxValue : (uint)centralSize); writer.Write(zip64 ? uint.MaxValue : (uint)central); writer.Write((ushort)comment.Length); writer.Write(comment);
    return output.ToArray();
}
async Task ExtractAndCompare(string name, byte[] zip, string password = "", Encoding? encoding = null)
{
    string file = Write(name + ".zip", zip), destination = Path.Combine(root, name + "-" + Guid.NewGuid().ToString("N"));
    var percentages = new List<int>();
    await AesZipDecoder.ExtractAsync(file, destination, password, encoding ?? Encoding.UTF8, default, (_, percent) => percentages.Add(percent));
    Assert(File.ReadAllBytes(Path.Combine(destination, "中文文件.bin")).SequenceEqual(data), "Decoded bytes differ");
    Assert(percentages.Count >= 2 && percentages[0] == 0 && percentages[^1] == 100, "Missing progress boundaries");
    Assert(percentages.Zip(percentages.Skip(1)).All(pair => pair.First <= pair.Second), "Progress decreased");
}
foreach (bool deflate in new[] { false, true })
    await Check("plain-" + (deflate ? "deflate" : "store"), () => ExtractAndCompare("plain-" + deflate, MakeZip(data, "中文文件.bin", deflate: deflate)));
await Check("media-prefix-and-trailing-data", () => ExtractAndCompare("media-trailer", Wrap(MakeZip(data, "中文文件.bin"))));
await Check("trailer-false-EOCD-is-skipped", () => {
    byte[] fake = new byte[64]; "PK\x05\x06"u8.CopyTo(fake); BinaryPrimitives.WriteUInt16LittleEndian(fake.AsSpan(10), 1); BinaryPrimitives.WriteUInt32LittleEndian(fake.AsSpan(12), 46);
    return ExtractAndCompare("false-eocd", Wrap(MakeZip(data, "中文文件.bin"), fake));
});
await Check("ZIP64-variable-record-prefix-and-trailer", () => ExtractAndCompare("zip64", Wrap(MakeZip(data, "中文文件.bin", zip64: true))));
foreach (ushort version in new ushort[] { 1, 2 })
    foreach (bool deflate in new[] { false, true })
        await Check($"AES-AE{version}-" + (deflate ? "deflate" : "store"), () => ExtractAndCompare($"aes-{version}-{deflate}", Wrap(MakeZip(data, "中文文件.bin", "test-password", deflate: deflate, aesVersion: version)), "test-password"));
await Check("AES-GBK-password-bytes", () => ExtractAndCompare("gbk", MakeZip(data, "中文文件.bin", "中文测试密码", Encoding.GetEncoding(936)), "中文测试密码", Encoding.GetEncoding(936)));
foreach (bool deflate in new[] { false, true })
    await Check("ZipCrypto-" + (deflate ? "deflate" : "store"), () => ExtractAndCompare("crypto-" + deflate, Wrap(MakeZip(data, "中文文件.bin", "test-password", deflate: deflate, crypto: true)), "test-password"));
await Check("ZipCrypto-GBK-password-bytes", () => ExtractAndCompare("crypto-gbk", MakeZip(data, "中文文件.bin", "中文测试密码", Encoding.GetEncoding(936), crypto: true), "中文测试密码", Encoding.GetEncoding(936)));
foreach (string password in new[] { "中文密码", "日本語パスワード", "한국어암호", "Пароль", "كلمةالمرور", "café🔒e\u0301", "中文・日本語・😀" })
    await Check("Unicode-password-" + password, () => ExtractAndCompare("unicode-" + Guid.NewGuid().ToString("N"), MakeZip(data, "中文文件.bin", password), password));
await Check("Japanese-ShiftJIS-password-bytes", () => ExtractAndCompare("shiftjis", MakeZip(data, "中文文件.bin", "日本語パスワード", Encoding.GetEncoding(932)), "日本語パスワード", Encoding.GetEncoding(932)));
async Task Reject(string name, byte[] zip, string password, string? message = null, CancellationToken cancel = default)
{
    try { await AesZipDecoder.ExtractAsync(Write(name + ".zip", zip), Path.Combine(root, name + "-" + Guid.NewGuid().ToString("N")), password, Encoding.UTF8, cancel); }
    catch (IOException error) { Assert(message == null || error.Message.Contains(message), "Unexpected rejection: " + error.Message); return; }
    throw new Exception("Invalid archive was accepted");
}
await Check("AES-wrong-password", () => Reject("wrong-password", MakeZip(data, "中文文件.bin", "correct"), "wrong", "密码"));
await Check("AES-tampered-MAC", () => {
    byte[] zip = MakeZip(data, "中文文件.bin", "correct"); int central = zip.AsSpan().IndexOf("PK\x01\x02"u8); zip[central - 1] ^= 1;
    return Reject("tampered-mac", zip, "correct", "完整性");
});
await Check("AES-AE1-tampered-CRC", () => {
    byte[] zip = MakeZip(data, "中文文件.bin", "correct"); int central = zip.AsSpan().IndexOf("PK\x01\x02"u8); zip[central + 16] ^= 1;
    return Reject("tampered-crc", zip, "correct", "CRC");
});
await Check("unsafe-output-path", () => Reject("traversal", MakeZip(data, "../escape.bin"), "", "路径"));
await Check("symbolic-link-entry", () => Reject("symlink", MakeZip(data, "link.bin", symlink: true), "", "链接"));
await Check("truncated-directory", () => Reject("truncated", MakeZip(data, "中文文件.bin")[..^100], "", "目录"));
await Check("empty-ZIP-with-prefix-and-trailer", async () => {
    using var buffer = new MemoryStream(); using (var empty = new ZipArchive(buffer, ZipArchiveMode.Create, true)) { }
    string output = Path.Combine(root, "empty-" + Guid.NewGuid().ToString("N"));
    await AesZipDecoder.ExtractAsync(Write("empty.zip", Wrap(buffer.ToArray())), output, "", Encoding.UTF8, default);
    Assert(!Directory.EnumerateFileSystemEntries(output).Any(), "Empty archive created entries");
});
await Check("pre-cancelled-extraction", async () => {
    using var cancellation = new CancellationTokenSource(); cancellation.Cancel();
    try { await AesZipDecoder.ExtractAsync(Write("cancelled.zip", MakeZip(data, "中文文件.bin")), Path.Combine(root, "cancelled-output"), "", Encoding.UTF8, cancellation.Token); }
    catch (OperationCanceledException) { return; } throw new Exception("Cancellation was ignored");
});
string toolRoot = Path.Combine(AppContext.BaseDirectory, "tools", "7zip"); Directory.CreateDirectory(toolRoot);
string projectRoot = Path.GetFullPath(Environment.GetEnvironmentVariable("WUSHIZIP_PACKAGE_ROOT") ?? Path.Combine(root, "../../"));
foreach (string file in Directory.EnumerateFiles(Path.Combine(projectRoot, "tools", "7zip"), "*", SearchOption.TopDirectoryOnly)) File.Copy(file, Path.Combine(toolRoot, Path.GetFileName(file)), true);
await Check("recursive-media-ZIP-and-nested-archive", async () => {
    byte[] inner = MakeZip(data, "中文文件.bin"); byte[] outer = MakeZip(inner, "inner.zip", "test-password");
    string input = Write("nested.mp4", Wrap(outer)); var log = new List<ProgressUpdate>();
    var engine = new Engine(new RunOptions { Settings = new() { OutputDirectory = Path.Combine(root, "nested-result"), Recursive = true }, Passwords = ["test-password"] }, new ImmediateProgress(log.Add));
    var result = await engine.ExtractAsync(input);
    Assert(result.Success && result.Stages == 2, "Recursive extraction failed: " + result.Message);
    Assert(log.All(update => !update.Message.Contains("2.zip")), "Scanner fallback ran");
    Assert(Directory.EnumerateFiles(result.Output!, "中文文件.bin", SearchOption.AllDirectories).Any(file => File.ReadAllBytes(file).SequenceEqual(data)), "Nested bytes differ");
});
await Check("wrong-verifier-skips-native-extraction", async () => {
    var log = new List<ProgressUpdate>();
    var engine = new Engine(new RunOptions { Settings = new() { OutputDirectory = Path.Combine(root, "wrong-result"), Recursive = false }, Passwords = ["wrong-password"] }, new ImmediateProgress(log.Add));
    var result = await engine.ExtractAsync(Write("wrong-engine.zip", MakeZip(data, "中文文件.bin", "correct-password")));
    Assert(!result.Success && result.Message.Contains("密码"), "Wrong password was accepted");
    Assert(log.All(update => !update.Message.StartsWith("解压：")), "Native extraction repeated a rejected password");
    Assert(engine.SuccessfulPasswords.Count == 0, "Rejected password was retained");
});
await Check("cancel-cleans-workspace-and-publishes-nothing", async () => {
    string output = Path.Combine(root, "cancel-result-" + Guid.NewGuid().ToString("N"));
    using var cancellation = new CancellationTokenSource();
    var observer = new ImmediateProgress(update => { if (update.Message.StartsWith("解密并校验 ZIP：")) cancellation.Cancel(); });
    var engine = new Engine(new RunOptions { Settings = new() { OutputDirectory = output }, Passwords = ["test-password"] }, observer, cancellation.Token);
    var result = await engine.ExtractAsync(Write("cancel-engine.mp4", Wrap(MakeZip(data, "中文文件.bin", "test-password"))));
    Assert(result.Cancelled && !result.Success && result.Output == null, "Cancellation reported success");
    Assert(!Directory.EnumerateFileSystemEntries(output).Any(), "Cancellation left output or workspace");
    Assert(engine.SuccessfulPasswords.Count == 0, "Cancelled password was retained");
});
await Check("password-visibility-Unicode-editing-and-IME", () => {
    Exception? failure = null;
    var thread = new Thread(() => {
        try {
            var app = new App(); app.InitializeComponent();
            var control = new PasswordInput();
            control.Measure(new Size(400, 44)); control.Arrange(new Rect(0, 0, 400, 44)); control.UpdateLayout();
            TextBox FindEditor(DependencyObject node) {
                if (node is TextBox text) return text;
                for (int index = 0; index < VisualTreeHelper.GetChildrenCount(node); index++) {
                    try { return FindEditor(VisualTreeHelper.GetChild(node, index)); } catch (InvalidOperationException) { }
                }
                throw new InvalidOperationException("Editor missing");
            }
            var editor = FindEditor(control);
            string value = "中文 日本語 한국어 العربية русский café 😀 e\u0301";
            editor.Text = value; editor.Select(3, 3);
            Assert(!control.IsPasswordVisible && InputMethod.GetIsInputMethodEnabled(editor), "IME disabled in hidden mode");
            var peer = UIElementAutomationPeer.CreatePeerForElement(editor);
            Assert(peer.IsPassword() && peer.GetPattern(PatternInterface.Value) == null, "Hidden password exposed to value automation");
            control.TogglePasswordVisibility();
            Assert(control.Password == value && control.IsPasswordVisible && editor.SelectionStart == 3 && editor.SelectionLength == 3, "Reveal changed text or selection");
            editor.SelectedText = "かな"; string edited = editor.Text;
            control.TogglePasswordVisibility();
            Assert(control.Password == edited && !control.IsPasswordVisible && InputMethod.GetIsInputMethodEnabled(editor), "Hide changed edited password");
            editor.AppendText("中文追加"); Assert(control.Password.EndsWith("中文追加"), "Hidden Unicode editing lost input");
            control.Clear(); Assert(control.Password.Length == 0 && !control.IsPasswordVisible, "Clear retained password");

            void SavePreview(Window window, string name) {
                var visual = (FrameworkElement)window.Content; int width = (int)window.Width, height = (int)window.Height;
                visual.Measure(new Size(width, height)); visual.Arrange(new Rect(0, 0, width, height)); visual.UpdateLayout();
                var bitmap = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
                var background = new DrawingVisual(); using (var draw = background.RenderOpen()) draw.DrawRectangle(window.Background, null, new Rect(0, 0, width, height));
                bitmap.Render(background); bitmap.Render(visual); var png = new PngBitmapEncoder(); png.Frames.Add(BitmapFrame.Create(bitmap));
                using var file = File.Create(Path.Combine(root, "../" + name)); png.Save(file);
            }
            var main = new MainWindow(); ((PasswordInput)main.FindName("Password")).Password = "中文密码・日本語";
            ((PasswordInput)main.FindName("Password")).TogglePasswordVisibility();
            SavePreview(main, "密码界面.png");
            ((PasswordInput)main.FindName("Password")).TogglePasswordVisibility();
            SavePreview(main, "密码隐藏界面.png");
            var settings = new PasswordSettingsWindow(new Settings(), initialPassword: "日本語パスワード");
            ((PasswordInput)settings.FindName("EntryPassword")).TogglePasswordVisibility();
            SavePreview(settings, "密码本界面.png");
        } catch (Exception error) { failure = error; }
    });
    thread.SetApartmentState(ApartmentState.STA); thread.Start(); thread.Join(); if (failure != null) throw failure;
    return Task.CompletedTask;
});
await ExtractionRegression.Run(root,projectRoot,Check,Assert,(bytes,name,password)=>MakeZip(bytes,name,password));
string report = Path.GetFullPath(Path.Combine(root, "../回归测试报告.json"));
File.WriteAllText(report, JsonSerializer.Serialize(new { passed = results.Count - failures, total = results.Count, results }, new JsonSerializerOptions { WriteIndented = true }));
Console.WriteLine($"{results.Count - failures}/{results.Count} passed"); return failures == 0 ? 0 : 1;

sealed class ImmediateProgress(Action<ProgressUpdate> action) : IProgress<ProgressUpdate> { public void Report(ProgressUpdate value) => action(value); }
