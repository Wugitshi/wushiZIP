import com.wushizip.core.CompletedInputs;
import com.wushizip.core.ResultDelivery;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Exercises the production output transaction against a fault-injecting document store. */
public final class ResultDeliveryChecks {
    private static final List<String> passed=new ArrayList<>();
    private static Path root;

    private static final class Store implements ResultDelivery.Destination<File> {
        boolean failWrite,shortWrite,nullStream,failClose,unknownSize;
        AtomicBoolean cancelDuringWrite;
        public File create(File parent,String name,boolean directory)throws Exception{
            File target=new File(parent,name);int suffix=1;
            while(target.exists())target=new File(parent,name+" ("+(suffix++)+")");
            if(directory){if(!target.mkdir())throw new IOException("mkdir failed");}
            else if(!target.createNewFile())throw new IOException("create failed");
            return target;
        }
        public OutputStream open(File file)throws Exception{
            if(nullStream)return null;
            return new FilterOutputStream(new FileOutputStream(file)){
                public void write(byte[] data,int start,int count)throws IOException{
                    if(failWrite)throw new IOException("destination full");
                    out.write(data,start,shortWrite?Math.max(0,count-1):count);
                    if(cancelDuringWrite!=null)cancelDuringWrite.set(true);
                }
                public void close()throws IOException{super.close();if(failClose)throw new IOException("provider close failed");}
            };
        }
        public long size(File file){return unknownSize?-1:file.length();}
        public void delete(File file)throws IOException{remove(file.toPath());}
    }

    public static void main(String[] args)throws Exception{
        root=Paths.get(args[0]).toAbsolutePath();Files.createDirectory(root);
        success();empty();failure("write-failure",1);failure("truncated-output",2);
        failure("null-stream",3);failure("close-failure",4);cancelled();unknownSize();bounds();queues();
        StringBuilder report=new StringBuilder("{\"passed\":").append(passed.size()).append(",\"total\":").append(passed.size()).append(",\"cases\":[");
        for(int i=0;i<passed.size();i++){if(i>0)report.append(',');report.append('"').append(passed.get(i)).append('"');}
        report.append("]}");Files.write(root.resolve("result-delivery.json"),report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("PASS "+passed.size()+" output and queue regression checks");
    }

    private static Path setup(String name)throws Exception{Path scenario=root.resolve(name);Files.createDirectory(scenario);Files.createDirectory(scenario.resolve("private"));Files.createDirectory(scenario.resolve("public"));return scenario;}
    private static File sample(Path scenario)throws Exception{
        Path source=scenario.resolve("private/中文_日本語_解压");Files.createDirectory(source);
        Files.createDirectories(source.resolve("子目录/empty"));Files.write(source.resolve("子目录/readme.txt"),"系统文件管理器可见".getBytes(StandardCharsets.UTF_8));
        byte[] large=new byte[2*1024*1024+17];new Random(42).nextBytes(large);Files.write(source.resolve("video.bin"),large);Files.createFile(source.resolve("zero.txt"));return source.toFile();
    }
    private static void success()throws Exception{
        Path scenario=setup("successful-export");File source=sample(scenario);Store store=new Store();
        File conflict=new File(scenario.resolve("public").toFile(),source.getName());conflict.mkdir();Files.write(conflict.toPath().resolve("keep.txt"),new byte[]{42});
        File destination=new ResultDelivery<File>(store,()->false).export(source,scenario.resolve("public").toFile());
        check(!conflict.equals(destination),"collision creates separate result");compare(source.toPath(),destination.toPath());check(source.exists(),"source retained until commit");
        ResultDelivery.release(scenario.resolve("private").toFile(),source);check(!source.exists(),"private copy released after successful export");
        check(Files.readAllBytes(conflict.toPath().resolve("keep.txt"))[0]==42,"unrelated destination preserved");
        compareExpected(destination);passed.add("nested-unicode-large-empty-collision-and-cleanup");
    }
    private static void empty()throws Exception{
        Path scenario=setup("empty-directory");File source=new File(scenario.resolve("private").toFile(),"empty");source.mkdir();
        File target=new ResultDelivery<File>(new Store(),()->false).export(source,scenario.resolve("public").toFile());
        check(target.isDirectory()&&target.list().length==0,"empty directory exported");passed.add("empty-result-directory");
    }
    private static void failure(String name,int mode)throws Exception{
        Path scenario=setup(name);File source=sample(scenario);Store store=new Store();store.failWrite=mode==1;store.shortWrite=mode==2;store.nullStream=mode==3;store.failClose=mode==4;
        boolean failed=false;try{new ResultDelivery<File>(store,()->false).export(source,scenario.resolve("public").toFile());}catch(IOException expected){failed=true;}
        check(failed,"export must fail "+name);compareExpected(source);check(scenario.resolve("public").toFile().list().length==0,"partial output rolled back "+name);passed.add(name+"-retains-complete-source");
    }
    private static void cancelled()throws Exception{
        Path scenario=setup("cancelled");File source=sample(scenario);Store store=new Store();AtomicBoolean stop=new AtomicBoolean(false);store.cancelDuringWrite=stop;
        boolean failed=false;try{new ResultDelivery<File>(store,stop::get).export(source,scenario.resolve("public").toFile());}catch(InterruptedIOException expected){failed=true;}
        check(failed,"cancel during copy");compareExpected(source);check(scenario.resolve("public").toFile().list().length==0,"cancel rollback");
        stop.set(false);store.cancelDuringWrite=null;File retried=new ResultDelivery<File>(store,stop::get).export(source,scenario.resolve("public").toFile());compare(source.toPath(),retried.toPath());passed.add("cancel-and-retry-without-reextraction");
    }
    private static void unknownSize()throws Exception{
        Path scenario=setup("unknown-provider-size");File source=sample(scenario);Store store=new Store();store.unknownSize=true;
        File target=new ResultDelivery<File>(store,()->false).export(source,scenario.resolve("public").toFile());compare(source.toPath(),target.toPath());passed.add("provider-with-unknown-size");
    }
    private static void bounds()throws Exception{
        Path scenario=setup("cleanup-bounds");File source=sample(scenario);boolean rootRefused=false,outsideRefused=false;
        try{ResultDelivery.release(source,source);}catch(IOException expected){rootRefused=true;}
        try{ResultDelivery.release(scenario.resolve("public").toFile(),source);}catch(IOException expected){outsideRefused=true;}
        check(rootRefused&&outsideRefused,"cleanup bounds");compareExpected(source);passed.add("cleanup-refuses-root-and-outside-files");
    }
    private static void queues(){
        for(int mode=0;mode<4;mode++){
            List<String> inputs=new ArrayList<>(Arrays.asList("first.001.enc","first.002.enc","failed.zip"));List<String> names=new ArrayList<>(inputs);Map<String,String> overrides=new HashMap<>();for(String input:inputs)overrides.put(input,"saved-setting");
            int count=CompletedInputs.remove(inputs,names,overrides,Arrays.asList("first.001.enc","first.002.enc"),mode!=1,mode!=2,mode==3);
            if(mode==0){check(count==2&&inputs.equals(Collections.singletonList("failed.zip")),"remove only completed volume group");check(names.equals(inputs)&&overrides.size()==1,"remove matching names and per-file settings");}
            else check(count==0&&inputs.size()==3&&names.size()==3&&overrides.size()==3,"retain incomplete task "+mode);
            passed.add(new String[]{"complete-volume-group-removed-from-queue","partial-task-retained","export-failed-task-retained","cancelled-task-retained"}[mode]);
        }
    }
    private static void compare(Path left,Path right)throws Exception{
        try(java.util.stream.Stream<Path> walk=Files.walk(left)){for(Path item:(Iterable<Path>)walk::iterator){Path target=right.resolve(left.relativize(item));check(Files.isDirectory(item)==Files.isDirectory(target),"structure mismatch");if(Files.isRegularFile(item))check(Arrays.equals(Files.readAllBytes(item),Files.readAllBytes(target)),"content mismatch");}}
    }
    private static void compareExpected(File directory)throws Exception{
        Path path=directory.toPath();check(Files.isDirectory(path.resolve("子目录/empty")),"nested empty dir");check(Files.size(path.resolve("video.bin"))==2*1024*1024+17,"large file intact");check(Files.size(path.resolve("zero.txt"))==0,"empty file intact");
        check("系统文件管理器可见".equals(new String(Files.readAllBytes(path.resolve("子目录/readme.txt")),StandardCharsets.UTF_8)),"unicode content intact");
    }
    private static void remove(Path path)throws IOException{if(Files.isDirectory(path))try(DirectoryStream<Path> children=Files.newDirectoryStream(path)){for(Path child:children)remove(child);}Files.deleteIfExists(path);}
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
}
