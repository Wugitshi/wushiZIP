using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using SharpCompress.Common;
using SharpCompress.Readers;

namespace WushiZip;

/// <summary>Encrypted ZIP with explicit password bytes; unencrypted entries remain library-decoded.</summary>
public static class AesZipDecoder
{
    private const long SizeLimit = 50L * 1024 * 1024 * 1024;
    private sealed record CentralEntry(long LocalOffset, long CompressedSize, long Size,
        uint Crc, ushort Flags, ushort Method, ushort ModifiedTime, ushort AesVersion, int Strength, ushort ActualMethod);

    public static async Task ExtractAsync(string file, string output, string password,
        Encoding encoding, CancellationToken cancel, Action<string, int>? progress = null)
    {
        cancel.ThrowIfCancellationRequested();
        string root = Path.GetFullPath(output);
        if (root.Length > (Path.GetPathRoot(root)?.Length ?? 0))
            root = root.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        var records = ReadCentralDirectory(file, cancel, out var directory);
        using var archiveFile = File.OpenRead(file);
        using Stream archiveSource = new PrefixStream(archiveFile, directory.Prefix, directory.ArchiveEnd - directory.Prefix);
        using var archive = SharpCompress.Archives.Zip.ZipArchive.Open(archiveSource,
            new ReaderOptions { Password = password, LeaveStreamOpen = true, ArchiveEncoding = new ArchiveEncoding { Password = encoding } });
        var entries = archive.Entries.ToArray();
        if (entries.Length != records.Count || entries.Length > 100000)
            throw new IOException("ZIP 目录记录不一致或条目过多。");

        // Validate the complete plan before creating any entry or decrypting data.
        long total = 0, largestCompressed = 0, totalWork = 0;
        var paths = new string[entries.Length];
        for (int index = 0; index < entries.Length; index++)
        {
            var entry = entries[index]; var record = records[index];
            string key = entry.Key ?? "";
            paths[index] = SafePath(root, key);
            if (record.Size != entry.Size || record.Size < 0 || record.CompressedSize < 0)
                throw new IOException("ZIP 文件大小记录不一致。");
            total = checked(total + record.Size);
            bool encrypted = record.Method == 99 || (record.Flags & 1) != 0;
            totalWork = checked(totalWork + (encrypted ? record.CompressedSize : 0)
                + (encrypted && record.ActualMethod == 0 ? 0 : record.Size));
            if (total > SizeLimit) throw new IOException("单层解压大小超过 50 GB。");
            if (record.Method == 99)
            {
                if (record.Strength is < 1 or > 3 || record.AesVersion is < 1 or > 2 || (record.Flags & 1) == 0)
                    throw new IOException("ZIP AES 参数无效。");
                if (record.ActualMethod != 0) largestCompressed = Math.Max(largestCompressed, record.CompressedSize);
            }
            if ((record.Method == 99 || (record.Flags & 1) != 0) && record.ActualMethod is not (0 or 8 or 9 or 12))
                throw new IOException($"所选密码编码暂不支持此加密 ZIP 压缩方法（编号 {record.ActualMethod}）；支持存储、Deflate、Deflate64 和 BZip2。");
            if ((record.Flags & 1) != 0 && record.ActualMethod != 0) largestCompressed = Math.Max(largestCompressed, record.CompressedSize);
            if (entry.IsDirectory && record.Size != 0) throw new IOException("ZIP 目录条目包含异常数据。");
        }
        Directory.CreateDirectory(root);
        AssertNotLink(root);
        try
        {
            var drive = new DriveInfo(Path.GetPathRoot(root)!);
            if (drive.IsReady && drive.AvailableFreeSpace < checked(total + largestCompressed + 64 * 1024 * 1024))
                throw new IOException("输出磁盘空间不足。");
        }
        catch (ArgumentException) { } // A UNC share can have no DriveInfo root.

        long completed = 0, lastReport = 0;
        void Report(string phase, long done, bool force = false)
        {
            if (progress == null) return;
            long now = Stopwatch.GetTimestamp();
            if (!force && now - lastReport < Stopwatch.Frequency / 5) return;
            lastReport = now;
            int percent = totalWork == 0 ? 100 : (int)Math.Clamp((completed + done) * 100.0 / totalWork, 0, 100);
            progress(phase + $"（{percent}%）", percent);
        }
        for (int index = 0; index < entries.Length; index++)
        {
            cancel.ThrowIfCancellationRequested();
            var entry = entries[index]; var record = records[index];
            string target = paths[index];
            if (entry.IsDirectory) { CreateSafeDirectory(root, target); continue; }
            CreateSafeDirectory(root, Path.GetDirectoryName(target)!);
            target = UniqueFile(target);
            if (record.Method != 99 && (record.Flags & 1) == 0)
            {
                string phase = "解压并校验 ZIP：" + entry.Key;
                Report(phase, 0, true);
                using var stream = entry.OpenEntryStream();
                await CopyAndVerify(stream, target, record.Size, record.Crc, true, cancel, done => Report(phase, done));
                completed += record.Size;
                Report(phase, 0, true);
                continue;
            }

            string decryptPhase = "解密并校验 ZIP：" + entry.Key;
            Report(decryptPhase, 0, true);
            // Stored entries need no intermediate compressed file. Authenticate,
            // decrypt and check their CRC in the same sequential pass.
            if (record.ActualMethod == 0)
            {
                if (record.Method == 99) await DecryptCompressed(file, target, password, encoding, record, cancel, true, done => Report(decryptPhase, done));
                else await DecryptZipCrypto(file, target, password, encoding, record, cancel, true, done => Report(decryptPhase, done));
                completed += record.CompressedSize;
                Report(decryptPhase, 0, true);
                continue;
            }

            string compressed = Path.Combine(root, ".wushizip-aes-" + Guid.NewGuid().ToString("N") + ".tmp");
            try
            {
                if (record.Method == 99) await DecryptCompressed(file, compressed, password, encoding, record, cancel, false, done => Report(decryptPhase, done));
                else await DecryptZipCrypto(file, compressed, password, encoding, record, cancel, false, done => Report(decryptPhase, done));
                completed += record.CompressedSize;
                string phase = "解压并校验 ZIP：" + entry.Key;
                Report(phase, 0, true);
                await using var raw = File.OpenRead(compressed);
                using Stream decoded = record.ActualMethod switch
                {
                    0 => raw,
                    8 => new DeflateStream(raw, CompressionMode.Decompress, leaveOpen: true),
                    9 => new SharpCompress.Compressors.Deflate64.Deflate64Stream(raw, SharpCompress.Compressors.CompressionMode.Decompress),
                    12 => new SharpCompress.Compressors.BZip2.BZip2Stream(raw, SharpCompress.Compressors.CompressionMode.Decompress, false),
                    _ => throw new IOException("不支持的 ZIP AES 压缩方法。")
                };
                // AE-2 authenticates with its MAC and intentionally stores no CRC.
                await CopyAndVerify(decoded, target, record.Size, record.Crc, record.Method != 99 || record.AesVersion != 2, cancel, done => Report(phase, done));
                completed += record.Size;
                Report(phase, 0, true);
            }
            finally { if (File.Exists(compressed)) File.Delete(compressed); }
        }
    }

    private static async Task DecryptZipCrypto(string file, string output, string password,
        Encoding encoding, CentralEntry record, CancellationToken cancel, bool stored, Action<long>? progress)
    {
        using var source = File.OpenRead(file); source.Position = record.LocalOffset;
        byte[] local = Read(source, 30);
        if (U32(local, 0) != 0x04034b50 || U16(local, 8) != record.Method)
            throw new IOException("ZIP 本地文件记录无效。");
        source.Position = checked(source.Position + U16(local, 26) + U16(local, 28));
        if (record.CompressedSize < 12 || record.CompressedSize > source.Length - source.Position)
            throw new IOException("ZipCrypto 内容不完整。");
        if (stored && record.CompressedSize - 12 != record.Size) throw new IOException("ZIP 文件大小校验失败。");
        byte[] passwordBytes = encoding.GetBytes(password);
        using var keys = new ZipCryptoKeys();
        try { foreach (byte value in passwordBytes) keys.Update(value); }
        finally { CryptographicOperations.ZeroMemory(passwordBytes); }
        byte[] header = Read(source, 12);
        for (int at = 0; at < header.Length; at++) header[at] = keys.Decrypt(header[at]);
        byte expected = (record.Flags & 8) != 0 ? (byte)(record.ModifiedTime >> 8) : (byte)(record.Crc >> 24);
        if (header[11] != expected) throw new ZipPasswordException("ZIP 密码或密码编码不正确。");
        await using var destination = new FileStream(output, FileMode.CreateNew, FileAccess.Write,
            FileShare.None, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        byte[] buffer = new byte[1024 * 1024]; long remaining = record.CompressedSize - 12; uint crc = uint.MaxValue;
        while (remaining > 0)
        {
            cancel.ThrowIfCancellationRequested(); int count = (int)Math.Min(buffer.Length, remaining);
            await source.ReadExactlyAsync(buffer.AsMemory(0, count), cancel);
            for (int at = 0; at < count; at++) buffer[at] = keys.Decrypt(buffer[at]);
            if (stored) crc = ZipAuthentication.UpdateCrc(crc, buffer.AsSpan(0, count));
            await destination.WriteAsync(buffer.AsMemory(0, count), cancel); remaining -= count;
            progress?.Invoke(record.CompressedSize - remaining);
        }
        if (stored && ~crc != record.Crc) throw new IOException("ZIP CRC 校验失败。");
        keys.Clear();
    }

    private sealed class ZipCryptoKeys : IDisposable
    {
        private uint first = 0x12345678, second = 0x23456789, third = 0x34567890;
        private static readonly uint[] CrcTable = CreateTable();
        private static uint[] CreateTable()
        {
            uint[] table = new uint[256];
            for (uint at = 0; at < 256; at++)
            { uint value = at; for (int bit = 0; bit < 8; bit++) value = (value >> 1) ^ ((value & 1) == 0 ? 0 : 0xedb88320u); table[at] = value; }
            return table;
        }
        public void Update(byte value)
        {
            first = (first >> 8) ^ CrcTable[(first ^ value) & 255];
            second = unchecked((second + (byte)first) * 134775813u + 1);
            third = (third >> 8) ^ CrcTable[(third ^ (byte)(second >> 24)) & 255];
        }
        public byte Decrypt(byte value)
        { uint temp = (third & 0xffff) | 2; byte plain = (byte)(value ^ ((temp * (temp ^ 1)) >> 8)); Update(plain); return plain; }
        public void Clear() { first = second = third = 0; }
        public void Dispose() => Clear();
    }

    private static async Task CopyAndVerify(Stream input, string target, long size, uint expectedCrc,
        bool checkCrc, CancellationToken cancel, Action<long>? progress)
    {
        await using var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write,
            FileShare.None, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        byte[] buffer = new byte[1024 * 1024]; uint crc = uint.MaxValue;
        int count;
        while ((count = await input.ReadAsync(buffer, cancel)) != 0)
        {
            if (output.Length > size - count) throw new IOException("ZIP 文件大小超出目录记录。");
            if (checkCrc) crc = ZipAuthentication.UpdateCrc(crc, buffer.AsSpan(0, count));
            await output.WriteAsync(buffer.AsMemory(0, count), cancel);
            progress?.Invoke(output.Length);
        }
        if (output.Length != size) throw new IOException("ZIP 文件大小校验失败。");
        if (checkCrc && ~crc != expectedCrc) throw new IOException("ZIP CRC 校验失败。");
    }

    private static async Task DecryptCompressed(string file, string output, string password,
        Encoding encoding, CentralEntry record, CancellationToken cancel, bool stored, Action<long>? progress)
    {
        using var source = File.OpenRead(file);
        source.Position = record.LocalOffset;
        byte[] local = Read(source, 30);
        if (U32(local, 0) != 0x04034b50 || U16(local, 8) != 99)
            throw new IOException("ZIP AES 本地文件记录无效。");
        source.Position = checked(source.Position + U16(local, 26) + U16(local, 28));
        int keySize = record.Strength switch { 1 => 16, 2 => 24, 3 => 32, _ => throw new IOException("ZIP AES 密钥长度无效。") };
        int saltSize = keySize / 2;
        long encryptedSize = record.CompressedSize - saltSize - 12;
        if (encryptedSize < 0 || record.CompressedSize > source.Length - source.Position)
            throw new IOException("ZIP AES 内容不完整。");
        if (stored && encryptedSize != record.Size) throw new IOException("ZIP 文件大小校验失败。");
        byte[] salt = Read(source, saltSize), verifier = Read(source, 2);
        byte[] passwordBytes = encoding.GetBytes(password), derived = [];
        try
        {
            derived = Rfc2898DeriveBytes.Pbkdf2(passwordBytes, salt, 1000, HashAlgorithmName.SHA1, 2 * keySize + 2);
            if (!CryptographicOperations.FixedTimeEquals(verifier, derived.AsSpan(2 * keySize, 2)))
                throw new ZipPasswordException("ZIP 密码或密码编码不正确。");
            using var mac = IncrementalHash.CreateHMAC(HashAlgorithmName.SHA1, derived.AsSpan(keySize, keySize));
            using var aes = Aes.Create(); aes.Mode = CipherMode.ECB; aes.Padding = PaddingMode.None;
            byte[] key = derived.AsSpan(0, keySize).ToArray();
            try { aes.Key = key; } finally { CryptographicOperations.ZeroMemory(key); }
            using var transformer = aes.CreateEncryptor();
            await using var destination = new FileStream(output, FileMode.CreateNew, FileAccess.Write,
                FileShare.None, 1024 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
            byte[] cipher = new byte[1024 * 1024], counters = new byte[1024 * 1024], keystream = new byte[1024 * 1024];
            uint counter = 1, crc = uint.MaxValue;
            while (encryptedSize > 0)
            {
                cancel.ThrowIfCancellationRequested();
                int count = (int)Math.Min(cipher.Length, encryptedSize);
                await source.ReadExactlyAsync(cipher.AsMemory(0, count), cancel);
                mac.AppendData(cipher.AsSpan(0, count));
                int aligned = (count + 15) & ~15;
                for (int offset = 0; offset < aligned; offset += 16)
                {
                    if (counter == 0) throw new IOException("ZIP AES 计数器超出支持范围。");
                    BinaryPrimitives.WriteUInt32LittleEndian(counters.AsSpan(offset, 4), counter++);
                }
                transformer.TransformBlock(counters, 0, aligned, keystream, 0);
                for (int offset = 0; offset < count; offset++) cipher[offset] ^= keystream[offset];
                if (stored && record.AesVersion != 2) crc = ZipAuthentication.UpdateCrc(crc, cipher.AsSpan(0, count));
                await destination.WriteAsync(cipher.AsMemory(0, count), cancel);
                encryptedSize -= count;
                progress?.Invoke(record.CompressedSize - encryptedSize);
            }
            byte[] authentication = Read(source, 10), actual = mac.GetHashAndReset();
            if (!CryptographicOperations.FixedTimeEquals(authentication, actual.AsSpan(0, 10)))
                throw new IOException("ZIP AES 完整性校验失败。");
            if (stored && record.AesVersion != 2 && ~crc != record.Crc) throw new IOException("ZIP CRC 校验失败。");
        }
        finally
        {
            CryptographicOperations.ZeroMemory(passwordBytes);
            CryptographicOperations.ZeroMemory(derived);
        }
    }

    private static List<CentralEntry> ReadCentralDirectory(string file, CancellationToken cancel, out ZipDirectory directory)
    {
        using var source = File.OpenRead(file);
        directory = ZipDirectory.Read(source, cancel);
        long prefix = directory.Prefix, centralStart = directory.CentralStart, size = directory.CentralSize, count = directory.Entries;
        source.Position = centralStart;
        var records = new List<CentralEntry>((int)count);
        for (long index = 0; index < count; index++)
        {
            cancel.ThrowIfCancellationRequested();
            byte[] header = Read(source, 46);
            if (U32(header, 0) != 0x02014b50) throw new IOException("ZIP 中央目录记录无效。");
            if ((U32(header, 38) >> 16 & 0xf000) == 0xa000) throw new IOException("ZIP 包含文件系统链接。");
            long compressed = U32(header, 20), unpacked = U32(header, 24), local = U32(header, 42);
            int nameSize = U16(header, 28), extraSize = U16(header, 30), commentSize = U16(header, 32);
            Read(source, nameSize); byte[] extra = Read(source, extraSize);
            source.Position = checked(source.Position + commentSize);
            ushort aesVersion = 0, actualMethod = U16(header, 10); int strength = 0;
            for (int at = 0; at + 4 <= extra.Length;)
            {
                int tag = U16(extra, at), length = U16(extra, at + 2), start = at + 4;
                if (start + length > extra.Length) throw new IOException("ZIP 扩展字段不完整。");
                if (tag == 0x9901 && length >= 7 && extra[start + 2] == 'A' && extra[start + 3] == 'E')
                { aesVersion = U16(extra, start); strength = extra[start + 4]; actualMethod = U16(extra, start + 5); }
                if (tag == 1)
                {
                    int cursor = start;
                    if (unpacked == uint.MaxValue) { unpacked = ExtraLong(extra, ref cursor, start + length); }
                    if (compressed == uint.MaxValue) { compressed = ExtraLong(extra, ref cursor, start + length); }
                    if (local == uint.MaxValue) { local = ExtraLong(extra, ref cursor, start + length); }
                }
                at = start + length;
            }
            long absoluteLocal = checked(prefix + local);
            if (absoluteLocal < 0 || absoluteLocal > centralStart - 30 || source.Position > centralStart + size)
                throw new IOException("ZIP 文件记录越界。");
            records.Add(new(absoluteLocal, compressed, unpacked, U32(header, 16), U16(header, 8), U16(header, 10), U16(header, 12), aesVersion, strength, actualMethod));
        }
        return records;
    }

    private static string SafePath(string root, string key)
    {
        key = key.Replace('/', Path.DirectorySeparatorChar).Replace('\\', Path.DirectorySeparatorChar);
        if (key.Length == 0 || Path.IsPathRooted(key) || key.Contains(':') || key.Split(Path.DirectorySeparatorChar).Any(segment => segment == ".."))
            throw new IOException("ZIP 包含不安全的输出路径。");
        foreach (string segment in key.Split(Path.DirectorySeparatorChar, StringSplitOptions.RemoveEmptyEntries))
        {
            if ((segment != "." && segment.TrimEnd(' ', '.').Length == 0) || segment.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0
                || System.Text.RegularExpressions.Regex.IsMatch(segment.TrimEnd(' ', '.'), @"^(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\.|$)", System.Text.RegularExpressions.RegexOptions.IgnoreCase))
                throw new IOException("ZIP 包含无效或保留的 Windows 输出路径。");
        }
        string target = Path.GetFullPath(Path.Combine(root, key));
        string prefix = Path.EndsInDirectorySeparator(root) ? root : root + Path.DirectorySeparatorChar;
        if (!target.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            throw new IOException("ZIP 输出路径超出任务目录。");
        return target;
    }
    private static void CreateSafeDirectory(string root, string directory)
    {
        if (directory.Equals(root, StringComparison.OrdinalIgnoreCase)) { AssertNotLink(root); return; }
        string relative = Path.GetRelativePath(root, directory), path = root;
        foreach (string segment in relative.Split(Path.DirectorySeparatorChar))
        {
            path = Path.Combine(path, segment);
            if (File.Exists(path)) throw new IOException("ZIP 中的目录与文件名称冲突。");
            Directory.CreateDirectory(path); AssertNotLink(path);
        }
    }
    private static void AssertNotLink(string path)
    { if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0) throw new IOException("ZIP 输出目录包含文件系统链接。"); }
    private static string UniqueFile(string path)
    {
        if (!File.Exists(path) && !Directory.Exists(path)) return path;
        string parent = Path.GetDirectoryName(path)!, stem = Path.GetFileNameWithoutExtension(path), extension = Path.GetExtension(path);
        int number = 2; string candidate;
        do { candidate = Path.Combine(parent, stem + " (" + number++ + ")" + extension); }
        while (File.Exists(candidate) || Directory.Exists(candidate));
        return candidate;
    }
    private static byte[] Read(FileStream stream, int count) { byte[] data = new byte[count]; stream.ReadExactly(data); return data; }
    private static ushort U16(byte[] data, int offset) => BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(offset, 2));
    private static uint U32(byte[] data, int offset) => BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(offset, 4));
    private static ulong U64(byte[] data, int offset) => BinaryPrimitives.ReadUInt64LittleEndian(data.AsSpan(offset, 8));
    private static long Long(ulong value) => value <= long.MaxValue ? (long)value : throw new IOException("ZIP64 大小超出支持范围。");
    private static long ExtraLong(byte[] data, ref int cursor, int limit)
    { if (cursor + 8 > limit) throw new IOException("ZIP64 扩展记录不完整。"); long value = Long(U64(data, cursor)); cursor += 8; return value; }

    // Present an appended ZIP as a seekable stream whose offset zero is its
    // first byte, without copying a potentially large MP4 cover or payload.
    private sealed class PrefixStream(FileStream source, long prefix, long length) : Stream
    {
        private long position;
        public override bool CanRead => true;
        public override bool CanSeek => true;
        public override bool CanWrite => false;
        public override long Length => length;
        public override long Position { get => position; set => Seek(value, SeekOrigin.Begin); }
        public override int Read(byte[] buffer, int offset, int count) => Read(buffer.AsSpan(offset, count));
        public override int Read(Span<byte> buffer)
        {
            if (position == Length) return 0;
            source.Position = prefix + position;
            int count = source.Read(buffer[..(int)Math.Min(buffer.Length, Length - position)]);
            position += count; return count;
        }
        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            if (position == Length) return 0;
            source.Position = prefix + position;
            int count = await source.ReadAsync(buffer[..(int)Math.Min(buffer.Length, Length - position)], cancellationToken);
            position += count; return count;
        }
        public override long Seek(long offset, SeekOrigin origin)
        {
            long next = checked((origin switch { SeekOrigin.Begin => 0, SeekOrigin.Current => position, SeekOrigin.End => Length, _ => throw new ArgumentException("无效的查找方式。") }) + offset);
            if (next < 0 || next > Length) throw new IOException("ZIP 读取位置超出文件范围。");
            position = next; return position;
        }
        public override void Flush() { }
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }
}
