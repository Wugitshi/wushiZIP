package com.wushizip.core;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.*;
import java.util.regex.*;

public final class NativeProcess {
    private static final Pattern PERCENT=Pattern.compile("(\\d{1,3})%$");
    public static final class Result { public final int code;public final String text;Result(int code,String text){this.code=code;this.text=text;} }
    public static Result run(String tool,List<String> args,File directory,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        if(stop.getAsBoolean())throw new InterruptedIOException("已取消");List<String> command=new ArrayList<>();command.add(tool);command.addAll(args);
        ProcessBuilder builder=new ProcessBuilder(command).directory(directory).redirectErrorStream(true);Process process=builder.start();process.getOutputStream().close();
        StringBuilder text=new StringBuilder();IOException[] error=new IOException[1];
        Thread reader=new Thread(()->{
            try(Reader stream=new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8)){
                StringBuilder line=new StringBuilder();char[] buffer=new char[4096];int count,last=-1;long notified=0;
                while((count=stream.read(buffer))!=-1){
                    if(text.length()+count>4*1024*1024){process.destroyForcibly();throw new IOException("组件输出超过 4 MiB，已终止组件");}
                    text.append(buffer,0,count);
                    for(int index=0;index<count;index++){
                        char ch=buffer[index];if(ch=='\r'||ch=='\n'||ch=='\b'){line.setLength(0);continue;}
                        line.append(ch);if(line.length()>2048)line.delete(0,line.length()-512);
                        if(ch=='%'&&logger!=null){Matcher percent=PERCENT.matcher(line);if(percent.find()){
                            int current=Integer.parseInt(percent.group(1));long now=System.nanoTime();
                            if(current<=100&&current!=last&&(current==100||now-notified>=100000000L)){last=current;notified=now;logger.accept("正在处理（"+current+"%）");}
                        }}
                    }
                }
            }catch(IOException failure){error[0]=failure;process.destroyForcibly();}
        },"native-output");reader.start();
        try{while(!process.waitFor(100,TimeUnit.MILLISECONDS))if(stop.getAsBoolean()){process.destroyForcibly();throw new InterruptedIOException("已取消");}reader.join();if(stop.getAsBoolean())throw new InterruptedIOException("已取消");if(error[0]!=null)throw error[0];return new Result(process.exitValue(),text.toString());}
        finally{if(process.isAlive())process.destroyForcibly();reader.join(3000);}
    }
}
