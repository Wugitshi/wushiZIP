import com.wushizip.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Real unencrypted ZIP extraction followed by the production result handoff. */
public final class AndroidOutputIntegration {
    private static Path root;
    private static String tool;
    private static final class PublicFolder implements ResultDelivery.Destination<File>{
        public File create(File parent,String name,boolean directory)throws Exception{
            File target=new File(parent,name);int i=1;while(target.exists())target=new File(parent,name+" ("+(i++)+")");
            if(directory){if(!target.mkdir())throw new IOException("mkdir");}else if(!target.createNewFile())throw new IOException("create");return target;
        }
        public OutputStream open(File file)throws Exception{return new FileOutputStream(file);}
        public long size(File file){return file.length();}
        public void delete(File file)throws Exception{remove(file.toPath());}
    }
    public static void main(String[] args)throws Exception{
        root=Paths.get(args[0]).toAbsolutePath();Files.createDirectory(root);tool=args[1];
        normal();volumes();partial();
        Files.write(root.resolve("integration.json"),"{\"passed\":3,\"total\":3,\"cases\":[\"zip-export-release-remove-task-keep-original\",\"split-zip-all-consumed-tasks-removed\",\"nested-failure-retains-task-and-files\"]}".getBytes(StandardCharsets.UTF_8));
        System.out.println("PASS 3 real ZIP extraction and output integration checks");
    }
    private static ArchiveEngine engine(List<File> inputs){return new ArchiveEngine(tool,Collections.emptyList(),"","",Collections.singletonList(StandardCharsets.UTF_8),true,line->{},()->false).configureBatch(inputs,false,"","");}
    private static byte[] zip(boolean brokenNested)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream output=new ZipOutputStream(bytes)){
            output.putNextEntry(new ZipEntry("中文_日本語/readme.txt"));output.write("已经保存到系统目录".getBytes(StandardCharsets.UTF_8));output.closeEntry();
            if(brokenNested){output.putNextEntry(new ZipEntry("broken.zip"));output.write(new byte[]{0x50,0x4b,3,4,5,6});output.closeEntry();}
        }
        return bytes.toByteArray();
    }
    private static Path scenario(String name)throws Exception{Path result=root.resolve(name);Files.createDirectories(result.resolve("private/results"));Files.createDirectory(result.resolve("public"));return result;}
    private static void normal()throws Exception{
        Path scenario=scenario("single");Path archive=scenario.resolve("普通文件.zip");Files.write(archive,zip(false));
        ArchiveEngine engine=engine(Collections.singletonList(archive.toFile()));File local=engine.extract(archive.toFile(),scenario.resolve("private/results").toFile());
        check(engine.getWarnings().isEmpty(),"single warning");check(engine.getConsumedSources().contains(archive.toFile()),"single consumed");
        File external=new ResultDelivery<File>(new PublicFolder(),()->false).export(local,scenario.resolve("public").toFile());
        ResultDelivery.release(scenario.resolve("private/results").toFile(),local);
        List<File> queue=new ArrayList<>(Arrays.asList(archive.toFile()));List<String> names=new ArrayList<>(Arrays.asList(archive.getFileName().toString()));
        check(CompletedInputs.remove(queue,names,new HashMap<File,String>(),engine.getConsumedSources(),true,true,false)==1,"single queue removal");
        check(Files.exists(archive)&&!local.exists(),"source preserved, private copy removed");checkContent(external);
    }
    private static void volumes()throws Exception{
        Path scenario=scenario("volumes");byte[] data=zip(false);List<File> pieces=new ArrayList<>();int split=data.length/2;
        for(int i=0;i<2;i++){Path path=scenario.resolve("分卷.zip.00"+(i+1));Files.write(path,Arrays.copyOfRange(data,i==0?0:split,i==0?split:data.length));pieces.add(path.toFile());}
        ArchiveEngine engine=engine(pieces);File local=engine.extract(pieces.get(0),scenario.resolve("private/results").toFile());
        check(engine.getWarnings().isEmpty()&&engine.getConsumedSources().containsAll(pieces),"all volumes consumed");
        File external=new ResultDelivery<File>(new PublicFolder(),()->false).export(local,scenario.resolve("public").toFile());ResultDelivery.release(scenario.resolve("private/results").toFile(),local);
        List<File> queue=new ArrayList<>(pieces);List<String> names=new ArrayList<>(Arrays.asList("first","second"));
        check(CompletedInputs.remove(queue,names,new HashMap<File,String>(),engine.getConsumedSources(),true,true,false)==2,"volume queue removal");for(File piece:pieces)check(piece.isFile(),"original volume retained");checkContent(external);
    }
    private static void partial()throws Exception{
        Path scenario=scenario("partial");Path archive=scenario.resolve("部分完成.zip");Files.write(archive,zip(true));
        ArchiveEngine engine=engine(Collections.singletonList(archive.toFile()));File local=engine.extract(archive.toFile(),scenario.resolve("private/results").toFile());
        check(!engine.getWarnings().isEmpty(),"nested failure warning");
        File external=new ResultDelivery<File>(new PublicFolder(),()->false).export(local,scenario.resolve("public").toFile());ResultDelivery.release(scenario.resolve("private/results").toFile(),local);
        List<File> queue=new ArrayList<>(Collections.singletonList(archive.toFile()));List<String> names=new ArrayList<>(Collections.singletonList("partial"));
        check(CompletedInputs.remove(queue,names,new HashMap<File,String>(),engine.getConsumedSources(),false,true,false)==0,"partial queue retained");
        check(archive.toFile().isFile()&&new File(external,"broken.zip").isFile(),"partial original and inner archive retained");checkContent(external);
    }
    private static void checkContent(File folder)throws Exception{check("已经保存到系统目录".equals(new String(Files.readAllBytes(new File(folder,"中文_日本語/readme.txt").toPath()),StandardCharsets.UTF_8)),"external content");}
    private static void remove(Path path)throws Exception{if(Files.isDirectory(path))try(DirectoryStream<Path> children=Files.newDirectoryStream(path)){for(Path child:children)remove(child);}Files.deleteIfExists(path);}
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
