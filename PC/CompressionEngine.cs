using System.Buffers.Binary;
using System.Text;

namespace WushiZip;

public sealed record ArchiveFormat(string Id,string Label,string Extension,string? NativeType,bool Stream=false,bool Password=false)
{ public override string ToString()=>Label; }
public sealed record CompressionOptions(IReadOnlyList<string> Inputs,string Output,ArchiveFormat Format,
    string Password="",string Method="LZMA2",int Level=5,string? Cover=null, string Encryption="AES256",bool EncryptNames=true,bool SelfExtract=false,long VolumeSize=0,string Filter="Auto",int? CodecLevel=null,int Threads=0,int DictionaryMB=0,int PasswordCodePage=65001,string Solid="Auto");
public sealed record CompressionResult(bool Success,string? Output,string Message,bool Cancelled=false,IReadOnlyList<string>? Files=null);
public sealed class CompressionEngine
{
    public static IReadOnlyList<ArchiveFormat> Formats {get;} = new ArchiveFormat[]{
        new("7z","7Z", ".7z","7z",Password:true),new("zip","ZIP", ".zip","zip",Password:true),
        new("tar","TAR", ".tar","tar"),new("wim","WIM", ".wim","wim"),
        new("gzip","GZip（TAR.GZ）", ".tar.gz","gzip",true),new("bzip2","BZip2（TAR.BZ2）", ".tar.bz2","bzip2",true),
        new("xz","XZ（TAR.XZ）", ".tar.xz","xz",true),new("zstd","Zstandard（TAR.ZST）", ".tar.zst","zstd",true),
        new("brotli","Brotli（TAR.BR）", ".tar.br","brotli",true),new("lz4","LZ4（TAR.LZ4）", ".tar.lz4","lz4",true),
        new("lz5","LZ5（TAR.LZ5）", ".tar.lz5","lz5",true),new("lizard","Lizard（TAR.LIZ）", ".tar.liz","lizard",true),
        new("enc","ENC（Paranoia / SSE）", ".enc",null,Password:true),new("mp4","Steganographier · MP4", ".mp4",null,Password:true),new("mp4zarchive","Steganographier · MP4 ZArchiver", ".mp4",null,Password:true),new("mkv","Steganographier · MKV 附件", ".mkv",null,Password:true),new("apate","Apate · MP4 伪装", ".mp4",null,Password:true)}.Concat(CompressionCatalog.Extras).ToArray();
    public static IReadOnlyList<string> SevenZipMethods {get;} = new[]{"LZMA2","LZMA","PPMd","Copy","BZip2","Deflate","Deflate64","FLZMA2","ZSTD","BROTLI","LZ4","LZ5","LIZARD"};
    private readonly string tools;
    private readonly IProgress<ProgressUpdate>? progress;
    private readonly CancellationToken cancellation;
    public CompressionEngine(IProgress<ProgressUpdate>? progress=null,CancellationToken cancellation=default,string? toolsDirectory=null)
    {tools=toolsDirectory??Path.Combine(AppContext.BaseDirectory,"tools");this.progress=progress;this.cancellation=cancellation;}
    private void Log(string message,int? percent=null)=>progress?.Report(new(message,percent));
    public async Task<CompressionResult> CreateAsync(CompressionOptions options)
    {
        string? work=null;
        try{
            cancellation.ThrowIfCancellationRequested();
            if(options.Inputs.Count==0)throw new IOException("请添加需要压缩的文件或文件夹。");
            if(!Formats.Contains(options.Format)||options.Level<0||options.Level>9)throw new IOException("压缩格式或压缩级别无效。");
            if(options.VolumeSize<0||options.Threads<0||options.Threads>128)throw new IOException("分卷或线程设置无效。");
            if(!CompressionCatalog.Encryption(options.Format).Contains(options.Encryption)&&options.Encryption!="AES256"||!CompressionCatalog.Filters.Contains(options.Filter))throw new IOException("加密或过滤算法无效。");
            string method=CompressionCatalog.NormalizeMethod(options.Format,options.Method);if(!CompressionCatalog.Methods(options.Format).Contains(method)&&method!="Default")throw new IOException("压缩算法无效。");
            if(options.Format.Id=="7z")CompressionRules.Validate(method,options.CodecLevel,options.DictionaryMB);else if(options.DictionaryMB!=0||options.CodecLevel.HasValue||options.Solid is not ("" or "Auto"))throw new IOException("字典、编码质量和固实设置适用于 7Z。");
            if(options.Format.Id=="7z")_=CompressionRules.SolidArgument(options.Solid,0);
            string nativeMethod=options.Format.Id=="7z"?CompressionRules.NativeMethod(method):method;int? quality=options.CodecLevel??CompressionRules.DefaultQuality(method);
            var passwordEncoding=EncodingCatalog.Get(options.PasswordCodePage);
            if(options.Password.Length>0&&options.Format.Id is not ("zip" or "zipx" or "mp4" or "mp4zarchive" or "mkv" or "apate")&&options.PasswordCodePage!=65001)throw new IOException("此格式使用固定的密码表示，请选择 UTF-8；ZIP 与媒体 ZIP 可以更改密码编码。");
            if(options.Password.Length>0)try{_=passwordEncoding.GetBytes(options.Password);}catch(EncoderFallbackException){throw new IOException("密码包含所选编码不能表示的字符，请更改编码。");}
            if(options.Password.Length>0&&!options.Format.Password)throw new IOException("所选格式不支持密码，请选择 7Z、ZIP、ENC 或 MP4。");
            if(options.Format.Id=="enc"&&options.Password.Length==0)throw new IOException("ENC 必须设置密码。");
            string output=Path.GetFullPath(options.Output),parent=Path.GetDirectoryName(output)!;
            if(File.Exists(output)||Directory.Exists(output))throw new IOException("输出文件已存在，请选择新的文件名。");
            var inputs=options.Inputs.Select(Path.GetFullPath).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
            foreach(var input in inputs){
                if(!File.Exists(input)&&!Directory.Exists(input))throw new IOException("输入不存在："+Path.GetFileName(input));
                if(input.Equals(output,StringComparison.OrdinalIgnoreCase)||Directory.Exists(input)&&output.StartsWith(input.TrimEnd(Path.DirectorySeparatorChar)+Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase))throw new IOException("输出文件不能放在待压缩的文件夹里面。");
            }
            Directory.CreateDirectory(parent);work=Path.Combine(parent,".wushizip-pack-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(work);
            string staged=Path.Combine(work,"inputs"),result=Path.Combine(work,"result"+options.Format.Extension);Directory.CreateDirectory(staged);
            int count=0;long inputBytes=0,copiedBytes=0;
            var copyPlan=new List<(string Source,string Target,long Length)>();
            Log("正在统计输入文件…");
            void Scan(string source,string target){
                cancellation.ThrowIfCancellationRequested();
                if((File.GetAttributes(source)&FileAttributes.ReparsePoint)!=0)throw new IOException("输入包含文件系统链接："+Path.GetFileName(source));
                if(++count>100000)throw new IOException("文件数量超过 100000，请分批压缩。");
                if(Directory.Exists(source)){Directory.CreateDirectory(target);foreach(var child in Directory.EnumerateFileSystemEntries(source))Scan(child,Path.Combine(target,Path.GetFileName(child)));}
                else{long length=new FileInfo(source).Length;inputBytes=checked(inputBytes+length);copyPlan.Add((source,target,length));}
            }
            var reservedNames=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach(var input in inputs){string name=Path.GetFileName(input.TrimEnd(Path.DirectorySeparatorChar));if(name.Length==0||name.Any(char.IsControl))throw new IOException("输入名称无效。");string target=Path.Combine(staged,name);int duplicate=2;while(!reservedNames.Add(target))target=Path.Combine(staged,Path.GetFileNameWithoutExtension(name)+" ("+duplicate+++")"+Path.GetExtension(name));Scan(input,target);}
            Log("准备输入文件（按字节）",0);
            byte[] copyBuffer=new byte[1024*1024];int lastCopyPercent=-1;
            foreach(var entry in copyPlan){
                cancellation.ThrowIfCancellationRequested();
                await using var read=File.OpenRead(entry.Source);
                if(read.Length!=entry.Length)throw new IOException("统计后输入文件大小发生变化，请重试："+Path.GetFileName(entry.Source));
                await using var write=new FileStream(entry.Target,FileMode.CreateNew,FileAccess.Write,FileShare.None,copyBuffer.Length,true);
                int bytes;while((bytes=await read.ReadAsync(copyBuffer,cancellation))>0){await write.WriteAsync(copyBuffer.AsMemory(0,bytes),cancellation);copiedBytes=checked(copiedBytes+bytes);int percent=inputBytes==0?100:(int)Math.Min(100,copiedBytes*100.0/inputBytes);if(percent!=lastCopyPercent){Log("准备输入文件（按字节）",percent);lastCopyPercent=percent;}}
            }
            Log("准备输入文件（按字节）",100);
            string list=Path.Combine(work,"inputs.txt");await File.WriteAllLinesAsync(list,Directory.EnumerateFileSystemEntries(staged).Select(path=>Path.GetFileName(path)!),new UTF8Encoding(false),cancellation);
            async Task Pack(string type,string target,string directory,string source,bool encrypt=false){
                if(type=="zip"&&encrypt&&options.Password.Length>0&&method=="Deflate"&&options.PasswordCodePage==65001){
                    Log("ZIP 加密",0);
                    string pf=Path.Combine(tools,"enc","paranoia");var encoded=await ProcessRunner.RunAsync(Path.Combine(pf,"runtime","bin","java.exe"),new[]{"-XX:-UsePerfData","-Djava.io.tmpdir="+work,"-cp",Path.Combine(tools,"enc","ZipEncoder.jar"),"com.wushizip.core.ZipEncoder",directory,target,options.Level.ToString()},directory,cancellation,Convert.ToBase64String(Encoding.UTF8.GetBytes(options.Password)),value=>Log("ZIP 加密…",value));
                    if(encoded.Code!=0||!File.Exists(target))throw new IOException("ZIP 加密失败："+encoded.Error.Trim());return;
                }
                if(type=="zip"&&encrypt&&options.Password.Length>0){
                    string raw=target+".plain.zip";await Pack(type,raw,directory,source);
                    Log("ZIP 编码加密",0);
                    string pf=Path.Combine(tools,"enc","paranoia");var encoded=await ProcessRunner.RunAsync(Path.Combine(pf,"runtime","bin","java.exe"),new[]{"-XX:-UsePerfData","-Djava.io.tmpdir="+work,"-cp",Path.Combine(tools,"enc","ZipEncoder.jar"),"com.wushizip.core.ZipTranscoder","encrypt-bytes",raw,target},directory,cancellation,Convert.ToBase64String(passwordEncoding.GetBytes(options.Password)),value=>Log("ZIP 编码加密…",value));
                    if(encoded.Code!=0||!File.Exists(target))throw new IOException("ZIP 编码加密失败："+encoded.Error.Trim());File.Delete(raw);return;
                }
                var args=new List<string>{"a","-t"+type,"-y","-sccUTF-8","-scsUTF-8","-bsp1","-bb0","-mx="+(type=="7z"&&quality.HasValue?quality.Value:options.Level)};
                if(type=="zip")args.Add("-mm="+method);
                if(type=="7z"){args.Add("-m0="+nativeMethod);string? solid=CompressionRules.SolidArgument(options.Solid,inputBytes);if(solid!=null)args.Add(solid);}
                if(type=="7z"){if(options.Threads>0)args.Add("-mmt="+options.Threads);if(options.DictionaryMB>0)args.Add("-md="+options.DictionaryMB+"m");if(options.Filter!="Auto")args.Add("-mf="+options.Filter);}
                if(encrypt&&options.Password.Length>0){args.Add("-p"+options.Password);if(type=="7z"){args.Add("-mhe="+(options.EncryptNames?"on":"off"));args.Add("-mem="+options.Encryption);}else args.Add("-mem=AES256");}
                string phase="压缩 "+type.ToUpperInvariant();args.Add(target);args.Add(source);Log(phase,0);
                var run=await ProcessRunner.RunAsync(Path.Combine(tools,"7zip","7z.exe"),args,directory,cancellation,progress:value=>Log(phase,value));
                if(run.Code!=0||!File.Exists(target))throw new IOException("压缩失败："+(run.Error.Length>0?run.Error:run.Output).Trim());
            }
            if(CompressionCatalog.IsExtra(options.Format.Id)){
                string payload=Path.Combine(work,"payload.tar");if(options.Format.Id=="upx"){if(inputs.Length!=1||!File.Exists(inputs[0]))throw new IOException("UPX 只处理一个 EXE/DLL/ELF 文件。");payload=Path.Combine(work,"input.exe");File.Copy(inputs[0],payload);}else await Pack("tar",payload,staged,"@"+list);
                Log("正在压缩："+options.Format.Label+"（组件未提供百分比）");await PeaZipBackends.CreateAsync(tools,options.Format.Id,payload,result,method,options.Level,options.Password,options.Encryption,cancellation);
            }else if(options.Format.Id=="enc"){
                string pf=Path.Combine(tools,"enc","paranoia"),bridge=Path.Combine(tools,"enc","EncBridge.jar"),encrypted=Path.Combine(work,"encrypted");Directory.CreateDirectory(encrypted);
                Log("ENC 加密",0);var run=await ProcessRunner.RunAsync(Path.Combine(pf,"runtime","bin","java.exe"),new[]{"-XX:-UsePerfData","-Djava.io.tmpdir="+work,"-Xmx1g","-Dfile.encoding=UTF-8","-Djava.awt.headless=true","-Djava.library.path="+Path.Combine(pf,"app"),"-cp",bridge+Path.PathSeparator+Path.Combine(pf,"app","pfte.jar"),"EncBridge","encrypt",staged,encrypted},Path.Combine(pf,"app"),cancellation,Convert.ToBase64String(Encoding.UTF8.GetBytes(options.Password)),value=>Log("ENC 加密…",value));
                var generated=Directory.GetFiles(encrypted,"*.enc");if(run.Code!=0||generated.Length!=1)throw new IOException("ENC 加密失败："+run.Error.Trim());File.Move(generated[0],result);
            }else if(options.Format.Id is "mp4" or "mp4zarchive" or "mkv" or "apate"){
                string zip=Path.Combine(work,"payload.zip");await Pack("zip",zip,staged,"@"+list,true);
                Log("正在写入媒体容器…");
                string cover=string.IsNullOrWhiteSpace(options.Cover)?Path.Combine(tools,"media",options.Format.Id=="mkv"?"cover.mkv":"cover.mp4"):options.Cover;
                if(options.Format.Id=="apate")await WrapMp4(zip,result,options.Cover);else if(options.Format.Id=="mkv")await MediaContainers.MkvAsync(zip,result,cover,tools,cancellation);else await MediaContainers.Mp4Async(zip,result,cover,options.Format.Id=="mp4zarchive",cancellation);
            }else if(options.Format.Stream){
                string tar=Path.Combine(work,"payload.tar");await Pack("tar",tar,staged,"@"+list);await Pack(options.Format.NativeType!,result,work,"payload.tar");
            }else await Pack(options.Format.NativeType!,result,staged,"@"+list,options.Format.Password);
            cancellation.ThrowIfCancellationRequested();
            if(options.SelfExtract){if(options.Format.Id!="7z")throw new IOException("自解压输出请选择 7Z 格式。");if(options.VolumeSize!=0)throw new IOException("自解压 EXE 请选择单文件输出；分卷可使用普通 7Z。");string sfx=Path.Combine(work,"sfx.exe"),stub=Path.Combine(tools,"7zip","7z.sfx");await using(var destination=File.Create(sfx)){await using(var header=File.OpenRead(stub))await header.CopyToAsync(destination,1024*1024,cancellation);await using(var archive=File.OpenRead(result))await archive.CopyToAsync(destination,1024*1024,cancellation);}result=sfx;}
            Log(options.VolumeSize>0?"正在写入分卷…":"正在保存输出…");var files=await ArchiveParts.PublishAsync(result,output,options.VolumeSize,cancellation);Log("压缩完成："+files[0],100);return new(true,files[0],options.VolumeSize>0?$"压缩完成：{files.Count} 个分卷":"压缩完成",Files:files);
        }catch(OperationCanceledException){return new(false,null,"已取消",true);}
        catch(Exception error){return new(false,null,error.Message);}
        finally{if(work!=null&&Directory.Exists(work))try{Directory.Delete(work,true);}catch(IOException){Log("临时目录未能清理："+work);}}
    }
    private async Task WrapMp4(string payload,string target,string? cover)
    {
        byte[] simple={0,0,0,32,102,116,121,112,105,115,111,109,0,0,2,0,105,115,111,109,105,115,111,50,97,118,99,49,109,112,52,49};
        int mask=simple.Length;
        await using var output=new FileStream(target,FileMode.CreateNew,FileAccess.Write,FileShare.None,1024*1024,true);
        if(!string.IsNullOrWhiteSpace(cover)){
            await using var video=File.OpenRead(cover);if(video.Length<8||video.Length>int.MaxValue/7)throw new IOException("MP4 封面文件大小无效。");
            byte[] header=new byte[8];await video.ReadExactlyAsync(header,cancellation);if(!header.AsSpan(4).SequenceEqual("ftyp"u8))throw new IOException("请选择有效的 MP4 封面。");
            mask=(int)video.Length;video.Position=0;await video.CopyToAsync(output,1024*1024,cancellation);
        }else await output.WriteAsync(simple,cancellation);
        await using var source=File.OpenRead(payload);long saved=Math.Min(mask,source.Length);
        source.Position=saved;await source.CopyToAsync(output,1024*1024,cancellation);
        byte[] buffer=new byte[1024*1024];long remaining=saved;
        while(remaining>0){cancellation.ThrowIfCancellationRequested();int size=(int)Math.Min(buffer.Length,remaining);source.Position=remaining-size;await source.ReadExactlyAsync(buffer.AsMemory(0,size),cancellation);buffer.AsSpan(0,size).Reverse();await output.WriteAsync(buffer.AsMemory(0,size),cancellation);remaining-=size;}
        byte[] trailer=new byte[4];BinaryPrimitives.WriteInt32LittleEndian(trailer,mask);await output.WriteAsync(trailer,cancellation);
    }
}
