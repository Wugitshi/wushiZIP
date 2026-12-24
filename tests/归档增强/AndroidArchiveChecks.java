import com.wushizip.core.ArchiveCatalog;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public final class AndroidArchiveChecks {
    private static int passed;
    private static void check(boolean value,String text){if(!value)throw new AssertionError(text);passed++;System.out.println("PASS "+text);}
    public static void main(String[] args)throws Exception{
        File root=new File(args[0]);root.mkdirs();File zip=new File(root,"中文と日本語.zip");
        try(ZipOutputStream output=new ZipOutputStream(new FileOutputStream(zip))){for(String name:new String[]{"folder/[test].txt","folder/中文.txt","unselected.txt"}){output.putNextEntry(new ZipEntry(name));output.write(name.getBytes(StandardCharsets.UTF_8));output.closeEntry();}}
        List<ArchiveCatalog.Entry> entries=ArchiveCatalog.list(args[1],zip,"",()->false);
        check(entries.size()==3&&entries.stream().anyMatch(e->e.path.equals("folder/中文.txt")),"Android Unicode metadata list");
        List<ArchiveCatalog.Entry> children=ArchiveCatalog.children(entries,"","");
        check(children.size()==2&&children.get(0).directory,"Android virtual folder navigation");
        ArchiveCatalog.Entry selected=entries.stream().filter(e->e.path.endsWith("[test].txt")).findFirst().get();
        File output=ArchiveCatalog.extract(args[1],zip,entries,Arrays.asList(selected),"",root,()->false);
        check(new File(output,selected.path).isFile()&&!new File(output,"unselected.txt").exists(),"Android selected extraction excludes siblings");
        output=ArchiveCatalog.extract(args[1],zip,entries,Arrays.asList(children.get(0)),"",root,()->false);
        check(new File(output,"folder/中文.txt").isFile()&&!new File(output,"unselected.txt").exists(),"Android selected directory extraction");
        boolean rejected=false;try{ArchiveCatalog.safe("../escape");}catch(IOException error){rejected=true;}check(rejected,"Android traversal rejected");
        List<ArchiveCatalog.Entry> unsafe=new ArrayList<>(entries);unsafe.add(new ArchiveCatalog.Entry("folder/link",false,0,false,true));rejected=false;
        try{ArchiveCatalog.extract(args[1],zip,unsafe,Arrays.asList(children.get(0)),"",root,()->false);}catch(IOException error){rejected=true;}check(rejected,"Android descendant link rejected before extraction");
        boolean cancelled=false;try{ArchiveCatalog.list(args[1],zip,"",()->true);}catch(InterruptedIOException error){cancelled=true;}check(cancelled,"Android metadata cancellation");
        File links=new File(root,"links.zip");try(ZipOutputStream stream=new ZipOutputStream(new FileOutputStream(links))){stream.putNextEntry(new ZipEntry("folder/link"));stream.write("../../outside".getBytes(StandardCharsets.UTF_8));stream.closeEntry();}
        byte[] data=Files.readAllBytes(links.toPath());for(int i=0;i<data.length-46;i++)if(data[i]==0x50&&data[i+1]==0x4b&&data[i+2]==1&&data[i+3]==2){data[i+5]=3;data[i+38]=0;data[i+39]=0;data[i+40]=(byte)0xff;data[i+41]=(byte)0xa1;break;}Files.write(links.toPath(),data);
        List<ArchiveCatalog.Entry> realLinks=ArchiveCatalog.list(args[1],links,"",()->false);check(realLinks.get(0).link,"Android recognizes real ZIP Unix link attributes");
        rejected=false;try{ArchiveCatalog.extract(args[1],links,realLinks,Arrays.asList(new ArchiveCatalog.Entry("folder",true,0,false,false)),"",root,()->false);}catch(IOException error){rejected=true;}check(rejected&&!new File(root,"outside").exists(),"Android real link descendant refused");
        Files.write(new File(root,"report.json").toPath(),("{\"passed\":"+passed+",\"total\":9,\"AndroidDeviceTested\":false}").getBytes(StandardCharsets.UTF_8));
    }
}
