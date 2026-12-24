package com.wushizip.core;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;

public final class ExtraBackends {
    public static final List<String> IDS=Arrays.asList("zpaq","lpaq1","lpaq5","lpaq8","paq8f","paq8l","paq8o","paq8jd");
    private static String tool(String main,String id){return new File(new File(main).getParentFile(),"lib"+id+"runner.so").getPath();}
    public static void create(String main,String id,File payload,File output,String method,String password,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        String executable=tool(main,id);if(!new File(executable).isFile())throw new IOException("此安卓包缺少 "+id+" 组件");File directory=payload.getParentFile();List<String> args=new ArrayList<>();String target=output.getName();
        if(id.equals("zpaq")){args.addAll(Arrays.asList("a",target,payload.getName(),"-m"+method));if(!password.isEmpty())args.addAll(Arrays.asList("-key",password));}
        else if(id.startsWith("lpaq"))args.addAll(Arrays.asList(method,payload.getName(),target));
        else args.addAll(Arrays.asList("-"+method,target.substring(0,target.lastIndexOf('.')),payload.getName()));
        NativeProcess.Result result=NativeProcess.run(executable,args,directory,stop,logger);
        if(!output.exists()&&id.startsWith("paq8")){File[] files=directory.listFiles((dir,name)->name.startsWith(target.substring(0,target.lastIndexOf('.'))+".paq8"));if(files!=null&&files.length==1)Files.move(files[0].toPath(),output.toPath());}
        if(result.code!=0||!output.isFile()||result.text.contains("tmpfile"))throw new IOException(id+" 压缩失败");
    }
    public static boolean extract(String main,File archive,File output,String password,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        String name=archive.getName();String id=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);if(!IDS.contains(id))return false;String executable=tool(main,id);if(!new File(executable).isFile())throw new IOException("此安卓包缺少 "+id+" 解压组件");File input=new File(output,"input."+id);Files.copy(archive.toPath(),input.toPath());List<String> args=new ArrayList<>();
        if(id.equals("zpaq")){new File(output,"extracted").mkdir();args.addAll(Arrays.asList("x",input.getName(),"-to","extracted/"));if(!password.isEmpty())args.addAll(Arrays.asList("-key",password));}
        else if(id.startsWith("lpaq"))args.addAll(Arrays.asList("d",input.getName(),"payload.tar"));else args.addAll(Arrays.asList("-d",input.getName()));
        NativeProcess.Result result=NativeProcess.run(executable,args,output,stop,logger);Files.deleteIfExists(input.toPath());if(result.code!=0)throw new IOException(id+" 解压失败");return true;
    }
}
