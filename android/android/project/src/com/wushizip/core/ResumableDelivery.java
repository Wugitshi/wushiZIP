package com.wushizip.core;

import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Only for FINISHED native tasks: durably record each external file before releasing its local copy. */
public final class ResumableDelivery<T> {
    public static final class Receipt<T> {
        public final T target;public final long size;public final boolean directory;
        public Receipt(T target,long size,boolean directory){this.target=target;this.size=size;this.directory=directory;}
    }
    public interface Journal<T> {
        Receipt<T> get(String path);
        void save(String path,Receipt<T> receipt)throws Exception;
        Collection<Receipt<T>> entries();
    }
    private final ResultDelivery.Destination<T> destination;
    private final Journal<T> journal;
    private final BooleanSupplier stop;
    private final byte[] buffer=new byte[1024*1024];
    private File root;
    public ResumableDelivery(ResultDelivery.Destination<T> destination,Journal<T> journal,BooleanSupplier stop){this.destination=destination;this.journal=journal;this.stop=stop;}
    public T export(File folder,T parent)throws Exception{
        root=folder.getCanonicalFile();
        if(!root.isDirectory())throw new IOException("续导出的本地目录不存在，请保留恢复记录");
        T target=directory("",parent,folder.getName());
        children(root,"",target,0);
        for(Receipt<T> receipt:journal.entries())if(!receipt.directory&&destination.size(receipt.target)!=receipt.size)throw new IOException("已导出的文件发生变化，请检查系统输出目录");
        check();return target;
    }
    private T directory(String path,T parent,String name)throws Exception{
        Receipt<T> receipt=journal.get(path);if(receipt!=null){if(!receipt.directory)throw new IOException("导出记录类型冲突");return receipt.target;}
        T target=destination.create(parent,name,true);if(target==null)throw new IOException("无法创建系统输出目录");
        journal.save(path,new Receipt<>(target,0,true));return target;
    }
    private void children(File folder,String prefix,T parent,int depth)throws Exception{
        if(depth>256)throw new IOException("目录嵌套超过256层");
        File[] files=folder.listFiles();if(files==null)throw new IOException("无法读取待导出的结果");
        for(File file:files){
            check();File canonical=file.getCanonicalFile();if(!canonical.getPath().startsWith(root.getPath()+File.separator))throw new IOException("结果包含不安全链接");
            String relative=prefix+file.getName();
            if(file.isDirectory()){children(file,relative+"/",directory(relative,parent,file.getName()),depth+1);continue;}
            Receipt<T> receipt=journal.get(relative);
            if(receipt==null){
                T target=destination.create(parent,file.getName(),false);if(target==null)throw new IOException("无法创建系统输出文件");
                long expected=file.length(),copied=0;
                try{
                    try(InputStream input=new BufferedInputStream(new FileInputStream(file));OutputStream output=destination.open(target)){
                        if(output==null)throw new IOException("无法写入系统输出文件");int count;
                        while((count=input.read(buffer))!=-1){check();output.write(buffer,0,count);copied+=count;}output.flush();
                    }
                    if(copied!=expected||file.length()!=expected||destination.size(target)!=expected)throw new IOException("系统输出无法核对完整大小，保留本地文件");
                }catch(Exception error){try{destination.delete(target);}catch(Exception cleanup){error.addSuppressed(cleanup);}throw error;}
                receipt=new Receipt<>(target,expected,false);
                // If the durable write fails, retain BOTH copies. A completed
                // record must never point to a destination deleted by cleanup.
                journal.save(relative,receipt);
            }
            if(receipt.directory||receipt.size!=file.length()||destination.size(receipt.target)!=receipt.size)throw new IOException("输出校验不一致，本地文件保留");
            if(!file.delete())throw new IOException("文件已保存，但本地副本无法释放；可以继续重试");
        }
    }
    private void check()throws InterruptedIOException{if(stop.getAsBoolean())throw new InterruptedIOException("已暂停导出，可继续");}
}
