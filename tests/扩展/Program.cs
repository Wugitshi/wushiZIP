using System.IO;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using WushiZip;

string workspace=Path.GetFullPath(Environment.GetEnvironmentVariable("WUSHIZIP_LEGACY_WORKSPACE") ?? ".."),root=Path.Combine(workspace,"缓存","验证","1.4.0"),tools=Path.Combine(workspace,"PC","tools");Directory.CreateDirectory(root);
var tests=new List<object>();int failures=0;byte[] data=new byte[65536+7];new Random(27).NextBytes(data.AsSpan(0,16384));for(int i=16384;i<data.Length;i++)data[i]=(byte)(i%47);
string Fresh(string name){string path=Path.Combine(root,name+"-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(path);return path;}
string input=Fresh("input"),file=Path.Combine(input,"中文_日本語.bin");File.WriteAllBytes(file,data);
void Assert(bool ok,string reason){if(!ok)throw new IOException(reason);}
bool Content(string folder)=>Directory.EnumerateFiles(folder,"*",SearchOption.AllDirectories).Any(file=>File.ReadAllBytes(file).SequenceEqual(data));
void ZipMethod(string path,string method){var expected=new Dictionary<string,int>{{"Copy",0},{"Deflate",8},{"Deflate64",9},{"BZip2",12},{"LZMA",14},{"PPMd",98},{"ZSTD",93},{"XZ",95}};using var stream=File.OpenRead(path);using var reader=new BinaryReader(stream);stream.Position=stream.Length-6;uint central=reader.ReadUInt32();stream.Position=central;Assert(reader.ReadUInt32()==0x02014b50,"ZIP central signature");stream.Position=central+10;int actual=reader.ReadUInt16();stream.Position=central+28;int name=reader.ReadUInt16(),extra=reader.ReadUInt16();stream.Position=central+46+name;byte[] metadata=reader.ReadBytes(extra);if(actual==99){for(int at=0;at+4<=metadata.Length;){int id=BitConverter.ToUInt16(metadata,at),length=BitConverter.ToUInt16(metadata,at+2);if(id==0x9901)actual=BitConverter.ToUInt16(metadata,at+9);at+=4+length;}}Assert(actual==expected[method],$"ZIP selected {method} but stored method {actual}");}
async Task Check(string name,Func<Task> action){string? filter=Environment.GetEnvironmentVariable("WUSHIZIP_TEST_FILTER");if(filter!=null&&!name.Contains(filter,StringComparison.OrdinalIgnoreCase))return;var watch=Stopwatch.StartNew();try{await action();tests.Add(new{name,passed=true,seconds=watch.Elapsed.TotalSeconds});Console.WriteLine("PASS "+name);}catch(Exception error){failures++;tests.Add(new{name,passed=false,error=error.ToString()});Console.WriteLine("FAIL "+name+": "+error.Message);}}
ArchiveFormat Format(string id)=>CompressionEngine.Formats.Single(format=>format.Id==id);
async Task Roundtrip(string id,string method="LZMA2",string password="",string encryption="AES256",string filter="Auto",bool sfx=false,long volume=0,int? quality=null,string[]? inputs=null){
    string path=Path.Combine(Fresh("pack"),"output"+(sfx?".exe":Format(id).Extension));var result=await new CompressionEngine(toolsDirectory:tools).CreateAsync(new(inputs??new[]{file},path,Format(id),password,method,5,Encryption:encryption,Filter:filter,SelfExtract:sfx,VolumeSize:volume,CodecLevel:quality));Assert(result.Success,result.Message);
    if(id=="zip"&&volume==0)ZipMethod(path,method);
    string destination=Fresh("decode");var engine=new Engine(new RunOptions{Settings=new(){OutputDirectory=destination,Recursive=true},Passwords=new[]{password}},toolsDirectory:tools);var decoded=await engine.ExtractAsync(result.Output!);Assert(decoded.Success&&!decoded.Partial,decoded.Message);Assert(Content(decoded.Output!),"Decoded bytes differ");
}
foreach (string method in CompressionEngine.SevenZipMethods)
{
    await Check("7z-codec-" + method, () => Roundtrip("7z", method));
    if (method != "LZMA2")
        await Check("7z-method-" + method, () => Roundtrip("7z", method, inputs: [input]));
}
foreach(string method in CompressionCatalog.ZipMethods)await Check("zip-codec-"+method,()=>Roundtrip("zip",method));
foreach(string method in CompressionCatalog.ZipMethods)await Check("zip-unicode-"+method,()=>Roundtrip("zip",method,"中文_日本語密码"));
foreach(string encryption in CompressionCatalog.Encryption(Format("7z")))await Check("7z-encryption-"+encryption,()=>Roundtrip("7z",password:"中文_日本語密码",encryption:encryption));
foreach(string filter in CompressionCatalog.Filters.Where(filter=>filter!="Auto"))await Check("7z-filter-"+filter,()=>Roundtrip("7z",filter:filter));
foreach(string id in new[]{"mp4","mp4zarchive","mkv","apate"})await Check("media-"+id,async()=>{
    string path=Path.Combine(Fresh("media"),"output"+Format(id).Extension);var packed=await new CompressionEngine(toolsDirectory:tools).CreateAsync(new(new[]{file},path,Format(id),"中文_日本語密码"));Assert(packed.Success,packed.Message);var decoded=await new Engine(new RunOptions{Settings=new(){OutputDirectory=Fresh("media-result")},Passwords=new[]{"中文_日本語密码"}},toolsDirectory:tools).ExtractAsync(path);Assert(decoded.Success&&Content(decoded.Output!),decoded.Message);
    if(id!="apate"){string ffmpeg=Environment.GetEnvironmentVariable("FFMPEG") ?? "ffmpeg";var frames=await ProcessRunner.RunAsync(ffmpeg,new[]{"-v","error","-i",path,"-map","0:v:0","-f","framemd5","-"},root);Assert(frames.Code==0,"Video no longer decodes: "+frames.Error);File.WriteAllText(Path.Combine(Path.GetDirectoryName(path)!,"frames.txt"),frames.Output);}
});
await Check("self-extracting-7z",()=>Roundtrip("7z",method:"ZSTD",password:"中文_日本語密码",sfx:true));
foreach(string id in new[]{"7z","zip","enc","mp4","mkv"})await Check("split-"+id,()=>Roundtrip(id,password:Format(id).Password?"中文_日本語密码":"",volume:2048));
foreach(var item in new[]{("ZSTD",22),("BROTLI",11),("LZ4",12),("LZ5",15),("LIZARD",49)})await Check("codec-quality-"+item.Item1,()=>Roundtrip("7z",item.Item1,quality:item.Item2));
foreach(string id in new[]{"arc","pea","zpaq","lpaq1","lpaq5","lpaq8","paq8f","paq8l","paq8o","paq8jd","bcm"})await Check("peazip-"+id,()=>Roundtrip(id));
foreach(string encryption in new[]{"aes","blowfish","serpent","twofish"})await Check("arc-encryption-"+encryption,()=>Roundtrip("arc",password:"test-password",encryption:encryption));
await Check("pea-encryption",()=>Roundtrip("pea",password:"中文_日本語密码",encryption:"EAX256"));
await Check("zpaq-encryption",()=>Roundtrip("zpaq",password:"中文_日本語密码"));
foreach(string method in CompressionCatalog.ArcMethods.Where(method=>!char.IsDigit(method[0])))await Check("backend-option-arc-"+method,()=>Roundtrip("arc",method));
foreach(string method in CompressionCatalog.PeaMethods)await Check("backend-option-pea-"+method,()=>Roundtrip("pea",method));
foreach(string cipher in CompressionCatalog.Encryption(Format("pea")))await Check("backend-option-pea-encryption-"+cipher,()=>Roundtrip("pea",password:"中文_日本語密码",encryption:cipher));
await Check("UPX-executable-roundtrip",async()=>{string executable=Path.Combine(tools,"7zip","7z.exe"),packed=Path.Combine(Fresh("upx"),"packed.exe");var result=await new CompressionEngine(toolsDirectory:tools).CreateAsync(new(new[]{executable},packed,Format("upx")));Assert(result.Success,result.Message);var decoded=await new Engine(new RunOptions{Settings=new(){OutputDirectory=Fresh("upx-decoded")}},toolsDirectory:tools).ExtractAsync(packed);Assert(decoded.Success,decoded.Message);Assert(File.ReadAllBytes(Path.Combine(decoded.Output!,"packed.exe")).SequenceEqual(File.ReadAllBytes(executable)),"UPX bytes changed");});
File.WriteAllText(Path.Combine(root,Environment.GetEnvironmentVariable("WUSHIZIP_TEST_FILTER") is string selected?"扩展回归-"+selected+".json":"扩展回归.json"),JsonSerializer.Serialize(new{passed=tests.Count-failures,total=tests.Count,tests},new JsonSerializerOptions{WriteIndented=true}));Console.WriteLine($"{tests.Count-failures}/{tests.Count} passed");return failures==0?0:1;
