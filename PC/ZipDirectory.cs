using System.Buffers.Binary;

namespace WushiZip;

internal sealed class ZipPasswordException(string message) : IOException(message);

// ZIPs hidden in media can have both a cover prefix and a short trailer.
// Locate and validate the directory, then expose only the archive's byte range.
internal sealed record ZipDirectory(long Prefix, long CentralStart, long CentralSize,
    long Entries, long ArchiveEnd)
{
    private const int MaximumTrailer = 1024 * 1024;
    private static ushort U16(byte[] data, int offset) => BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(offset, 2));
    private static uint U32(byte[] data, int offset) => BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(offset, 4));
    private static ulong U64(byte[] data, int offset) => BinaryPrimitives.ReadUInt64LittleEndian(data.AsSpan(offset, 8));
    private static long Long(ulong value) => value <= long.MaxValue ? (long)value : throw new IOException("ZIP64 位置超出支持范围。");
    private static byte[] Read(Stream source, int count) { byte[] data = new byte[count]; source.ReadExactly(data); return data; }

    public static ZipDirectory Read(Stream source, CancellationToken cancel = default)
    {
        int tailSize = (int)Math.Min(source.Length, 65557L + MaximumTrailer);
        long tailStart = source.Length - tailSize;
        source.Position = tailStart;
        byte[] tail = Read(source, tailSize);
        for (int end = tailSize - 22; end >= 0; end--)
        {
            if ((end & 4095) == 0) cancel.ThrowIfCancellationRequested();
            if (U32(tail, end) != 0x06054b50 || end + 22 + U16(tail, end + 20) > tailSize) continue;
            try
            {
                if (U16(tail, end + 4) != 0 || U16(tail, end + 6) != 0 || U16(tail, end + 8) != U16(tail, end + 10))
                    throw new IOException("所选密码编码不支持直接处理跨卷 ZIP，请先合并分卷。");
                long endPosition = tailStart + end, centralEnd = endPosition;
                long size = U32(tail, end + 12), offset = U32(tail, end + 16), entries = U16(tail, end + 10);
                if (entries == ushort.MaxValue || size == uint.MaxValue || offset == uint.MaxValue)
                {
                    long locatorPosition = endPosition - 20;
                    if (locatorPosition < 0) throw new IOException("ZIP64 目录不完整。");
                    source.Position = locatorPosition;
                    byte[] locator = Read(source, 20);
                    if (U32(locator, 0) != 0x07064b50 || U32(locator, 4) != 0 || U32(locator, 16) != 1)
                        throw new IOException("ZIP64 分卷目录不能直接处理。");
                    long scanStart = Math.Max(0, locatorPosition - MaximumTrailer);
                    source.Position = scanStart;
                    byte[] wideTail = Read(source, (int)(locatorPosition - scanStart));
                    int widePosition = -1;
                    for (int index = wideTail.Length - 56; index >= 0; index--)
                    {
                        if ((index & 4095) == 0) cancel.ThrowIfCancellationRequested();
                        if (U32(wideTail, index) == 0x06064b50 && U64(wideTail, index + 4) == (ulong)(wideTail.Length - index - 12))
                        { widePosition = index; break; }
                    }
                    if (widePosition < 0 || U32(wideTail, widePosition + 16) != 0 || U32(wideTail, widePosition + 20) != 0
                        || U64(wideTail, widePosition + 24) != U64(wideTail, widePosition + 32))
                        throw new IOException("ZIP64 目录无效。");
                    centralEnd = scanStart + widePosition;
                    entries = Long(U64(wideTail, widePosition + 32));
                    size = Long(U64(wideTail, widePosition + 40));
                    offset = Long(U64(wideTail, widePosition + 48));
                }
                long prefix = checked(centralEnd - size - offset), centralStart = centralEnd - size;
                if (prefix < 0 || entries > 100000 || entries > size / 46 || (entries == 0 && size != 0))
                    throw new IOException("ZIP 目录范围无效。");
                source.Position = centralStart;
                for (long index = 0; index < entries; index++)
                {
                    cancel.ThrowIfCancellationRequested();
                    if (source.Position > centralEnd - 46) throw new IOException("ZIP 目录不完整。");
                    byte[] header = Read(source, 46);
                    if (U32(header, 0) != 0x02014b50) throw new IOException("ZIP 中央目录记录无效。");
                    long next = source.Position + U16(header, 28) + U16(header, 30) + U16(header, 32);
                    if (next > centralEnd) throw new IOException("ZIP 目录记录越界。");
                    uint local = U32(header, 42);
                    if (local != uint.MaxValue)
                    {
                        long absolute = checked(prefix + local);
                        if (absolute > centralStart - 30) throw new IOException("ZIP 本地文件记录越界。");
                        source.Position = absolute;
                        if (U32(Read(source, 4), 0) != 0x04034b50) throw new IOException("ZIP 本地文件记录无效。");
                    }
                    source.Position = next;
                }
                return new(prefix, centralStart, size, entries, endPosition + 22 + U16(tail, end + 20));
            }
            catch (IOException) { } // A signature in a comment/trailer is not a directory.
            catch (OverflowException) { }
        }
        throw new IOException("ZIP 目录不完整或无效。");
    }
}
