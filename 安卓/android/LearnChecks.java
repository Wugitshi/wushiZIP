import com.wushizip.core.*;
import com.wushizip.android.PasswordStore;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class LearnChecks {
    private static final String PASSWORD=requiredEnv("WUSHIZIP_TEST_PASSWORD");
    private static final String ENC_PASSWORD=requiredEnv("WUSHIZIP_TEST_ENC_PASSWORD");
    private static final String GBK_PASSWORD=requiredEnv("WUSHIZIP_TEST_GBK_PASSWORD");
    private static final String OUTER_PASSWORD=requiredEnv("WUSHIZIP_TEST_OUTER_PASSWORD");
    private static final String WRONG_PASSWORD=requiredEnv("WUSHIZIP_TEST_WRONG_PASSWORD");
    private static final String NEW_PASSWORD=requiredEnv("WUSHIZIP_TEST_NEW_PASSWORD");
    private static String requiredEnv(String name){String value=System.getenv(name);if(value==null||value.isEmpty())throw new IllegalArgumentException("Missing test environment variable: "+name);return value;}
    private static String envOr(String name,String fallback){String value=System.getenv(name);return value==null||value.isEmpty()?fallback:value;}
    private static File fixture(String name){return new File(envOr("WUSHIZIP_TEST_FIXTURES","work/qa-input"),name);}
    private static final File TOOL=new File(envOr("WUSHIZIP_TEST_TOOL","work/app/assets/tools/7zip/7z.exe"));
    private static final File ROOT=new File(envOr("WUSHIZIP_TEST_OUTPUT","work/android-learn-tests"));
    private static int passed;
    private static ArchiveEngine engine(String password,String enc,AtomicBoolean flag,List<String> logs){return new ArchiveEngine(TOOL.getAbsolutePath(),Collections.emptyList(),password,enc,Arrays.asList(StandardCharsets.UTF_8,Charset.forName("GBK"),StandardCharsets.UTF_16LE),true,logs::add,flag::get);}
    private static void check(boolean condition,String label){if(!condition)throw new AssertionError(label);passed++;System.out.println(label+" PASS");}
    private static boolean contains(List<PasswordItem> items,String password){for(PasswordItem item:items)if(item.password.equals(password))return true;return false;}
    private static void failure(ArchiveEngine engine,File input)throws Exception{boolean failed=false;try{engine.extract(input,ROOT);failed=!engine.getWarnings().isEmpty();}catch(IOException expected){failed=true;}if(!failed)throw new AssertionError("expected failure");}
    public static void main(String[] args)throws Exception{
        ROOT.mkdirs();List<String> logs=new ArrayList<>();AtomicBoolean flag=new AtomicBoolean(false);
        File encrypted=fixture("AES 密码包.zip");byte[] before=Files.readAllBytes(encrypted.toPath());
        ArchiveEngine zip=engine(PASSWORD,null,flag,logs);zip.extract(encrypted,ROOT);List<PasswordItem> learned=zip.getSuccessfulPasswords();
        check(learned.size()==1&&contains(learned,PASSWORD)&&"UTF-8".equals(learned.get(0).encoding),"encrypted ZIP learns verified encoding");
        learned.get(0).password="changed";check(contains(zip.getSuccessfulPasswords(),PASSWORD),"learned password snapshot is independent");
        ArchiveEngine plain=engine(WRONG_PASSWORD,null,flag,logs);plain.extract(fixture("普通压缩.zip"),ROOT);check(plain.getSuccessfulPasswords().isEmpty(),"unencrypted ZIP does not learn submitted password");
        ArchiveEngine wrong=engine(WRONG_PASSWORD,null,flag,logs);failure(wrong,encrypted);check(wrong.getSuccessfulPasswords().isEmpty(),"wrong password failure does not learn");
        ArchiveEngine seven=engine(PASSWORD,null,flag,logs);seven.extract(fixture("加密文件名.7z"),ROOT);check(contains(seven.getSuccessfulPasswords(),PASSWORD)&&seven.getSuccessfulPasswords().get(0).encoding.isEmpty(),"encrypted 7z learns fixed-format password");
        File marker=new File(ROOT,"Encrypted = +.txt");Files.write(marker.toPath(),"plain file".getBytes(StandardCharsets.UTF_8));File plainSeven=new File(ROOT,"unencrypted-marker.7z");if(plainSeven.exists())plainSeven.delete();Process markerProcess=new ProcessBuilder(TOOL.getAbsolutePath(),"a","-t7z",plainSeven.getAbsolutePath(),marker.getAbsolutePath()).redirectErrorStream(true).start();try(InputStream in=markerProcess.getInputStream()){byte[] b=new byte[4096];while(in.read(b)!=-1){}}if(markerProcess.waitFor()!=0)throw new AssertionError("marker fixture creation");ArchiveEngine plainMarker=engine(WRONG_PASSWORD,null,flag,logs);plainMarker.extract(plainSeven,ROOT);check(plainMarker.getSuccessfulPasswords().isEmpty(),"unencrypted 7z filename is not an encryption property");
        ArchiveEngine gbk=new ArchiveEngine(TOOL.getAbsolutePath(),Collections.emptyList(),GBK_PASSWORD,null,Collections.singletonList(Charset.forName("GBK")),true,logs::add,flag::get);gbk.extract(new File(envOr("WUSHIZIP_TEST_GBK_ZIP","work/password-feature-tests/aes-gbk.zip")),ROOT);check(gbk.getSuccessfulPasswords().size()==1&&gbk.getSuccessfulPasswords().get(0).password.equals(GBK_PASSWORD)&&gbk.getSuccessfulPasswords().get(0).encoding.equals("GBK"),"GBK ZIP learns the successful byte encoding");
        ArchiveEngine combined=engine(PASSWORD,ENC_PASSWORD,flag,logs);combined.extract(fixture("一键联合 三合一.7z"),ROOT);check(contains(combined.getSuccessfulPasswords(),PASSWORD)&&contains(combined.getSuccessfulPasswords(),ENC_PASSWORD)&&combined.getSuccessfulPasswords().size()==2,"nested ENC and ZIP learn both actual passwords");
        File broken=new File(ROOT,"invalid.enc");Files.write(broken.toPath(),"invalid encrypted file".getBytes(StandardCharsets.UTF_8));File outer=new File(ROOT,"partial-failure.7z");if(outer.exists())outer.delete();Process p=new ProcessBuilder(TOOL.getAbsolutePath(),"a","-t7z","-mhe=on","-p"+OUTER_PASSWORD,outer.getAbsolutePath(),broken.getAbsolutePath()).redirectErrorStream(true).start();try(InputStream in=p.getInputStream()){byte[] b=new byte[4096];while(in.read(b)!=-1){}}if(p.waitFor()!=0)throw new AssertionError("fixture creation");
        ArchiveEngine partial=engine(OUTER_PASSWORD,null,flag,logs);failure(partial,outer);check(partial.getSuccessfulPasswords().isEmpty(),"outer success followed by inner failure does not learn");
        AtomicBoolean cancel=new AtomicBoolean(false);ArchiveEngine canceled=new ArchiveEngine(TOOL.getAbsolutePath(),Collections.emptyList(),PASSWORD,null,Collections.singletonList(StandardCharsets.UTF_8),true,line->{if(line.startsWith("ZIP 密码编码"))cancel.set(true);},cancel::get);failure(canceled,encrypted);check(canceled.getSuccessfulPasswords().isEmpty(),"canceled before publication does not learn");
        List<PasswordItem> existing=Arrays.asList(new PasswordItem(PASSWORD,"original note","GBK",false),new PasswordItem(PASSWORD,"second record","UTF-16LE",true));
        List<PasswordItem> merged=PasswordStore.mergeSuccessful(existing,Arrays.asList(new PasswordItem(PASSWORD,"replace","UTF-8",true),new PasswordItem(NEW_PASSWORD,"","UTF-16LE",true),new PasswordItem(NEW_PASSWORD,"","GBK",true),new PasswordItem("","","",true)));
        check(merged.size()==3&&merged.get(0).note.equals("original note")&&merged.get(0).encoding.equals("GBK")&&!merged.get(0).enabled&&merged.get(1).note.equals("second record")&&merged.get(2).encoding.equals("UTF-16LE"),"automatic merge deduplicates text and preserves all existing metadata");
        check(existing.size()==2&&existing.get(0).note.equals("original note"),"automatic merge leaves input records unchanged");
        check(Arrays.equals(before,Files.readAllBytes(encrypted.toPath())),"archive input remains unchanged");
        boolean leaked=false;for(String line:logs)if(line.contains(PASSWORD)||line.contains(ENC_PASSWORD))leaked=true;check(!leaked,"logs contain no learned passwords");
        System.out.println("LEARN TOTAL "+passed);
    }
}
