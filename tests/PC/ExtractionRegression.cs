using System.Text;
using System.Buffers.Binary;
using WushiZip;

internal static class ExtractionRegression
{
    public static async Task Run(string root,string packageRoot,Func<string,Func<Task>,Task> check,Action<bool,string> assert,Func<byte[],string,string?,byte[]> zip)
    {
        string suite=Path.Combine(root,"extraction-1.6-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(suite);
        string tools=Path.Combine(packageRoot,"tools");byte[] payload=Encoding.UTF8.GetBytes("跨层分卷和完整成功清理测试。");
        string Folder(string name){string folder=Path.Combine(suite,name);Directory.CreateDirectory(folder);return folder;}
        string Write(string folder,string name,byte[] bytes){string path=Path.Combine(folder,name);File.WriteAllBytes(path,bytes);return path;}
        Settings Config(string name,bool clean=false,bool delete=false)=>new(){OutputDirectory=Folder(name),Recursive=true,FinalFilesOnly=clean,DeleteOriginalAfterExtraction=delete,ParanoiaDirectory=Path.Combine(tools,"enc","paranoia")};
        Engine Create(RunOptions options,IProgress<ProgressUpdate>? progress=null,CancellationToken cancel=default)=>new(options,progress,cancel,tools);
        void Content(JobResult result){assert(result.Success&&!result.Partial,result.Message);assert(Directory.EnumerateFiles(result.Output!,"final.txt",SearchOption.AllDirectories).Any(path=>File.ReadAllBytes(path).SequenceEqual(payload)),"Final bytes differ");}

        await check("extraction-cleanup-defaults-off",()=>{assert(!new Settings().FinalFilesOnly&&!new Settings().DeleteOriginalAfterExtraction,"Cleanup must default off");assert(!new FilePasswordOptions("","").HasOverride,"Empty overrides must fall back");return Task.CompletedTask;});
        await check("first-volume-preserves-numeric-width",()=>{
            string folder=Folder("wide-volumes"),first=Write(folder,"sample.7z.0001",[]),second=Write(folder,"sample.7z.0002",[]),firstMedia=Write(folder,"sample.zip.0001.mp4",[]),secondMedia=Write(folder,"sample.zip.0002.mp4",[]);
            assert(Engine.FirstVolume(second)==first&&Engine.FirstVolume(secondMedia)==firstMedia,"Wide numeric first volume was not selected");return Task.CompletedTask;
        });
        await check("reverse-selected-wrapper-volumes-prioritize-first",()=>{
            var classify=typeof(MainWindow).GetMethod("IsCompanionVolume",System.Reflection.BindingFlags.NonPublic|System.Reflection.BindingFlags.Static)!;
            foreach(string suffix in new[]{"",".enc",".mp4",".mp4.enc"})
                foreach(int width in new[]{3,4})
                {
                    string first="payload.zip."+1.ToString("D"+width)+suffix,second="payload.zip."+2.ToString("D"+width)+suffix;
                    string[] ordered=new[]{second,first}.OrderBy(path=>(bool)classify.Invoke(null,new object[]{path})!).ToArray();
                    assert(ordered[0]==first,"Later selected volume ran before first: "+suffix+" width "+width);
                }
            return Task.CompletedTask;
        });
        await check("per-input-password-priority-and-learning-choice",async()=>{
            string input=Write(Folder("override-input"),"private.zip",zip(payload,"final.txt","文件密码・日本語"));
            var credential=new FilePasswordOptions("文件密码・日本語",SaveSuccessfulPasswords:false);
            var engine=Create(new(){Settings=Config("override-output"),Passwords=["wrong-global"],FilePasswords=new Dictionary<string,FilePasswordOptions>{{input,credential}}});
            Content(await engine.ExtractAsync(input));assert(engine.SuccessfulPasswords.Any(p=>p.Password==credential.UnifiedPassword),"Override was not verified");assert(engine.PasswordsToRemember.Count==0,"Opt-out override would be saved");
            engine=Create(new(){Settings=Config("remember-output"),FilePasswords=new Dictionary<string,FilePasswordOptions>{{input,credential with{SaveSuccessfulPasswords=true}}}});
            Content(await engine.ExtractAsync(input));assert(engine.PasswordsToRemember.Count==1,"Opt-in verified override missing");assert(File.Exists(input),"Default removed original");
        });
        await check("empty-file-passwords-fall-back-to-global-and-book",async()=>{
            string input=Write(Folder("fallback-input"),"fallback.zip",zip(payload,"final.txt","book-password"));
            var engine=Create(new(){Settings=Config("fallback-output"),Passwords=["wrong-global"],PasswordEntries=[new(){Password="book-password",Enabled=true}],FilePasswords=new Dictionary<string,FilePasswordOptions>{{input,new("","")}}});
            Content(await engine.ExtractAsync(input));
        });
        await check("intermediate-archives-retained-by-default",async()=>{
            string input=Write(Folder("retain-input"),"outer.zip",zip(zip(payload,"final.txt",null),"inner.zip",null));
            var result=await Create(new(){Settings=Config("retain-output")}).ExtractAsync(input);Content(result);assert(File.Exists(Path.Combine(result.Output!,"inner.zip"))&&File.Exists(input),"Default removed archive");
        });
        foreach(string method in new[]{"Deflate64","PPMd","ZSTD","XZ"})
            await check("plain-ZIP-codec-"+method,async()=>{
                string folder=Folder("codec-"+method),source=Write(folder,"final.txt",payload),input=Path.Combine(folder,"codec.zip");
                var packed=await ProcessRunner.RunAsync(Path.Combine(tools,"7zip","7z.exe"),new[]{"a","-tzip","-mm="+method,"-mx=1",input,source},folder);assert(packed.Code==0,"Codec fixture failed: "+packed.Error);
                Content(await Create(new(){Settings=Config("codec-output-"+method)}).ExtractAsync(input));
            });
        async Task<string> Mkv(string folder,string name,string attachment,string mime)
        {
            string output=Path.Combine(folder,name);
            var packed=await ProcessRunner.RunAsync(Path.Combine(tools,"mkv","mkvmerge.exe"),new[]{"-o",output,"--attachment-name",Path.GetFileName(attachment),"--attachment-mime-type",mime,"--attach-file",attachment,Path.Combine(tools,"media","cover.mkv")},folder);
            assert(packed.Code<=1&&File.Exists(output),"MKV fixture failed: "+packed.Error);return output;
        }
        await check("ordinary-MKV-attachment-success-retains-video-source",async()=>{
            string folder=Folder("ordinary-mkv-input"),font=Write(folder,"subtitle-font.ttf","ordinary font attachment"u8.ToArray());
            string input=await Mkv(folder,"ordinary.mkv",font,"application/x-truetype-font");
            var engine=Create(new(){Settings=Config("ordinary-mkv-output",true,true)});var result=await engine.ExtractAsync(input);
            assert(result.Success&&!result.Partial&&File.Exists(Path.Combine(result.Output!,"subtitle-font.ttf")),"Ordinary attachment extraction stopped working");
            assert(File.Exists(input)&&engine.DeletedInputs.Count==0,"Ordinary MKV original video deleted");
        });
        await check("nested-ordinary-MKV-retained-by-final-files-cleanup",async()=>{
            string folder=Folder("nested-ordinary-mkv-input"),font=Write(folder,"subtitle-font.ttf","ordinary font attachment"u8.ToArray());
            string video=await Mkv(folder,"ordinary.mkv",font,"application/x-truetype-font");
            string input=Write(folder,"outer.zip",zip(File.ReadAllBytes(video),"ordinary.mkv",null));
            var result=await Create(new(){Settings=Config("nested-ordinary-mkv-output",true,true)}).ExtractAsync(input);
            assert(result.Success&&!result.Partial&&File.Exists(Path.Combine(result.Output!,"ordinary.mkv")),"Ordinary nested MKV video deleted");
            assert(Directory.EnumerateFiles(result.Output!,"subtitle-font.ttf",SearchOption.AllDirectories).Any(),"Ordinary nested attachment missing");
        });
        await check("MKV-with-real-archive-payload-remains-cleanup-eligible",async()=>{
            string folder=Folder("payload-mkv-input"),archive=Write(folder,"payload.zip",zip(payload,"final.txt",null));
            string input=await Mkv(folder,"hidden.mkv",archive,"application/zip");
            var engine=Create(new(){Settings=Config("payload-mkv-output",true,true)});Content(await engine.ExtractAsync(input));
            assert(!File.Exists(input)&&engine.DeletedInputs.Contains(input),"MKV real payload did not permit requested source deletion");
        });
        await check("cleanup-and-source-deletion-only-after-all-layers-succeed",async()=>{
            string input=Write(Folder("clean-input"),"outer.zip",zip(zip(payload,"final.txt",null),"inner.zip",null));
            var engine=Create(new(){Settings=Config("clean-output",true,true)});var result=await engine.ExtractAsync(input);Content(result);assert(!File.Exists(input)&&engine.DeletedInputs.Contains(input),"Successful source retained");assert(!Directory.EnumerateFiles(result.Output!,"*.zip",SearchOption.AllDirectories).Any(),"Expanded intermediate retained");
        });
        await check("partial-descendant-preserves-original-and-intermediates",async()=>{
            string input=Write(Folder("partial-input"),"outer.zip",zip(zip(zip(payload,"final.txt","missing"),"locked.zip",null),"inner.zip",null));
            var engine=Create(new(){Settings=Config("partial-output",true,true)});var result=await engine.ExtractAsync(input);
            assert(result.Success&&result.Partial&&File.Exists(input),"Partial extraction removed original");assert(File.Exists(Path.Combine(result.Output!,"inner.zip"))&&Directory.EnumerateFiles(result.Output!,"locked.zip",SearchOption.AllDirectories).Any(),"Partial extraction removed intermediate");assert(engine.DeletedInputs.Count==0&&engine.PasswordsToRemember.Count==0,"Partial extraction retained credentials or deleted sources");
        });
        await check("cross-layer-split-pairs-selected-companion-and-deletes-group",async()=>{
            byte[] archive=zip(payload,"final.txt","inner-password");int midpoint=archive.Length/2;
            string input=Write(Folder("cross-input"),"outer.zip",zip(archive[..midpoint],"payload.zip.001",null));
            string second=Write(Folder("cross-companion"),"payload.zip.002",archive[midpoint..]);
            var engine=Create(new(){Settings=Config("cross-output",true,true),Passwords=["inner-password"],CompanionInputs=[input,second]});var result=await engine.ExtractAsync(input);Content(result);
            assert(engine.ConsumedInputs.Contains(second)&&!File.Exists(input)&&!File.Exists(second),"Companion not tracked or group not deleted");assert(!Directory.EnumerateFiles(result.Output!,"*.001",SearchOption.AllDirectories).Any(),"Expanded first part retained");
        });
        await check("unused-numbered-sibling-never-deleted",async()=>{
            byte[] archive=zip(payload,"final.txt",null);int midpoint=archive.Length/2;string folder=Folder("extra-part-input");
            string first=Write(folder,"payload.zip.001",archive[..midpoint]),second=Write(folder,"payload.zip.002",archive[midpoint..]),extra=Write(folder,"payload.zip.999","unrelated"u8.ToArray());
            var engine=Create(new(){Settings=Config("extra-part-output",true,true)});Content(await engine.ExtractAsync(first));assert(!File.Exists(first)&&!File.Exists(second)&&File.Exists(extra)&&!engine.ConsumedInputs.Contains(extra),"Unused .999 sibling deleted");
        });
        await check("failed-incomplete-split-preserves-all-source-parts",async()=>{
            string folder=Folder("missing-input");byte[] archive=zip(payload,"final.txt",null);
            string first=Write(folder,"payload.zip.001",archive[..20]),third=Write(folder,"payload.zip.003",archive[20..]);
            var engine=Create(new(){Settings=Config("missing-output",true,true)});var result=await engine.ExtractAsync(first);
            assert(!result.Success&&File.Exists(first)&&File.Exists(third)&&engine.DeletedInputs.Count==0,"Incomplete split removed source");
        });
        await check("ambiguous-companion-never-deleted",async()=>{
            byte[] archive=zip(payload,"final.txt",null);int midpoint=archive.Length/2;
            string input=Write(Folder("ambiguous-input"),"outer.zip",zip(archive[..midpoint],"payload.zip.001",null));
            string second=Write(Folder("ambiguous-a"),"payload.zip.002",archive[midpoint..]),other=Write(Folder("ambiguous-b"),"payload.zip.002",archive[midpoint..]);
            var result=await Create(new(){Settings=Config("ambiguous-output",true,true),CompanionInputs=[second,other]}).ExtractAsync(input);
            assert(result.Partial&&File.Exists(input)&&File.Exists(second)&&File.Exists(other),"Ambiguous split did not retain every input");
        });
        await check("native-volume-count-excludes-extra-lookalike",()=>{
            string folder=Folder("native-count"),first=Write(folder,"sample.part01.rar",[]),second=Write(folder,"sample.part02.rar",[]),extra=Write(folder,"sample.part99.rar",[]);
            var group=ArchiveParts.NativeVolumeFiles(first,2);assert(group.SequenceEqual(new[]{first,second})&&!group.Contains(extra),"Native count included unused sibling");
            return Task.CompletedTask;
        });
        await check("native-spanned-ZIP-cleans-only-declared-volumes",async()=>{
            byte[] archive=zip(payload,"final.txt",null);int central=archive.AsSpan().IndexOf("PK\x01\x02"u8),end=archive.AsSpan().LastIndexOf("PK\x05\x06"u8);
            BinaryPrimitives.WriteUInt32LittleEndian(archive.AsSpan(central+42),4);
            BinaryPrimitives.WriteUInt16LittleEndian(archive.AsSpan(end+4),1);BinaryPrimitives.WriteUInt16LittleEndian(archive.AsSpan(end+6),1);BinaryPrimitives.WriteUInt32LittleEndian(archive.AsSpan(end+16),0);
            string folder=Folder("native-split-input");string first=Write(folder,"payload.z01",[.."PK\x07\x08"u8.ToArray(),..archive[..central]]),last=Write(folder,"payload.zip",archive[central..]),extra=Write(folder,"payload.z99","unrelated"u8.ToArray());
            var engine=Create(new(){Settings=Config("native-split-output",true,true)});Content(await engine.ExtractAsync(last));
            assert(engine.ConsumedInputs.Contains(first)&&!File.Exists(first)&&!File.Exists(last)&&File.Exists(extra),"Native spanned ZIP removed wrong volume group");
        });
        await check("Apate-restored-split-tracks-original-disguised-volumes",async()=>{
            byte[] WrapPart(byte[] bytes)
            {
                byte[] cover={0,0,0,32,102,116,121,112,105,115,111,109,0,0,2,0,105,115,111,109,105,115,111,50,97,118,99,49,109,112,52,49};
                int saved=Math.Min(32,bytes.Length);byte[] masked=bytes[..saved];Array.Reverse(masked);byte[] tail=new byte[4];BinaryPrimitives.WriteInt32LittleEndian(tail,32);return [..cover,..bytes[saved..],..masked,..tail];
            }
            byte[] archive=zip(payload,"final.txt",null);int midpoint=archive.Length/2;string folder=Folder("apate-input");
            string first=Write(folder,"payload.zip.001.mp4",WrapPart(archive[..midpoint])),second=Write(folder,"payload.zip.002.mp4",WrapPart(archive[midpoint..]));
            var engine=Create(new(){Settings=Config("apate-output",true,true)});Content(await engine.ExtractAsync(first));
            assert(engine.ConsumedInputs.Contains(second)&&!File.Exists(first)&&!File.Exists(second),"Disguised original volumes not tracked/deleted");
        });
        await check("cancelled-cleanup-request-preserves-original",async()=>{
            string input=Write(Folder("cancel-input"),"cancel.zip",zip(payload,"final.txt","cancel-password"));using var stop=new CancellationTokenSource();
            var progress=new SyncProgress(update=>{if(update.Message.StartsWith("解密并校验 ZIP：",StringComparison.Ordinal))stop.Cancel();});
            var engine=Create(new(){Settings=Config("cancel-output",true,true),Passwords=["cancel-password"]},progress,stop.Token);var result=await engine.ExtractAsync(input);assert(result.Cancelled&&File.Exists(input)&&engine.DeletedInputs.Count==0,"Cancellation removed source");
        });
        await check("ENC-first-part-and-selected-raw-second-part",async()=>{
            byte[] archive=zip(payload,"final.txt","archive-password");int midpoint=archive.Length/2;
            string plain=Write(Folder("enc-plain"),"payload.zip.001",archive[..midpoint]),inputFolder=Folder("enc-input");
            string pf=Path.Combine(tools,"enc","paranoia"),app=Path.Combine(pf,"app");
            var encrypted=await ProcessRunner.RunAsync(Path.Combine(pf,"runtime","bin","java.exe"),new[]{"-XX:-UsePerfData","-Xmx1g","-Dfile.encoding=UTF-8","-Djava.awt.headless=true","-Djava.library.path="+app,"-cp",Path.Combine(tools,"enc","EncBridge.jar")+Path.PathSeparator+Path.Combine(app,"pfte.jar"),"EncBridge","encrypt",plain,inputFolder},app,input:Convert.ToBase64String(Encoding.UTF8.GetBytes("ENC独立密码")));
            assert(encrypted.Code==0,"ENC fixture encryption failed: "+encrypted.Error);string input=Directory.GetFiles(inputFolder,"*.enc").Single();
            string second=Write(Folder("enc-companion"),"payload.zip.002",archive[midpoint..]);
            var engine=Create(new(){Settings=Config("enc-output",true),Passwords=["wrong-global"],EncPassword="wrong-enc",FilePasswords=new Dictionary<string,FilePasswordOptions>{{input,new("archive-password","ENC独立密码")}},CompanionInputs=[input,second]});
            Content(await engine.ExtractAsync(input));assert(engine.ConsumedInputs.Contains(second),"ENC output did not pair companion");assert(engine.SuccessfulPasswords.Count==2,"Separate ENC/archive passwords were not verified");assert(File.Exists(input)&&File.Exists(second),"Default removed ENC or companion");
        });
        byte[] pairedArchive=zip(payload,"final.txt","archive-inner");int pairedMidpoint=pairedArchive.Length/2;
        async Task<string> EncryptPart(string label,string name,byte[] bytes,string password)
        {
            string plain=Write(Folder(label+"-plain"),name,bytes),target=Folder(label+"-encrypted");
            string pf=Path.Combine(tools,"enc","paranoia"),app=Path.Combine(pf,"app");
            var encrypted=await ProcessRunner.RunAsync(Path.Combine(pf,"runtime","bin","java.exe"),new[]{"-XX:-UsePerfData","-Xmx1g","-Dfile.encoding=UTF-8","-Djava.awt.headless=true","-Djava.library.path="+app,"-cp",Path.Combine(tools,"enc","EncBridge.jar")+Path.PathSeparator+Path.Combine(app,"pfte.jar"),"EncBridge","encrypt",plain,target},app,input:Convert.ToBase64String(Encoding.UTF8.GetBytes(password)));
            assert(encrypted.Code==0,"ENC companion fixture failed: "+encrypted.Error);return Directory.GetFiles(target,"*.enc").Single();
        }
        string fixtureFirst=await EncryptPart("paired-first","payload.zip.001",pairedArchive[..pairedMidpoint],"same-ENC");
        string fixtureSecond=await EncryptPart("paired-second","payload.zip.002",pairedArchive[pairedMidpoint..],"same-ENC");
        string fixtureDifferent=await EncryptPart("paired-different","payload.zip.002",pairedArchive[pairedMidpoint..],"different-ENC");
        string CopyFixture(string fixture,string label){string target=Path.Combine(Folder(label),Path.GetFileName(fixture));File.Copy(fixture,target);return target;}
        await check("ENC-both-parts-same-password-consume-only-needed-wrappers",async()=>{
            string first=CopyFixture(fixtureFirst,"paired-same-first"),second=CopyFixture(fixtureSecond,"paired-same-second");
            string extra=Write(Folder("paired-same-extra"),"payload.zip.999.enc","SSE-unused-invalid-wrapper"u8.ToArray());
            var engine=Create(new(){Settings=Config("paired-same-output",true,true),Passwords=["archive-inner"],EncPassword="same-ENC",CompanionInputs=[first,second,extra]});
            Content(await engine.ExtractAsync(first));assert(engine.ConsumedInputs.Contains(second)&&!File.Exists(first)&&!File.Exists(second),"Used ENC wrappers not tracked/deleted");
            assert(File.Exists(extra)&&!engine.ConsumedInputs.Contains(extra),"Unused .999.enc was decrypted or deleted");
        });
        await check("ENC-companion-own-password-and-save-opt-out",async()=>{
            string first=CopyFixture(fixtureFirst,"paired-own-first"),second=CopyFixture(fixtureDifferent,"paired-own-second");
            var engine=Create(new(){Settings=Config("paired-own-output",true),Passwords=["wrong-global"],EncPassword="wrong-enc",CompanionInputs=[first,second],
                FilePasswords=new Dictionary<string,FilePasswordOptions>{{first,new("archive-inner","same-ENC")},{second,new(EncPassword:"different-ENC",SaveSuccessfulPasswords:false)}}});
            Content(await engine.ExtractAsync(first));assert(engine.ConsumedInputs.Contains(second)&&File.Exists(first)&&File.Exists(second),"Companion usage/default retention incorrect");
            assert(engine.SuccessfulPasswords.Any(value=>value.Password=="different-ENC")&&!engine.PasswordsToRemember.Any(value=>value.Password=="different-ENC"),"Companion save opt-out ignored");
            assert(engine.PasswordsToRemember.Any(value=>value.Password=="same-ENC")&&engine.PasswordsToRemember.Any(value=>value.Password=="archive-inner"),"Main credentials not remembered");
        });
        await check("ENC-corrupt-companion-preserves-all-originals",async()=>{
            string first=CopyFixture(fixtureFirst,"paired-bad-first"),second=Write(Folder("paired-bad-second"),"payload.zip.002.enc","SSE-corrupt-wrapper"u8.ToArray());
            var engine=Create(new(){Settings=Config("paired-bad-output",true,true),Passwords=["archive-inner"],EncPassword="same-ENC",CompanionInputs=[first,second]});
            var result=await engine.ExtractAsync(first);assert(result.Partial&&File.Exists(first)&&File.Exists(second)&&engine.DeletedInputs.Count==0&&engine.PasswordsToRemember.Count==0,"Corrupt companion permitted cleanup or learning");
        });
        await check("ENC-missing-second-keeps-later-wrapper-untouched",async()=>{
            string first=CopyFixture(fixtureFirst,"paired-missing-first"),later=Write(Folder("paired-missing-later"),"payload.zip.003.enc","SSE-unused-later-wrapper"u8.ToArray());
            var engine=Create(new(){Settings=Config("paired-missing-output",true,true),Passwords=["archive-inner"],EncPassword="same-ENC",CompanionInputs=[first,later]});
            var result=await engine.ExtractAsync(first);assert(result.Partial&&File.Exists(first)&&File.Exists(later)&&!engine.ConsumedInputs.Contains(later)&&engine.DeletedInputs.Count==0,"Missing second volume consumed later wrapper");
        });
        await check("ENC-duplicate-raw-and-wrapped-companion-rejected",async()=>{
            string first=CopyFixture(fixtureFirst,"paired-duplicate-first"),second=CopyFixture(fixtureSecond,"paired-duplicate-second"),raw=Write(Folder("paired-duplicate-raw"),"payload.zip.002",pairedArchive[pairedMidpoint..]);
            var engine=Create(new(){Settings=Config("paired-duplicate-output",true,true),Passwords=["archive-inner"],EncPassword="same-ENC",CompanionInputs=[first,second,raw]});
            var result=await engine.ExtractAsync(first);assert(result.Partial&&File.Exists(first)&&File.Exists(second)&&File.Exists(raw)&&engine.DeletedInputs.Count==0,"Ambiguous companion selected/deleted");
        });
        await check("ENC-companion-cancel-preserves-all-originals",async()=>{
            string first=CopyFixture(fixtureFirst,"paired-cancel-first"),second=CopyFixture(fixtureSecond,"paired-cancel-second");using var stop=new CancellationTokenSource();
            var progress=new SyncProgress(update=>{if(update.Message=="ENC 解密："+Path.GetFileName(second))stop.Cancel();});
            var engine=Create(new(){Settings=Config("paired-cancel-output",true,true),Passwords=["archive-inner"],EncPassword="same-ENC",CompanionInputs=[first,second]},progress,stop.Token);
            var result=await engine.ExtractAsync(first);assert(result.Cancelled&&File.Exists(first)&&File.Exists(second)&&engine.DeletedInputs.Count==0&&engine.PasswordsToRemember.Count==0,"Companion cancellation permitted cleanup");
        });
    }
    private sealed class SyncProgress(Action<ProgressUpdate> report):IProgress<ProgressUpdate>{public void Report(ProgressUpdate value)=>report(value);}
}
