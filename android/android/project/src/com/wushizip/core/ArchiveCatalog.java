package com.wushizip.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Metadata-only browsing and on-demand extraction using the existing native backend. */
public final class ArchiveCatalog {
    private static boolean special(Map<String,String> fields){if(fields.containsKey("Symbolic Link")||fields.containsKey("Hard Link"))return true;for(String word:fields.getOrDefault("Attributes","").split("\\s+"))if(word.length()>=10&&"lbcps".indexOf(word.charAt(0))>=0)return true;return false;}
    public static final class Entry {
        public final String path; public final boolean directory,encrypted,link; public final long size;
        public Entry(String path,boolean directory,long size,boolean encrypted,boolean link){this.path=path;this.directory=directory;this.size=size;this.encrypted=encrypted;this.link=link;}
        public String name(){int slash=path.lastIndexOf('/');return path.substring(slash+1);}
    }
    public static String safe(String path)throws IOException{
        String normalized=path.replace('\\','/');
        if(normalized.startsWith("/")||normalized.indexOf(':')>=0||normalized.indexOf('\n')>=0||normalized.indexOf('\r')>=0||normalized.indexOf(0)>=0)throw new IOException("归档包含不安全路径");
        for(String part:normalized.split("/"))if(part.equals("..")||part.equals("."))throw new IOException("归档包含目录穿越路径");
        while(normalized.endsWith("/"))normalized=normalized.substring(0,normalized.length()-1);return normalized;
    }
    public static List<Entry> list(String tool,File archive,String password,BooleanSupplier stop)throws Exception{
        Process process=new ProcessBuilder(tool,"l","-slt","-ba","-sccUTF-8","-p"+password,"--",archive.getAbsolutePath()).redirectErrorStream(true).start();process.getOutputStream().close();
        List<Entry> entries=new ArrayList<>();Exception[] failure=new Exception[1];
        Thread reader=new Thread(()->{try(BufferedReader input=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8))){Map<String,String> fields=new HashMap<>();String line;while((line=input.readLine())!=null){if(line.length()>32768)throw new IOException("归档条目名称过长");if(line.isEmpty()){add(entries,fields);continue;}int at=line.indexOf(" = ");if(at>0&&fields.size()<100)fields.put(line.substring(0,at),line.substring(at+3));}add(entries,fields);}catch(Exception error){failure[0]=error;process.destroyForcibly();}},"archive-catalog");reader.start();
        try{while(!process.waitFor(100,TimeUnit.MILLISECONDS))if(stop.getAsBoolean())throw new InterruptedIOException("已取消");reader.join();if(stop.getAsBoolean())throw new InterruptedIOException("已取消");if(failure[0]!=null)throw failure[0];if(process.exitValue()!=0)throw new IOException("无法读取归档目录，请检查完整性、格式或已知密码");return entries;}
        finally{if(process.isAlive())process.destroyForcibly();reader.join(3000);}
    }
    private static void add(List<Entry> entries,Map<String,String> fields)throws IOException{
        String name=fields.get("Path");if(name!=null){String path=safe(name);long size=0;try{size=Long.parseLong(fields.getOrDefault("Size","0"));}catch(NumberFormatException ignored){}if(!path.isEmpty())entries.add(new Entry(path,"+".equals(fields.get("Folder"))||fields.getOrDefault("Attributes","").startsWith("D"),size,"+".equals(fields.get("Encrypted")),special(fields)));if(entries.size()>100000)throw new IOException("归档条目超过100,000");}fields.clear();
    }
    public static File extract(String tool,File archive,List<Entry> entries,List<Entry> chosen,String password,File parent,BooleanSupplier stop)throws Exception{
        if(chosen.isEmpty())throw new IOException("请先选择条目");
        for(Entry item:chosen){safe(item.path);for(Entry other:entries)if((other.path.equals(item.path)||other.path.startsWith(item.path+"/"))&&other.link)throw new IOException("所选内容包含链接，已拒绝按需提取");}
        File output=new File(parent,"归档选择-"+UUID.randomUUID());if(!output.mkdirs())throw new IOException("无法创建输出目录");
        File list=File.createTempFile("entries-",".txt",parent);boolean success=false;
        try{try(Writer writer=new OutputStreamWriter(new FileOutputStream(list),StandardCharsets.UTF_8)){for(Entry entry:chosen){writer.write(entry.path);writer.write('\n');}}NativeProcess.Result result=NativeProcess.run(tool,Arrays.asList("x","-y","-spd","-scsUTF-8","-sccUTF-8","-p"+password,"-o"+output.getAbsolutePath(),"-i@"+list.getAbsolutePath(),"--",archive.getAbsolutePath()),output,stop,null);if(result.code!=0)throw new IOException("所选文件提取失败");success=true;return output;}
        finally{list.delete();if(!success)ArchiveEngine.remove(output);}
    }
    public static List<Entry> children(List<Entry> entries,String folder,String filter){
        Map<String,Entry> children=new LinkedHashMap<>();for(Entry entry:entries){if(!entry.path.startsWith(folder))continue;String tail=entry.path.substring(folder.length());if(tail.isEmpty())continue;int slash=tail.indexOf('/');Entry child=slash<0?entry:new Entry(folder+tail.substring(0,slash),true,0,false,false);if(child.name().toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT)))children.putIfAbsent(child.path,child);}
        List<Entry> result=new ArrayList<>(children.values());result.sort(Comparator.comparing((Entry item)->!item.directory).thenComparing(item->item.name(),String.CASE_INSENSITIVE_ORDER));return result;
    }
}
