using System.Diagnostics;
using System.Text;
using System.Text.RegularExpressions;

namespace WushiZip;

public sealed record ProcessResult(int Code, string Output, string Error);
public static class ProcessRunner
{
    public static async Task<ProcessResult> RunAsync(string executable,IEnumerable<string> arguments,string workingDirectory,
        CancellationToken cancellation=default,string? input=null,Action<int>? progress=null,bool rejectPasswordPrompt=false)
    {
        cancellation.ThrowIfCancellationRequested();
        var start=new ProcessStartInfo(executable){UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,
            RedirectStandardOutput=true,RedirectStandardError=true,StandardOutputEncoding=Encoding.UTF8,
            StandardErrorEncoding=Encoding.UTF8,StandardInputEncoding=new UTF8Encoding(false),WorkingDirectory=workingDirectory};
        start.Environment["TMP"]=workingDirectory;start.Environment["TEMP"]=workingDirectory;start.Environment["TMPDIR"]=workingDirectory;
        foreach(var argument in arguments)start.ArgumentList.Add(argument);
        using var process=new Process{StartInfo=start};process.Start();await using var job=ProcessJob.Attach(process);
        void Stop(){job?.Stop();try{if(!process.HasExited)process.Kill(true);}catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}}
        using var registration=cancellation.Register(Stop);
        int totalOutput=0;
        async Task<string> Read(StreamReader reader,bool report)
        {
            try{
                var text=new StringBuilder();char[] buffer=new char[4096];int count;
                while((count=await reader.ReadAsync(buffer.AsMemory(),cancellation))!=0){
                    if(Interlocked.Add(ref totalOutput,count)>4*1024*1024){Stop();throw new IOException("组件输出超过 4 MiB，已终止组件；请减少本次处理的文件数量。");}
                    text.Append(buffer,0,count);string tail=text.ToString(Math.Max(0,text.Length-512),Math.Min(512,text.Length));
                    if(rejectPasswordPrompt&&Regex.IsMatch(tail,@"(?i)(?:enter|input|type|wrong|incorrect|bad)[^\r\n]{0,35}password|password\s*[:?]|(?:输入|错误|不正确)[^\r\n]{0,20}密码")){Stop();throw new IOException("密码未通过，已跳过组件的交互式密码提示。");}
                    if(report&&progress!=null){var matches=Regex.Matches(tail,@"(?:PROGRESS:\s*(\d{1,3})(?:%|(?=\s|$))|(?<![\w.])(\d{1,3})%)");if(matches.Count>0){var match=matches[^1];string number=match.Groups[1].Success?match.Groups[1].Value:match.Groups[2].Value;if(int.TryParse(number,out int value)&&value<=100)progress(value);}}
                }return text.ToString();
            }catch{Stop();throw;}
        }
        var stdout=Read(process.StandardOutput,true);var stderr=Read(process.StandardError,false);
        try{
            if(input!=null)await process.StandardInput.WriteLineAsync(input.AsMemory(),cancellation);
            process.StandardInput.Close();
            async Task WaitProcess(){await process.WaitForExitAsync(cancellation);job?.Stop();}
            await Task.WhenAll(stdout,stderr,WaitProcess());
            cancellation.ThrowIfCancellationRequested();return new(process.ExitCode,await stdout,await stderr);
        }catch{Stop();try{await process.WaitForExitAsync();}catch(InvalidOperationException){}throw;}
    }
}
