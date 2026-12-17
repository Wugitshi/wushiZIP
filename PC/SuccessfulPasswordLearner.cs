using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Serialization;

namespace WushiZip;

public sealed record VerifiedPassword([property: JsonIgnore] string Password, int CodePage = 0);

public static class SuccessfulPasswordLearner
{
    public static int Remember(IEnumerable<VerifiedPassword> verified, bool protectNewBook, string note = "解压成功自动保存")
    {
        var candidates=verified.Where(p=>p.Password.Length>0).DistinctBy(p=>p.Password,StringComparer.Ordinal).ToArray();
        if(candidates.Length==0)return 0;
        Directory.CreateDirectory(AppDataPaths.DataDirectory);
        using var fileLock=AcquireLock();
        var stored=PasswordBookStore.Load();
        var known=stored.Select(e=>e.Password).ToHashSet(StringComparer.Ordinal);
        int added=0;
        foreach(var candidate in candidates)
        {
            if(!known.Add(candidate.Password))continue;
            stored.Add(new(){Password=candidate.Password,CodePage=candidate.CodePage,Note=note,Enabled=true});
            added++;
        }
        if(added>0)PasswordBookStore.SavePreservingExisting(stored,File.Exists(PasswordBookStore.FilePath)?PasswordBookStore.IsProtected:protectNewBook);
        return added;
    }
    private static FileStream AcquireLock()
    {
        string path=Path.Combine(AppDataPaths.DataDirectory,"password-book.lock");
        for(int i=0;;i++)
        {
            try{return new(path,FileMode.OpenOrCreate,FileAccess.ReadWrite,FileShare.None);}
            catch(IOException) when(i<100){Thread.Sleep(20);}
        }
    }
}
