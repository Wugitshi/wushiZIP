using System.Text;

namespace WushiZip;

public sealed record EncodingChoice(int CodePage, string Label, string WebName)
{
    public override string ToString() => Label;
}

public static class EncodingCatalog
{
    static EncodingCatalog(){Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);}
    private static readonly int[] CommonPages = [65001, 936, 54936, 1200, 1201, 950, 932, 1252, 437, 28591, 12000, 12001, 51949];
    public static IReadOnlyList<EncodingChoice> All { get; } = Build();
    public static IReadOnlyList<EncodingChoice> EntryChoices { get; } = new[] { new EncodingChoice(0, "使用全局编码", "") }.Concat(All).ToArray();
    private static IReadOnlyList<EncodingChoice> Build()
    {
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
        var names = new Dictionary<int,string> {
            [65001]="UTF-8",[1200]="UTF-16 LE（小端）",[1201]="UTF-16 BE（大端）",
            [12000]="UTF-32 LE（小端）",[12001]="UTF-32 BE（大端）",[936]="GBK / GB2312",
            [54936]="GB18030",[950]="Big5（繁体中文）",[932]="Shift-JIS（日文）",
            [51949]="EUC-KR（韩文）",[1252]="Windows-1252",[437]="OEM 437",[28591]="ISO-8859-1",[20127]="ASCII"
        };
        var result = new List<EncodingChoice>();
        foreach (var info in Encoding.GetEncodings())
        {
            try
            {
                var enc=Encoding.GetEncoding(info.CodePage,EncoderFallback.ExceptionFallback,DecoderFallback.ExceptionFallback);
                string label=names.TryGetValue(info.CodePage,out var name)?name:info.DisplayName;
                result.Add(new(info.CodePage,$"{label}  ·  {info.CodePage}",enc.WebName));
            }
            catch (ArgumentException) { }
        }
        return result.OrderBy(x=>Array.IndexOf(CommonPages,x.CodePage) is int n && n>=0?n:1000).ThenBy(x=>x.Label,StringComparer.OrdinalIgnoreCase).ToArray();
    }
    public static Encoding Get(int codePage) => Encoding.GetEncoding(codePage,EncoderFallback.ExceptionFallback,DecoderFallback.ExceptionFallback);
    public static IReadOnlyList<Encoding> ForPassword(Settings settings, int entryCodePage=0)
    {
        if(entryCodePage>0)return [Get(entryCodePage)];
        var pages=new List<int>{settings.PasswordCodePage};
        if(settings.TryCommonPasswordEncodings)pages.AddRange(CommonPages);
        return pages.Distinct().Select(Get).ToArray();
    }
    public static string Name(int codePage) => All.FirstOrDefault(x=>x.CodePage==codePage)?.Label ?? codePage.ToString();
    public static int Resolve(string name) => int.TryParse(name,out int page)?Get(page).CodePage:Encoding.GetEncoding(name).CodePage;
}
