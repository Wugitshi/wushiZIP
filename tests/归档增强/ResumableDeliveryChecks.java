import com.wushizip.core.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ResumableDeliveryChecks {
    static int passed;
    static void check(boolean value,String label){if(!value)throw new AssertionError(label);passed++;System.out.println("PASS "+label);}
    static final class Destination implements ResultDelivery.Destination<File>{
        boolean fail;
        public File create(File parent,String name,boolean dir)throws Exception{File path=new File(parent,name);if(dir)path.mkdirs();else if(!path.createNewFile())throw new IOException("exists");return path;}
        public OutputStream open(File target)throws Exception{if(fail)throw new IOException("injected provider failure");return new FileOutputStream(target);}
        public long size(File target){return target.isFile()?target.length():-1;}
        public void delete(File target){target.delete();}
    }
    static final class Journal implements ResumableDelivery.Journal<File>{
        Map<String,ResumableDelivery.Receipt<File>> values=new LinkedHashMap<>();boolean failFile;AtomicBoolean pause;
        public ResumableDelivery.Receipt<File> get(String name){return values.get(name);}
        public Collection<ResumableDelivery.Receipt<File>> entries(){return values.values();}
        public void save(String path,ResumableDelivery.Receipt<File> receipt)throws Exception{if(failFile&&!receipt.directory)throw new IOException("injected journal failure");values.put(path,receipt);if(pause!=null&&!receipt.directory)pause.set(true);}
    }
    static File source(File root,String name)throws Exception{File folder=new File(root,name);folder.mkdirs();Files.write(new File(folder,"a.txt").toPath(),new byte[]{1,2,3});Files.write(new File(folder,"b.txt").toPath(),new byte[]{4,5});return folder;}
    public static void main(String[] args)throws Exception{
        File root=new File(args[0]);root.mkdirs();File external=new File(root,"external");external.mkdirs();
        Destination destination=new Destination();Journal journal=new Journal();AtomicBoolean stop=new AtomicBoolean();journal.pause=stop;
        File source=source(root,"pause");boolean paused=false;
        try{new ResumableDelivery<File>(destination,journal,stop::get).export(source,external);}catch(InterruptedIOException error){paused=true;}
        long remaining=Arrays.stream(source.listFiles()).filter(File::isFile).count();
        check(paused&&remaining==1&&journal.entries().stream().filter(r->!r.directory).count()==1,"Pause retains delivered receipt and only unfinished local file");
        journal.pause=null;stop.set(false);File saved=new ResumableDelivery<File>(destination,journal,stop::get).export(source,external);
        check(new File(saved,"a.txt").length()==3&&new File(saved,"b.txt").length()==2&&source.listFiles().length==0,"Resume reuses destination and releases each verified local file");
        source=source(root,"provider-failure");destination.fail=true;boolean failed=false;
        try{new ResumableDelivery<File>(destination,new Journal(),()->false).export(source,external);}catch(IOException error){failed=true;}
        check(failed&&source.listFiles().length==2,"Provider failure keeps local source");destination.fail=false;
        source=source(root,"journal-failure");journal=new Journal();journal.failFile=true;failed=false;
        try{new ResumableDelivery<File>(destination,journal,()->false).export(source,external);}catch(IOException error){failed=true;}
        check(failed&&source.listFiles().length==2,"Receipt persistence failure never releases source");
        // Simulate a crash after a receipt was persisted but before source delete.
        source=source(root,"committed-before-delete");journal=new Journal();File target=destination.create(external,source.getName(),true);journal.save("",new ResumableDelivery.Receipt<>(target,0,true));File a=new File(target,"a.txt");Files.copy(new File(source,"a.txt").toPath(),a.toPath());journal.save("a.txt",new ResumableDelivery.Receipt<>(a,3,false));
        new ResumableDelivery<File>(destination,journal,()->false).export(source,external);
        check(target.listFiles().length==2&&source.listFiles().length==0,"Crash after durable receipt resumes without duplicating delivered file");
        Files.write(new File(root,"report.json").toPath(),("{\"passed\":"+passed+",\"total\":5}").getBytes("UTF-8"));
    }
}
