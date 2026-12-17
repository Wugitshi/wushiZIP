namespace WushiZip;

public static class PeaZipBackends
{
    public static bool? PasswordProtected(string file)
    {
        using var stream=File.OpenRead(file);byte[] header=new byte[Math.Min(32,stream.Length)];stream.ReadExactly(header);string id=Path.GetExtension(file).TrimStart('.').ToLowerInvariant();
        if(id=="pea"&&header.Length>=22&&header[0]==234&&header.AsSpan(10,6).SequenceEqual(new byte[]{0,0,80,79,68,0}))return header[18] is 48 or 49 or 50 or 51 or >=65 and <=76;
        if(id=="zpaq")return header.Length<13||!header.AsSpan(0,13).SequenceEqual(new byte[]{0x37,0x6b,0x53,0x74,0xa0,0x31,0x83,0xd3,0x8c,0xb2,0x28,0xb0,0xd3});
        return null;
    }
    public static string Executable(string tools,string id)=>Path.Combine(tools,"peazip",id switch{
        "arc"=>"res/bin/arc/Arc.exe","pea"=>"pea.exe","zpaq"=>"res/bin/zpaq/zpaq.exe",
        "bcm" or "balz" or "quad"=>"res/bin/quad/"+id+".exe","upx"=>"res/bin/upx/upx.exe",
        "lpaq1" or "lpaq5" or "lpaq8"=>"res/bin/lpaq/"+id+".exe",_=>"res/bin/paq/"+id+".exe"});
    private static string Safe(string text,string password)=>password.Length==0?text:text.Replace(password,"[密码已隐藏]",StringComparison.Ordinal);
    public static async Task CreateAsync(string tools,string id,string payload,string target,string method,int level,string password,string encryption,CancellationToken stop)
    {
        string executable=Executable(tools,id);if(!File.Exists(executable))throw new IOException("缺少 "+id+" 组件；请补齐 PC/tools/peazip 中对应的官方后端。");string directory=Path.GetDirectoryName(payload)!;string input=Path.GetFileName(payload),output=Path.GetFileName(target);var args=new List<string>();
        switch(id){
            case "arc":args.AddRange(new[]{"a","-i0","-m"+method,"-lc512","-ld512"});if(password.Length>0){args.Add("-hp"+password);args.Add("-ae"+(encryption=="AES256"?"aes":encryption));}args.AddRange(new[]{output,input});break;
            case "pea":
                string prefix=Path.GetFileNameWithoutExtension(target);string cipher=password.Length==0?"SHA256":encryption=="AES256"?"EAX256":encryption;args.AddRange(new[]{"PEA",Path.Combine(directory,prefix),"0",method,"SHA256","SHA256",cipher,"HIDDEN"});if(password.Length>0)args.AddRange(new[]{password,"NOKEYFILE"});args.AddRange(new[]{"FROMCL",payload});break;
            case "zpaq":args.AddRange(new[]{"a",output,input,"-m"+method});if(password.Length>0)args.AddRange(new[]{"-key",password});break;
            case "lpaq1":case "lpaq5":case "lpaq8":args.AddRange(new[]{method,input,output});break;
            case "bcm":args.AddRange(new[]{"-b20",input,output});break;
            case "balz":case "quad":args.AddRange(new[]{"c",input,output});break;
            case "upx":args.AddRange(new[]{"-"+Math.Clamp(level,1,9),"--exact","--overlay=copy","-o",output,input});break;
            default:args.AddRange(new[]{"-"+method,Path.GetFileNameWithoutExtension(target),input});break;
        }
        using var timeout=CancellationTokenSource.CreateLinkedTokenSource(stop);timeout.CancelAfter(TimeSpan.FromMinutes(30));
        ProcessResult result=await ProcessRunner.RunAsync(executable,args,directory,timeout.Token);
        if(id=="pea"&&!File.Exists(target)){var created=Directory.GetFiles(directory,Path.GetFileNameWithoutExtension(target)+"*.pea");if(created.Length==1)File.Move(created[0],target);}
        if(!File.Exists(target)&&id.StartsWith("paq8",StringComparison.Ordinal)){var created=Directory.GetFiles(directory,Path.GetFileNameWithoutExtension(target)+".paq8*");if(created.Length==1)File.Move(created[0],target);}
        if(result.Code!=0||!File.Exists(target)||result.Error.Contains("tmpfile")||result.Output.Contains("Cannot create"))throw new IOException(id+" 压缩失败："+Safe(result.Error+result.Output,password));
    }
    public static async Task<bool> ExtractAsync(string tools,string file,string output,string password,CancellationToken stop)
    {
        string id=Path.GetExtension(file).TrimStart('.').ToLowerInvariant();if(!CompressionCatalog.IsExtra(id)||id=="upx")return false;string executable=Executable(tools,id);if(!File.Exists(executable))throw new IOException("缺少 "+id+" 解压组件。");string local=Path.Combine(output,"input."+id);File.Copy(file,local);var args=new List<string>();
        switch(id){
            case "arc":args.AddRange(new[]{"x","-i0","-y","input.arc","-dp"+output});if(password.Length>0)args.Add("-p"+password);break;
            case "pea":args.AddRange(new[]{"UNPEA",local,Path.Combine(output,"unpea"),"RESETDATE","RESETATTR","EXTRACT2DIR","HIDDEN",password,"NOKEYFILE"});break;
            case "zpaq":Directory.CreateDirectory(Path.Combine(output,"extracted"));args.AddRange(new[]{"x","input.zpaq","-to","extracted/"});if(password.Length>0)args.AddRange(new[]{"-key",password});break;
            case "lpaq1":case "lpaq5":case "lpaq8":args.AddRange(new[]{"d","input."+id,"payload.tar"});break;
            case "bcm":args.AddRange(new[]{"-d","input.bcm","payload.tar"});break;
            case "quad":case "balz":args.AddRange(new[]{"d","input."+id,"payload.tar"});break;
            default:args.AddRange(new[]{"-d","input."+id});break;
        }
        using var timeout=CancellationTokenSource.CreateLinkedTokenSource(stop);timeout.CancelAfter(TimeSpan.FromSeconds(30));ProcessResult result;
        try{result=await ProcessRunner.RunAsync(executable,args,output,timeout.Token,rejectPasswordPrompt:id is "arc" or "pea");}catch(OperationCanceledException)when(!stop.IsCancellationRequested){throw new IOException("密码校验超时，已跳过此密码。");}File.Delete(local);
        if(result.Code!=0)throw new IOException(id+" 解压失败："+Safe(result.Error+result.Output,password));return true;
    }
}
