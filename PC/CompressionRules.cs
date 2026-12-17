using System.Text.RegularExpressions;

namespace WushiZip;

public static class CompressionRules
{
    public static readonly string[] SevenZipLabels={"LZMA2 [std]","LZMA [std]","PPMd [std]","BZip2 [std]","Deflate [std]","Deflate64 [std]","Zstandard","Brotli","LZ4","LZ5","Lizard, FastLZ4","Lizard, LIZv1","Lizard, FastLZ4 + Huffman","Lizard, LIZv1 + Huffman","Copy [std]","LZMA2, Fast [std]"};
    public static readonly string[] SolidChoices={"Auto","非固实","固实","16M","32M","64M","128M","256M","512M","1G","2G","4G","8G","16G","32G","64G","5%","10%","20%","25%","50%","75%","100%"};
    public static string NativeMethod(string value)=>value switch{
        "LZMA2, Fast [std]"=>"FLZMA2","Zstandard"=>"ZSTD","Brotli"=>"BROTLI",
        _ when value.StartsWith("Lizard,",StringComparison.Ordinal)=>"LIZARD",
        _=>value.Replace(" [std]","").ToUpperInvariant() switch{"PPMD"=>"PPMd","COPY"=>"Copy","BZIP2"=>"BZip2","DEFLATE"=>"Deflate","DEFLATE64"=>"Deflate64",var native=>native}};
    public static (int Min,int Max) QualityRange(string method)=>method switch{
        "Lizard, FastLZ4"=>(10,19),"Lizard, LIZv1"=>(20,29),"Lizard, FastLZ4 + Huffman"=>(30,39),"Lizard, LIZv1 + Huffman"=>(40,49),
        _=>NativeMethod(method) switch{"ZSTD"=>(1,22),"BROTLI"=>(0,11),"LZ4"=>(1,12),"LZ5"=>(1,15),"LIZARD"=>(10,49),"FLZMA2"=>(0,10),"Copy"=>(0,0),_=>(0,9)}};
    public static int DictionaryMaximum(string method)=>NativeMethod(method) switch{"LZMA" or "LZMA2" or "PPMd"=>4095,"FLZMA2"=>1024,_=>0};
    public static int? DefaultQuality(string method)=>method.StartsWith("Lizard,",StringComparison.Ordinal)?QualityRange(method).Min:null;
    public static void Validate(string method,int? quality,int dictionary)
    {
        var range=QualityRange(method);if(quality.HasValue&&(quality<range.Min||quality>range.Max))throw new IOException($"{method} 的编码质量范围为 {range.Min}–{range.Max}。");
        int max=DictionaryMaximum(method);if(dictionary<0||dictionary>max)throw new IOException(max==0?"此编码器不支持自定义字典，请使用 0（默认）。":$"字典范围为 1–{max} MiB，或 0（默认）。");
    }
    public static string? SolidArgument(string value,long inputBytes)
    {
        value=value.Trim();if(value.Length==0||value.Equals("Auto",StringComparison.OrdinalIgnoreCase))return null;
        if(value is "非固实" or "off" or "non-solid")return "-ms=off";if(value is "固实" or "on" or "solid")return "-ms=on";
        if(value.EndsWith('%')){if(!int.TryParse(value[..^1],out int percent)||percent<1||percent>100)throw new IOException("固实百分比范围为 1%–100%（输入文件总大小）。");long size=checked(inputBytes/100*percent+inputBytes%100*percent/100);return size==0?"-ms=off":"-ms="+size+"b";}
        if(!Regex.IsMatch(value,@"^\d+\s*(B|K|KB|KIB|M|MB|MIB|G|GB|GIB)$",RegexOptions.IgnoreCase))throw new IOException("固实大小请选择固实、非固实、4G、20% 等。");
        return "-ms="+ArchiveParts.ParseSize(value)+"b";
    }
}
