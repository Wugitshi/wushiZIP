import com.wushizip.core.*;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

public final class AndroidIssueChecks {
    public static void main(String[] args)throws Exception{
        System.setOut(new PrintStream(System.out,true,"UTF-8"));File root=new File(args[0]);root.mkdirs();String tool=args[1];
        ArchiveEngine mkv=new ArchiveEngine(tool,Collections.emptyList(),"",null,Collections.singletonList(StandardCharsets.UTF_8),true,line->{},()->false);
        File result=mkv.extract(new File(args[2]),root);if(!new File(result,"普通.mp4").isFile()||!new File(result,"照片.txt").isFile()||!mkv.getWarnings().isEmpty())throw new AssertionError("ordinary MKV attachment");System.out.println("PASS ordinary MKV attachments retained");
        java.lang.reflect.Method candidate=ArchiveEngine.class.getDeclaredMethod("candidate",File.class);candidate.setAccessible(true);
        File sfx=new File(args[3]);if(!(Boolean)candidate.invoke(null,sfx))throw new AssertionError("SFX excluded");System.out.println("PASS SFX detected without execution");
        ArchiveEngine trailing=new ArchiveEngine(tool,Collections.emptyList(),"wrong-password",null,Collections.singletonList(StandardCharsets.UTF_8),true,line->{},()->false);
        File partial=trailing.extract(new File(args[4]),root);if(trailing.getWarnings().isEmpty()||!new File(partial,"尾附.mp4").isFile())throw new AssertionError("media failure lost");System.out.println("PASS trailing ZIP error preserved as partial");
        try{NativeProcess.run("powershell.exe",Arrays.asList("-NoProfile","-Command","$text='x'*4096; for($index=0;$index -lt 100000;$index++){[Console]::WriteLine($text)}"),root,()->false,null);throw new AssertionError("output cap ignored");}catch(IOException expected){if(!expected.getMessage().contains("4 MiB"))throw expected;}System.out.println("PASS native output cap terminates process");
        System.out.println("TOTAL 4");
    }
}
