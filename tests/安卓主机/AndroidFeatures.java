import com.wushizip.core.*;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public final class AndroidFeatures {
    private static File root,tool,folder,file;private static byte[] expected;private static int passed;
    private interface Test{void run()throws Exception;}
    private static void check(String name,Test test)throws Exception{test.run();passed++;System.out.println("PASS "+name);}
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static File fresh(String name){File target=new File(root,name+"-"+UUID.randomUUID());target.mkdirs();return target;}
    private static boolean content(File directory)throws IOException{File[] files=directory.listFiles();if(files!=null)for(File file:files)if(file.isDirectory()?content(file):Arrays.equals(Files.readAllBytes(file.toPath()),expected))return true;return false;}
    private static ArchiveEngine engine(){return new ArchiveEngine(tool.getAbsolutePath(),Collections.emptyList(),"中文・日本語密码",null,Arrays.asList(StandardCharsets.UTF_8,Charset.forName("GBK")),true,line->{},()->false);}
    private static File zip(File source,File target)throws Exception{try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(target))){for(File file:source.listFiles()){out.putNextEntry(new ZipEntry(file.getName()));Files.copy(file.toPath(),out);out.closeEntry();}}return target;}
    public static void main(String[] args)throws Exception{
        System.setOut(new PrintStream(System.out,true,"UTF-8"));root=new File(args[0]);root.mkdirs();tool=new File(args[1]);File input=fresh("input");folder=new File(input,"日本語目录");folder.mkdir();new File(folder,"空目录").mkdir();expected=new byte[8199];new Random(19).nextBytes(expected);Files.write(new File(folder,"日本語.bin").toPath(),expected);file=new File(input,"照片.txt");Files.write(file.toPath(),"中文 / 日本語 / 🙂".getBytes(StandardCharsets.UTF_8));
        for(CompressionEngine.Format format:CompressionEngine.FORMATS)check("roundtrip-"+format.id,()->{
            File output=new File(fresh("pack"),"output"+format.extension);new CompressionEngine(tool.getAbsolutePath(),()->false,line->{}).create(Arrays.asList(file,folder),output,format,format.password?"中文・日本語密码":"","LZMA2",5,null);ArchiveEngine decoder=engine();File result=decoder.extract(output,fresh("decode"));require(content(result),"Output bytes differ");require(decoder.getWarnings().isEmpty(),"Unexpected warning");if(format.id.equals("enc"))Files.write(new File(root,"android-created.enc.path").toPath(),output.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        });
        for(String method:CompressionEngine.METHODS)if(!method.equals("LZMA2"))check("7z-method-"+method,()->{File output=new File(fresh("method"),"output.7z");new CompressionEngine(tool.getAbsolutePath(),()->false,line->{}).create(Collections.singletonList(folder),output,CompressionEngine.FORMATS.get(0),"",method,5,null);require(content(engine().extract(output,fresh("method-result"))),"Method output differs");});
        check("partial-retains-siblings",()->{File dir=fresh("partial-input");Files.copy(file.toPath(),new File(dir,"照片.txt").toPath());Files.write(new File(dir,"损坏.zip").toPath(),new byte[]{'P','K',3,4,1,2,3});File archive=zip(dir,new File(fresh("partial-pack"),"outer.zip"));ArchiveEngine engine=engine();File result=engine.extract(archive,fresh("partial-result"));require(new File(result,"照片.txt").isFile()&&new File(result,"损坏.zip").isFile(),"Partial data lost");require(engine.getWarnings().size()==1,"Missing partial warnings");});
        check("split-volume-case",()->{File dir=fresh("volume");for(String extension:Arrays.asList("z01","Z01","r00","R00")){File master=new File(dir,"movie."+(extension.toLowerCase(Locale.ROOT).startsWith("z")?"zip":"rar"));Files.write(master.toPath(),new byte[0]);File volume=new File(dir,"movie."+extension);Files.write(volume.toPath(),new byte[0]);require(ArchiveEngine.firstVolume(volume).equals(master),extension);}});
        check("cancel-preserves-output",()->{File dir=fresh("cancel");try{new CompressionEngine(tool.getAbsolutePath(),()->true,line->{}).create(Collections.singletonList(file),new File(dir,"output.7z"),CompressionEngine.FORMATS.get(0),"","LZMA2",5,null);throw new AssertionError("Cancellation ignored");}catch(InterruptedIOException expected){}require(dir.list().length==0,"Cancellation left output");});
        check("existing-output-preserved",()->{File output=new File(fresh("exists"),"output.7z");Files.write(output.toPath(),new byte[]{1,2,3});try{new CompressionEngine(tool.getAbsolutePath(),()->false,line->{}).create(Collections.singletonList(file),output,CompressionEngine.FORMATS.get(0),"","LZMA2",5,null);throw new AssertionError("Existing output overwritten");}catch(IOException expected){}require(Arrays.equals(Files.readAllBytes(output.toPath()),new byte[]{1,2,3}),"Existing output modified");});
        System.out.println("TOTAL "+passed);
    }
}
