using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.Json;
using WushiZip;

class Regression
{
static async Task Main()
{
string workspace="D:/jiebao/wushiZIP",root=Path.Combine(workspace,"缓存","验证","1.6.0","密码性能");
Directory.CreateDirectory(root);string test=Path.Combine(root,Guid.NewGuid().ToString("N"));Directory.CreateDirectory(test);
string source=Path.Combine(test,"中文_日本語.txt");File.WriteAllText(source,"密码本回归内容");
var records=new List<object>();int failed=0;var utf8=EncodingCatalog.Get(65001);
void Assert(bool value,string reason){if(!value)throw new Exception(reason);}
async Task Check(string name,Func<Task> action){var time=Stopwatch.StartNew();try{await action();records.Add(new{name,passed=true,seconds=time.Elapsed.TotalSeconds});Console.WriteLine("PASS "+name);}catch(Exception error){failed++;records.Add(new{name,passed=false,error=error.ToString()});Console.WriteLine("FAIL "+name+": "+error.Message);}}
async Task<ZipPasswordProbe> Probe(string encryption,string password)
{
    string archive=Path.Combine(test,encryption+Guid.NewGuid().ToString("N")+".zip");
    var result=await ProcessRunner.RunAsync(Path.Combine(workspace,"PC","tools","7zip","7z.exe"),new[]{"a","-tzip","-mem="+encryption,"-p"+password,archive,source},test);
    Assert(result.Code==0,result.Error);return ZipPasswordProbe.Open(archive)!;
}
foreach(string encryption in new[]{"AES128","AES192","AES256","ZipCrypto"})await Check("correct-and-wrong-password-"+encryption,async()=>
{
    var probe=await Probe(encryption,"correct-test");Assert(probe.Matches(utf8.GetBytes("correct-test")),"Valid password rejected");
    Assert(Enumerable.Range(0,64).Any(i=>!probe.Matches(utf8.GetBytes("wrong-"+i))),"All wrong passwords accepted");
});
await Check("multilingual-password-bytes-and-legacy-encodings",async()=>
{
    foreach(var item in new[]{(65001,"中文_日本語_🔒"),(936,"中文密码"),(932,"日本語パスワード")})
    {
        string archive=Path.Combine(test,"unicode-"+item.Item1+".zip");
        var packed=await new CompressionEngine(toolsDirectory:Path.Combine(workspace,"PC","tools")).CreateAsync(new(new[]{source},archive,CompressionEngine.Formats.Single(f=>f.Id=="zip"),item.Item2,PasswordCodePage:item.Item1));
        Assert(packed.Success,packed.Message);var probe=ZipPasswordProbe.Open(archive)!;
        Assert(probe.Matches(EncodingCatalog.Get(item.Item1).GetBytes(item.Item2)),"Encoded password rejected");
    }
});
await Check("stop-after-verified-early-match-20001",async()=>
{
    string password="early-valid-password";var probe=await Probe("AES256",password);
    var passwords=Enumerable.Range(0,20000).Select(i=>"wrong-"+i).ToList();passwords.Insert(64,password);int visited=0,verified=0;
    var watch=Stopwatch.StartNew();bool found=await ZipPasswordProbe.FindAsync(probe,passwords,p=>{visited++;return new[]{utf8};},(p,e)=>{verified++;return Task.FromResult(p==password);},default);
    double seconds=watch.Elapsed.TotalSeconds;Assert(found&&visited<200&&verified>=1,"Scanned full book or missed match");
    File.WriteAllText(Path.Combine(root,"提前停止.json"),JsonSerializer.Serialize(new{total=passwords.Count,visited,verified,seconds}));
});
await Check("verifier-collision-requires-real-verification",async()=>
{
    const string password="crypto-correct";var probe=await Probe("ZipCrypto",password);
    string collision=Enumerable.Range(0,10000).Select(i=>"wrong-collision-"+i).First(p=>probe.Matches(utf8.GetBytes(p)));
    int verified=0;bool found=await ZipPasswordProbe.FindAsync(probe,new[]{collision,password},p=>new[]{utf8},(p,e)=>{verified++;return Task.FromResult(p==password);},default);
    Assert(found&&verified==2,"Verifier collision accepted as a valid password");
});
await Check("encoded-byte-dedup-and-no-match",async()=>
{
    var probe=await Probe("AES256","ascii-valid");int verified=0;bool found=await ZipPasswordProbe.FindAsync(probe,new[]{"ascii-valid","ascii-valid"},p=>new[]{utf8,EncodingCatalog.Get(1252)},(p,e)=>{verified++;return Task.FromResult(false);},default);
    Assert(!found&&verified==1,"Identical password bytes were checked twice");
});
await Check("cancel-during-lazy-book-enumeration",async()=>
{
    var probe=await Probe("AES256","never-found");using var cancellation=new CancellationTokenSource();int visited=0;
    try{await ZipPasswordProbe.FindAsync(probe,Enumerable.Range(0,10000).Select(i=>"wrong-"+i).ToArray(),p=>{if(++visited==80)cancellation.Cancel();return new[]{utf8};},(p,e)=>Task.FromResult(false),cancellation.Token);throw new Exception("Cancellation ignored");}
    catch(OperationCanceledException){Assert(visited<=80,"Kept enumerating cancelled input");}
});
await Check("full-scan-versus-early-match-benchmark",async()=>
{
    var probe=await Probe("AES256","benchmark-valid");var passwords=Enumerable.Range(0,4999).Select(i=>"benchmark-wrong-"+i).ToList();passwords.Insert(64,"benchmark-valid");
    var watch=Stopwatch.StartNew();var old=await ZipPasswordProbe.FilterAsync(probe,passwords,p=>new[]{utf8},default);double full=watch.Elapsed.TotalSeconds;
    watch.Restart();bool found=await ZipPasswordProbe.FindAsync(probe,passwords,p=>new[]{utf8},(p,e)=>Task.FromResult(p=="benchmark-valid"),default);double early=watch.Elapsed.TotalSeconds;
    Assert(found&&old.Any(p=>p.Password=="benchmark-valid"),"Benchmark missed real password");
    File.WriteAllText(Path.Combine(root,"5000条密码性能对比.json"),JsonSerializer.Serialize(new{passwords=passwords.Count,matchPosition=65,fullScanSeconds=full,earlyStopSeconds=early,speedup=full/early}));
    Console.WriteLine($"5000 candidates, position65: {full:F3}s -> {early:F3}s ({full/early:F1}x)");
});
File.WriteAllText(Path.Combine(root,"回归报告.json"),JsonSerializer.Serialize(new{passed=records.Count-failed,total=records.Count,tests=records},new JsonSerializerOptions{WriteIndented=true}));
Environment.ExitCode=failed==0?0:1;
}
}
