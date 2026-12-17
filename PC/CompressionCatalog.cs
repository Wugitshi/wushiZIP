namespace WushiZip;

public static class CompressionCatalog
{
    public static readonly string[] ZipMethods={"Deflate","Copy","Deflate64","BZip2","LZMA","PPMd","ZSTD","XZ"};
    public static readonly string[] ArcMethods={"0","1","2","3","4","5","6","7","8","9","lzma","ppmd","grzip","tor","rep","dict","delta","exe","mm"};
    public static readonly string[] PeaMethods={"PCOMPRESS0","PCOMPRESS1","PCOMPRESS2","PCOMPRESS3"};
    public static readonly string[] Filters={"Auto","off","BCJ","BCJ2","ARM","ARMT","ARM64","PPC","IA64","SPARC","RISCV","Delta","Swap2","Swap4"};
    public static IReadOnlyList<string> Methods(ArchiveFormat format)=>format.Id switch{
        "7z"=>CompressionEngine.SevenZipMethods.Concat(CompressionRules.SevenZipLabels).Distinct().ToArray(),
        "zip" or "zipx" or "mp4" or "mp4zarchive" or "mkv" or "apate"=>ZipMethods,
        "arc"=>ArcMethods,"pea"=>PeaMethods,"zpaq"=>new[]{"0","1","2","3","4","5"},
        "lpaq1" or "lpaq5" or "lpaq8"=>new[]{"0","1","2","3","4","5","6","7","8","9"},
        "paq8f" or "paq8l" or "paq8o" or "paq8jd"=>new[]{"0","1","2","3","4","5","6","7","8"},
        _=>new[]{"Default"}};
    public static IReadOnlyList<string> Encryption(ArchiveFormat format)=>format.Id switch{
        "7z"=>new[]{"AES256","XChaCha20","XChaCha20-Poly1305","AXP","AXA","XAA"},
        "arc"=>new[]{"aes","blowfish","serpent","twofish"},
        "pea"=>new[]{"EAX256","TF256","SP256","EAX","TF","SP","HMAC","TRIATS","TRITSA","TRISAT","SRIATS","SRITSA","SRISAT","HRIATS","HRITSA","HRISAT"},
        "zpaq"=>new[]{"AES256"},_=>new[]{"AES256"}};
    public static string NormalizeMethod(ArchiveFormat format,string method)=>method is "LZMA2" or "Default"&&!Methods(format).Contains(method)?format.Id switch{
        "zip" or "zipx" or "mp4" or "mp4zarchive" or "mkv" or "apate"=>"Deflate","arc"=>"3","pea"=>"PCOMPRESS2","zpaq"=>"1","lpaq1" or "lpaq5" or "lpaq8"=>"1","paq8f" or "paq8l" or "paq8o" or "paq8jd"=>"1",_=>"Default"}:method;
    public static bool IsExtra(string id)=>id is "arc" or "pea" or "zpaq" or "bcm" or "balz" or "quad" or "lpaq1" or "lpaq5" or "lpaq8" or "paq8f" or "paq8l" or "paq8o" or "paq8jd" or "upx";
    public static IEnumerable<ArchiveFormat> Extras=>new[]{
        new ArchiveFormat("zipx","ZIPX", ".zipx","zip",Password:true),new("arc","ARC · FreeArc", ".arc",null,Password:true),
        new("pea","PEA · PeaZip", ".pea",null,Password:true),new("zpaq","ZPAQ", ".zpaq",null,Password:true),
        new("lpaq1","LPAQ1（TAR）", ".tar.lpaq1",null),new("lpaq5","LPAQ5（TAR）", ".tar.lpaq5",null),new("lpaq8","LPAQ8（TAR）", ".tar.lpaq8",null),
        new("paq8f","PAQ8F（TAR）", ".paq8f",null),new("paq8l","PAQ8L（TAR）", ".paq8l",null),new("paq8o","PAQ8O（TAR）", ".paq8o",null),new("paq8jd","PAQ8JD（TAR）", ".paq8jd",null),
        new("bcm","BCM（TAR）", ".tar.bcm",null),new("balz","BALZ（TAR）", ".tar.balz",null),new("quad","QUAD（TAR）", ".tar.quad",null),
        new("upx","UPX · 可执行文件压缩", ".exe",null)};
}
