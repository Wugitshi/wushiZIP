import com.wushizip.core.*;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
public final class HostMediaCheck {
    public static void main(String[] args)throws Exception {
        System.setOut(new PrintStream(System.out,true,"UTF-8"));
        BufferedReader input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        int count=Integer.parseInt(input.readLine());List<PasswordItem> book=new ArrayList<>();
        for(int index=0;index<count;index++)book.add(new PasswordItem(new String(Base64.getDecoder().decode(input.readLine()),StandardCharsets.UTF_8),"",input.readLine(),true));
        ArchiveEngine engine=new ArchiveEngine(args[0],book,null,null,Arrays.asList(StandardCharsets.UTF_8,Charset.forName("GBK"),Charset.forName("Shift_JIS")),true,System.out::println,()->false);
        long start=System.nanoTime();File result=engine.extract(new File(args[1]),new File(args[2]));
        System.out.println("RESULT\t"+result.getAbsolutePath());System.out.println("SECONDS\t"+((System.nanoTime()-start)/1e9));
    }
}
