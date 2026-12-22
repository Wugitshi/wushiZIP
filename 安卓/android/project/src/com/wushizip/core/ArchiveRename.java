package com.wushizip.core;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

public final class ArchiveRename {
    public static String render(String template,String name,String password,Date finished,double seconds,String timeFormat)throws IOException{
        if(template.trim().isEmpty())throw new IOException("改名模板不能为空");String time=new SimpleDateFormat(timeFormat,Locale.getDefault()).format(finished);Matcher matcher=Pattern.compile("\\{\\}|（）|\\(\\)|【】|\\{name\\}|\\{password\\}|\\{time\\}|\\{date\\}|\\{duration\\}").matcher(template);StringBuffer result=new StringBuffer();while(matcher.find()){String replacement;switch(matcher.group()){case "{}":case "{name}":replacement=name;break;case "（）":replacement="（"+password+"）";break;case "()":replacement="("+password+")";break;case "【】":replacement="【"+time+"】";break;case "{password}":replacement=password;break;case "{time}":case "{date}":replacement=time;break;default:replacement=String.format(Locale.ROOT,"%.2f",seconds);}matcher.appendReplacement(result,Matcher.quoteReplacement(replacement));}matcher.appendTail(result);String value=result.toString().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").trim().replaceAll("\\.+$","");if(value.isEmpty())throw new IOException("模板生成了空文件名");return value.length()>180?value.substring(0,180):value;
    }
    private static String[] parts(String name){for(String suffix:Arrays.asList(".tar.gz",".tar.bz2",".tar.xz",".tar.zst",".tar.br",".tar.lz4",".tar.lz5",".tar.liz"))if(name.toLowerCase(Locale.ROOT).endsWith(suffix))return new String[]{name.substring(0,name.length()-suffix.length()),name.substring(name.length()-suffix.length())};int p=name.lastIndexOf('.');return p<0?new String[]{name,""}:new String[]{name.substring(0,p),name.substring(p)};}
    public static Map<File,String> plan(List<File> files,File input,String template,String password,Date time,double seconds,String timeFormat)throws IOException{
        String name=input.getName();Matcher numeric=Pattern.compile("^(.*)(\\.\\d{3,})$").matcher(name),rar=Pattern.compile("^(.*)(\\.part\\d+\\.rar)$",Pattern.CASE_INSENSITIVE).matcher(name);Map<File,String> suffixes=new LinkedHashMap<>();String stem;
        if(numeric.matches()){String[] root=parts(numeric.group(1));stem=root[0];Pattern group=Pattern.compile("^"+Pattern.quote(numeric.group(1))+"(\\.\\d{3,})$",Pattern.CASE_INSENSITIVE);for(File file:files){Matcher m=group.matcher(file.getName());if(m.matches())suffixes.put(file,root[1]+m.group(1));}}
        else if(rar.matches()){stem=rar.group(1);Pattern group=Pattern.compile("^"+Pattern.quote(stem)+"(\\.part\\d+\\.rar)$",Pattern.CASE_INSENSITIVE);for(File file:files){Matcher m=group.matcher(file.getName());if(m.matches())suffixes.put(file,m.group(1));}}
        else{String[] root=parts(name);stem=root[0];suffixes.put(input,root[1]);if(root[1].equalsIgnoreCase(".zip")||root[1].equalsIgnoreCase(".rar")){Pattern group=Pattern.compile("^"+Pattern.quote(stem)+"(\\."+(root[1].equalsIgnoreCase(".zip")?"z":"r")+"\\d\\d)$",Pattern.CASE_INSENSITIVE);for(File file:files){Matcher m=group.matcher(file.getName());if(m.matches())suffixes.put(file,m.group(1));}}}
        String renamed=render(template,stem,password,time,seconds,timeFormat);Map<File,String> result=new LinkedHashMap<>();for(Map.Entry<File,String> entry:suffixes.entrySet())result.put(entry.getKey(),renamed+entry.getValue());return result;
    }
}
