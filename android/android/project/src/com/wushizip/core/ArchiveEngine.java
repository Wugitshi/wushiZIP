package com.wushizip.core;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.regex.*;

public final class ArchiveEngine {
    private final String tool;
    private final List<PasswordItem> book;
    private final String password,encPassword;
    private final List<Charset> encodings;
    private final Map<String,List<Charset>> bookEncodings=new LinkedHashMap<>();
    private boolean processingTop;private final List<String> topPasswords=new ArrayList<>();
    public List<String> getTopPasswords(){return new ArrayList<>(topPasswords);}
    private final boolean recursive;
    private String archiveOverride="",encOverride="";
    private boolean cleanExpanded,topOrdinaryMedia;private int archivePayloads;private File topInput;
    private final Map<File,File> sourceAliases=new HashMap<>();
    public static final class SourcePasswords{public final String archive,enc;public final boolean save;public SourcePasswords(String archive,String enc,boolean save){this.archive=archive==null?"":archive;this.enc=enc==null?"":enc;this.save=save;}}
    private final Map<File,SourcePasswords> sourcePasswords=new HashMap<>();
    private final Set<String> rememberedPasswords=new HashSet<>();
    private SourcePasswords activePasswords;
    private final List<File> decodedCompanions=new ArrayList<>();
    public ArchiveEngine configureSourcePasswords(Map<File,SourcePasswords> values){sourcePasswords.clear();sourcePasswords.putAll(values);return this;}
    private final Set<String> ordinaryMedia=new HashSet<>();
    public boolean canDeleteOriginal(){return published&&warnings.isEmpty()&&!topOrdinaryMedia;}
    private List<File> batchSources=Collections.emptyList();
    private final Set<File> consumedSources=new LinkedHashSet<>();
    private final Set<File> expandedSources=new LinkedHashSet<>();
    public ArchiveEngine configureBatch(List<File> sources,boolean cleanup,String archivePassword,String encPassword){batchSources=new ArrayList<>(sources);cleanExpanded=cleanup;archiveOverride=archivePassword==null?"":archivePassword;encOverride=encPassword==null?"":encPassword;return this;}
    public Set<File> getConsumedSources(){return new LinkedHashSet<>(consumedSources);}
    private boolean passwordsHaveNoPriority(){return archiveOverride.isEmpty()&&(password==null||password.isEmpty())&&successfulPasswords.isEmpty();}
    private final Consumer<String> logger;
    private final BooleanSupplier cancelled;
    private File work;
    private int stages;
    private final Set<String> processed=new HashSet<>();
    private final LinkedHashMap<String,PasswordItem> successfulPasswords=new LinkedHashMap<>();
    private boolean published;
    private final List<String> warnings=new ArrayList<>();
    public List<String> getWarnings(){return new ArrayList<>(warnings);}
    private void warn(File file,String reason){warnings.add(file.getName()+" · "+reason);log("未展开："+file.getName()+" · "+reason);}

    private static final Set<String> ARCHIVES=new HashSet<>(Arrays.asList(("7z zip zipx rar tar gz gzip bz2 bzip2 xz txz tgz tbz tbz2 zst zstd tzst tzstd br brotli tbr lz4 tlz4 lz5 tlz5 liz tliz lz lzip tlz lzma lzma86 z taz cab iso img wim swm esd arj lzh lha deb rpm xar cpio chm dmg squashfs qcow qcow2 vhd vhdx vmdk vdi enc exe nsis 001 zpaq lpaq1 lpaq5 lpaq8 paq8f paq8l paq8o paq8jd").split(" ")));
    public ArchiveEngine(String tool,List<PasswordItem> book,String password,String encPassword,List<Charset> encodings,boolean recursive,Consumer<String> logger,BooleanSupplier cancelled){this.tool=tool;this.book=book;this.password=password;this.encPassword=encPassword;this.encodings=encodings;this.recursive=recursive;this.logger=logger;this.cancelled=cancelled;for(PasswordItem item:book)if(item.enabled){List<Charset> list=bookEncodings.computeIfAbsent(item.password,key->new ArrayList<>());if(item.encoding==null||item.encoding.isEmpty())list.addAll(encodings);else try{list.add(Charset.forName(item.encoding));}catch(Exception ignored){}}EncAdapter.setZipExtractor((zip,output,stop)->archive(zip,output,null));}
    private void check()throws IOException{if(cancelled.getAsBoolean())throw new IOException("已取消");}
    private void log(String text){logger.accept(text);}
    private static String ext(File file){String n=file.getName();int p=n.lastIndexOf('.');return p<0?"":n.substring(p+1).toLowerCase(Locale.ROOT);}
    private static String stem(File file){String n=file.getName();int p=n.lastIndexOf('.');return p>0?n.substring(0,p):n;}
    private File temporary(String label)throws IOException{File f=new File(work,label+"-"+UUID.randomUUID());if(!f.mkdirs())throw new IOException("无法创建临时目录");return f;}
    public File extract(File input,File outputParent)throws Exception{
        successfulPasswords.clear();published=false;warnings.clear();topPasswords.clear();consumedSources.clear();expandedSources.clear();ordinaryMedia.clear();sourceAliases.clear();rememberedPasswords.clear();decodedCompanions.clear();topOrdinaryMedia=false;archivePayloads=0;topInput=firstVolume(input);activePasswords=sourcePasswords.get(topInput);
        input=firstVolume(input);stages=0;processed.clear();check();
        if(!new File(tool).isFile())throw new IOException("解压组件未找到");
        outputParent.mkdirs();work=new File(outputParent,".wushizip-"+UUID.randomUUID());if(!work.mkdirs())throw new IOException("无法创建输出目录");
        try{File result=new File(work,"result");result.mkdir();processingTop=true;layer(input,result);processingTop=false;if(recursive)expand(result,1);check();if(cleanExpanded&&warnings.isEmpty()){for(File expanded:expandedSources){check();remove(expanded);}}File target=Restorers.unique(outputParent,stem(input)+"_解压");if(!result.renameTo(target))throw new IOException("无法发布解压结果");published=true;if(!warnings.isEmpty())successfulPasswords.clear();log((warnings.isEmpty()?"完成：":"部分完成（"+warnings.size()+" 个文件未展开）：")+target.getName());return target;}
        catch(Exception error){successfulPasswords.clear();published=false;throw error;}
        finally{processingTop=false;remove(work);}
    }
    /** Successful credentials are available only after the complete job publishes. Never log them. */
    public List<PasswordItem> getSuccessfulPasswords(){List<PasswordItem> result=new ArrayList<>();if(published)for(PasswordItem item:successfulPasswords.values())if(rememberedPasswords.contains(item.password))result.add(new PasswordItem(item.password,item.note,item.encoding,item.enabled));return result;}
    private void learned(String pwd,String encoding){if(pwd==null||pwd.isEmpty())return;if(activePasswords==null||activePasswords.save||!pwd.equals(activePasswords.archive)&&!pwd.equals(activePasswords.enc))rememberedPasswords.add(pwd);if(processingTop&&!topPasswords.contains(pwd))topPasswords.add(pwd);String actual=encoding==null?"":encoding;PasswordItem current=successfulPasswords.get(pwd);if(current==null||current.encoding.isEmpty()&&!actual.isEmpty())successfulPasswords.put(pwd,new PasswordItem(pwd,"自动保存的成功密码",actual,true));}
    private List<String> passwords(boolean enc){LinkedHashSet<String> p=new LinkedHashSet<>();if(enc&&!encOverride.isEmpty())p.add(encOverride);if(!archiveOverride.isEmpty())p.add(archiveOverride);if(enc&&encPassword!=null&&!encPassword.isEmpty())p.add(encPassword);if(password!=null&&!password.isEmpty())p.add(password);p.addAll(successfulPasswords.keySet());p.addAll(bookEncodings.keySet());p.add("");return new ArrayList<>(p);}
    private List<Charset> passwordEncodings(String pwd){List<Charset> list=new ArrayList<>();if(Objects.equals(pwd,password)||Objects.equals(pwd,archiveOverride)||pwd.isEmpty())list.addAll(encodings);if(bookEncodings.containsKey(pwd))list.addAll(bookEncodings.get(pwd));
        if(list.isEmpty())list.addAll(encodings);LinkedHashMap<String,Charset> unique=new LinkedHashMap<>();for(Charset cs:list)try{byte[] b=encoded(pwd,cs);unique.putIfAbsent(Base64.getEncoder().encodeToString(b),cs);}catch(CharacterCodingException ignored){}return new ArrayList<>(unique.values());}
    private static byte[] encoded(String password,Charset encoding)throws CharacterCodingException{java.nio.ByteBuffer b=encoding.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(password));byte[] value=new byte[b.remaining()];b.get(value);return value;}
    private static boolean candidate(File file){String extension=ext(file);if(extension.equals("exe"))return sfx(file);if(Arrays.asList("docx","xlsx","pptx","odt","ods","epub","jar","apk").contains(extension))return false;return ARCHIVES.contains(extension)||Restorers.isEnc(file)||Restorers.isMp4(file)||Restorers.isMkv(file)||Restorers.extension(Restorers.head(file,32))!=null&&Arrays.asList("zip","7z","rar","gz","bz2","xz","zst","lz4","lz5","liz","cab").contains(Restorers.extension(Restorers.head(file,32)));}
    private File originalSource(File file){while(sourceAliases.containsKey(file))file=sourceAliases.get(file);return file;}
    private void consumed(File file)throws IOException{file=originalSource(file);if(file.getCanonicalPath().startsWith(work.getCanonicalPath()+File.separator))expandedSources.add(file);else consumedSources.add(file);}
    /** Decode only explicitly selected, consecutively needed ENC companion volumes. */
    private void prepareEncryptedVolumes(File input)throws Exception{
        if(input.getParentFile().getName().startsWith("paired-volumes-"))return;Matcher first=Pattern.compile("(?i)^(.*)\\.(0*1)$").matcher(input.getName());if(!first.matches()||first.group(2).length()<3)return;
        for(int index=2;index<=100000;index++){check();String wanted=first.group(1)+"."+String.format(Locale.ROOT,"%0"+first.group(2).length()+"d",index);Set<File> raw=new LinkedHashSet<>(),encrypted=new LinkedHashSet<>();List<File> available=new ArrayList<>(batchSources);available.addAll(decodedCompanions);File[] local=input.getParentFile().listFiles();if(local!=null)available.addAll(Arrays.asList(local));for(File file:available)if(file.isFile()&&file.getName().equalsIgnoreCase(wanted))raw.add(file.getCanonicalFile());for(File file:available)if(file.isFile()&&file.getName().equalsIgnoreCase(wanted+".enc"))encrypted.add(file.getCanonicalFile());if(raw.size()>1||encrypted.size()>1)throw new IOException("存在同名分卷，无法确定配对来源："+wanted);if(!raw.isEmpty()){if(!encrypted.isEmpty()&&!originalSource(raw.iterator().next()).equals(encrypted.iterator().next()))throw new IOException("同时存在原始和ENC分卷："+wanted);continue;}if(encrypted.isEmpty())break;File source=encrypted.iterator().next();SourcePasswords credentials=sourcePasswords.get(source);LinkedHashSet<String> candidates=new LinkedHashSet<>();if(credentials!=null){if(!credentials.enc.isEmpty())candidates.add(credentials.enc);if(!credentials.archive.isEmpty())candidates.add(credentials.archive);}if(encPassword!=null&&!encPassword.isEmpty())candidates.add(encPassword);if(password!=null&&!password.isEmpty())candidates.add(password);candidates.addAll(successfulPasswords.keySet());candidates.addAll(bookEncodings.keySet());candidates.add("");boolean decoded=false;SourcePasswords previous=activePasswords;activePasswords=credentials;try{for(String pwd:candidates){check();File attempt=temporary("enc-companion");try{EncAdapter.decrypt(source,attempt,pwd,cancelled);List<File> outputs=allFiles(attempt);if(outputs.size()!=1||!outputs.get(0).getName().equalsIgnoreCase(wanted))throw new IOException("ENC分卷中未找到唯一对应文件："+wanted);File volume=outputs.get(0);decodedCompanions.add(volume);sourceAliases.put(volume,source);learned(pwd,"");decoded=true;break;}catch(IOException error){check();remove(attempt);}}}finally{activePasswords=previous;}if(!decoded)throw new IOException("ENC后续分卷密码不正确或文件损坏："+source.getName());}
    }
    private void layer(File input,File output)throws Exception{layerInternal(input,output);if(!ordinaryMedia.contains(input.getCanonicalPath()))consumed(input);else if(input.equals(topInput))topOrdinaryMedia=true;}
    private void layerInternal(File input,File output)throws Exception{
        check();
        prepareEncryptedVolumes(input);List<File> companions=new ArrayList<>(batchSources);companions.addAll(decodedCompanions);File original=input;List<File> members=ArchiveParts.members(input,input.getParentFile().getName().startsWith("paired-volumes-")?Collections.emptyList():companions);
        if(members.size()>1&&!input.getParentFile().getName().startsWith("paired-volumes-")){File group=temporary("paired-volumes");for(File member:members){check();File copy=new File(group,member.getName());Files.copy(member.toPath(),copy.toPath());sourceAliases.put(copy,member);}input=firstVolume(new File(group,input.getName()));}
        File joined=ArchiveParts.join(input,temporary("volumes"),cancelled);
        if(joined!=null){layer(joined,output);for(File member:members)consumed(member);return;}
        if(!members.isEmpty()&&!original.equals(input)){layer(input,output);return;}
        if(++stages>1000)throw new IOException("内层文件过多，请分批处理");
        if(ExtraBackends.IDS.contains(ext(input))){String last="";boolean protectedArchive=ext(input).equals("zpaq")&&!Arrays.equals(Restorers.head(input,13),new byte[]{0x37,0x6b,0x53,0x74,(byte)0xa0,0x31,(byte)0x83,(byte)0xd3,(byte)0x8c,(byte)0xb2,0x28,(byte)0xb0,(byte)0xd3});List<String> extraPasswords=protectedArchive?passwords(false):Collections.singletonList("");if(protectedArchive&&extraPasswords.size()>=8&&(password==null||password.isEmpty())){ExtraMatch match=findExtraPassword(input,extraPasswords);if(match==null)throw new IOException("密码本未通过此归档的校验");try{merge(match.folder,output);learned(match.password,"");return;}finally{remove(match.folder);}}for(String pwd:extraPasswords){if(protectedArchive&&pwd.isEmpty())continue;File attempt=temporary("extra");try{if(ExtraBackends.extract(tool,input,attempt,pwd,cancelled,this::log)){merge(attempt,output);if(protectedArchive)learned(pwd,"");return;}}catch(IOException error){check();last=error.getMessage();}finally{remove(attempt);}}throw new IOException(last);}
        if(Restorers.isEnc(input)){decryptEnc(input,output);return;}
        if(ext(input).equals("enc"))throw new IOException("这不是 Paranoia/SSE 格式的 ENC 文件");
        if(Restorers.isMp4(input)||Arrays.asList("mp4","m4v","mov").contains(ext(input))){
            Restorers.ApateInfo apate=Restorers.inspectApate(input,false);
            if(apate!=null){log("还原 Apate："+input.getName());File dir=temporary("apate");String name=stem(input);if(name.indexOf('.')<0)name+="."+apate.extension;File restored=new File(dir,name);Restorers.restoreApate(input,restored,apate,cancelled);sourceAliases.put(restored,input);boolean media=Restorers.isMp4(restored)||Restorers.isMkv(restored);
                if(!media&&(apate.archive||candidate(restored))){restoreVolumes(input,dir,name);layer(restored,output);return;}
                if(media)try{layer(restored,output);if(ordinaryMedia.contains(restored.getCanonicalPath()))ordinaryMedia.add(input.getCanonicalPath());return;}catch(NoPayload ignored){}
                move(restored,new File(output,name));return;
            }
            File dir=temporary("mp4");List<File> payloads=Restorers.mp4Payloads(input,dir,cancelled);if(!payloads.isEmpty()){for(File payload:payloads)layer(payload,output);return;}
            if(ZipDirectory.inspect(input,cancelled)!=null){archive(input,output,"zip");return;}
            try{archive(input,output,"zip");return;}catch(IOException ignored){check();}
            File scan=temporary("scan");Command c=run(Arrays.asList("x","-t#","-y","-sccUTF-8","-o"+scan.getAbsolutePath(),"--",input.getAbsolutePath()));
            List<File> found=allFiles(scan);boolean any=false;if(c.code<=1)for(File f:found)if(ARCHIVES.contains(ext(f))){layer(f,output);any=true;}if(any)return;
            throw new NoPayload("没有找到隐藏压缩包；请检查密码，普通视频没有可提取内容");
        }
        if(Restorers.isMkv(input)||Arrays.asList("mkv","webm").contains(ext(input))){File dir=temporary("mkv");List<File> payloads=Restorers.mkvAttachments(input,dir,cancelled);if(payloads.isEmpty())throw new NoPayload("MKV 没有附件");int payloadsBefore=archivePayloads;for(File p:payloads)if(candidate(p)){File attempt=temporary("attachment");try{layer(p,attempt);merge(attempt,output);}catch(NoPayload ordinary){move(p,Restorers.unique(output,p.getName()));}catch(IOException error){check();warn(p,error.getMessage());move(p,Restorers.unique(output,p.getName()));}finally{remove(attempt);}}else move(p,Restorers.unique(output,p.getName()));if(archivePayloads==payloadsBefore){ordinaryMedia.add(input.getCanonicalPath());log("已提取普通 MKV 附件，视频来源保留");}return;}
        archive(input,output,null);
    }
    private void decryptEnc(File input,File output)throws Exception{
        log("ENC 解密："+input.getName());for(String pwd:passwords(true)){check();File dir=temporary("enc");try{EncAdapter.decrypt(input,dir,pwd,cancelled);merge(dir,output);learned(pwd,"");return;}catch(IOException error){check();remove(dir);}}
        throw new IOException("ENC 密码不正确、文件损坏或格式不支持");
    }
    private void archive(File input,File output,String type)throws Exception{archiveInternal(input,output,type);archivePayloads++;}
    private void archiveInternal(File input,File output,String type)throws Exception{
        boolean zip="zip".equals(type)||"zip".equals(Restorers.extension(Restorers.head(input,32)))||ZipDirectory.inspect(input,cancelled)!=null;String error="无法解压：格式不支持、文件损坏或密码不正确";
        List<String> candidates=passwords(false);Map<String,List<Charset>> filtered=null;if(zip){ZipPasswordProbe probe=null;try{probe=ZipPasswordProbe.open(input,cancelled);}catch(IOException ignored){}if(probe!=null){if(ZipPasswordProbe.find(probe,candidates,this::passwordEncodings,cancelled,this::log,match->quickZip(input,output,match.password,match.encoding)))return;if(probe.encrypted())throw new IOException("密码不正确、编码不匹配或文件损坏");candidates=Collections.singletonList("");}}else if(candidates.size()>=8&&passwordsHaveNoPriority()){String winner=findNativePassword(input,type,candidates);if(winner==null)throw new IOException("密码本未通过校验，或文件已损坏");candidates=Collections.singletonList(winner);}for(String pwd:candidates){check();List<Charset> choices=filtered==null?passwordEncodings(pwd):filtered.get(pwd);
            if(zip){boolean allRejected=!choices.isEmpty();
                for(Charset encoding:choices){File dir=temporary("zip");try{
                    if(ZipDecoder.extract(input,dir,pwd,encoding,cancelled,this::log)){merge(dir,output);if(zipEncrypted(input))learned(pwd,encoding.name());log("ZIP 密码编码："+encoding.name());return;}
                    allRejected=false;
                }catch(ZipDecoder.PasswordException ignored){check();}catch(IOException ignored){check();allRejected=false;if(!pwd.isEmpty())try{if(rawZip(input,output,pwd,encoding))return;}catch(IOException unsupported){check();}}finally{remove(dir);}}
                if(allRejected){error="密码不正确或文件已损坏，请输入正确密码后重试";continue;}
                if(!pwd.isEmpty()){boolean same=false;for(Charset cs:choices)try{if(Arrays.equals(encoded(pwd,cs),pwd.getBytes(StandardCharsets.UTF_8)))same=true;}catch(CharacterCodingException ignored){}if(!same){error="ZIP 密码或编码不匹配";continue;}}
            }
            File dir=temporary("archive");List<String> args=new ArrayList<>(Arrays.asList("l","-slt","-sccUTF-8","-p"+pwd));if(type!=null)args.add("-t"+type);args.add("--");args.add(input.getAbsolutePath());Command listing=run(args);
            if(listing.code!=0||listing.text.contains("ERROR:")){error=friendly(listing.text);remove(dir);continue;}String entryListing=listing.text;int entryStart=entryListing.indexOf("----------");if(entryStart>=0)entryListing=entryListing.substring(entryStart+10);validateListing(entryListing,dir);
            args=new ArrayList<>(Arrays.asList("x","-y","-aou","-sccUTF-8","-bsp1","-p"+pwd,"-o"+dir.getAbsolutePath()));if(type!=null)args.add("-t"+type);args.add("--");args.add(input.getAbsolutePath());log("解压："+input.getName());Command extracted=run(args);
            if(extracted.code==0&&!extracted.text.contains("ERROR:")){validateFiles(dir);merge(dir,output);Matcher volumes=Pattern.compile("(?m)^Volumes = (\\d+)\\r?$").matcher(listing.text);if(volumes.find())for(File member:ArchiveParts.nativeMembers(input,Integer.parseInt(volumes.group(1))))consumed(member);if(listingEncrypted(listing.text))learned(pwd,zip?StandardCharsets.UTF_8.name():"");remove(dir);return;}error=friendly(extracted.text);remove(dir);
        }throw new IOException(error);
    }
    private boolean quickZip(File input,File output,String pwd,Charset encoding)throws Exception{File dir=temporary("zip-quick");try{if(ZipDecoder.extract(input,dir,pwd,encoding,cancelled,this::log)){merge(dir,output);if(zipEncrypted(input))learned(pwd,encoding.name());return true;}if(!pwd.isEmpty())return rawZip(input,output,pwd,encoding);}catch(IOException error){check();if(!pwd.isEmpty())try{return rawZip(input,output,pwd,encoding);}catch(IOException unsupported){check();}}finally{remove(dir);}return false;}
    private String findNativePassword(File input,String type,List<String> passwords)throws Exception{
        List<String> listing=new ArrayList<>(Arrays.asList("l","-slt","-ba","-sccUTF-8","-p"));if(type!=null)listing.add("-t"+type);listing.addAll(Arrays.asList("--",input.getAbsolutePath()));Command plain=run(listing);if(plain.code<=1&&!plain.text.contains("ERROR:")&&!listingEncrypted(plain.text))return "";
        int workers=Math.max(1,Math.min(4,Runtime.getRuntime().availableProcessors()));ExecutorService pool=Executors.newFixedThreadPool(workers);AtomicReference<String> winner=new AtomicReference<>();AtomicInteger next=new AtomicInteger(),checked=new AtomicInteger();CompletionService<String> completion=new ExecutorCompletionService<>(pool);
        try{for(int worker=0;worker<workers;worker++)completion.submit(()->{for(int index;(index=next.getAndIncrement())<passwords.size()&&winner.get()==null;){check();String pwd=passwords.get(index);if(pwd.isEmpty())continue;List<String> args=new ArrayList<>(Arrays.asList("t","-y","-sccUTF-8","-bb0","-p"+pwd));if(type!=null)args.add("-t"+type);args.addAll(Arrays.asList("--",input.getAbsolutePath()));try{NativeProcess.Result result=NativeProcess.run(tool,args,work,()->cancelled.getAsBoolean()||winner.get()!=null,null);if(result.code==0)winner.compareAndSet(null,pwd);}catch(InterruptedIOException stopped){if(winner.get()!=null)return winner.get();throw stopped;}int done=checked.incrementAndGet();if(done%16==0)log("密码预检："+done+"/"+passwords.size());}return winner.get();});for(int i=0;i<workers;i++){check();try{String value=completion.take().get();if(value!=null)return value;}catch(ExecutionException error){check();if(winner.get()!=null)return winner.get();}}return winner.get();}finally{pool.shutdownNow();pool.awaitTermination(5,TimeUnit.SECONDS);}
    }
    private static final class ExtraMatch{final String password;final File folder;ExtraMatch(String password,File folder){this.password=password;this.folder=folder;}}
    private ExtraMatch findExtraPassword(File input,List<String> passwords)throws Exception{
        int workers=Math.max(1,Math.min(4,Runtime.getRuntime().availableProcessors()));ExecutorService pool=Executors.newFixedThreadPool(workers);AtomicReference<ExtraMatch> winner=new AtomicReference<>();List<File> folders=Collections.synchronizedList(new ArrayList<>());AtomicInteger next=new AtomicInteger(),checked=new AtomicInteger();CompletionService<ExtraMatch> completion=new ExecutorCompletionService<>(pool);
        try{for(int worker=0;worker<workers;worker++)completion.submit(()->{for(int index;(index=next.getAndIncrement())<passwords.size()&&winner.get()==null;){check();String pwd=passwords.get(index);if(pwd.isEmpty())continue;File attempt=temporary("extra-search");folders.add(attempt);try{if(ExtraBackends.extract(tool,input,attempt,pwd,()->cancelled.getAsBoolean()||winner.get()!=null,null)){validateFiles(attempt);winner.compareAndSet(null,new ExtraMatch(pwd,attempt));}}catch(IOException ignored){check();}int done=checked.incrementAndGet();if(done%16==0)log("密码预检："+done+"/"+passwords.size());}return winner.get();});for(int i=0;i<workers;i++){check();try{ExtraMatch match=completion.take().get();if(match!=null)return match;}catch(ExecutionException error){check();if(winner.get()!=null)return winner.get();}}return winner.get();}finally{pool.shutdownNow();pool.awaitTermination(5,TimeUnit.SECONDS);synchronized(folders){for(File folder:folders)if(winner.get()==null||!folder.equals(winner.get().folder))remove(folder);}}
    }
    private boolean rawZip(File input,File output,String pwd,Charset encoding)throws Exception{
        File directory=temporary("zip-raw"),decoded=temporary("zip-decoded"),raw=new File(directory,"plain.zip");
        try{ZipTranscoder.transform(input,raw,pwd,encoding,false,cancelled,null);Command listing=run(Arrays.asList("l","-slt","-ba","-sccUTF-8","--",raw.getAbsolutePath()));if(listing.code!=0)return false;validateListing(listing.text,decoded);
            Command result=run(Arrays.asList("x","-y","-sccUTF-8","-o"+decoded.getAbsolutePath(),"--",raw.getAbsolutePath()));if(result.code!=0)return false;validateFiles(decoded);merge(decoded,output);learned(pwd,encoding.name());return true;
        }finally{remove(directory);remove(decoded);}
    }
    private static boolean listingEncrypted(String text){for(String line:text.split("\\r?\\n"))if(line.equals("Encrypted = +"))return true;return false;}
    // Inspect validated central-directory encryption flags, not merely a supplied password.
    private boolean zipEncrypted(File file)throws IOException{return ZipDirectory.encrypted(file,cancelled);}
    private void expand(File folder,int depth)throws Exception{
        List<File> files=allFiles(folder);for(File file:files){check();if(!candidate(file)||ArchiveParts.isContinuation(file)||!processed.add(file.getCanonicalPath()))continue;
            if(depth>=12){warn(file,"达到12层上限，原文件已保留");continue;}
            File target=Restorers.unique(file.getParentFile(),stem(file)+"_解压"),attempt=temporary("nested");
            try{layer(firstVolume(file),attempt);move(attempt,target);expand(target,depth+1);}
            catch(NoPayload ordinary){log("保留普通媒体："+file.getName());}
            catch(IOException error){check();warn(file,error.getMessage());}finally{remove(attempt);}
        }
    }
    private void restoreVolumes(File source,File target,String name)throws Exception{
        Matcher numeric=Pattern.compile("^(.*)\\.(\\d{3,})$").matcher(name),rar=Pattern.compile("^(.*\\.part)(\\d+)(\\.rar)$",Pattern.CASE_INSENSITIVE).matcher(name);boolean n=numeric.matches(),r=rar.matches();if(!n&&!r)return;int width=n?numeric.group(2).length():rar.group(2).length();for(int index=2;index<=100000;index++){String partName=n?numeric.group(1)+"."+String.format(Locale.ROOT,"%0"+width+"d",index):rar.group(1)+String.format(Locale.ROOT,"%0"+width+"d",index)+rar.group(3);File sibling=new File(source.getParentFile(),partName+".mp4");if(!sibling.isFile())break;Restorers.ApateInfo info=Restorers.inspectApate(sibling,true);if(info==null)throw new IOException("Apate 分卷无法还原");File restored=new File(target,partName);Restorers.restoreApate(sibling,restored,info,cancelled);sourceAliases.put(restored,sibling);}
    }
    public static File firstVolume(File input){String name=input.getName();File parent=input.getParentFile();if(name.toLowerCase(Locale.ROOT).endsWith(".enc")){String inner=name.substring(0,name.length()-4);Matcher encryptedNumber=Pattern.compile("(?i)^(.*)\\.(\\d{3,})$").matcher(inner);if(encryptedNumber.matches()&&!encryptedNumber.group(2).matches("0*1")){File first=new File(parent,encryptedNumber.group(1)+"."+String.format(Locale.ROOT,"%0"+encryptedNumber.group(2).length()+"d",1)+".enc");if(first.exists())return first;}Matcher encryptedRar=Pattern.compile("(?i)^(.*\\.part)(\\d+)(\\.rar)$").matcher(inner);if(encryptedRar.matches()&&!encryptedRar.group(2).matches("0*1")){File first=new File(parent,encryptedRar.group(1)+String.format(Locale.ROOT,"%0"+encryptedRar.group(2).length()+"d",1)+encryptedRar.group(3)+".enc");if(first.exists())return first;}}boolean apate=name.toLowerCase(Locale.ROOT).endsWith(".mp4");String plain=apate?stem(input):name;Matcher n=Pattern.compile("^(.*)\\.(\\d{3,})$").matcher(plain);if(n.matches()){File f=new File(parent,n.group(1)+"."+String.format(Locale.ROOT,"%0"+n.group(2).length()+"d",1)+(apate?".mp4":""));if(f.exists())return f;}Matcher r=Pattern.compile("^(.*\\.part)(\\d+)(\\.rar)$",Pattern.CASE_INSENSITIVE).matcher(plain);if(r.matches()){String number=String.format(Locale.ROOT,"%0"+r.group(2).length()+"d",1);File f=new File(parent,r.group(1)+number+r.group(3)+(apate?".mp4":""));if(f.exists())return f;}if(name.matches("(?i).*\\.(z\\d\\d|r\\d\\d)$")){File f=new File(parent,stem(input)+(name.substring(name.length()-3).toLowerCase(Locale.ROOT).startsWith("z")?".zip":".rar"));if(f.exists())return f;}return input;}
    private static String friendly(String text){String low=text.toLowerCase(Locale.ROOT);if(low.contains("password")||low.contains("encrypted"))return "密码不正确或文件损坏";if(low.contains("missing volume")||low.contains("unexpected end"))return "文件不完整或缺少分卷，请同时选择全部分卷";return "无法解压：文件损坏或方法不支持";}
    private static void validateListing(String text,File dir)throws IOException{long size=0;int entries=0;for(String line:text.split("\\r?\\n")){if(line.startsWith("Path = ")){if(++entries>100000)throw new IOException("文件条目过多");String path=line.substring(7).replace('\\','/');if(path.startsWith("/")||path.contains(":")||Arrays.asList(path.split("/")).contains(".."))throw new IOException("压缩包包含不安全路径");}if((line.startsWith("Symbolic Link = ")&&!line.substring(16).trim().isEmpty())||(line.startsWith("Hard Link = ")&&!line.substring(12).trim().isEmpty()))throw new IOException("压缩包包含文件链接");if(line.startsWith("Size = "))try{size=Math.addExact(size,Long.parseLong(line.substring(7).trim()));}catch(NumberFormatException ignored){}catch(ArithmeticException e){throw new IOException("文件大小超限");}}
        if(size>50L*1024*1024*1024||dir.getUsableSpace()<size+64L*1024*1024)throw new IOException("解压大小过大或空间不足");}
    private static void validateFiles(File dir)throws IOException{File[] files=dir.listFiles();if(files==null)return;for(File f:files){if(Files.isSymbolicLink(f.toPath()))throw new IOException("解压结果包含文件链接");if(f.isDirectory())validateFiles(f);}}
    private static List<File> allFiles(File dir){List<File> out=new ArrayList<>();File[] list=dir.listFiles();if(list!=null)for(File file:list)if(file.isDirectory())out.addAll(allFiles(file));else out.add(file);return out;}
    private static void move(File source,File target)throws IOException{if(!source.renameTo(target))throw new IOException("无法移动结果文件");}
    private static void merge(File source,File target)throws IOException{File[] files=source.listFiles();if(files==null)return;for(File f:files){File dest=new File(target,f.getName());if(f.isDirectory()){if(dest.isFile())dest=Restorers.unique(target,f.getName());dest.mkdirs();merge(f,dest);}else{if(dest.exists())dest=Restorers.unique(target,f.getName());move(f,dest);}}}
    public static void remove(File file){if(file==null||!file.exists())return;if(!Files.isSymbolicLink(file.toPath())&&file.isDirectory()){File[] files=file.listFiles();if(files!=null)for(File child:files)remove(child);}file.delete();}
    private static final class NoPayload extends IOException{NoPayload(String text){super(text);}}
    private static final class Command{int code;String text;Command(int code,String text){this.code=code;this.text=text;}}
    private Command run(List<String> args)throws Exception{NativeProcess.Result result=NativeProcess.run(tool,args,new File(tool).getParentFile(),cancelled,this::log);return new Command(result.code,result.text);}
    private static boolean sfx(File file){
        byte[] bytes=Restorers.head(file,2*1024*1024);if(bytes.length<32||bytes[0]!='M'||bytes[1]!='Z')return false;
        try{if(ZipDirectory.inspect(file,()->false)!=null)return true;}catch(IOException ignored){}
        for(int offset=2;offset<=bytes.length-32;offset++){
            if(bytes[offset]==0x37&&bytes[offset+1]==0x7a&&bytes[offset+2]==(byte)0xbc&&bytes[offset+3]==(byte)0xaf&&bytes[offset+4]==0x27&&bytes[offset+5]==0x1c){java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(bytes,offset+12,20);long expected=0;for(int i=0;i<4;i++)expected|=(long)(bytes[offset+8+i]&255)<<(8*i);if(crc.getValue()==expected)return true;}
        }return false;
    }
}
