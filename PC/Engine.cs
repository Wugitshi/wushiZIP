using System.Buffers.Binary;
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using SharpCompress.Readers;
using SharpCompress.Common;
using System.Runtime.InteropServices;

namespace WushiZip;

public sealed class Engine
{
    private readonly RunOptions options;
    private readonly IProgress<ProgressUpdate>? progress;
    private readonly CancellationToken cancel;
    private readonly string tools = Path.Combine(AppContext.BaseDirectory, "tools");
    private int stages;
    private int expanded;
    private string workspace = "";
    private readonly HashSet<string> processed = new(StringComparer.OrdinalIgnoreCase);
    private readonly List<VerifiedPassword> verifiedPasswords=[];
    public IReadOnlyList<VerifiedPassword> SuccessfulPasswords => verifiedPasswords;
    private void Verified(string password,int codePage=0)
    {
        if(password.Length==0)return;
        int index=verifiedPasswords.FindIndex(p=>p.Password==password);
        if(index<0)verifiedPasswords.Add(new(password,codePage));
        else if(verifiedPasswords[index].CodePage==0&&codePage>0)verifiedPasswords[index]=new(password,codePage);
    }
    private static readonly HashSet<string> Archives = new("7z zip zipx rar tar gz gzip bz2 bzip2 xz txz tgz tbz tbz2 zst zstd tzst tzstd br brotli tbr lz4 tlz4 lz5 tlz5 liz tliz lz lzip tlz lzma lzma86 z taz cab iso img wim swm esd arj lzh lha deb rpm xar cpio chm dmg squashfs qcow qcow2 vhd vhdx vmdk vdi enc exe nsis 001".Split(' '), StringComparer.OrdinalIgnoreCase);
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true, Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping };
    public Engine(RunOptions options, IProgress<ProgressUpdate>? progress = null, CancellationToken cancel = default)
    { this.options = options; this.progress = progress; this.cancel = cancel; }
    private void Log(string message, int? percent = null) => progress?.Report(new(message, percent));
    private static string Extension(string file) => Path.GetExtension(file).TrimStart('.').ToLowerInvariant();
    public static string Describe(string file)
    {
        if (IsEnc(file)) return "ENC 加密文件";
        string ext = Extension(file);
        if (ext is "mp4" or "m4v" or "mov") return "MP4 隐写候选";
        if (ext is "mkv" or "webm") return "MKV 隐写候选";
        return ext.Length == 0 ? "自动识别" : ext.ToUpperInvariant();
    }
    private static byte[] Head(string file, int count = 16)
    {
        try { using var stream = File.OpenRead(file); byte[] bytes = new byte[Math.Min(count, stream.Length)]; stream.ReadExactly(bytes); return bytes; }
        catch { return []; }
    }
    public static bool IsEnc(string file) { var h = Head(file, 8); return h.Length == 8 && h[0] == 'S' && h[1] == 'S' && h[2] == 'E'; }
    private static bool IsMp4(string file) { var h = Head(file); return h.Length >= 8 && h.AsSpan(4, 4).SequenceEqual("ftyp"u8); }
    private static bool IsMkv(string file) { var h = Head(file, 4); return h.AsSpan().SequenceEqual(new byte[] { 0x1a, 0x45, 0xdf, 0xa3 }); }
    private static bool HasArchiveSignature(string file)
    {
        var h = Head(file);
        byte[][] signatures = ["PK\u0003\u0004"u8.ToArray(), "PK\u0005\u0006"u8.ToArray(), [0x37,0x7a,0xbc,0xaf,0x27,0x1c], "Rar!"u8.ToArray(), [0x1f,0x8b], "BZh"u8.ToArray(), [0xfd,0x37,0x7a,0x58,0x5a,0x00], [0x28,0xb5,0x2f,0xfd], [0x04,0x22,0x4d,0x18], [0x05,0x22,0x4d,0x18], [0x06,0x22,0x4d,0x18], "MSCF"u8.ToArray()];
        return signatures.Any(s => h.Length >= s.Length && h.AsSpan(0, s.Length).SequenceEqual(s));
    }
    public static bool IsCandidate(string file)
    {
        var ext = Extension(file);
        if (ext is "docx" or "xlsx" or "pptx" or "odt" or "ods" or "epub" or "jar" or "apk" or "exe") return false;
        return Archives.Contains(ext) || IsEnc(file) || IsMp4(file) || IsMkv(file) || HasArchiveSignature(file);
    }
    public static string FirstVolume(string input)
    {
        string file = Path.GetFullPath(input), name = Path.GetFileName(file), dir = Path.GetDirectoryName(file)!;
        if(name.EndsWith(".mp4",StringComparison.OrdinalIgnoreCase))
        {
            string originalName=Path.GetFileNameWithoutExtension(name);
            var disguisedNumeric=Regex.Match(originalName,@"^(.*)\.(\d{3})$");
            if(disguisedNumeric.Success&&disguisedNumeric.Groups[2].Value!="001")
            {string first=Path.Combine(dir,disguisedNumeric.Groups[1].Value+".001.mp4");if(File.Exists(first))return first;}
            var disguisedRar=Regex.Match(originalName,@"^(.*\.part)(\d+)(\.rar)$",RegexOptions.IgnoreCase);
            if(disguisedRar.Success)
            {string first=Path.Combine(dir,disguisedRar.Groups[1].Value+"1".PadLeft(disguisedRar.Groups[2].Length,'0')+disguisedRar.Groups[3].Value+".mp4");if(File.Exists(first))return first;}
        }
        var numeric = Regex.Match(name, @"^(.*)\.(\d{3})$", RegexOptions.IgnoreCase);
        if (numeric.Success && numeric.Groups[2].Value != "001" && File.Exists(Path.Combine(dir, numeric.Groups[1].Value + ".001"))) return Path.Combine(dir, numeric.Groups[1].Value + ".001");
        var rar = Regex.Match(name, @"^(.*\.part)(\d+)(\.rar)$", RegexOptions.IgnoreCase);
        if (rar.Success) { string first = Path.Combine(dir, rar.Groups[1].Value + "1".PadLeft(rar.Groups[2].Length, '0') + rar.Groups[3].Value); if (File.Exists(first)) return first; }
        if (Regex.IsMatch(name, @"\.(z\d\d|r\d\d)$", RegexOptions.IgnoreCase))
        { string first = Path.ChangeExtension(file, name[^3..].StartsWith('z') ? ".zip" : ".rar"); if (File.Exists(first)) return first; }
        return file;
    }
    public async Task<JobResult> ExtractAsync(string input)
    {
        input = FirstVolume(input); stages = 0; expanded = 0; processed.Clear();verifiedPasswords.Clear();
        string? destination = null;
        try
        {
            cancel.ThrowIfCancellationRequested();
            if (!File.Exists(input)) throw new IOException("输入文件不存在。");
            if (!File.Exists(Path.Combine(tools, "7zip", "7z.exe"))) throw new IOException("7-Zip ZS 组件缺失，请保留软件目录中的 tools 文件夹。");
            string parent = string.IsNullOrWhiteSpace(options.Settings.OutputDirectory) ? Path.GetDirectoryName(input)! : Path.GetFullPath(options.Settings.OutputDirectory);
            Directory.CreateDirectory(parent);
            workspace = Path.Combine(parent, ".wushizip-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(workspace);
            string output = Path.Combine(workspace, "result"); Directory.CreateDirectory(output);
            Log("正在识别：" + Path.GetFileName(input), 0);
            await ExtractLayer(input, output, true);
            if (options.Settings.Recursive) await ExpandNested(output, 1);
            cancel.ThrowIfCancellationRequested();
            string stem = SafeStem(input);
            string candidate = UniqueDirectory(parent, stem + "_解压");
            Directory.Move(output, candidate);
            destination = candidate;
            Log("完成：" + destination, 100);
            return new(input, true, destination, "处理完成", stages);
        }
        catch (OperationCanceledException) { verifiedPasswords.Clear();Log("已取消：" + Path.GetFileName(input)); return new(input, false, null, "已取消", stages, true); }
        catch (Exception error) { verifiedPasswords.Clear();Log("失败：" + error.Message); return new(input, false, destination, error.Message, stages); }
        finally
        {
            if (workspace.Length != 0 && Directory.Exists(workspace))
                try { Directory.Delete(workspace, true); } catch { Log("临时目录无法清理：" + workspace); }
            workspace = "";
        }
    }
    private static string SafeStem(string file)
    {
        string name = Path.GetFileNameWithoutExtension(file);
        foreach (char c in Path.GetInvalidFileNameChars()) name = name.Replace(c, '_');
        name = name.Trim().TrimEnd('.');
        return name.Length == 0 ? "解压结果" : name.Length > 100 ? name[..100] : name;
    }
    private static string UniqueDirectory(string parent, string name)
    {
        string candidate = Path.Combine(parent, name); int n = 2;
        while (Directory.Exists(candidate) || File.Exists(candidate)) candidate = Path.Combine(parent, name + " (" + n++ + ")");
        return candidate;
    }
    private string TempDirectory(string label)
    { string dir = Path.Combine(workspace, label + "-" + Guid.NewGuid().ToString("N")); Directory.CreateDirectory(dir); return dir; }
    private IReadOnlyList<string> Passwords(bool enc = false)
    {
        var p = new List<string>();
        if (enc && options.EncPassword != null) p.Add(options.EncPassword);
        p.AddRange(options.Passwords);
        p.AddRange(options.PasswordEntries.Where(e=>e.Enabled).Select(e=>e.Password));
        p.Add("");
        return p.Distinct(StringComparer.Ordinal).ToArray();
    }
    private IReadOnlyList<Encoding> ZipEncodings(string password)
    {
        var encodings=new List<Encoding>();
        if(options.Passwords.Contains(password,StringComparer.Ordinal) || password.Length==0)
            encodings.AddRange(EncodingCatalog.ForPassword(options.Settings));
        foreach(var entry in options.PasswordEntries.Where(e=>e.Enabled&&e.Password==password))
            encodings.AddRange(EncodingCatalog.ForPassword(options.Settings,entry.CodePage));
        if(encodings.Count==0)encodings.AddRange(EncodingCatalog.ForPassword(options.Settings));
        var bytes=new HashSet<string>(StringComparer.Ordinal);
        return encodings.Where(encoding=>
        {
            try{return bytes.Add(Convert.ToBase64String(encoding.GetBytes(password)));}
            catch(EncoderFallbackException){return false;}
        }).ToArray();
    }
    private static bool LooksLikeZip(string file,string? type)
    {
        if(type=="zip")return true;
        var head=Head(file,2);if(head.AsSpan().SequenceEqual("PK"u8))return true;
        try
        {
            using var input=File.OpenRead(file);
            _ = ZipDirectory.Read(input);
            return true;
        }
        catch(IOException){}
        return false;
    }
    [DllImport("kernel32.dll")]private static extern uint GetACP();
    private static bool MatchesNativeZipEncoding(string password,IReadOnlyList<Encoding> encodings)
    {
        try
        {
            byte[] native=EncodingCatalog.Get((int)GetACP()).GetBytes(password);
            return encodings.Any(e=>e.GetBytes(password).AsSpan().SequenceEqual(native));
        }
        catch(EncoderFallbackException){return false;}
    }
    private async Task ExtractLayer(string file, string output, bool top = false)
    {
        cancel.ThrowIfCancellationRequested();
        stages++;
        if (stages > 1000) throw new IOException("嵌套文件超过 1000 个，请关闭自动解压内层后分批处理。");
        if (IsEnc(file)) { await ExtractEnc(file, output); return; }
        if (Extension(file) == "enc") throw new IOException("这不是 Paranoia/SSE 格式的 ENC 文件；.enc 只是扩展名，不能通用解密。");
        if (IsMp4(file) || Extension(file) is "mp4" or "m4v" or "mov")
        {
            if(ApateDecoder.TryInspect(file,out var apate))
            {
                Log("还原 Apate MP4 伪装："+Path.GetFileName(file));
                string name=Path.GetFileNameWithoutExtension(file);
                if(string.IsNullOrWhiteSpace(name))name="Apate原文件";
                if(!Path.HasExtension(name))name+="."+apate!.Extension;
                string restoreDirectory=TempDirectory("apate"),restored=Path.Combine(restoreDirectory,name);
                await ApateDecoder.RestoreAsync(file,restored,apate!,cancel);
                bool restoredMedia=IsMp4(restored)||IsMkv(restored);
                if(!restoredMedia&&(apate!.IsArchive||IsCandidate(restored)))
                {
                    await RestoreApateVolumes(file,restoreDirectory,name);
                    await ExtractLayer(restored,output);return;
                }
                if(restoredMedia)
                {
                    try{await ExtractLayer(restored,output);return;}
                    catch(NoPayloadException){}
                }
                File.Move(restored,Path.Combine(output,name));Log("Apate 原始文件已还原。 ");return;
            }
            await ExtractMp4(file, output); return;
        }
        if (IsMkv(file) || Extension(file) is "mkv" or "webm") { await ExtractMkv(file, output); return; }
        await ExtractArchive(file, output);
    }
    private async Task RestoreApateVolumes(string source,string target,string originalName)
    {
        var numeric=Regex.Match(originalName,@"^(.*)\.(\d{3})$");
        var rar=Regex.Match(originalName,@"^(.*\.part)(\d+)(\.rar)$",RegexOptions.IgnoreCase);
        if(!numeric.Success&&!rar.Success)return;
        foreach(string sibling in Directory.EnumerateFiles(Path.GetDirectoryName(source)!,"*.mp4"))
        {
            cancel.ThrowIfCancellationRequested();if(sibling.Equals(source,StringComparison.OrdinalIgnoreCase))continue;
            string candidate=Path.GetFileNameWithoutExtension(sibling);
            bool matches=numeric.Success?Regex.IsMatch(candidate,"^"+Regex.Escape(numeric.Groups[1].Value)+@"\.\d{3}$",RegexOptions.IgnoreCase):Regex.IsMatch(candidate,"^"+Regex.Escape(rar.Groups[1].Value)+@"\d+"+Regex.Escape(rar.Groups[3].Value)+"$",RegexOptions.IgnoreCase);
            if(!matches)continue;
            if(!ApateDecoder.TryInspect(sibling,out var info,true))throw new IOException("Apate 分卷无法还原："+Path.GetFileName(sibling));
            Log("还原 Apate 分卷："+Path.GetFileName(sibling));
            await ApateDecoder.RestoreAsync(sibling,Path.Combine(target,candidate),info!,cancel);
        }
    }
    private async Task ExpandNested(string folder, int depth)
    {
        cancel.ThrowIfCancellationRequested();
        var files = Directory.EnumerateFiles(folder, "*", SearchOption.AllDirectories).Where(IsCandidate).Select(FirstVolume).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        if (files.Length == 0) return;
        if (depth >= options.Settings.MaxDepth) throw new IOException($"已达到 {options.Settings.MaxDepth} 层上限，请关闭自动解压内层后处理剩余文件。");
        foreach (string file in files)
        {
            cancel.ThrowIfCancellationRequested();
            if (!processed.Add(file)) continue;
            if (++expanded > 1000) throw new IOException("内层文件数量过多，请分批处理。");
            // A normal video or executable inside an archive remains a user file unless it has a hidden payload.
            bool optional = Extension(file) is "mp4" or "mov" or "m4v" or "mkv" or "webm" or "exe";
            string nested = UniqueDirectory(Path.GetDirectoryName(file)!, SafeStem(file) + "_解压");
            Directory.CreateDirectory(nested);
            Log($"第 {depth + 1} 层：{Path.GetFileName(file)}");
            try { await ExtractLayer(file, nested); await ExpandNested(nested, depth + 1); }
            catch (NoPayloadException) when (optional) { Directory.Delete(nested, true); Log("普通媒体文件，已保留：" + Path.GetFileName(file)); }
        }
    }
    private async Task ExtractArchive(string file, string output, string? type = null)
    {
        string? lastError = null;
        bool zip=LooksLikeZip(file,type);
        if (zip) Log("提取 ZIP：" + Path.GetFileName(file));
        foreach (string password in Passwords())
        {
            cancel.ThrowIfCancellationRequested();
            var encodings=ZipEncodings(password);
            if(zip)
            {
                bool allRejected = encodings.Count > 0;
                foreach(var encoding in encodings)
                {
                    var zipAttempt = await TryZipManaged(file,output,password,encoding,type);
                    if (zipAttempt == ZipAttempt.Success) return;
                    allRejected &= zipAttempt == ZipAttempt.WrongPassword;
                }
                // A failed password verifier already rules out these password
                // bytes; repeating a full native extraction cannot fix them.
                if (allRejected) { lastError = "密码不正确或文件已损坏，请输入正确密码后重试。"; continue; }
                if(password.Length>0 && !MatchesNativeZipEncoding(password,encodings))
                {lastError="ZIP 密码或密码编码不匹配，请检查编码页或启用自动编码尝试。";continue;}
            }
            string attempt = TempDirectory("archive");
            var args = new List<string> { "l", "-slt", "-ba", "-sccUTF-8", "-p" + password };
            if (type != null) args.Add("-t" + type);
            args.Add("--"); args.Add(file);
            var listing = await Run(Path.Combine(tools, "7zip", "7z.exe"), args);
            if (listing.Code > 1 || listing.Output.Contains("ERROR:", StringComparison.OrdinalIgnoreCase))
            {
                lastError = FriendlyArchiveError(listing); Directory.Delete(attempt, true);
                continue;
            }
            ValidateListing(listing.Output, attempt);
            Log("解压：" + Path.GetFileName(file));
            args = ["x", "-y", "-aou", "-sccUTF-8", "-bsp1", "-p" + password, "-o" + attempt];
            if (type != null) args.Add("-t" + type);
            args.Add("--"); args.Add(file);
            var extracted = await Run(Path.Combine(tools, "7zip", "7z.exe"), args, showProgress: true);
            if (extracted.Code <= 1 && !extracted.Output.Contains("ERROR:", StringComparison.OrdinalIgnoreCase) && !extracted.Error.Contains("ERROR:", StringComparison.OrdinalIgnoreCase))
            {
                ValidateOutput(attempt);
                if (extracted.Code == 1) Log("已提取内容；格式包含附加数据或产生警告。");
                Merge(attempt, output); Directory.Delete(attempt, true);
                if(listing.Output.Split('\n').Any(line=>line.TrimEnd('\r')=="Encrypted = +"))
                    Verified(password,zip?(int)GetACP():0);
                return;
            }
            lastError = FriendlyArchiveError(extracted); Directory.Delete(attempt, true);
        }
        if (Extension(file) == "exe") throw new NoPayloadException("没有可提取的压缩内容。");
        throw new IOException(lastError ?? "未识别到可解压的格式。");
    }
    private enum ZipAttempt { Failed, Success, WrongPassword }
    private async Task<ZipAttempt> TryZipManaged(string file, string output, string password, Encoding encoding, string? type)
    {
        string folder = TempDirectory("zip-encoding");
        try
        {
            bool encrypted=ZipAuthentication.HasEncryptedEntries(file);
            try
            {
                await AesZipDecoder.ExtractAsync(file,folder,password,encoding,cancel,(message,percent)=>Log(message,percent));
                ValidateOutput(folder);Merge(folder,output);if(encrypted)Verified(password,encoding.CodePage);Log("ZIP 密码编码："+encoding.WebName);return ZipAttempt.Success;
            }
            catch(OperationCanceledException){throw;}
            catch(ZipPasswordException){throw;}
            catch when(encoding.CodePage==65001)
            {Directory.Delete(folder,true);Directory.CreateDirectory(folder);}
            // The byte-aware decoder verifies AES itself. Only the library
            // fallback needs a separate MAC pass over the encrypted payload.
            ZipAuthentication.Verify(file, password, encoding, cancel);
            using var archive = SharpCompress.Archives.Zip.ZipArchive.Open(file, new ReaderOptions { Password = password, ArchiveEncoding = new ArchiveEncoding { Password = encoding } });
            var entries = archive.Entries.ToArray();
            if(entries.Length==0 && ZipAuthentication.HasEntries(file))throw new IOException("ZIP 条目读取失败。");
            if (entries.Length > 100000) throw new IOException("压缩包包含过多文件。");
            long total = 0;
            foreach (var entry in entries)
            {
                string key = (entry.Key ?? "").Replace('/', '\\');
                if (key.Length == 0 || Path.IsPathRooted(key) || key.Contains(':') || key.Split('\\').Contains("..")) throw new IOException("ZIP 包含不安全的输出路径。");
                total = checked(total + entry.Size);
            }
            if (total > 50L * 1024 * 1024 * 1024) throw new IOException("解压大小超过 50 GB。");
            foreach (var entry in entries)
            {
                cancel.ThrowIfCancellationRequested();
                string target = Path.GetFullPath(Path.Combine(folder, entry.Key!.Replace('/', Path.DirectorySeparatorChar)));
                if (!target.StartsWith(folder + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) throw new IOException("ZIP 输出路径超出任务目录。");
                if (entry.IsDirectory) { Directory.CreateDirectory(target); continue; }
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                if (File.Exists(target))
                {
                    string parent = Path.GetDirectoryName(target)!, stem = Path.GetFileNameWithoutExtension(target), ext = Path.GetExtension(target); int n = 2;
                    do { target = Path.Combine(parent, stem + " (" + n++ + ")" + ext); } while (File.Exists(target) || Directory.Exists(target));
                }
                using var input = entry.OpenEntryStream();
                await using var dest = File.Create(target);
                byte[] buffer = new byte[1024 * 1024]; int count; uint crc = uint.MaxValue;
                while ((count = await input.ReadAsync(buffer, cancel)) > 0)
                {
                    crc = ZipAuthentication.UpdateCrc(crc, buffer.AsSpan(0, count));
                    await dest.WriteAsync(buffer.AsMemory(0, count), cancel);
                    if (dest.Length > entry.Size) throw new IOException("ZIP 文件大小超出目录记录。");
                }
                if (dest.Length != entry.Size) throw new IOException("ZIP 文件大小校验失败。");
                if (entry.Crc != 0 && ~crc != unchecked((uint)entry.Crc)) throw new IOException("ZIP CRC 校验失败。");
            }
            ValidateOutput(folder); Merge(folder, output);
            if(encrypted)Verified(password,encoding.CodePage);
            Log("ZIP 密码编码："+encoding.WebName);
            return ZipAttempt.Success;
        }
        catch (OperationCanceledException) { throw; }
        catch (ZipPasswordException) { return ZipAttempt.WrongPassword; }
        catch { return ZipAttempt.Failed; }
        finally { if (Directory.Exists(folder)) Directory.Delete(folder, true); }
    }
    private static string FriendlyArchiveError(ProcessResult r)
    {
        string text = r.Output + r.Error;
        if (text.Contains("password", StringComparison.OrdinalIgnoreCase) || text.Contains("encrypted", StringComparison.OrdinalIgnoreCase)) return "密码不正确或文件已损坏，请输入正确密码后重试。";
        if (text.Contains("Missing volume", StringComparison.OrdinalIgnoreCase) || text.Contains("Unexpected end", StringComparison.OrdinalIgnoreCase)) return "压缩包不完整或缺少分卷，请将全部分卷放在同一目录。";
        if (text.Contains("Unsupported Method", StringComparison.OrdinalIgnoreCase)) return "压缩包使用了当前组件不支持的方法。";
        return "无法解压：格式不支持、文件损坏或密码不正确。";
    }
    private static void ValidateListing(string listing, string dir)
    {
        long bytes = 0; int count = 0;
        foreach (string line in listing.Split('\n'))
        {
            if (line.StartsWith("Path = "))
            {
                if (++count > 100000) throw new IOException("压缩包包含过多文件，请分批处理。");
                string path = line[7..].TrimEnd('\r').Replace('/', '\\');
                if (Path.IsPathRooted(path) || path.Split('\\').Any(p => p == "..") || path.Contains(':')) throw new IOException("压缩包包含指向输出目录之外的路径，已停止处理。");
            }
            if ((line.StartsWith("Symbolic Link = ") && line[16..].Trim().Length > 0) || (line.StartsWith("Hard Link = ") && line[12..].Trim().Length > 0) || Regex.IsMatch(line, @"^(?:Attributes|Mode) = .*\bl[rwx-]{9}")) throw new IOException("压缩包包含链接，请使用专用工具检查后处理。");
            if (line.StartsWith("Size = ") && long.TryParse(line[7..].Trim(), out long size)) { bytes = checked(bytes + size); }
        }
        if (bytes > 50L * 1024 * 1024 * 1024) throw new IOException("单层解压大小超过 50 GB，请使用组件中的 7-Zip 文件管理器单独处理。");
        try { var drive = new DriveInfo(Path.GetPathRoot(dir)!); if (drive.AvailableFreeSpace < bytes + 64 * 1024 * 1024) throw new IOException("输出磁盘空间不足。"); } catch (ArgumentException) { }
    }
    private static void ValidateOutput(string folder)
    {
        foreach (string path in Directory.EnumerateFileSystemEntries(folder, "*", SearchOption.AllDirectories))
            if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0) throw new IOException("解压结果包含文件系统链接，已停止处理。");
    }
    private static void Merge(string source, string target)
    {
        foreach (string child in Directory.EnumerateFileSystemEntries(source))
        {
            string destination = Path.Combine(target, Path.GetFileName(child));
            if (Directory.Exists(child))
            {
                if (File.Exists(destination)) destination = UniqueDirectory(target, Path.GetFileName(child));
                Directory.CreateDirectory(destination); Merge(child, destination);
            }
            else
            {
                if (File.Exists(destination) || Directory.Exists(destination))
                { string ext = Path.GetExtension(child), stem = Path.GetFileNameWithoutExtension(child); int n = 2; do { destination = Path.Combine(target, stem + " (" + n++ + ")" + ext); } while (File.Exists(destination) || Directory.Exists(destination)); }
                File.Move(child, destination);
            }
        }
    }
    private async Task ExtractEnc(string file, string output)
    {
        string pf = options.Settings.ParanoiaDirectory;
        if (!File.Exists(Path.Combine(pf, "app", "pfte.jar")) && Directory.Exists(Settings.BundledParanoia)) pf = Settings.BundledParanoia;
        string jar = Path.Combine(pf, "app", "pfte.jar"), java = Path.Combine(pf, "runtime", "bin", "java.exe"), bridge = Path.Combine(tools, "enc", "EncBridge.jar");
        if (!File.Exists(jar) || !File.Exists(java)) throw new IOException("找不到 Paranoia 解密组件，请在“ENC 组件”中选择 Paranoia File & Text Encryption 安装目录。");
        if (!File.Exists(bridge)) throw new IOException("ENC 桥接组件缺失，请保留 tools 文件夹。");
        Log("ENC 解密：" + Path.GetFileName(file));
        string? last = null;
        foreach (string password in Passwords(true))
        {
            string attempt = TempDirectory("enc");
            string cp = bridge + Path.PathSeparator + jar;
            var args = new[] { "-Xmx1g", "-Dfile.encoding=UTF-8", "-Djava.awt.headless=true", "-Djava.library.path=" + Path.Combine(pf, "app"), "-cp", cp, "EncBridge", "decrypt", file, attempt };
            var result = await Run(java, args, Convert.ToBase64String(Encoding.UTF8.GetBytes(password)), true, Path.Combine(pf, "app"));
            if (result.Code == 0 && result.Output.Contains("SUCCESS"))
            { ValidateOutput(attempt); Merge(attempt, output); Directory.Delete(attempt, true);Verified(password); return; }
            Directory.Delete(attempt, true); last = result.Error;
        }
        if (last?.Contains("OutOfMemoryError") == true) throw new IOException("ENC 文件解密所需内存不足。");
        throw new IOException("ENC 解密失败：请检查密码、文件完整性及 Paranoia 版本。");
    }
    private async Task ExtractMp4(string file, string output)
    {
        Log("提取 MP4 隐写内容：" + Path.GetFileName(file));
        bool found = false;
        using (var stream = File.OpenRead(file))
        {
            while (stream.Position + 8 <= stream.Length)
            {
                cancel.ThrowIfCancellationRequested();
                long pos = stream.Position; byte[] header = new byte[8]; stream.ReadExactly(header);
                long size = BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(0,4)); int headerSize = 8;
                if (size == 1) { if (stream.Position + 8 > stream.Length) break; byte[] wide = new byte[8]; stream.ReadExactly(wide); ulong s = BinaryPrimitives.ReadUInt64BigEndian(wide); if (s > long.MaxValue) break; size = (long)s; headerSize = 16; }
                if (size == 0) size = stream.Length - pos;
                if (size < headerSize || size > stream.Length - pos) break;
                if (header.AsSpan(4,4).SequenceEqual("free"u8) && size > headerSize + 4)
                {
                    byte[] prefix = new byte[16]; int read = stream.Read(prefix,0,(int)Math.Min(16,size-headerSize));
                    if (prefix.AsSpan(0,Math.Min(2,read)).SequenceEqual("PK"u8) || (read >= 6 && prefix.AsSpan(0,6).SequenceEqual(new byte[] {0x37,0x7a,0xbc,0xaf,0x27,0x1c})) || (read >= 4 && prefix.AsSpan(0,4).SequenceEqual("Rar!"u8)))
                    {
                        string raw = Path.Combine(TempDirectory("mp4"), "hidden.archive");
                        stream.Position = pos + headerSize;
                        await CopyRange(stream, raw, size-headerSize);
                        await ExtractArchive(raw, output); found = true;
                    }
                }
                stream.Position = pos + size;
            }
        }
        if (found) return;
        // Traditional Steganographier files append a ZIP after the cover MP4.
        try { await ExtractArchive(file, output, "zip"); return; }
        catch (IOException) { }
        string container = TempDirectory("hidden");
        var scan = await Run(Path.Combine(tools,"7zip","7z.exe"), ["x","-t#","-y","-sccUTF-8","-o"+container,"--",file]);
        string[] payloads = Directory.EnumerateFiles(container,"*",SearchOption.AllDirectories).Where(p=>Archives.Contains(Extension(p)) && Extension(p)!="exe").ToArray();
        if (scan.Code <= 1 && payloads.Length > 0) { foreach (string payload in payloads) await ExtractLayer(payload, output); return; }
        throw new NoPayloadException("未找到 MP4 隐写压缩包，或密码不正确；普通 MP4 视频没有可解压内容。");
    }
    private async Task CopyRange(Stream input, string output, long count)
    {
        await using var target = File.Create(output); byte[] buffer = new byte[1024*1024];
        while (count > 0) { cancel.ThrowIfCancellationRequested(); int n = await input.ReadAsync(buffer.AsMemory(0,(int)Math.Min(buffer.Length,count)),cancel); if (n==0) throw new EndOfStreamException(); await target.WriteAsync(buffer.AsMemory(0,n),cancel); count-=n; }
    }
    private async Task ExtractMkv(string file, string output)
    {
        Log("提取 MKV 隐写附件：" + Path.GetFileName(file));
        string merge = Path.Combine(tools,"mkv","mkvmerge.exe"), extract = Path.Combine(tools,"mkv","mkvextract.exe");
        if (!File.Exists(merge) || !File.Exists(extract)) throw new IOException("MKVToolNix 组件缺失。");
        var identify = await Run(merge,["-J",file]);
        if (identify.Code > 1) throw new IOException("无法读取 MKV 文件。");
        using var json = JsonDocument.Parse(identify.Output);
        if (!json.RootElement.TryGetProperty("attachments",out var attachments) || attachments.GetArrayLength()==0) throw new NoPayloadException("MKV 中没有隐写附件。");
        int index=0;
        foreach (var attachment in attachments.EnumerateArray())
        {
            cancel.ThrowIfCancellationRequested();
            int id=attachment.GetProperty("id").GetInt32(); string name=Path.GetFileName(attachment.GetProperty("file_name").GetString() ?? "attachment.bin");
            string folder=TempDirectory("mkv"), raw=Path.Combine(folder, name.Length==0?"attachment.bin":name);
            var result=await Run(extract,[file,"attachments",id+":"+raw]);
            if (result.Code>1 || !File.Exists(raw)) throw new IOException("MKV 附件提取失败。");
            if (IsCandidate(raw)) await ExtractLayer(raw,output);
            else { Merge(folder,output); Log("已提取附件："+name); }
            index++;
        }
        if (index==0) throw new NoPayloadException("MKV 中没有隐写附件。");
    }
    private sealed record ProcessResult(int Code, string Output, string Error);
    private async Task<ProcessResult> Run(string exe, IEnumerable<string> args, string? stdin=null, bool showProgress=false, string? cwd=null)
    {
        cancel.ThrowIfCancellationRequested();
        var start = new ProcessStartInfo(exe) { UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardError=true,RedirectStandardInput=true,StandardOutputEncoding=Encoding.UTF8,StandardErrorEncoding=Encoding.UTF8,WorkingDirectory=cwd ?? tools };
        foreach (string arg in args) start.ArgumentList.Add(arg);
        using var process = new Process { StartInfo=start };
        process.Start();
        using var registration = cancel.Register(()=>{try{if(!process.HasExited)process.Kill(true);}catch{}});
        if(stdin!=null) await process.StandardInput.WriteLineAsync(stdin);
        process.StandardInput.Close();
        async Task<string> Read(StreamReader reader, bool report)
        {
            var text = new StringBuilder(); string? line;
            while((line=await reader.ReadLineAsync())!=null)
            {
                if(text.Length<4*1024*1024) text.AppendLine(line);
                else throw new IOException("组件输出过大，已停止处理。");
                if(report)
                {
                    var match=Regex.Match(line,@"(?:PROGRESS:|\b)(\d{1,3})(?:%|$)");
                    if(match.Success && int.TryParse(match.Groups[1].Value,out int value) && value<=100) Log("正在处理…",value);
                }
            }
            return text.ToString();
        }
        try
        {
            Task<string> stdout=Read(process.StandardOutput,showProgress), stderr=Read(process.StandardError,false);
            await process.WaitForExitAsync(cancel);
            string output=await stdout, error=await stderr;
            cancel.ThrowIfCancellationRequested();
            return new(process.ExitCode,output,error);
        }
        catch { try{if(!process.HasExited)process.Kill(true);}catch{} throw; }
    }
    public static void WriteReport(string path, object data)
    { Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!); File.WriteAllText(path,JsonSerializer.Serialize(data,JsonOptions),new UTF8Encoding(false)); }
    private sealed class NoPayloadException(string message) : IOException(message);
}
