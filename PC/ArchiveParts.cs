using System.Text.RegularExpressions;

namespace WushiZip;

public static class ArchiveParts
{
    public static IReadOnlyList<string> NativeVolumeFiles(string input,int count)
    {
        input=Path.GetFullPath(input);string name=Path.GetFileName(input),parent=Path.GetDirectoryName(input)!;
        if(count<2||count>100000)return [input];
        var rar=Regex.Match(name,@"^(.*\.part)\d+(\.rar(?:\.mp4)?)$",RegexOptions.IgnoreCase);
        var files=new List<string>{input};
        if(rar.Success)
        {
            int width=name.Length-rar.Groups[1].Length-rar.Groups[2].Length;files.Clear();
            for(int index=1;index<=count;index++)files.Add(Path.Combine(parent,rar.Groups[1].Value+index.ToString("D"+width)+rar.Groups[2].Value));
        }
        else if(Path.GetExtension(input).Equals(".zip",StringComparison.OrdinalIgnoreCase))
            for(int index=1;index<count;index++)files.Add(Path.Combine(parent,Path.GetFileNameWithoutExtension(input)+".z"+index.ToString("D2")));
        else if(Path.GetExtension(input).Equals(".rar",StringComparison.OrdinalIgnoreCase))
            for(int index=0;index<count-1;index++)files.Add(Path.Combine(parent,Path.GetFileNameWithoutExtension(input)+".r"+index.ToString("D2")));
        return files.All(File.Exists)?files:[input];
    }
    public static long ParseSize(string value)
    {
        if(string.IsNullOrWhiteSpace(value))return 0;var match=Regex.Match(value.Trim(),@"^(\d+)\s*(B|K|KB|KIB|M|MB|MIB|G|GB|GIB)?$",RegexOptions.IgnoreCase);
        if(!match.Success||!long.TryParse(match.Groups[1].Value,out long size))throw new IOException("分卷大小请使用 100M、1G 或字节数。");
        long multiplier=match.Groups[2].Value.ToUpperInvariant() switch{"K" or "KB" or "KIB"=>1024,"M" or "MB" or "MIB"=>1024*1024,"G" or "GB" or "GIB"=>1024L*1024*1024,_=>1};size=checked(size*multiplier);
        if(size<1024)throw new IOException("分卷大小至少为 1 KiB。");return size;
    }
    public static async Task<IReadOnlyList<string>> PublishAsync(string file,string output,long size,CancellationToken stop)
    {
        if(size==0){File.Move(file,output);return new[]{output};}long count=(new FileInfo(file).Length+size-1)/size;if(count>100000)throw new IOException("分卷数量超过 100000。");
        var targets=Enumerable.Range(1,(int)Math.Max(1,count)).Select(index=>output+"."+index.ToString("D3")).ToArray();foreach(var target in targets)if(File.Exists(target)||Directory.Exists(target))throw new IOException("分卷已存在："+Path.GetFileName(target));
        var staged=new List<string>();var published=new List<string>();try{
            await using var input=File.OpenRead(file);byte[] buffer=new byte[1024*1024];foreach(var target in targets){stop.ThrowIfCancellationRequested();string stage=Path.Combine(Path.GetDirectoryName(file)!,Guid.NewGuid().ToString("N")+".part");staged.Add(stage);await using var outFile=new FileStream(stage,FileMode.CreateNew,FileAccess.Write,FileShare.None,1024*1024,true);long left=Math.Min(size,input.Length-input.Position);while(left>0){int bytes=(int)Math.Min(buffer.Length,left);await input.ReadExactlyAsync(buffer.AsMemory(0,bytes),stop);await outFile.WriteAsync(buffer.AsMemory(0,bytes),stop);left-=bytes;}}
            for(int index=0;index<targets.Length;index++){stop.ThrowIfCancellationRequested();File.Move(staged[index],targets[index]);published.Add(targets[index]);}return targets;
        }catch{foreach(var target in published)File.Delete(target);throw;}finally{foreach(var stage in staged)if(File.Exists(stage))File.Delete(stage);}
    }
    public static async Task<string?> JoinAsync(string first,string folder,CancellationToken stop,IEnumerable<string>? companions=null,Action<string>? consumed=null)
    {
        var match=Regex.Match(Path.GetFileName(first),@"^(.*)\.0*1$",RegexOptions.IgnoreCase);if(!match.Success)return null;
        string stem=match.Groups[1].Value,parent=Path.GetDirectoryName(first)!;
        var candidates=Directory.EnumerateFiles(parent).Concat(companions??[]).Where(File.Exists).Select(Path.GetFullPath).Distinct(StringComparer.OrdinalIgnoreCase);
        var all=candidates.Select(path=>(Path:path,Match:Regex.Match(Path.GetFileName(path),"^"+Regex.Escape(stem)+@"\.(\d{3,})$",RegexOptions.IgnoreCase))).Where(entry=>entry.Match.Success).Select(entry=>(entry.Path,Index:int.Parse(entry.Match.Groups[1].Value))).ToArray();
        var ordered=all.GroupBy(entry=>entry.Index).Select(group=>
        {
            if(group.Count()!=1)throw new IOException("找到多个同名分卷，无法确定配对："+Path.GetFileName(group.First().Path));
            return group.Single();
        }).OrderBy(entry=>entry.Index).ToArray();
        var parts=ordered.TakeWhile((entry,index)=>entry.Index==index+1).ToArray();
        if(parts.Length==0)throw new IOException("缺少首个分卷，请补齐全部分卷。");
        string target=Path.Combine(folder,stem);await using var output=new FileStream(target,FileMode.CreateNew,FileAccess.Write,FileShare.None,1024*1024,true);foreach(var part in parts){await using var input=File.OpenRead(part.Path);await input.CopyToAsync(output,1024*1024,stop);consumed?.Invoke(part.Path);}return target;
    }
}
