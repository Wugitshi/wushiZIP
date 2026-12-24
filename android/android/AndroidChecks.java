package com.wushizip.core;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;

/** Host checks: run against the classes compiled into the release APK. */
public final class AndroidChecks {
    private static File fixtures, root, tool;
    private static byte[] expected;
    private static int passed;
    private static File output(String name) { File file=new File(root,name+"-"+UUID.randomUUID());file.mkdirs();return file; }
    private static void require(boolean value,String reason) { if(!value)throw new AssertionError(reason); }
    private static byte[] hash(File file)throws Exception { return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath())); }
    private static void check(String name,Checked action)throws Exception { action.run();passed++;System.out.println("PASS "+name); }
    private interface Checked { void run()throws Exception; }
    private static List<File> files(File root) { List<File> all=new ArrayList<>();File[] children=root.listFiles();if(children!=null)for(File child:children)if(child.isDirectory())all.addAll(files(child));else all.add(child);return all; }
    private static boolean content(File root)throws Exception { for(File file:files(root))if(Arrays.equals(Files.readAllBytes(file.toPath()),expected))return true;return false; }
    private static void extract(String fixture,String pwd,Charset codec,boolean store)throws Exception {
        File input=new File(fixtures,fixture),target=output(fixture);byte[] before=hash(input);List<Integer> progress=new ArrayList<>();
        boolean zip=ZipDecoder.extract(input,target,pwd,codec,()->false,line->{
            Matcher matcher=Pattern.compile("(\\d{1,3})%").matcher(line);if(matcher.find())progress.add(Integer.parseInt(matcher.group(1)));
            if(store)for(File file:files(target))require(!file.getName().startsWith(".wushizip-packed-"),"Store copied a temporary payload");
        });
        require(zip&&content(target),"Output content differs");require(Arrays.equals(before,hash(input)),"Input was modified");
        require(progress.size()>=2&&progress.get(0)==0&&progress.get(progress.size()-1)==100,"Missing progress boundaries");
        for(int index=1;index<progress.size();index++)require(progress.get(index)>=progress.get(index-1),"Progress decreased");
        require(files(target).size()==1,"Unexpected output files");
    }
    private static void reject(String fixture,String pwd,String reason,boolean typed)throws Exception {
        File target=output(fixture);boolean failed=false;
        try{ZipDecoder.extract(new File(fixtures,fixture),target,pwd,StandardCharsets.UTF_8,()->false);}
        catch(IOException failure){failed=true;require(failure.getMessage().contains(reason),"Wrong failure: "+failure.getMessage());if(typed)require(failure instanceof ZipDecoder.PasswordException,"Missing typed password rejection");}
        require(failed,"Invalid input accepted");require(files(target).isEmpty(),"Failed extraction left partial files");
    }
    private static ArchiveEngine engine(File executable,String pwd,AtomicBoolean stop,List<String> logs) {
        return new ArchiveEngine(executable.getAbsolutePath(),Collections.emptyList(),pwd,null,Arrays.asList(StandardCharsets.UTF_8,Charset.forName("GBK"),Charset.forName("Shift_JIS")),true,logs::add,stop::get);
    }
    public static void main(String[] args)throws Exception {
        System.setOut(new PrintStream(System.out,true,"UTF-8"));fixtures=new File(args[0]);root=new File(args[1]);tool=new File(args[2]);expected=Files.readAllBytes(Paths.get(args[3]));root.mkdirs();
        for(String name:Arrays.asList("plain-False.zip","plain-True.zip","media-trailer.zip","false-eocd.zip","zip64.zip"))check(name,()->extract(name,"",StandardCharsets.UTF_8,false));
        for(String name:Arrays.asList("aes-1-False.zip","aes-1-True.zip","aes-2-False.zip","aes-2-True.zip","crypto-False.zip","crypto-True.zip"))check(name,()->extract(name,"test-password",StandardCharsets.UTF_8,name.contains("False")));
        check("AES Chinese GBK",()->extract("gbk.zip","中文测试密码",Charset.forName("GBK"),true));
        check("ZipCrypto Chinese GBK",()->extract("crypto-gbk.zip","中文测试密码",Charset.forName("GBK"),true));
        check("Japanese Shift-JIS",()->extract("shiftjis.zip","日本語パスワード",Charset.forName("Shift_JIS"),true));
        String[] multilingual={"中文密码","日本語パスワード","한국어암호","Пароль","كلمةالمرور","café🔒e\u0301","中文・日本語・😀"};
        File[] unicode=fixtures.listFiles((dir,name)->name.startsWith("unicode-")&&name.endsWith(".zip"));
        for(String pwd:multilingual)check("Unicode "+pwd,()->{boolean matched=false;for(File input:unicode){File target=output("unicode");try{if(ZipDecoder.extract(input,target,pwd,StandardCharsets.UTF_8,()->false)&&content(target)){matched=true;break;}}catch(ZipDecoder.PasswordException ignored){}}require(matched,"No Unicode fixture matched");});
        check("Wrong verifier",()->reject("wrong-password.zip","wrong","密码",true));
        check("Tampered authentication",()->reject("tampered-mac.zip","correct","完整性",false));
        check("Tampered CRC",()->reject("tampered-crc.zip","correct","CRC",false));
        check("Path traversal",()->reject("traversal.zip","","路径",false));
        check("Symbolic link",()->reject("symlink.zip","","链接",false));
        check("Truncated directory",()->reject("truncated.zip","","目录",false));
        check("Empty prefixed ZIP with trailer",()->{File target=output("empty");require(ZipDecoder.extract(new File(fixtures,"empty.zip"),target,"",StandardCharsets.UTF_8,()->false),"Not recognized");require(files(target).isEmpty(),"Empty ZIP contains output");});
        check("Pre-cancelled",()->{try{ZipDecoder.extract(new File(fixtures,"cancelled.zip"),output("cancel"),"",StandardCharsets.UTF_8,()->true);throw new AssertionError("Cancellation ignored");}catch(InterruptedIOException expected){}});
        check("Cancel Store clears partial output",()->{File target=output("midcancel");try{ZipDecoder.extract(new File(fixtures,"aes-1-False.zip"),target,"test-password",StandardCharsets.UTF_8,()->!files(target).isEmpty());throw new AssertionError("Cancellation ignored");}catch(InterruptedIOException expected){}require(files(target).isEmpty(),"Partial output retained");});
        check("Recursive media ZIP",()->{List<String> logs=new ArrayList<>();ArchiveEngine engine=engine(tool,"test-password",new AtomicBoolean(),logs);File target=engine.extract(new File(fixtures,"nested.mp4"),output("nested"));require(content(target),"Nested bytes differ");require(engine.getSuccessfulPasswords().size()==1,"Successful password missing");require(logs.stream().noneMatch(line->line.contains("test-password")),"Password leaked in logs");});
        check("Wrong verifier skips native",()->{File invalid=new File(root,"not-an-executable.bin");Files.write(invalid.toPath(),new byte[]{1});ArchiveEngine engine=engine(invalid,"wrong-password",new AtomicBoolean(),new ArrayList<>());try{engine.extract(new File(fixtures,"wrong-engine.zip"),output("wrong"));throw new AssertionError("Wrong password accepted");}catch(IOException failure){require(failure.getMessage().contains("密码"),"Native process was invoked: "+failure.getMessage());}require(engine.getSuccessfulPasswords().isEmpty(),"Failure published a password");});
        check("Wrong media verifier skips scanner",()->{File media=new File(root,"wrong-media.mp4");try(OutputStream out=new FileOutputStream(media)){out.write(new byte[]{0,0,0,8,'f','t','y','p'});Files.copy(new File(fixtures,"wrong-engine.zip").toPath(),out);out.write(new byte[17429]);}ArchiveEngine engine=engine(new File(root,"not-an-executable.bin"),"wrong-password",new AtomicBoolean(),new ArrayList<>());try{engine.extract(media,output("wrongmedia"));throw new AssertionError("Wrong password accepted");}catch(IOException failure){require(failure.getMessage().contains("密码"),"Scanner invoked for rejected password: "+failure.getMessage());}});
        check("Engine cancellation cleans workspace",()->{AtomicBoolean stop=new AtomicBoolean();File target=output("enginecancel");ArchiveEngine engine=new ArchiveEngine(tool.getAbsolutePath(),Collections.emptyList(),"test-password",null,Collections.singletonList(StandardCharsets.UTF_8),true,line->{if(line.startsWith("解密并校验 ZIP："))stop.set(true);},stop::get);try{engine.extract(new File(fixtures,"cancel-engine.mp4"),target);throw new AssertionError("Cancellation ignored");}catch(IOException expected){}require(target.list().length==0,"Task retained workspace");require(engine.getSuccessfulPasswords().isEmpty(),"Canceled password published");});
        System.out.println("TOTAL "+passed);
    }
}
