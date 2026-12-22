using System.Security.Cryptography;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;

namespace WushiZip;

public sealed record ChecksumAlgorithm(string Id, string Label, int HexLength);
public sealed record ChecksumItem(string Path, string Hash);
public sealed record ChecksumVerificationResult(int Total, int Passed, IReadOnlyList<string> Errors)
{
    public bool Success => Errors.Count == 0 && Passed == Total;
}

public static class ChecksumService
{
    private static readonly uint[] Crc32Table = BuildCrc32Table();
    private static readonly ushort[] Crc16CcittTable = BuildCrc16CcittTable();
    private static readonly uint[] Crc24OpenPgpTable = BuildCrc24OpenPgpTable();
    // 7-Zip ZS algorithms, extended by LibRHash and checksum formats exposed by PeaZip.
    public static IReadOnlyList<ChecksumAlgorithm> Algorithms { get; } =
    [
        new("SHA256", "SHA-256（推荐）", 64),
        new("SHA512", "SHA-512", 128),
        new("SHA384", "SHA-384", 96),
        new("SHA1", "SHA-1", 40),
        new("SHA3-224", "SHA3-224", 56),
        new("SHA3-256", "SHA3-256", 64),
        new("SHA3-384", "SHA3-384", 96),
        new("SHA3-512", "SHA3-512", 128),
        new("SHA512-224", "SHA-512/224", 56),
        new("SHA512-256", "SHA-512/256", 64),
        new("BLAKE2sp", "BLAKE2sp", 64),
        new("BLAKE3", "BLAKE3", 64),
        new("MD2", "MD2（兼容性）", 32),
        new("MD4", "MD4（兼容性）", 32),
        new("MD5", "MD5", 32),
        new("XXH32", "XXH32", 8),
        new("XXH64", "XXH64", 16),
        new("XXH3-64", "XXH3-64", 16),
        new("XXH3-128", "XXH3-128", 32),
        new("CRC32", "CRC-32", 8),
        new("CRC64", "CRC-64 (7-Zip)", 16),
        new("ADLER32", "Adler-32", 8),
        new("CRC16", "CRC-16 / XMODEM (PeaZip)", 4),
        new("CRC24", "CRC-24 / OpenPGP (PeaZip)", 6),
        new("SHAKE128-256", "SHAKE128-256", 64),
        new("SHAKE256-512", "SHAKE256-512", 128),
        new("SHA224", "SHA-224", 56),
        new("TIGER", "Tiger", 48),
        new("TTH", "Tiger Tree Hash (TTH)", 48),
        new("BTIH", "BitTorrent Info Hash (BTIH)", 40),
        new("ED2K", "eDonkey2000 (ED2K)", 32),
        new("AICH", "Advanced Intelligent Corruption Handling (AICH)", 40),
        new("WHIRLPOOL", "Whirlpool", 128),
        new("RIPEMD160", "RIPEMD-160", 40),
        new("GOST94", "GOST R 34.11-94", 64),
        new("GOST94-CRYPTOPRO", "GOST R 34.11-94 CryptoPro", 64),
        new("GOST12-256", "GOST R 34.11-2012-256", 64),
        new("GOST12-512", "GOST R 34.11-2012-512", 128),
        new("HAS160", "HAS-160", 40),
        new("EDONR256", "EDON-R-256", 64),
        new("EDONR512", "EDON-R-512", 128),
        new("CRC32C", "CRC-32C (Castagnoli)", 8),
        new("SNEFRU128", "Snefru-128", 32),
        new("SNEFRU256", "Snefru-256", 64),
        new("BLAKE2S", "BLAKE2s-256", 64),
        new("BLAKE2B", "BLAKE2b-512", 128),
        new("CRC64-ECMA", "CRC-64/ECMA", 16),
        new("CRC64-NVME", "CRC-64/NVMe", 16),
        new("CRC64-WE", "CRC-64/WE", 16),
        new("CRC64-XZ", "CRC-64/XZ", 16),
        new("SM3", "SM3", 64),
        new("TIGER2", "Tiger2", 48),
        new("EDONR224", "EDON-R-224", 56),
        new("EDONR384", "EDON-R-384", 96)
    ];
    public static ChecksumAlgorithm Resolve(string id) => Algorithms.FirstOrDefault(item => item.Id.Equals(id, StringComparison.OrdinalIgnoreCase)) ?? throw new ArgumentException("不支持的校验算法：" + id);

    public static async Task<string> ComputeAsync(string path, string algorithm, CancellationToken cancellation = default, IProgress<long>? progress = null)
    {
        if (!File.Exists(path)) throw new FileNotFoundException("找不到待计算校验码的文件。", path);
        string id = Resolve(algorithm).Id;
        if (id is "SHAKE128-256" or "SHAKE256-512")
        {
            int outputLength = Resolve(id).HexLength / 2;
            byte[] digest = await ShakeFileAsync(path, id == "SHAKE128-256" ? 128 : 256, outputLength, cancellation, progress);
            return Convert.ToHexString(digest);
        }
        if (id is "ADLER32" or "CRC16" or "CRC24")
            return await ComputePeaZipChecksumAsync(path, id, cancellation, progress);
        if (id == "SM3")
            return await ComputeSm3Async(path, cancellation, progress);
        if (id is not ("CRC32" or "SHA256" or "SHA512" or "SHA384" or "SHA1" or "MD5"))
            return await ComputeWithSevenZipAsync(path, id, cancellation, progress);

        await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        long read = 0; byte[] buffer = new byte[1024 * 1024];
        if (id == "CRC32")
        {
            uint crc = 0xFFFFFFFF;
            int count; while ((count = await stream.ReadAsync(buffer, cancellation)) > 0)
            { cancellation.ThrowIfCancellationRequested(); for (int i = 0; i < count; i++) crc = Crc32Table[(crc ^ buffer[i]) & 0xFF] ^ (crc >> 8); read += count; progress?.Report(read); }
            return (~crc).ToString("X8");
        }
        using IncrementalHash hash = IncrementalHash.CreateHash(id switch { "SHA512" => HashAlgorithmName.SHA512, "SHA384" => HashAlgorithmName.SHA384, "SHA1" => HashAlgorithmName.SHA1, "MD5" => HashAlgorithmName.MD5, _ => HashAlgorithmName.SHA256 });
        int bytes; while ((bytes = await stream.ReadAsync(buffer, cancellation)) > 0) { cancellation.ThrowIfCancellationRequested(); hash.AppendData(buffer, 0, bytes); read += bytes; progress?.Report(read); }
        return Convert.ToHexString(hash.GetHashAndReset());
    }

    private static async Task<string> ComputeWithSevenZipAsync(string path, string algorithm, CancellationToken cancellation, IProgress<long>? progress)
    {
        if (!SevenZipAlgorithms.Contains(algorithm))
            return await ComputeWithRHashAsync(path, algorithm, cancellation, progress);
        string executable = Path.Combine(AppContext.BaseDirectory, "tools", "7zip", "7z.exe");
        if (!File.Exists(executable)) throw new FileNotFoundException(@"找不到 7-Zip ZS 校验组件，请保留软件目录中的 tools\7zip 文件夹。", executable);

        string fullPath = Path.GetFullPath(path);
        long length = new FileInfo(fullPath).Length;
        var result = await ProcessRunner.RunAsync(executable, ["h", "-sccUTF-8", "-scrc" + algorithm, "--", fullPath], Path.GetDirectoryName(fullPath)!, cancellation);
        if (result.Code != 0) throw new IOException($"7-Zip ZS 计算 {algorithm} 失败：{result.Error} {result.Output}".Trim());

        Match digest = Regex.Match(result.Output + Environment.NewLine + result.Error, $"(?im)^\\s*{Regex.Escape(algorithm)}\\s+for data:\\s*([0-9a-f]+)\\s*$");
        if (!digest.Success) throw new IOException($"7-Zip ZS 未返回可识别的 {algorithm} 校验码。");
        string value = digest.Groups[1].Value.ToUpperInvariant();
        if (value.Length != Resolve(algorithm).HexLength) throw new IOException($"7-Zip ZS 返回的 {algorithm} 校验码长度异常。");
        progress?.Report(length);
        return value;
    }

    private static readonly HashSet<string> SevenZipAlgorithms = new(StringComparer.Ordinal)
    { "CRC32", "CRC64", "SHA256", "SHA512", "SHA384", "SHA1", "SHA3-224", "SHA3-256", "SHA3-384", "SHA3-512", "SHA512-224", "SHA512-256", "BLAKE2sp", "BLAKE3", "MD2", "MD4", "MD5", "XXH32", "XXH64", "XXH3-64", "XXH3-128" };

    private static async Task<string> ComputeWithRHashAsync(string path, string algorithm, CancellationToken cancellation, IProgress<long>? progress)
    {
        string library = Path.Combine(AppContext.BaseDirectory, "tools", "checksum", "librhash.dll");
        if (!File.Exists(library)) throw new FileNotFoundException(@"找不到 LibRHash 校验组件，请保留软件目录中的 tools\checksum 文件夹。", library);
        uint id = RHashNative.GetAlgorithmId(algorithm);
        RHashNative.Initialize(library);
        IntPtr context = RHashNative.rhash_init(id);
        if (context == IntPtr.Zero) throw new IOException($"LibRHash 无法初始化 {algorithm}。");
        try
        {
            string fullPath = Path.GetFullPath(path);
            long length = new FileInfo(fullPath).Length;
            if (algorithm == "BTIH")
            {
                if (RHashNative.rhash_torrent_add_file(context, Path.GetFileName(fullPath), (ulong)length) == 0)
                    throw new IOException("LibRHash 无法为单文件种子设置 BTIH 元数据。");
                RHashNative.rhash_torrent_set_batch_size(context, (ulong)length);
            }
            await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
            byte[] buffer = new byte[1024 * 1024]; long total = 0; int count;
            while ((count = await stream.ReadAsync(buffer, cancellation)) > 0)
            {
                cancellation.ThrowIfCancellationRequested();
                if (RHashNative.rhash_update(context, buffer, (nuint)count) != 0) throw new IOException($"LibRHash 计算 {algorithm} 失败。");
                total += count; progress?.Report(total);
            }
            cancellation.ThrowIfCancellationRequested();
            if (RHashNative.rhash_final(context, IntPtr.Zero) != 0) throw new IOException($"LibRHash 完成 {algorithm} 计算失败。");
            byte[] output = new byte[Resolve(algorithm).HexLength + 1];
            nuint written = RHashNative.rhash_print(output, context, id, 0x02 | 0x08); // hexadecimal, uppercase
            if (written != (nuint)Resolve(algorithm).HexLength) throw new IOException($"LibRHash 返回的 {algorithm} 校验码长度异常。");
            return Encoding.ASCII.GetString(output, 0, (int)written);
        }
        finally { RHashNative.rhash_free(context); }
    }

    private static async Task<byte[]> ShakeFileAsync(string path, int strength, int outputLength, CancellationToken cancellation, IProgress<long>? progress)
    {
        await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        var hash = new ShakeAccumulator(strength, outputLength); byte[] buffer = new byte[1024 * 1024]; long read = 0; int count;
        while ((count = await stream.ReadAsync(buffer, cancellation)) > 0)
        { cancellation.ThrowIfCancellationRequested(); hash.Append(buffer.AsSpan(0, count)); read += count; progress?.Report(read); }
        return hash.Finish();
    }

    private static async Task<string> ComputeSm3Async(string path, CancellationToken cancellation, IProgress<long>? progress)
    {
        await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        var hash = new Sm3Accumulator(); byte[] buffer = new byte[1024 * 1024]; long read = 0; int count;
        while ((count = await stream.ReadAsync(buffer, cancellation)) > 0)
        { cancellation.ThrowIfCancellationRequested(); hash.Append(buffer.AsSpan(0, count)); read += count; progress?.Report(read); }
        return Convert.ToHexString(hash.Finish());
    }

    private static async Task<string> ComputePeaZipChecksumAsync(string path, string algorithm, CancellationToken cancellation, IProgress<long>? progress)
    {
        await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        byte[] buffer = new byte[1024 * 1024]; long read = 0; int count;
        uint adlerA = 1, adlerB = 0; ushort crc16 = 0; uint crc24 = 0xB704CE;
        while ((count = await stream.ReadAsync(buffer, cancellation)) > 0)
        {
            cancellation.ThrowIfCancellationRequested();
            if (algorithm == "ADLER32")
            {
                const uint Base = 65521, MaxBlock = 5552;
                for (int offset = 0; offset < count;)
                {
                    int blockLength = (int)Math.Min(MaxBlock, (uint)(count - offset)); int end = offset + blockLength;
                    for (; offset < end; offset++) { adlerA += buffer[offset]; adlerB += adlerA; }
                    adlerA %= Base; adlerB %= Base;
                }
            }
            else if (algorithm == "CRC16")
                for (int i = 0; i < count; i++) crc16 = (ushort)((crc16 << 8) ^ Crc16CcittTable[((crc16 >> 8) ^ buffer[i]) & 0xFF]);
            else
                for (int i = 0; i < count; i++) crc24 = ((crc24 << 8) ^ Crc24OpenPgpTable[((crc24 >> 16) ^ buffer[i]) & 0xFF]) & 0xFFFFFF;
            read += count; progress?.Report(read);
        }
        return algorithm switch { "ADLER32" => ((adlerB << 16) | adlerA).ToString("X8"), "CRC16" => crc16.ToString("X4"), _ => (crc24 & 0xFFFFFF).ToString("X6") };
    }

    private static class RHashNative
    {
        private const string LibraryName = "librhash.dll";
        private static int resolverInstalled;
        internal static void Initialize(string fullPath)
        {
            if (Interlocked.Exchange(ref resolverInstalled, 1) == 0)
                NativeLibrary.SetDllImportResolver(typeof(ChecksumService).Assembly, (name, assembly, searchPath) => name == LibraryName ? NativeLibrary.Load(fullPath) : IntPtr.Zero);
            rhash_library_init();
        }
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern void rhash_library_init();
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern IntPtr rhash_init(uint algorithm);
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern int rhash_update(IntPtr context, [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] data, nuint length);
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern int rhash_final(IntPtr context, IntPtr firstResult);
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern void rhash_free(IntPtr context);
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern nuint rhash_print([System.Runtime.InteropServices.Out] byte[] output, IntPtr context, uint algorithm, int flags);
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern int rhash_torrent_add_file(IntPtr context, [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPUTF8Str)] string path, ulong size);
        [System.Runtime.InteropServices.DllImport(LibraryName, CallingConvention = System.Runtime.InteropServices.CallingConvention.Cdecl)] internal static extern void rhash_torrent_set_batch_size(IntPtr context, ulong size);

        internal static uint GetAlgorithmId(string algorithm) => algorithm switch
        {
            "TIGER" => 0x80000004, "TTH" => 0x80000005, "BTIH" => 0x80000006, "ED2K" => 0x80000007, "AICH" => 0x80000008,
            "WHIRLPOOL" => 0x80000009, "RIPEMD160" => 0x8000000A, "GOST94" => 0x8000000B, "GOST94-CRYPTOPRO" => 0x8000000C,
            "HAS160" => 0x8000000D, "GOST12-256" => 0x8000000E, "GOST12-512" => 0x8000000F, "SHA224" => 0x80000010,
            "EDONR256" => 0x80000014, "EDONR512" => 0x80000015, "EDONR224" => 0x80000025, "EDONR384" => 0x80000026, "TIGER2" => 0x80000024, "CRC32C" => 0x8000001A,
            "SNEFRU128" => 0x8000001B, "SNEFRU256" => 0x8000001C, "BLAKE2S" => 0x8000001D, "BLAKE2B" => 0x8000001E,
            "CRC64-ECMA" => 0x80000020, "CRC64-NVME" => 0x80000021, "CRC64-WE" => 0x80000022, "CRC64-XZ" => 0x80000023,
            _ => throw new ArgumentException("不支持的 LibRHash 算法：" + algorithm)
        };
    }

    public static async Task<IReadOnlyList<ChecksumItem>> ComputeManyAsync(IEnumerable<string> paths, string algorithm, CancellationToken cancellation = default, IProgress<(int Index, int Total, long Read, long Length, string Path)>? progress = null)
    {
        string[] files = paths.Where(File.Exists).Select(Path.GetFullPath).Distinct(StringComparer.OrdinalIgnoreCase).ToArray(); var result = new List<ChecksumItem>(files.Length);
        for (int index = 0; index < files.Length; index++) { string file = files[index]; long length = new FileInfo(file).Length; string hash = await ComputeAsync(file, algorithm, cancellation, new Progress<long>(read => progress?.Report((index + 1, files.Length, read, length, file)))); result.Add(new(file, hash)); }
        return result;
    }

    public static async Task WriteManifestAsync(IEnumerable<ChecksumItem> items, string algorithm, string output, CancellationToken cancellation = default)
    {
        var list = items.ToArray(); if (list.Length == 0) throw new IOException("没有可写入校验码的文件。");
        string manifest = Path.GetFullPath(output), parent = Path.GetDirectoryName(manifest)!; Directory.CreateDirectory(parent);
        if (list.Any(item => Path.GetFullPath(item.Path).Equals(manifest, StringComparison.OrdinalIgnoreCase))) throw new IOException("校验码清单不能覆盖输入文件。");
        string temporary = manifest + ".tmp-" + Guid.NewGuid().ToString("N");
        try
        {
            await using (var stream = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None, 64 * 1024, true))
            await using (var writer = new StreamWriter(stream, new UTF8Encoding(false)))
            {
                await writer.WriteLineAsync($"# wushiZIP checksum manifest; algorithm={Resolve(algorithm).Id}");
                foreach (var item in list) { cancellation.ThrowIfCancellationRequested(); string relative = Path.GetRelativePath(parent, item.Path).Replace('\\', '/'); await writer.WriteLineAsync($"{item.Hash} *{relative}"); }
            }
            cancellation.ThrowIfCancellationRequested(); File.Move(temporary, manifest, true);
        }
        finally { try { if (File.Exists(temporary)) File.Delete(temporary); } catch { } }
    }

    public static async Task<ChecksumVerificationResult> VerifyManifestAsync(string manifest, string algorithm, CancellationToken cancellation = default, IProgress<(int Index, int Total, string Path)>? progress = null)
    {
        string file = Path.GetFullPath(manifest); if (!File.Exists(file)) throw new FileNotFoundException("找不到校验码文件。", file); string root = Path.GetDirectoryName(file)!;
        var entries = new List<(string Hash, string Path)>();
        var errors = new List<string>(); var expected = Resolve(algorithm);
        foreach (string raw in await File.ReadAllLinesAsync(file, Encoding.UTF8, cancellation)) { string line = raw.Trim(); if (line.Length == 0 || line.StartsWith('#')) continue; Match match = Regex.Match(line, @"^(?<hash>[0-9A-Fa-f]+)\s+\*?(?<path>.+)$"); if (!match.Success) { errors.Add("无法识别校验码行：" + line); continue; } string hash = match.Groups["hash"].Value; if (hash.Length != expected.HexLength) { errors.Add("校验码长度与所选算法不匹配：" + match.Groups["path"].Value); continue; } string path = match.Groups["path"].Value.Trim(); if (!Path.IsPathFullyQualified(path)) path = Path.Combine(root, path.Replace('/', Path.DirectorySeparatorChar)); entries.Add((hash, Path.GetFullPath(path))); }
        if (entries.Count == 0 && errors.Count == 0) errors.Add("校验码文件中没有可验证的记录。");
        int passed = 0;
        for (int i = 0; i < entries.Count; i++) { cancellation.ThrowIfCancellationRequested(); var entry = entries[i]; progress?.Report((i + 1, entries.Count, entry.Path)); try { if (!File.Exists(entry.Path)) { errors.Add($"缺少文件：{entry.Path}"); continue; } string actual = await ComputeAsync(entry.Path, algorithm, cancellation); if (!actual.Equals(entry.Hash, StringComparison.OrdinalIgnoreCase)) errors.Add($"校验失败：{entry.Path}"); else passed++; } catch (Exception error) { errors.Add($"无法校验 {entry.Path}：{error.Message}"); } }
        return new(entries.Count + errors.Count, passed, errors);
    }

    private static uint[] BuildCrc32Table()
    {
        var table = new uint[256];
        for (uint value = 0; value < table.Length; value++) { uint crc = value; for (int bit = 0; bit < 8; bit++) crc = (crc >> 1) ^ (0xEDB88320u & (uint)-(int)(crc & 1)); table[value] = crc; }
        return table;
    }

    private static ushort[] BuildCrc16CcittTable()
    {
        var table = new ushort[256];
        for (int value = 0; value < table.Length; value++)
        {
            ushort crc = (ushort)(value << 8);
            for (int bit = 0; bit < 8; bit++) crc = (ushort)((crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1);
            table[value] = crc;
        }
        return table;
    }

    private static uint[] BuildCrc24OpenPgpTable()
    {
        var table = new uint[256];
        for (int value = 0; value < table.Length; value++)
        {
            uint crc = (uint)value << 16;
            for (int bit = 0; bit < 8; bit++) crc = ((crc & 0x800000) != 0 ? (crc << 1) ^ 0x864CFB : crc << 1) & 0xFFFFFF;
            table[value] = crc;
        }
        return table;
    }

}
