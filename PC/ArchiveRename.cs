using System.Text.RegularExpressions;

namespace WushiZip;

public static class ArchiveRename
{
    public static readonly string[] Templates={"{}（）","{}【】","{}（）【】","【】{}（）","{name}-{password}","{name}_{password}","{name}【{time}】","【{time}】{name}","{name}_{duration}s"};
    public static string Render(string template,string name,string password,DateTime finished,TimeSpan duration,string timeFormat)
    {
        if(string.IsNullOrWhiteSpace(template))throw new IOException("改名模板不能为空。");
        string value=Regex.Replace(template,@"\{\}|（）|\(\)|【】|\{name\}|\{password\}|\{time\}|\{date\}|\{duration\}",match=>match.Value switch{
            "{}" or "{name}"=>name,"（）"=>"（"+password+"）","()"=>"("+password+")","【】"=>"【"+finished.ToString(timeFormat)+"】","{password}"=>password,"{time}" or "{date}"=>finished.ToString(timeFormat),_=>duration.TotalSeconds.ToString("0.00",System.Globalization.CultureInfo.InvariantCulture)});
        foreach(char character in Path.GetInvalidFileNameChars())value=value.Replace(character,'_');value=value.Trim().TrimEnd('.');
        if(value.Length==0)throw new IOException("模板生成的文件名为空。");if(value.Length>180)value=value[..180];
        if(Regex.IsMatch(value,@"^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)",RegexOptions.IgnoreCase))value="_"+value;
        return value;
    }
    private static (string Stem,string Extension) NameParts(string name){foreach(string suffix in new[]{".tar.gz",".tar.bz2",".tar.xz",".tar.zst",".tar.br",".tar.lz4",".tar.lz5",".tar.liz"})if(name.EndsWith(suffix,StringComparison.OrdinalIgnoreCase))return(name[..^suffix.Length],name[^suffix.Length..]);return(Path.GetFileNameWithoutExtension(name),Path.GetExtension(name));}
    public static string Apply(string input,string template,string password,DateTime finished,TimeSpan duration,string timeFormat)
    {
        input=Path.GetFullPath(input);string parent=Path.GetDirectoryName(input)!,name=Path.GetFileName(input);var sources=new List<(string Path,string Suffix)>();
        var numeric=Regex.Match(name,@"^(.*)\.(\d{3,})$");var part=Regex.Match(name,@"^(.*)(\.part\d+\.rar)$",RegexOptions.IgnoreCase);string stem,extension;
        if(numeric.Success){(stem,extension)=NameParts(numeric.Groups[1].Value);var pattern=new Regex("^"+Regex.Escape(numeric.Groups[1].Value)+@"(\.\d{3,})$",RegexOptions.IgnoreCase);foreach(string file in Directory.EnumerateFiles(parent)){var match=pattern.Match(Path.GetFileName(file));if(match.Success)sources.Add((file,extension+match.Groups[1].Value));}}
        else if(part.Success){stem=part.Groups[1].Value;var pattern=new Regex("^"+Regex.Escape(stem)+@"(\.part\d+\.rar)$",RegexOptions.IgnoreCase);foreach(string file in Directory.EnumerateFiles(parent)){var match=pattern.Match(Path.GetFileName(file));if(match.Success)sources.Add((file,match.Groups[1].Value));}}
        else{(stem,extension)=NameParts(name);sources.Add((input,extension));if(extension.Equals(".zip",StringComparison.OrdinalIgnoreCase)||extension.Equals(".rar",StringComparison.OrdinalIgnoreCase)){string volume=extension.Equals(".zip",StringComparison.OrdinalIgnoreCase)?"z":"r";var pattern=new Regex("^"+Regex.Escape(stem)+@"\."+volume+@"\d\d$",RegexOptions.IgnoreCase);foreach(string file in Directory.EnumerateFiles(parent))if(pattern.IsMatch(Path.GetFileName(file)))sources.Add((file,Path.GetExtension(file)));}}
        if(sources.Count==0)throw new IOException("找不到需要改名的原压缩包。");sources=sources.OrderBy(source=>source.Path,StringComparer.OrdinalIgnoreCase).ToList();string rendered=Render(template,stem,password,finished,duration,timeFormat);List<(string Source,string Target,string Temp)> plan;int index=1;
        do{string candidate=rendered+(index==1?"":" ("+index+")");plan=sources.Select(source=>(Source:source.Path,Target:Path.Combine(parent,candidate+source.Suffix),Temp:Path.Combine(parent,".wushizip-rename-"+Guid.NewGuid().ToString("N")))).ToList();index++;if(index>10000)throw new IOException("同名文件过多，无法改名。");}while(plan.Any(entry=>(File.Exists(entry.Target)||Directory.Exists(entry.Target))&&!entry.Source.Equals(entry.Target,StringComparison.OrdinalIgnoreCase)));
        if(plan.All(entry=>entry.Source.Equals(entry.Target,StringComparison.OrdinalIgnoreCase)))return input;
        var staged=new List<(string Source,string Target,string Temp)>();var published=new List<(string Source,string Target,string Temp)>();
        try{foreach(var entry in plan){File.Move(entry.Source,entry.Temp);staged.Add(entry);}foreach(var entry in plan){File.Move(entry.Temp,entry.Target);published.Add(entry);}return plan.Single(entry=>entry.Source.Equals(input,StringComparison.OrdinalIgnoreCase)).Target;}
        catch{foreach(var entry in published.AsEnumerable().Reverse())if(File.Exists(entry.Target)&&!File.Exists(entry.Source))File.Move(entry.Target,entry.Source);foreach(var entry in staged)if(File.Exists(entry.Temp)&&!File.Exists(entry.Source))File.Move(entry.Temp,entry.Source);throw;}
    }
}
