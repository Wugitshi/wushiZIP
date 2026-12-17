import com.wushizip.core.*;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
public final class CoreChecks {
    private static int passed=0;
    static void test(String label,File input,File output,String pwd,String enc,List<PasswordItem> book,byte[] expected,boolean success)throws Exception{
        byte[] before=Files.readAllBytes(input.toPath());boolean ok=false;
        try{ArchiveEngine engine=new ArchiveEngine(new File("D:/jiebao/wushiZIP/tools/7zip/7z.exe").getAbsolutePath(),book,pwd,enc,Arrays.asList(StandardCharsets.UTF_8,Charset.forName("GBK"),StandardCharsets.UTF_16LE),true,s->{},()->false);File result=engine.extract(input,output);if(!success)throw new AssertionError(label+" should fail");ok=find(result,expected);}catch(IOException e){if(success)throw new AssertionError(label+" failed",e);ok=true;}
        if(!ok||!Arrays.equals(before,Files.readAllBytes(input.toPath())))throw new AssertionError(label);passed++;System.out.println(label+" PASS");
    }
    static boolean find(File root,byte[] expected)throws IOException{File[] list=root.listFiles();if(list!=null)for(File f:list)if(f.isDirectory()?find(f,expected):Arrays.equals(Files.readAllBytes(f.toPath()),expected))return true;return false;}
    public static void main(String[] args)throws Exception{
        File root=new File("D:/jiebao/wushiZIP/验证/安卓1.2.4/native-output");root.mkdirs();byte[] plain=Files.readAllBytes(Paths.get("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/qa-input/中文 文件 & 样本.txt"));String pwd="TestPassword! with space ";
        String[] files={"普通压缩.zip","codec-LZMA2.7z","codec-ZSTD.7z","codec-BROTLI.7z","codec-LZ4.7z","codec-LZ5.7z","codec-LIZARD.7z","加密文件名.7z","AES 密码包.zip","隐写 传统.mp4","隐写 ZArchiver.mp4","隐写 64bit.mp4","MKV 隐写.mkv","一键联合 三合一.7z","先隐写再ENC.mp4"};
        for(String file:files)test(file,new File("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/qa-input",file),root,pwd,"独立ENC密码 123!",Collections.emptyList(),plain,true);
        test("wrong password",new File("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/qa-input/AES 密码包.zip"),root,"wrong",null,Collections.emptyList(),plain,false);
        byte[] coded=("密码编码和自动密码本解压校验\n"+"").repeat(60).getBytes(StandardCharsets.UTF_8);
        List<PasswordItem> book=Arrays.asList(new PasswordItem("wrong","","",true),new PasswordItem("秘密中文 123 ","","GBK",true),new PasswordItem("独立 ENC 密码123","","",true),new PasswordItem("外层7z密码123","","",true));
        test("GBK password book",new File("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/password-feature-tests/aes-gbk.zip"),root,null,null,book,coded,true);
        test("Apate GBK",new File("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/apate-tests/input/GBK 密码包.zip.mp4"),root,null,null,book,coded,true);
        test("book encrypted7z ENC GBK",new File("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/book-pipeline/不同密码 多层.7z"),root,null,null,book,coded,true);
        test("Apate ordinary short",new File("C:/Users/Administrator/Documents/Codex/2026-12-13/new-chat-2/work/apate-tests/input/单字节.bin.mp4"),root,null,null,Collections.emptyList(),new byte[]{'X'},true);
        System.out.println("TOTAL "+passed);
    }
}
