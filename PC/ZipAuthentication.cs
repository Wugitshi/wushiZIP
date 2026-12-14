using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace WushiZip;

// SharpCompress 0.39 reads WinZip AES payloads but does not verify their MAC.
// Authenticate every AES entry before allowing the UTF-8 compatibility fallback.
internal static class ZipAuthentication
{
    private static ushort U16(byte[] b, int p) => BinaryPrimitives.ReadUInt16LittleEndian(b.AsSpan(p, 2));
    private static uint U32(byte[] b, int p) => BinaryPrimitives.ReadUInt32LittleEndian(b.AsSpan(p, 4));
    private static ulong U64(byte[] b, int p) => BinaryPrimitives.ReadUInt64LittleEndian(b.AsSpan(p, 8));
    private static long Long(ulong value) => value <= long.MaxValue ? (long)value : throw new IOException("ZIP 位置超出支持范围。");
    private static byte[] Read(FileStream stream, int count) { var b = new byte[count]; stream.ReadExactly(b); return b; }
    public static bool HasEntries(string path)
    {
        using var stream = File.OpenRead(path);
        return ZipDirectory.Read(stream).Entries > 0;
    }
    public static bool HasEncryptedEntries(string path)
    {
        using var stream = File.OpenRead(path);
        var directory = ZipDirectory.Read(stream);
        stream.Position = directory.CentralStart;
        for(long i=0;i<directory.Entries;i++)
        {byte[] header=Read(stream,46);if(U32(header,0)!=0x02014b50)throw new IOException("ZIP 目录无效。");if((U16(header,8)&1)!=0)return true;stream.Position+=U16(header,28)+U16(header,30)+U16(header,32);}
        return false;
    }
    public static void Verify(string path, string password, Encoding encoding, CancellationToken cancellation)
    {
        using var stream = File.OpenRead(path);
        var directory = ZipDirectory.Read(stream, cancellation);
        stream.Position = directory.CentralStart;
        for (long index = 0; index < directory.Entries; index++)
        {
            cancellation.ThrowIfCancellationRequested();
            byte[] header = Read(stream, 46);
            if (U32(header, 0) != 0x02014b50) throw new IOException("ZIP 目录记录无效。");
            if ((U32(header, 38) >> 16 & 0xf000) == 0xa000) throw new IOException("ZIP 包含文件系统链接。");
            ushort method = U16(header, 10);
            long compressedSize = U32(header, 20), localOffset = U32(header, 42);
            int nameLength = U16(header, 28), extraLength = U16(header, 30), commentLength = U16(header, 32);
            Read(stream, nameLength); byte[] extra = Read(stream, extraLength); stream.Position += commentLength;
            long next = stream.Position;
            int strength = 0;
            for (int i = 0; i + 4 <= extra.Length;)
            {
                int id = U16(extra, i), length = U16(extra, i + 2), start = i + 4;
                if (start + length > extra.Length) throw new IOException("ZIP 扩展字段不完整。");
                if (id == 0x9901 && length >= 7 && extra[start + 2] == 'A' && extra[start + 3] == 'E') strength = extra[start + 4];
                if (id == 1)
                {
                    int at = start;
                    if (U32(header, 24) == uint.MaxValue) at += 8;
                    if (compressedSize == uint.MaxValue) { if (at + 8 > start + length) throw new IOException(); compressedSize = Long(U64(extra, at)); at += 8; }
                    if (localOffset == uint.MaxValue) { if (at + 8 > start + length) throw new IOException(); localOffset = Long(U64(extra, at)); }
                }
                i = start + length;
            }
            if (method == 99)
            {
                if (strength is < 1 or > 3) throw new IOException("ZIP AES 参数无效。");
                stream.Position = checked(directory.Prefix + localOffset);
                byte[] local = Read(stream, 30);
                if (U32(local, 0) != 0x04034b50) throw new IOException("ZIP 文件记录无效。");
                stream.Position += U16(local, 26) + U16(local, 28);
                int keySize = strength switch { 1 => 16, 2 => 24, _ => 32 }, saltSize = keySize / 2;
                long encryptedSize = compressedSize - saltSize - 2 - 10;
                if (encryptedSize < 0 || encryptedSize > stream.Length - stream.Position - saltSize - 12) throw new IOException("ZIP AES 内容不完整。");
                byte[] salt = Read(stream, saltSize), verifier = Read(stream, 2);
                byte[] derived = Rfc2898DeriveBytes.Pbkdf2(encoding.GetBytes(password), salt, 1000, HashAlgorithmName.SHA1, 2 * keySize + 2);
                try
                {
                    if (!CryptographicOperations.FixedTimeEquals(derived.AsSpan(2 * keySize, 2), verifier)) throw new IOException("ZIP 密码不正确。");
                    using var mac = IncrementalHash.CreateHMAC(HashAlgorithmName.SHA1, derived.AsSpan(keySize, keySize));
                    byte[] buffer = new byte[1024 * 1024];
                    while (encryptedSize > 0)
                    {
                        cancellation.ThrowIfCancellationRequested();
                        int count = (int)Math.Min(buffer.Length, encryptedSize); stream.ReadExactly(buffer.AsSpan(0, count)); mac.AppendData(buffer.AsSpan(0, count)); encryptedSize -= count;
                    }
                    byte[] expected = Read(stream, 10), actual = mac.GetHashAndReset();
                    if (!CryptographicOperations.FixedTimeEquals(actual.AsSpan(0, 10), expected)) throw new IOException("ZIP AES 完整性校验失败。");
                }
                finally { CryptographicOperations.ZeroMemory(derived); }
            }
            stream.Position = next;
        }
    }
    private static readonly uint[] CrcTable = CreateCrcTable();
    private static uint[] CreateCrcTable()
    {
        uint[] table = new uint[8 * 256];
        for (int index = 0; index < 256; index++)
        {
            uint value = (uint)index;
            for (int bit = 0; bit < 8; bit++) value = (value >> 1) ^ ((value & 1) == 0 ? 0 : 0xedb88320u);
            table[index] = value;
        }
        for (int index = 0; index < 256; index++)
        {
            uint value = table[index];
            for (int slice = 1; slice < 8; slice++)
            { value = (value >> 8) ^ table[(byte)value]; table[slice * 256 + index] = value; }
        }
        return table;
    }
    public static uint UpdateCrc(uint crc, ReadOnlySpan<byte> data)
    {
        int offset = 0;
        for (; offset <= data.Length - 8; offset += 8)
        {
            uint first = BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(offset, 4)) ^ crc;
            uint second = BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(offset + 4, 4));
            crc = CrcTable[7 * 256 + (byte)first] ^ CrcTable[6 * 256 + (byte)(first >> 8)]
                ^ CrcTable[5 * 256 + (byte)(first >> 16)] ^ CrcTable[4 * 256 + (byte)(first >> 24)]
                ^ CrcTable[3 * 256 + (byte)second] ^ CrcTable[2 * 256 + (byte)(second >> 8)]
                ^ CrcTable[256 + (byte)(second >> 16)] ^ CrcTable[(byte)(second >> 24)];
        }
        for (; offset < data.Length; offset++) crc = (crc >> 8) ^ CrcTable[(byte)(crc ^ data[offset])];
        return crc;
    }
}
