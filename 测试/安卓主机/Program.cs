using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using WushiZip;

string workspace=@"D:\jiebao\wushiZIP", validation=Path.Combine(workspace,"验证","安卓1.2.4");
Environment.SetEnvironmentVariable("WUSHIZIP_DATA_DIR",Path.Combine(workspace,"data"));
string input=@"D:\下载\qq\5.3.3凸透镜成像题-调整高度【AZ】\5.3.3凸透镜成像题-调整高度【AZ】.mp4";
string Hash(string file){using var stream=File.OpenRead(file);return Convert.ToHexString(SHA256.HashData(stream));}
var sourceHash=Hash(input);
var dataHashes=Directory.GetFiles(Path.Combine(workspace,"data")).ToDictionary(file=>Path.GetFileName(file)!,Hash);
var credentials=PasswordBookStore.Load().Where(entry=>entry.Enabled).ToList();
var jars=Directory.GetFiles(Path.Combine(workspace,"安卓","源码","android","project","libs"),"*.jar");
string classpath=string.Join(';',new[]{Path.Combine(validation,"classes"),Path.Combine(workspace,"android-release-1.2.4","app.jar")}.Concat(jars));
var info=new ProcessStartInfo(@"C:\Program Files\Java\jdk-25.0.2\bin\java.exe") { UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true,RedirectStandardError=true,StandardInputEncoding=new UTF8Encoding(false),StandardOutputEncoding=Encoding.UTF8,StandardErrorEncoding=Encoding.UTF8 };
foreach(string arg in new[]{"-cp",classpath,"HostMediaCheck",Path.Combine(workspace,"tools","7zip","7z.exe"),input,Path.Combine(validation,"实际MP4")})info.ArgumentList.Add(arg);
using var process=Process.Start(info)!;
await process.StandardInput.WriteLineAsync(credentials.Count.ToString());
foreach(var entry in credentials){await process.StandardInput.WriteLineAsync(Convert.ToBase64String(Encoding.UTF8.GetBytes(entry.Password)));await process.StandardInput.WriteLineAsync(entry.CodePage==0?"":Encoding.GetEncoding(entry.CodePage).WebName);}
process.StandardInput.Close();credentials.Clear();
var outputTask=process.StandardOutput.ReadToEndAsync();var errorTask=process.StandardError.ReadToEndAsync();
using var timeout=new CancellationTokenSource(TimeSpan.FromSeconds(180));
try{await process.WaitForExitAsync(timeout.Token);}catch(OperationCanceledException){process.Kill(true);throw new IOException("安卓核心实际 MP4 验证超时。");}
string output=await outputTask,error=await errorTask;
File.WriteAllText(Path.Combine(validation,"实际MP4日志.txt"),output+error,Encoding.UTF8);
if(process.ExitCode!=0)throw new IOException("安卓核心实际文件验证失败，请查看日志。");
string result=output.Split('\n').Single(line=>line.StartsWith("RESULT\t"))[7..].TrimEnd('\r');
double seconds=double.Parse(output.Split('\n').Single(line=>line.StartsWith("SECONDS\t"))[8..],System.Globalization.CultureInfo.InvariantCulture);
var files=Directory.GetFiles(result,"*",SearchOption.AllDirectories).Select(file=>new{Path=Path.GetRelativePath(result,file),Length=new FileInfo(file).Length,SHA256=Hash(file)}).OrderBy(file=>file.Path).ToList();
var baselineDirectory=Directory.GetDirectories(Path.Combine(workspace,"验证","1.2.3正式版")).Single();
var baseline=Directory.GetFiles(baselineDirectory,"*",SearchOption.AllDirectories).Select(file=>new{Path=Path.GetRelativePath(baselineDirectory,file),Length=new FileInfo(file).Length,SHA256=Hash(file)}).OrderBy(file=>file.Path).ToList();
bool same=JsonSerializer.Serialize(files)==JsonSerializer.Serialize(baseline),sourceUnchanged=Hash(input)==sourceHash,dataUnchanged=dataHashes.All(pair=>Hash(Path.Combine(workspace,"data",pair.Key!))==pair.Value);
var report=new{Version="1.2.4",HostJava=true,PhysicalAndroidDevice=false,Seconds=seconds,OutputMatchesBaseline=same,SourceUnchanged=sourceUnchanged,DataUnchanged=dataUnchanged,Files=files};
File.WriteAllText(Path.Combine(validation,"实际MP4报告.json"),JsonSerializer.Serialize(report,new JsonSerializerOptions{WriteIndented=true}),Encoding.UTF8);
Console.WriteLine(JsonSerializer.Serialize(new{seconds,same,sourceUnchanged,dataUnchanged,FileCount=files.Count}));
if(!same||!sourceUnchanged||!dataUnchanged)throw new IOException("输出或源文件校验失败。");
