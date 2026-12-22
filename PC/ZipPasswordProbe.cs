using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace WushiZip;

/// <summary>Read one encrypted entry once; reject passwords before any extraction or full MAC pass.</summary>
public sealed class ZipPasswordProbe
{
    private sealed class PasswordBytesComparer : IEqualityComparer<byte[]>
    {
        public static readonly PasswordBytesComparer Instance = new();
        // Hashes choose a bucket only; equality always compares every password byte.
        public bool Equals(byte[]? left, byte[]? right) => ReferenceEquals(left, right) || left is not null && right is not null && left.AsSpan().SequenceEqual(right);
        public int GetHashCode(byte[] bytes)
        {
            unchecked
            {
                uint hash = 2166136261;
                foreach (byte value in bytes) hash = (hash ^ value) * 16777619;
                return (int)hash;
            }
        }
    }

    private readonly byte[] salt,verifier,header;private readonly int keySize,checkByte;
    private ZipPasswordProbe(byte[] salt,byte[] verifier,int keySize,byte[] header,int checkByte){this.salt=salt;this.verifier=verifier;this.keySize=keySize;this.header=header;this.checkByte=checkByte;}
    public bool Encrypted=>keySize!=0||header.Length>0;
    private static ushort U16(byte[] bytes,int offset)=>BinaryPrimitives.ReadUInt16LittleEndian(bytes.AsSpan(offset));
    private static uint U32(byte[] bytes,int offset)=>BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(offset));
    private static byte[] Read(Stream stream,int count){byte[] bytes=new byte[count];stream.ReadExactly(bytes);return bytes;}
    public static ZipPasswordProbe? Open(string file,CancellationToken stop=default)
    {
        using var stream=File.OpenRead(file);var directory=ZipDirectory.Read(stream,stop);stream.Position=directory.CentralStart;ZipPasswordProbe? crypto=null;
        for(long index=0;index<directory.Entries;index++){stop.ThrowIfCancellationRequested();byte[] record=Read(stream,46);int flags=U16(record,8),method=U16(record,10);long packed=U32(record,20),offset=U32(record,42);stream.Position+=U16(record,28);byte[] extra=Read(stream,U16(record,30));stream.Position+=U16(record,32);long next=stream.Position;int strength=0;
            for(int at=0;at+4<=extra.Length;){int id=U16(extra,at),length=U16(extra,at+2),start=at+4;if(start+length>extra.Length)throw new IOException("ZIP 扩展记录越界。");if(id==0x9901&&length>=7)strength=extra[start+4];if(id==1){int p=start;if(U32(record,24)==uint.MaxValue)p+=8;if(packed==uint.MaxValue){packed=checked((long)BinaryPrimitives.ReadUInt64LittleEndian(extra.AsSpan(p)));p+=8;}if(offset==uint.MaxValue)offset=checked((long)BinaryPrimitives.ReadUInt64LittleEndian(extra.AsSpan(p)));}at=start+length;}
            if((flags&1)!=0){if((flags&0x40)!=0)return null;stream.Position=checked(directory.Prefix+offset);byte[] local=Read(stream,30);if(U32(local,0)!=0x04034b50)throw new IOException("ZIP 本地记录无效。");stream.Position+=U16(local,26)+U16(local,28);
                if(method==99){if(strength<1||strength>3)return null;int key=strength==1?16:strength==2?24:32;if(packed<key/2+12)throw new IOException("ZIP AES 内容不完整。");return new(Read(stream,key/2),Read(stream,2),key,[],0);}
                if(packed<12)throw new IOException("ZIP 加密头不完整。");crypto??=new([],[],0,Read(stream,12),(flags&8)!=0?U16(record,12)>>8:(int)(U32(record,16)>>24));
            }stream.Position=next;
        }return crypto??new([],[],0,[],0);
    }
    public bool Matches(byte[] password,CancellationToken stop=default)
    {
        stop.ThrowIfCancellationRequested();if(!Encrypted)return true;
        if(keySize>0){int offset=2*keySize;byte[] seed=new byte[salt.Length+4];salt.CopyTo(seed,0);BinaryPrimitives.WriteInt32BigEndian(seed.AsSpan(salt.Length),offset/20+1);using var mac=new HMACSHA1(password);Span<byte> u=stackalloc byte[20],sum=stackalloc byte[20],next=stackalloc byte[20];mac.TryComputeHash(seed,u,out _);u.CopyTo(sum);
            for(int round=1;round<1000;round++){if((round&127)==0)stop.ThrowIfCancellationRequested();mac.TryComputeHash(u,next,out _);next.CopyTo(u);for(int i=0;i<20;i++)sum[i]^=u[i];}bool match=CryptographicOperations.FixedTimeEquals(sum.Slice(offset%20,2),verifier);CryptographicOperations.ZeroMemory(u);CryptographicOperations.ZeroMemory(sum);CryptographicOperations.ZeroMemory(next);return match;}
        uint a=0x12345678,b=0x23456789,c=0x34567890;void Update(byte value){Span<byte> one=stackalloc byte[1];one[0]=value;a=ZipAuthentication.UpdateCrc(a,one);b=unchecked((b+(byte)a)*134775813+1);one[0]=(byte)(b>>24);c=ZipAuthentication.UpdateCrc(c,one);}foreach(byte value in password)Update(value);byte last=0;foreach(byte encrypted in header){uint temp=(c&0xffff)|2;last=(byte)(encrypted^(temp*(temp^1)>>8));Update(last);}return last==checkByte;
    }
    public static async Task<IReadOnlyList<(string Password,Encoding Encoding)>> FilterAsync(ZipPasswordProbe probe,IReadOnlyList<string> passwords,Func<string,IReadOnlyList<Encoding>> encodings,CancellationToken stop,Action<int,int>? progress=null)
    {
        if(!probe.Encrypted)return new[]{("",EncodingCatalog.Get(65001))};var jobs=new List<(string Password,Encoding Encoding,byte[] Bytes)>();var seen=new HashSet<byte[]>(PasswordBytesComparer.Instance);
        foreach(string password in passwords)foreach(var encoding in encodings(password))try{byte[] bytes=encoding.GetBytes(password);byte[] key=(byte[])bytes.Clone();if(seen.Add(key))jobs.Add((password,encoding,bytes));else{CryptographicOperations.ZeroMemory(key);CryptographicOperations.ZeroMemory(bytes);}}catch(EncoderFallbackException){}
        var matches=new bool[jobs.Count];int completed=0;try{await Parallel.ForEachAsync(Enumerable.Range(0,jobs.Count),new ParallelOptions{CancellationToken=stop,MaxDegreeOfParallelism=Math.Clamp(Environment.ProcessorCount,1,8)},(index,_)=>{matches[index]=probe.Matches(jobs[index].Bytes,stop);int count=Interlocked.Increment(ref completed);if(count%64==0||count==jobs.Count)progress?.Invoke(count,jobs.Count);return ValueTask.CompletedTask;});return jobs.Where((job,index)=>matches[index]).Select(job=>(job.Password,job.Encoding)).ToArray();}
        finally{foreach(var job in jobs)CryptographicOperations.ZeroMemory(job.Bytes);foreach(var key in seen)CryptographicOperations.ZeroMemory(key);}
    }

    /// <summary>Verify small batches and stop immediately after a real extraction succeeds.
    /// The two-byte ZIP verifier is only a filter; collisions must still pass full authentication.</summary>
    public static async Task<bool> FindAsync(ZipPasswordProbe probe, IReadOnlyList<string> passwords,
        Func<string,IReadOnlyList<Encoding>> encodings, Func<string,Encoding,Task<bool>> verify,
        CancellationToken stop, Action<int,int>? progress=null,int maxDegreeOfParallelism=0)
    {
        stop.ThrowIfCancellationRequested();
        if(!probe.Encrypted)return await verify("",EncodingCatalog.Get(65001));
        int workers=maxDegreeOfParallelism<=0?Math.Clamp(Environment.ProcessorCount/2,1,8):Math.Clamp(maxDegreeOfParallelism,1,32),batchSize=workers*4,completed=0;
        var batch=new List<(string Password,Encoding Encoding,byte[] Bytes)>(batchSize);
        var seen=new HashSet<byte[]>(PasswordBytesComparer.Instance);
        async Task<bool> CheckBatch()
        {
            var matches=new bool[batch.Count];
            try
            {
                await Task.Run(()=>Parallel.For(0,batch.Count,new ParallelOptions{CancellationToken=stop,MaxDegreeOfParallelism=workers},index=>matches[index]=probe.Matches(batch[index].Bytes,stop)),stop);
                progress?.Invoke(completed,passwords.Count);
                for(int index=0;index<batch.Count;index++)
                {
                    stop.ThrowIfCancellationRequested();
                    if(matches[index]&&await verify(batch[index].Password,batch[index].Encoding))return true;
                }
                return false;
            }
            finally
            {
                foreach(var job in batch)CryptographicOperations.ZeroMemory(job.Bytes);
                batch.Clear();
            }
        }
        try
        {
            foreach(string password in passwords)
            {
                stop.ThrowIfCancellationRequested();
                foreach(var encoding in encodings(password))
                {
                    stop.ThrowIfCancellationRequested();
                    try
                    {
                        byte[] bytes=encoding.GetBytes(password);
                        byte[] key=(byte[])bytes.Clone();
                        if(seen.Add(key))batch.Add((password,encoding,bytes));
                        else{CryptographicOperations.ZeroMemory(key);CryptographicOperations.ZeroMemory(bytes);}
                    }
                    catch(EncoderFallbackException){}
                }
                completed++;
                if(batch.Count>=batchSize&&await CheckBatch())return true;
            }
            return batch.Count>0&&await CheckBatch();
        }
        finally
        {
            foreach(var job in batch)CryptographicOperations.ZeroMemory(job.Bytes);
            foreach(var key in seen)CryptographicOperations.ZeroMemory(key);
        }
    }
}
