package com.wushizip.core;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

public final class ArchiveParts {
    public static long parse(String value)throws IOException{if(value.trim().isEmpty())return 0;Matcher match=Pattern.compile("(?i)^(\\d+)\\s*(B|K|KB|KIB|M|MB|MIB|G|GB|GIB)?$").matcher(value.trim());if(!match.matches())throw new IOException("分卷大小请填写 100M、1G 或字节数");try{long size=Long.parseLong(match.group(1));String unit=match.group(2)==null?"":match.group(2).toUpperCase(Locale.ROOT);long multiplier=unit.startsWith("G")?1073741824L:unit.startsWith("M")?1048576:unit.startsWith("K")?1024:1;size=Math.multiplyExact(size,multiplier);if(size<1024)throw new IOException("分卷至少为1KiB");return size;}catch(ArithmeticException|NumberFormatException error){throw new IOException("分卷大小过大");}}
    public static List<File> publish(File input,File output,long size,BooleanSupplier stop)throws Exception{
        if(size==0){Files.move(input.toPath(),output.toPath());return Collections.singletonList(output);}long count=Math.max(1,(input.length()+size-1)/size);if(count>100000)throw new IOException("分卷数量过多");List<File> targets=new ArrayList<>(),created=new ArrayList<>();for(int i=1;i<=count;i++){File file=new File(output.getPath()+String.format(Locale.ROOT,".%03d",i));if(file.exists())throw new IOException("分卷已经存在");targets.add(file);}
        try(InputStream source=new BufferedInputStream(new FileInputStream(input))){byte[] buffer=new byte[1048576];for(File target:targets){if(stop.getAsBoolean())throw new InterruptedIOException("已取消");OutputStream opened=Files.newOutputStream(target.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);created.add(target);try(OutputStream out=new BufferedOutputStream(opened)){long left=size;while(left>0){if(stop.getAsBoolean())throw new InterruptedIOException("已取消");int countRead=source.read(buffer,0,(int)Math.min(left,buffer.length));if(countRead<0)break;out.write(buffer,0,countRead);left-=countRead;}}}return targets;
        }catch(Exception error){for(File file:created)Files.deleteIfExists(file.toPath());throw error;}
    }
    public static boolean isContinuation(File file){String name=file.getName();while(name.toLowerCase(Locale.ROOT).endsWith(".enc"))name=name.substring(0,name.length()-4);if(name.toLowerCase(Locale.ROOT).endsWith(".mp4"))name=name.substring(0,name.length()-4);Matcher numeric=Pattern.compile("(?i)^.*\\.(\\d{3,})$").matcher(name);if(numeric.matches())return !numeric.group(1).matches("0*1");Matcher rar=Pattern.compile("(?i)^.*\\.part(\\d+)\\.rar$").matcher(name);if(rar.matches())return !rar.group(1).matches("0*1");return name.matches("(?i).*\\.(z\\d\\d|r\\d\\d)$");}
    /** Find only members of the exact split set, including separately selected sources. */
    public static List<File> members(File input,List<File> external)throws IOException{
        String name=input.getName();Pattern group=null;
        Matcher numeric=Pattern.compile("(?i)^(.*)\\.\\d{3,}$").matcher(name),rar=Pattern.compile("(?i)^(.*\\.part)\\d+(\\.rar)$").matcher(name);
        if(numeric.matches())group=Pattern.compile("(?i)^"+Pattern.quote(numeric.group(1))+"\\.\\d{3,}$");
        else if(rar.matches())group=Pattern.compile("(?i)^"+Pattern.quote(rar.group(1))+"\\d+"+Pattern.quote(rar.group(2))+"$");
        else if(name.toLowerCase(Locale.ROOT).endsWith(".zip"))group=Pattern.compile("(?i)^"+Pattern.quote(name.substring(0,name.length()-4))+"\\.(zip|z\\d\\d)$");
        else if(name.toLowerCase(Locale.ROOT).endsWith(".rar"))group=Pattern.compile("(?i)^"+Pattern.quote(name.substring(0,name.length()-4))+"\\.(rar|r\\d\\d)$");
        if(group==null)return Collections.emptyList();
        LinkedHashMap<String,File> found=new LinkedHashMap<>();File[] local=input.getParentFile().listFiles();
        if(local!=null)for(File file:local)if(file.isFile()&&group.matcher(file.getName()).matches())found.put(file.getName().toLowerCase(Locale.ROOT),file);
        for(File file:external)if(file.isFile()&&group.matcher(file.getName()).matches()){String key=file.getName().toLowerCase(Locale.ROOT);File previous=found.get(key);if(previous!=null&&!previous.getCanonicalFile().equals(file.getCanonicalFile()))throw new IOException("存在同名分卷，无法确定配对来源："+file.getName());found.putIfAbsent(key,file);}
        if(numeric.matches()){Map<Integer,File> ordered=new TreeMap<>();for(File file:found.values()){Matcher part=Pattern.compile("(?i)^.*\\.(\\d{3,})$").matcher(file.getName());if(part.matches()){int index;try{index=Integer.parseInt(part.group(1));}catch(NumberFormatException error){throw new IOException("分卷编号过大");}if(ordered.put(index,file)!=null)throw new IOException("存在重复的分卷编号");}}List<File> contiguous=new ArrayList<>();for(int index=1;ordered.containsKey(index);index++)contiguous.add(ordered.get(index));return contiguous;}
        return new ArrayList<>(found.values());
    }
    /** Native multi-volume archives declare the exact number of used volumes. */
    public static List<File> nativeMembers(File input,int count){List<File> used=new ArrayList<>();used.add(input);if(count<2||count>100000)return used;String name=input.getName();Matcher rar=Pattern.compile("(?i)^(.*\\.part)(\\d+)(\\.rar)$").matcher(name);if(rar.matches()){for(int index=2;index<=count;index++){File file=new File(input.getParentFile(),rar.group(1)+String.format(Locale.ROOT,"%0"+rar.group(2).length()+"d",index)+rar.group(3));if(file.isFile())used.add(file);}}else{String base=name.substring(0,name.lastIndexOf('.'));String kind=name.toLowerCase(Locale.ROOT).endsWith(".zip")?"z":"r";for(int index=kind.equals("z")?1:0;used.size()<count;index++){File file=new File(input.getParentFile(),base+"."+kind+String.format(Locale.ROOT,"%02d",index));if(!file.isFile())break;used.add(file);}}return used;}
    public static File join(File first,File directory,BooleanSupplier stop)throws Exception{
        Matcher match=Pattern.compile("(?i)^(.*)\\.(0*1)$").matcher(first.getName());if(!match.matches()||match.group(2).length()<3)return null;String name=match.group(1);List<File> parts=members(first,Collections.emptyList());
        File result=new File(directory,name);try(OutputStream output=new BufferedOutputStream(new FileOutputStream(result))){byte[] buffer=new byte[1048576];for(File part:parts)try(InputStream input=new FileInputStream(part)){int count;while((count=input.read(buffer))!=-1){if(stop.getAsBoolean())throw new InterruptedIOException("已取消");output.write(buffer,0,count);}}}return result;
    }
}
