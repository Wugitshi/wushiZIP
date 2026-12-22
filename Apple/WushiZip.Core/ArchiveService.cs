using System.Formats.Tar;
using System.IO.Compression;
using SharpCompress.Archives;
using SharpCompress.Compressors.BZip2;
using SharpCompress.Compressors.LZMA;
using SharpCompress.Compressors.Xz;
using SharpCompress.Readers;

namespace WushiZip.Core;

public enum ArchiveKind { Zip, Tar, TarGzip, TarBzip2 }
public sealed record ArchiveProgress(string Message, int Percent);

/// <summary>Portable first-stage archive operations shared by iOS and Mac Catalyst.</summary>
public static class ArchiveService
{
    private const long MaxExpandedBytes = 50L * 1024 * 1024 * 1024;
    private const int MaxEntries = 100_000;
    private const int BufferSize = 1024 * 1024;

    public static string Extension(ArchiveKind kind) => kind switch
    {
        ArchiveKind.Zip => ".zip",
        ArchiveKind.Tar => ".tar",
        ArchiveKind.TarGzip => ".tar.gz",
        ArchiveKind.TarBzip2 => ".tar.bz2",
        _ => throw new ArgumentOutOfRangeException(nameof(kind))
    };

    public static async Task<string> CreateAsync(IReadOnlyList<string> inputs, string outputPath,
        ArchiveKind kind, IProgress<ArchiveProgress>? progress = null, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(inputs);
        if (inputs.Count == 0) throw new IOException("请先添加要压缩的文件。");
        string output = Path.GetFullPath(outputPath);
        if (File.Exists(output) || Directory.Exists(output)) throw new IOException("输出文件已存在。");
        Directory.CreateDirectory(Path.GetDirectoryName(output)!);
        string[] sources = inputs.Select(Path.GetFullPath).Distinct(StringComparer.Ordinal).ToArray();
        foreach (string source in sources)
        {
            if (!File.Exists(source) && !Directory.Exists(source)) throw new FileNotFoundException("输入文件不存在。", source);
            if (source.Equals(output, StringComparison.Ordinal) || Directory.Exists(source) && IsInside(output, source))
                throw new IOException("输出文件不能位于待压缩的文件夹中。");
        }

        try
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (kind == ArchiveKind.Zip)
            {
                await using var outputStream = new FileStream(output, FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None, BufferSize, true);
                using var archive = new ZipArchive(outputStream, ZipArchiveMode.Create, leaveOpen: true);
                List<FileItem> files = ExpandSources(sources);
                int completed = 0;
                foreach (FileItem item in files)
                {
                    cancellationToken.ThrowIfCancellationRequested();
                    ZipArchiveEntry entry = archive.CreateEntry(item.EntryName, CompressionLevel.Optimal);
                    await using var input = new FileStream(item.FullPath, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
                    await using var destination = entry.Open();
                    await input.CopyToAsync(destination, BufferSize, cancellationToken);
                    completed++;
                    progress?.Report(new ArchiveProgress("正在创建 ZIP", files.Count == 0 ? 100 : completed * 100 / files.Count));
                }
            }
            else if (kind == ArchiveKind.TarBzip2)
            {
                await using var file = new FileStream(output, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
                var bzip2 = new BZip2Stream(file, SharpCompress.Compressors.CompressionMode.Compress, false);
                try
                {
                    using var writer = new TarWriter(bzip2, TarEntryFormat.Pax, leaveOpen: true);
                    List<TarItem> items = ExpandTarSources(sources);
                    int completed = 0;
                    foreach (TarItem item in items)
                    {
                        cancellationToken.ThrowIfCancellationRequested();
                        if (item.IsDirectory) writer.WriteEntry(new PaxTarEntry(TarEntryType.Directory, item.EntryName));
                        else
                        {
                            await using var input = new FileStream(item.FullPath!, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
                            var entry = new PaxTarEntry(TarEntryType.RegularFile, item.EntryName) { DataStream = input };
                            writer.WriteEntry(entry);
                        }
                        completed++;
                        progress?.Report(new ArchiveProgress("正在创建 TAR.BZ2", items.Count == 0 ? 100 : completed * 100 / items.Count));
                    }
                }
                finally { await bzip2.DisposeAsync(); }
            }
            else
            {
                await using var file = new FileStream(output, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
                Stream tarStream = kind == ArchiveKind.TarGzip ? new GZipStream(file, CompressionLevel.Optimal, leaveOpen: true) : file;
                try
                {
                    using var writer = new TarWriter(tarStream, TarEntryFormat.Pax, leaveOpen: true);
                    List<TarItem> items = ExpandTarSources(sources);
                    int completed = 0;
                    foreach (TarItem item in items)
                    {
                        cancellationToken.ThrowIfCancellationRequested();
                        if (item.IsDirectory) writer.WriteEntry(new PaxTarEntry(TarEntryType.Directory, item.EntryName));
                        else
                        {
                            await using var input = new FileStream(item.FullPath!, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
                            var entry = new PaxTarEntry(TarEntryType.RegularFile, item.EntryName) { DataStream = input };
                            writer.WriteEntry(entry);
                        }
                        completed++;
                        progress?.Report(new ArchiveProgress(kind == ArchiveKind.Tar ? "正在创建 TAR" : "正在创建 TAR.GZ", items.Count == 0 ? 100 : completed * 100 / items.Count));
                    }
                }
                finally
                {
                    if (!ReferenceEquals(tarStream, file)) await tarStream.DisposeAsync();
                }
            }
            progress?.Report(new ArchiveProgress("压缩完成", 100));
            return output;
        }
        catch
        {
            TryDelete(output);
            throw;
        }
    }

    public static async Task<IReadOnlyList<string>> ExtractAsync(string archivePath, string destinationDirectory,
        IProgress<ArchiveProgress>? progress = null, CancellationToken cancellationToken = default, string? password = null)
    {
        string source = Path.GetFullPath(archivePath);
        if (!File.Exists(source)) throw new FileNotFoundException("压缩包不存在。", source);
        string name = Path.GetFileName(source);
        bool zip = name.EndsWith(".zip", StringComparison.OrdinalIgnoreCase);
        bool gzipTar = name.EndsWith(".tar.gz", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".tgz", StringComparison.OrdinalIgnoreCase);
        bool bzipTar = name.EndsWith(".tar.bz2", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".tbz", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".tbz2", StringComparison.OrdinalIgnoreCase);
        bool xzTar = name.EndsWith(".tar.xz", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".txz", StringComparison.OrdinalIgnoreCase);
        bool lzipTar = name.EndsWith(".tar.lz", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".tar.lzip", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".tlz", StringComparison.OrdinalIgnoreCase);
        bool tar = gzipTar || bzipTar || xzTar || lzipTar || name.EndsWith(".tar", StringComparison.OrdinalIgnoreCase);
        bool sevenZip = name.EndsWith(".7z", StringComparison.OrdinalIgnoreCase);
        bool rawCompressed = IsRawCompressionFormat(name);
        bool sharpReaderFormat = !zip && !tar && !sevenZip && !rawCompressed && IsSharpReaderFormat(name);
        if (!zip && !tar && !sevenZip && !sharpReaderFormat && !rawCompressed)
            throw new NotSupportedException("Apple 版暂不支持此格式。当前支持 ZIP、TAR、TAR.GZ、7Z、RAR、TAR.BZ2、TAR.XZ 和 TAR.LZip 等格式。");

        string root = Path.GetFullPath(destinationDirectory);
        Directory.CreateDirectory(root);
        var extracted = new List<string>();
        long totalBytes = 0;
        int count = 0;
        if (sevenZip)
        {
            await ExtractSevenZipAsync(source, root, extracted, progress, cancellationToken, password);
        }
        else if (rawCompressed)
        {
            await ExtractRawCompressedFileAsync(source, root, extracted, progress, cancellationToken);
        }
        else if (sharpReaderFormat)
        {
            await ExtractWithSharpReaderAsync(source, root, extracted, progress, cancellationToken, password);
        }
        else if (zip)
        {
            await using var file = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
            using var archive = new ZipArchive(file, ZipArchiveMode.Read);
            foreach (ZipArchiveEntry entry in archive.Entries)
            {
                cancellationToken.ThrowIfCancellationRequested();
                if (++count > MaxEntries) throw new IOException("压缩包条目数超过安全限制。");
                string target = SafeTarget(root, entry.FullName);
                bool directory = entry.FullName.EndsWith('/') || entry.FullName.EndsWith('\\');
                int unixType = (entry.ExternalAttributes >> 16) & 0xF000;
                if (unixType == 0xA000) throw new IOException("压缩包包含符号链接，已停止解压。");
                if (directory) { Directory.CreateDirectory(target); continue; }
                if (entry.Length < 0 || entry.Length > MaxExpandedBytes || totalBytes > MaxExpandedBytes - entry.Length)
                    throw new IOException("压缩包解压后会超过 50 GiB 安全限制。");
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                await using var input = entry.Open();
                await using var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
                totalBytes += await CopyBoundedAsync(input, output, entry.Length, totalBytes, cancellationToken);
                extracted.Add(target);
                progress?.Report(new ArchiveProgress("正在解压 ZIP", archive.Entries.Count == 0 ? 100 : count * 100 / archive.Entries.Count));
            }
        }
        else
        {
            await using var file = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
            Stream tarStream = gzipTar ? new GZipStream(file, CompressionMode.Decompress, leaveOpen: true)
                : bzipTar ? new BZip2Stream(file, SharpCompress.Compressors.CompressionMode.Decompress, true)
                : xzTar ? new XZStream(file)
                : lzipTar ? new LZipStream(file, SharpCompress.Compressors.CompressionMode.Decompress)
                : file;
            try
            {
                using var reader = new TarReader(tarStream, leaveOpen: true);
                TarEntry? entry;
                while ((entry = reader.GetNextEntry(copyData: false)) is not null)
                {
                    cancellationToken.ThrowIfCancellationRequested();
                    if (++count > MaxEntries) throw new IOException("压缩包条目数超过安全限制。");
                    string target = SafeTarget(root, entry.Name);
                    if (entry.EntryType == TarEntryType.Directory) { Directory.CreateDirectory(target); continue; }
                    if (entry.EntryType is not (TarEntryType.RegularFile or TarEntryType.V7RegularFile))
                        throw new IOException("TAR 包含链接或特殊文件，已停止解压。");
                    if (entry.Length < 0 || entry.Length > MaxExpandedBytes || totalBytes > MaxExpandedBytes - entry.Length)
                        throw new IOException("压缩包解压后会超过 50 GiB 安全限制。");
                    Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                    await using var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
                    Stream input = entry.DataStream ?? Stream.Null;
                    totalBytes += await CopyBoundedAsync(input, output, entry.Length, totalBytes, cancellationToken);
                    extracted.Add(target);
                    string formatName = gzipTar ? "TAR.GZ" : bzipTar ? "TAR.BZ2" : xzTar ? "TAR.XZ" : lzipTar ? "TAR.LZip" : "TAR";
                    progress?.Report(new ArchiveProgress("正在解压 " + formatName, 0));
                }
            }
            finally
            {
                if (!ReferenceEquals(tarStream, file)) await tarStream.DisposeAsync();
            }
        }
        progress?.Report(new ArchiveProgress("解压完成", 100));
        return extracted;
    }

    private static bool IsSharpReaderFormat(string name) => new[]
    {
        ".rar", ".rar4", ".rar5", ".tar.bz2", ".tbz", ".tbz2", ".tar.xz", ".txz",
        ".tar.lz", ".tar.lzip", ".tlz", ".gz"
    }.Any(extension => name.EndsWith(extension, StringComparison.OrdinalIgnoreCase));

    private static bool IsRawCompressionFormat(string name) =>
        (name.EndsWith(".bz2", StringComparison.OrdinalIgnoreCase) && !name.EndsWith(".tar.bz2", StringComparison.OrdinalIgnoreCase)) ||
        (name.EndsWith(".xz", StringComparison.OrdinalIgnoreCase) && !name.EndsWith(".tar.xz", StringComparison.OrdinalIgnoreCase)) ||
        (name.EndsWith(".lzip", StringComparison.OrdinalIgnoreCase) && !name.EndsWith(".tar.lzip", StringComparison.OrdinalIgnoreCase)) ||
        (name.EndsWith(".lz", StringComparison.OrdinalIgnoreCase) && !name.EndsWith(".tar.lz", StringComparison.OrdinalIgnoreCase));

    private static async Task ExtractRawCompressedFileAsync(string source, string root, List<string> extracted,
        IProgress<ArchiveProgress>? progress, CancellationToken cancellationToken)
    {
        await using var file = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
        string name = Path.GetFileName(source);
        Stream decoded = name.EndsWith(".bz2", StringComparison.OrdinalIgnoreCase)
            ? await Task.Run<Stream>(() => new BZip2Stream(file, SharpCompress.Compressors.CompressionMode.Decompress, true), cancellationToken)
            : name.EndsWith(".xz", StringComparison.OrdinalIgnoreCase)
                ? await Task.Run<Stream>(() => new XZStream(file), cancellationToken)
                : await Task.Run<Stream>(() => new LZipStream(file, SharpCompress.Compressors.CompressionMode.Decompress), cancellationToken);
        await using (decoded)
        {
            string target = SafeTarget(root, Path.GetFileNameWithoutExtension(name));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            await using var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
            await CopyBoundedAsync(decoded, output, null, 0, cancellationToken);
            extracted.Add(target);
            progress?.Report(new ArchiveProgress("压缩流已写入", 99));
        }
    }

    private static async Task ExtractSevenZipAsync(string source, string root, List<string> extracted,
        IProgress<ArchiveProgress>? progress, CancellationToken cancellationToken, string? password)
    {
        await using var file = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
        using var archive = await Task.Run(() => ArchiveFactory.Open(file, new ReaderOptions { Password = password }), cancellationToken);
        var entries = archive.Entries.Take(MaxEntries + 1).ToArray();
        if (entries.Length > MaxEntries) throw new IOException("压缩包条目数超过安全限制。");
        if (archive.TotalUncompressSize > MaxExpandedBytes)
            throw new IOException("压缩包解压后会超过 50 GiB 安全限制。");

        long totalBytes = 0;
        int count = 0;
        foreach (var entry in entries)
        {
            cancellationToken.ThrowIfCancellationRequested();
            count++;
            if (entry.IsEncrypted && string.IsNullOrEmpty(password)) throw new IOException("此压缩包需要密码，请输入解压密码后重试。");
            if (entry.LinkTarget is not null) throw new IOException("压缩包包含链接，已停止解压。");
            string target = SafeTarget(root, entry.Key ?? string.Empty);
            if (entry.IsDirectory)
            {
                Directory.CreateDirectory(target);
            }
            else
            {
                if (entry.Size < 0 || entry.Size > MaxExpandedBytes || totalBytes > MaxExpandedBytes - entry.Size)
                    throw new IOException("压缩包解压后会超过 50 GiB 安全限制。");
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                await using var input = await Task.Run(() => entry.OpenEntryStream(), cancellationToken);
                await using var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
                totalBytes += await CopyBoundedAsync(input, output, entry.Size, totalBytes, cancellationToken);
                if (!entry.IsComplete) throw new IOException("压缩包条目校验未完成。");
                extracted.Add(target);
            }
            int percent = archive.TotalUncompressSize > 0
                ? (int)Math.Min(99, totalBytes * 100 / archive.TotalUncompressSize)
                : count * 100 / Math.Max(entries.Length, 1);
            progress?.Report(new ArchiveProgress("正在解压 7Z", percent));
        }
    }

    private static async Task ExtractWithSharpReaderAsync(string source, string root, List<string> extracted,
        IProgress<ArchiveProgress>? progress, CancellationToken cancellationToken, string? password)
    {
        await using var file = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read, BufferSize, true);
        using var reader = await Task.Run(() => ReaderFactory.Open(file, new ReaderOptions { Password = password }), cancellationToken);
        long totalBytes = 0;
        int count = 0;
        while (await Task.Run(reader.MoveToNextEntry, cancellationToken))
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (++count > MaxEntries) throw new IOException("压缩包条目数超过安全限制。");
            var entry = reader.Entry;
            if (entry.IsEncrypted && string.IsNullOrEmpty(password)) throw new IOException("此压缩包需要密码，请输入解压密码后重试。");
            if (entry.LinkTarget is not null) throw new IOException("压缩包包含链接，已停止解压。");
            string target = SafeTarget(root, entry.Key ?? string.Empty);
            if (entry.IsDirectory)
            {
                Directory.CreateDirectory(target);
            }
            else
            {
                long? expectedSize = entry.Size >= 0 ? entry.Size : null;
                if (expectedSize > MaxExpandedBytes || expectedSize.HasValue && totalBytes > MaxExpandedBytes - expectedSize.Value)
                    throw new IOException("压缩包解压后会超过 50 GiB 安全限制。");
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                await using var input = await Task.Run(reader.OpenEntryStream, cancellationToken);
                await using var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None, BufferSize, true);
                totalBytes += await CopyBoundedAsync(input, output, expectedSize, totalBytes, cancellationToken);
                extracted.Add(target);
            }
            int percent = file.Length == 0 ? 0 : (int)Math.Clamp(file.Position * 100 / file.Length, 0, 99);
            progress?.Report(new ArchiveProgress("正在读取压缩包", percent));
        }
    }

    private sealed record FileItem(string FullPath, string EntryName);
    private sealed record TarItem(string? FullPath, string EntryName, bool IsDirectory);

    private static List<FileItem> ExpandSources(IEnumerable<string> sources)
    {
        var result = new List<FileItem>();
        var usedNames = new HashSet<string>(StringComparer.Ordinal);
        foreach (string source in sources)
        {
            string baseName = Path.GetFileName(source.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
            Add(source, UniqueRootName(baseName, usedNames), result);
        }
        return result;
    }

    private static void Add(string path, string entryName, List<FileItem> result)
    {
        if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0) throw new IOException("不压缩符号链接或重解析点。");
        if (Directory.Exists(path))
        {
            foreach (string child in Directory.EnumerateFileSystemEntries(path)) Add(child, entryName + "/" + Path.GetFileName(child), result);
        }
        else result.Add(new FileItem(path, entryName.Replace('\\', '/')));
        if (result.Count > MaxEntries) throw new IOException("输入文件数量超过 100000 个。");
    }

    private static List<TarItem> ExpandTarSources(IEnumerable<string> sources)
    {
        var result = new List<TarItem>();
        var usedNames = new HashSet<string>(StringComparer.Ordinal);
        foreach (string source in sources)
        {
            string name = Path.GetFileName(source.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
            AddTar(source, UniqueRootName(name, usedNames), result);
        }
        return result;
    }

    private static void AddTar(string path, string entryName, List<TarItem> result)
    {
        if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0) throw new IOException("不压缩符号链接或重解析点。");
        if (Directory.Exists(path))
        {
            result.Add(new TarItem(null, entryName + "/", true));
            foreach (string child in Directory.EnumerateFileSystemEntries(path)) AddTar(child, entryName + "/" + Path.GetFileName(child), result);
        }
        else result.Add(new TarItem(path, entryName.Replace('\\', '/'), false));
        if (result.Count > MaxEntries) throw new IOException("输入文件数量超过 100000 个。");
    }

    private static string UniqueRootName(string name, HashSet<string> usedNames)
    {
        string candidate = name;
        int index = 2;
        while (!usedNames.Add(candidate))
        {
            string extension = Path.GetExtension(name);
            string stem = extension.Length == 0 ? name : name[..^extension.Length];
            candidate = $"{stem} ({index++}){extension}";
        }
        return candidate;
    }

    private static string SafeTarget(string root, string entryName)
    {
        string normalized = entryName.Replace('\\', '/');
        if (string.IsNullOrWhiteSpace(normalized) || normalized.StartsWith('/') || normalized.Contains(':') ||
            normalized.Split('/').Any(part => part == ".."))
            throw new IOException("压缩包包含不安全的输出路径。");
        normalized = string.Join("/", normalized.Split('/', StringSplitOptions.RemoveEmptyEntries).Where(part => part != "."));
        if (normalized.Length == 0) return root;
        string rootPrefix = root.EndsWith(Path.DirectorySeparatorChar) ? root : root + Path.DirectorySeparatorChar;
        string target = Path.GetFullPath(Path.Combine(rootPrefix, normalized.Replace('/', Path.DirectorySeparatorChar)));
        if (!target.StartsWith(rootPrefix, StringComparison.Ordinal) && !target.Equals(root, StringComparison.Ordinal))
            throw new IOException("压缩包输出路径超出目标文件夹。");
        return target;
    }

    private static bool IsInside(string path, string parent)
    {
        string prefix = parent.EndsWith(Path.DirectorySeparatorChar) ? parent : parent + Path.DirectorySeparatorChar;
        return path.StartsWith(prefix, StringComparison.Ordinal);
    }

    private static async Task<long> CopyBoundedAsync(Stream input, Stream output, long? expectedLength, long alreadyWritten, CancellationToken cancellationToken)
    {
        byte[] buffer = new byte[BufferSize];
        long copied = 0;
        int read;
        while ((read = await input.ReadAsync(buffer.AsMemory(), cancellationToken)) != 0)
        {
            copied = checked(copied + read);
            if (expectedLength.HasValue && copied > expectedLength.Value || alreadyWritten > MaxExpandedBytes - copied)
                throw new IOException("解压数据超过安全限制。");
            await output.WriteAsync(buffer.AsMemory(0, read), cancellationToken);
        }
        if (expectedLength.HasValue && copied != expectedLength.Value) throw new IOException("压缩包中的文件长度校验失败。");
        return copied;
    }

    private static void TryDelete(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); } catch { }
    }
}
