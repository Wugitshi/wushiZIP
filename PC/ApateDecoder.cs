using System.Buffers.Binary;
using System.Security.Cryptography;

namespace WushiZip;

/// <summary>Read-only compatibility with Apate 1.4.1/1.4.2's saved-header trailer format.</summary>
public static class ApateDecoder
{
    public sealed record FormatInfo(int MaskLength,long OriginalLength,string Extension,bool IsArchive);
    private const int MaximumMaskLength=int.MaxValue/7;
    private const int DefaultMaskLength=1175741;
    private const string DefaultMaskSha256="2a21ca2dab1caaa34238accc403774224feec4e0b688b35db797e382c591f6d3";
    private static readonly byte[] SimpleMp4=[0,0,0,0x20,0x66,0x74,0x79,0x70,0x69,0x73,0x6f,0x6d,0,0,2,0,0x69,0x73,0x6f,0x6d,0x69,0x73,0x6f,0x32,0x61,0x76,0x63,0x31,0x6d,0x70,0x34,0x31];

    public static bool TryInspect(string file,out FormatInfo? info,bool allowKnownMaskWithoutSignature=false)
    {
        info=null;
        try
        {
            using var stream=File.OpenRead(file);
            if(stream.Length<5)return false;
            byte[] first=Read(stream,(int)Math.Min(32,stream.Length));
            bool mp4=first.Length>=8&&first.AsSpan(4,4).SequenceEqual("ftyp"u8);
            if(!mp4&&!Path.GetExtension(file).Equals(".mp4",StringComparison.OrdinalIgnoreCase))return false;
            stream.Position=stream.Length-4;int mask=BinaryPrimitives.ReadInt32LittleEndian(Read(stream,4));
            if(mask<=0||mask>MaximumMaskLength||mask>stream.Length-4)return false;
            long original=stream.Length-mask-4;
            byte[] head=OriginalPrefix(stream,mask,original,32784);
            string? extension=DetectExtension(head);
            bool known=mask==32&&first.AsSpan().SequenceEqual(SimpleMp4);
            bool exactDefault=false;
            if(mask==DefaultMaskLength&&mp4)
            {
                stream.Position=0;using var hash=IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                byte[] buffer=new byte[128*1024];int remaining=mask;
                while(remaining>0){int count=Math.Min(buffer.Length,remaining);stream.ReadExactly(buffer.AsSpan(0,count));hash.AppendData(buffer.AsSpan(0,count));remaining-=count;}
                exactDefault=Convert.ToHexString(hash.GetHashAndReset()).Equals(DefaultMaskSha256,StringComparison.OrdinalIgnoreCase);
            }
            // Unknown/custom masks require an independently recognizable original header.
            // The exact shipped mask can also recover ordinary files with no archive magic.
            if(extension==null&&!exactDefault&&!(known&&(original<mask||allowKnownMaskWithoutSignature)))return false;
            bool archive=extension is "zip" or "7z" or "rar" or "enc" or "gz" or "bz2" or "xz" or "zst" or "lz4" or "lz5" or "liz" or "cab" or "tar" or "iso" or "wim" or "cpio" or "arj" or "deb" or "rpm";
            info=new(mask,original,extension??"bin",archive);return true;
        }
        catch(IOException){return false;}
        catch(OverflowException){return false;}
        catch(UnauthorizedAccessException){return false;}
    }
    private static byte[] Read(Stream stream,int count){byte[] bytes=new byte[count];stream.ReadExactly(bytes);return bytes;}
    private static byte[] OriginalPrefix(FileStream stream,int mask,long original,int maximum)
    {
        int size=(int)Math.Min(original,maximum),saved=(int)Math.Min(mask,size);byte[] result=new byte[size];
        stream.Position=stream.Length-4-saved;
        stream.ReadExactly(result.AsSpan(0,saved));result.AsSpan(0,saved).Reverse();
        if(size>saved){stream.Position=mask;stream.ReadExactly(result.AsSpan(saved,size-saved));}
        return result;
    }
    private static string? DetectExtension(byte[] b)
    {
        bool Starts(ReadOnlySpan<byte> sig)=>b.Length>=sig.Length&&b.AsSpan(0,sig.Length).SequenceEqual(sig);
        if(Starts("PK\u0003\u0004"u8)||Starts("PK\u0005\u0006"u8)||Starts("PK\u0007\u0008"u8))return "zip";
        if(Starts(new byte[]{0x37,0x7a,0xbc,0xaf,0x27,0x1c}))
        {
            if(b.Length<32)return null;
            uint crc=~ZipAuthentication.UpdateCrc(uint.MaxValue,b.AsSpan(12,20));
            return crc==BinaryPrimitives.ReadUInt32LittleEndian(b.AsSpan(8,4))?"7z":null;
        }
        if(Starts(new byte[]{0x52,0x61,0x72,0x21,0x1a,0x07,0})||Starts(new byte[]{0x52,0x61,0x72,0x21,0x1a,0x07,1,0}))return "rar";
        if(b.Length>=8&&Starts("SSE"u8))return "enc";
        if(Starts(new byte[]{0x1f,0x8b,8}))return "gz";
        if(Starts("BZh"u8))return "bz2";
        if(Starts(new byte[]{0xfd,0x37,0x7a,0x58,0x5a,0}))return "xz";
        if(Starts(new byte[]{0x28,0xb5,0x2f,0xfd}))return "zst";
        if(Starts(new byte[]{0x04,0x22,0x4d,0x18}))return "lz4";
        if(Starts(new byte[]{0x05,0x22,0x4d,0x18}))return "lz5";
        if(Starts(new byte[]{0x06,0x22,0x4d,0x18}))return "liz";
        if(Starts("MSCF"u8))return "cab";
        if(b.Length>=262&&b.AsSpan(257,5).SequenceEqual("ustar"u8))return "tar";
        if(b.Length>=32774&&b.AsSpan(32769,5).SequenceEqual("CD001"u8))return "iso";
        if(Starts("MSWIM\0\0\0"u8))return "wim";
        if(Starts("070701"u8)||Starts("070702"u8)||Starts("070707"u8))return "cpio";
        if(Starts(new byte[]{0x60,0xea}))return "arj";
        if(Starts("!<arch>\n"u8))return "deb";
        if(Starts(new byte[]{0xed,0xab,0xee,0xdb}))return "rpm";
        if(Starts("%PDF-"u8))return "pdf";
        if(Starts(new byte[]{0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a}))return "png";
        if(Starts(new byte[]{0xff,0xd8,0xff}))return "jpg";
        if(b.Length>=8&&b.AsSpan(4,4).SequenceEqual("ftyp"u8))return "mp4";
        if(Starts(new byte[]{0x1a,0x45,0xdf,0xa3}))return "mkv";
        return null;
    }
    public static async Task RestoreAsync(string file,string target,FormatInfo info,CancellationToken cancellation)
    {
        await using var source=File.OpenRead(file);
        if(source.Length-info.MaskLength-4!=info.OriginalLength)throw new IOException("Apate 文件在处理前已发生变化。");
        await using var output=new FileStream(target,FileMode.CreateNew,FileAccess.Write,FileShare.None,1024*1024,FileOptions.Asynchronous);
        long saved=Math.Min(info.MaskLength,info.OriginalLength),done=0;
        byte[] buffer=new byte[1024*1024];
        while(done<saved)
        {
            cancellation.ThrowIfCancellationRequested();int count=(int)Math.Min(buffer.Length,saved-done);
            source.Position=source.Length-4-done-count;await source.ReadExactlyAsync(buffer.AsMemory(0,count),cancellation);
            Array.Reverse(buffer,0,count);await output.WriteAsync(buffer.AsMemory(0,count),cancellation);done+=count;
        }
        if(info.OriginalLength>info.MaskLength)
        {
            source.Position=info.MaskLength;long remaining=info.OriginalLength-info.MaskLength;
            while(remaining>0)
            {
                cancellation.ThrowIfCancellationRequested();int count=(int)Math.Min(buffer.Length,remaining);
                await source.ReadExactlyAsync(buffer.AsMemory(0,count),cancellation);await output.WriteAsync(buffer.AsMemory(0,count),cancellation);remaining-=count;
            }
        }
        if(output.Length!=info.OriginalLength)throw new IOException("Apate 还原长度校验失败。");
    }
}
