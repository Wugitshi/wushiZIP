import com.wushizip.core.*;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

public final class AndroidExpansion {
    static File root,input,coverMp4,coverMkv,stub;static String tool;static byte[] data;static int passed,failed;static List<String> records=new ArrayList<>();
    interface Test{void run()throws Exception;}
    static void check(String name,Test test)throws Exception{try{test.run();passed++;records.add("{\"name\":\""+name+"\",\"passed\":true}");System.out.println("PASS "+name);}catch(Throwable error){failed++;records.add("{\"name\":\""+name+"\",\"passed\":false}");System.out.println("FAIL "+name+": "+error);}}
    static File fresh(String name){File file=new File(root,name+"-"+UUID.randomUUID());file.mkdirs();return file;}
    static boolean content(File root)throws IOException{File[] list=root.listFiles();if(list!=null)for(File file:list)if(file.isDirectory()?content(file):Arrays.equals(Files.readAllBytes(file.toPath()),data))return true;return false;}
    static CompressionEngine.Format format(String id){for(CompressionEngine.Format format:CompressionEngine.FORMATS)if(format.id.equals(id))return format;throw new IllegalArgumentException(id);}
    static void run(String id,String method,String password,CompressionEngine.Advanced options)throws Exception{
        File output=new File(fresh("pack"),"output"+(options.sfx?".exe":format(id).extension));if(id.equals("mkv"))options.cover=coverMkv;else options.cover=coverMp4;options.stub=stub;
        File created=new CompressionEngine(tool,()->false,line->{}).create(Collections.singletonList(input),output,format(id),password,method,5,null,options);
        ArchiveEngine engine=new ArchiveEngine(tool,Collections.emptyList(),password,null,Collections.singletonList(StandardCharsets.UTF_8),true,line->{},()->false);File decoded=engine.extract(created,fresh("decode"));if(!content(decoded)||!engine.getWarnings().isEmpty())throw new AssertionError("output differs "+id);
    }
    public static void main(String[] args)throws Exception{
        System.setOut(new PrintStream(System.out,true,"UTF-8"));root=new File(args[0]);root.mkdirs();tool=args[1];coverMp4=new File(args[2]);coverMkv=new File(args[3]);stub=new File(args[4]);data=new byte[65543];new Random(27).nextBytes(data);for(int i=16384;i<data.length;i++)data[i]=(byte)(i%47);input=new File(fresh("input"),"中文_日本語.bin");Files.write(input.toPath(),data);
        for(String method:CompressionEngine.METHODS)check("codec-"+method,()->run("7z",method,"",new CompressionEngine.Advanced()));
        for(String method:CompressionEngine.ZIP_METHODS){check("zip-codec-"+method,()->run("zip",method,"",new CompressionEngine.Advanced()));check("zip-unicode-"+method,()->run("zip",method,"中文_日本語密码",new CompressionEngine.Advanced()));}
        for(String encryption:CompressionEngine.ENCRYPTION)check("encryption-"+encryption,()->{CompressionEngine.Advanced options=new CompressionEngine.Advanced();options.encryption=encryption;run("7z","LZMA2","中文_日本語密码",options);});
        for(String id:Arrays.asList("mp4","mp4zarchive","mkv","apate"))check("media-"+id,()->run(id,"Deflate","中文_日本語密码",new CompressionEngine.Advanced()));
        check("windows-SFX",()->{CompressionEngine.Advanced options=new CompressionEngine.Advanced();options.sfx=true;run("7z","ZSTD","中文_日本語密码",options);});
        for(String id:Arrays.asList("7z","zip","enc","mp4","mkv"))check("split-"+id,()->{CompressionEngine.Advanced options=new CompressionEngine.Advanced();options.volume=2048;run(id,id.equals("7z")?"LZMA2":"Deflate","中文_日本語密码",options);});
        for(String id:ExtraBackends.IDS)check("portable-backend-"+id,()->run(id,"1","",new CompressionEngine.Advanced()));
        check("raw-AES-rejects-wrong-password-and-tampering",()->{File encrypted=new File(fresh("authentication"),"encrypted.zip");new CompressionEngine(tool,()->false,line->{}).create(Collections.singletonList(input),encrypted,format("zip"),"中文_日本語密码","Copy",5,null);File wrong=new File(fresh("wrong"),"plain.zip");try{ZipTranscoder.transform(encrypted,wrong,"wrong-password",StandardCharsets.UTF_8,false,()->false,null);throw new AssertionError("wrong password accepted");}catch(IOException expected){}if(wrong.exists())throw new AssertionError("wrong password left output");try(RandomAccessFile file=new RandomAccessFile(encrypted,"rw")){file.seek(26);int name=file.readUnsignedByte()|file.readUnsignedByte()<<8,extra=file.readUnsignedByte()|file.readUnsignedByte()<<8;long offset=30+name+extra+18;file.seek(offset);int value=file.readUnsignedByte();file.seek(offset);file.write(value^1);}File tampered=new File(fresh("tampered"),"plain.zip");try{ZipTranscoder.transform(encrypted,tampered,"中文_日本語密码",StandardCharsets.UTF_8,false,()->false,null);throw new AssertionError("tampered AES accepted");}catch(IOException expected){}if(tampered.exists())throw new AssertionError("tampered AES left output");});
        Files.write(new File(root,"扩展回归.json").toPath(),("{\"passed\":"+passed+",\"total\":"+(passed+failed)+",\"tests\":["+String.join(",",records)+"]}").getBytes(StandardCharsets.UTF_8));System.out.println("TOTAL "+passed+"/"+(passed+failed));if(failed!=0)System.exit(1);
    }
}
