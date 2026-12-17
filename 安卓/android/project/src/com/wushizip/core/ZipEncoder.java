package com.wushizip.core;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.*;
import java.util.stream.Stream;
import java.util.zip.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

/** Streaming WinZip AES-256 AE-2 writer with UTF-8 passwords and ZIP64. */
public final class ZipEncoder {
    private static final class Entry{byte[] name;long size,packed,offset;boolean directory;}
    private static final class Counted extends OutputStream{final OutputStream out;long position;Counted(OutputStream out){this.out=out;}public void write(int value)throws IOException{out.write(value);position++;}public void write(byte[] data,int offset,int size)throws IOException{out.write(data,offset,size);position+=size;}public void close()throws IOException{out.close();}}
    private static void le(OutputStream out,long value,int count)throws IOException{for(int i=0;i<count;i++)out.write((int)(value>>>(8*i))&255);}
    private static byte[] extra(Entry entry,boolean central)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();boolean wide=entry.size>=0xffffffffL||entry.packed>=0xffffffffL||central&&entry.offset>=0xffffffffL;
        if(wide){le(out,1,2);le(out,central?24:16,2);le(out,entry.size,8);le(out,entry.packed,8);if(central)le(out,entry.offset,8);}
        if(!entry.directory){le(out,0x9901,2);le(out,7,2);le(out,2,2);out.write('A');out.write('E');out.write(3);le(out,8,2);}return out.toByteArray();}
    private static byte[] derive(byte[] password,byte[] salt)throws Exception{Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(password,"HmacSHA1"));byte[] result=new byte[66],seed=Arrays.copyOf(salt,salt.length+4);int offset=0;
        for(int block=1;offset<result.length;block++){seed[seed.length-1]=(byte)block;byte[] value=mac.doFinal(seed),sum=value.clone();for(int round=1;round<1000;round++){value=mac.doFinal(value);for(int i=0;i<sum.length;i++)sum[i]^=value[i];}int size=Math.min(sum.length,result.length-offset);System.arraycopy(sum,0,result,offset,size);offset+=size;Arrays.fill(value,(byte)0);Arrays.fill(sum,(byte)0);}return result;}
    private static void check(BooleanSupplier stop)throws IOException{if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");}
    private static final class PackProgress{final double total;final Consumer<String> logger;int last=-1;PackProgress(long bytes,Consumer<String> logger){this.total=Math.max(1,bytes)*2.0;this.logger=logger;}void update(double done){int value=(int)Math.min(99,done*100/total);if(value!=last){last=value;if(logger!=null)logger.accept("ZIP 压缩 / 加密（"+value+"%）");}}}
    public static void create(File directory,File target,String password,int level,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        if(password==null||password.isEmpty())throw new IOException("加密 ZIP 必须设置密码");byte[] passwordBytes=password.getBytes(StandardCharsets.UTF_8);List<Entry> entries=new ArrayList<>();List<Path> paths=new ArrayList<>();
        try(Stream<Path> walk=Files.walk(directory.toPath())){walk.filter(path->!path.equals(directory.toPath())).sorted().forEach(paths::add);}if(paths.size()>100000)throw new IOException("ZIP 条目数量过多");
        long totalBytes=0;for(Path path:paths)if(!Files.isDirectory(path))totalBytes=Math.addExact(totalBytes,Files.size(path));PackProgress progress=new PackProgress(totalBytes,logger);progress.update(0);long completedBytes=0;boolean created=false,complete=false;
        try{OutputStream opened=Files.newOutputStream(target.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);created=true;
            try(Counted out=new Counted(new BufferedOutputStream(opened,131072))){int index=0;
                for(Path path:paths){check(stop);if(Files.isSymbolicLink(path))throw new IOException("输入包含文件系统链接");Entry entry=new Entry();entry.directory=Files.isDirectory(path);String name=directory.toPath().relativize(path).toString().replace(File.separatorChar,'/');if(entry.directory)name+="/";entry.name=name.getBytes(StandardCharsets.UTF_8);if(entry.name.length>65535)throw new IOException("ZIP 文件名过长");entry.size=entry.directory?0:Files.size(path);File packed=null;
                    try{
                        if(!entry.directory){packed=File.createTempFile("zip-packed-",".tmp",target.getParentFile());Deflater deflater=new Deflater(level,true);try(InputStream input=Files.newInputStream(path);OutputStream compressed=new DeflaterOutputStream(new BufferedOutputStream(new FileOutputStream(packed)),deflater,131072)){byte[] buffer=new byte[131072];int count;long readBytes=0;while((count=input.read(buffer))!=-1){check(stop);compressed.write(buffer,0,count);readBytes+=count;progress.update(completedBytes*2.0+readBytes);}}finally{deflater.end();}entry.packed=packed.length()+28;}
                        entry.offset=out.position;boolean wide=entry.size>=0xffffffffL||entry.packed>=0xffffffffL;byte[] extra=extra(entry,false);
                        le(out,0x04034b50L,4);le(out,wide?45:20,2);le(out,entry.directory?0x800:0x801,2);le(out,entry.directory?0:99,2);le(out,0,4);le(out,0,4);le(out,wide?0xffffffffL:entry.packed,4);le(out,wide?0xffffffffL:entry.size,4);le(out,entry.name.length,2);le(out,extra.length,2);out.write(entry.name);out.write(extra);
                        if(!entry.directory){byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);byte[] derived=derive(passwordBytes,salt);try{out.write(salt);out.write(derived,64,2);Cipher aes=Cipher.getInstance("AES/ECB/NoPadding");aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(Arrays.copyOfRange(derived,0,32),"AES"));Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(Arrays.copyOfRange(derived,32,64),"HmacSHA1"));long counter=1;byte[] buffer=new byte[65536],counters=new byte[65536];
                            try(InputStream input=new FileInputStream(packed)){int count;long encryptedBytes=0;while((count=input.read(buffer))!=-1){check(stop);int aligned=(count+15)&~15;for(int at=0;at<aligned;at+=16){if(counter>0xffffffffL)throw new IOException("ZIP AES 计数器超限");for(int i=0;i<4;i++)counters[at+i]=(byte)(counter>>>(8*i));counter++;}byte[] stream=aes.doFinal(counters,0,aligned);for(int i=0;i<count;i++)buffer[i]^=stream[i];mac.update(buffer,0,count);out.write(buffer,0,count);encryptedBytes+=count;progress.update(completedBytes*2.0+entry.size+entry.size*(encryptedBytes/(double)Math.max(1,packed.length())));Arrays.fill(stream,(byte)0);}}out.write(mac.doFinal(),0,10);Arrays.fill(buffer,(byte)0);Arrays.fill(counters,(byte)0);
                        }finally{Arrays.fill(derived,(byte)0);}}
                        entries.add(entry);completedBytes+=entry.size;progress.update(completedBytes*2.0);
                    }finally{if(packed!=null)Files.deleteIfExists(packed.toPath());}
                }
                long central=out.position;
                for(Entry entry:entries){check(stop);boolean wide=entry.size>=0xffffffffL||entry.packed>=0xffffffffL||entry.offset>=0xffffffffL;byte[] extra=extra(entry,true);le(out,0x02014b50L,4);le(out,20,2);le(out,wide?45:20,2);le(out,entry.directory?0x800:0x801,2);le(out,entry.directory?0:99,2);le(out,0,4);le(out,0,4);le(out,wide?0xffffffffL:entry.packed,4);le(out,wide?0xffffffffL:entry.size,4);le(out,entry.name.length,2);le(out,extra.length,2);le(out,0,2);le(out,0,2);le(out,0,2);le(out,entry.directory?16:0,4);le(out,wide?0xffffffffL:entry.offset,4);out.write(entry.name);out.write(extra);}
                long size=out.position-central;boolean wide=entries.size()>=65535||central>=0xffffffffL||size>=0xffffffffL;
                if(wide){long wideOffset=out.position;le(out,0x06064b50L,4);le(out,44,8);le(out,45,2);le(out,45,2);le(out,0,4);le(out,0,4);le(out,entries.size(),8);le(out,entries.size(),8);le(out,size,8);le(out,central,8);le(out,0x07064b50L,4);le(out,0,4);le(out,wideOffset,8);le(out,1,4);}
                le(out,0x06054b50L,4);le(out,0,4);le(out,wide?65535:entries.size(),2);le(out,wide?65535:entries.size(),2);le(out,wide?0xffffffffL:size,4);le(out,wide?0xffffffffL:central,4);le(out,0,2);check(stop);
            }complete=true;if(logger!=null)logger.accept("ZIP 压缩 / 加密（100%）");
        }finally{Arrays.fill(passwordBytes,(byte)0);if(created&&!complete)Files.deleteIfExists(target.toPath());}
    }
    public static void main(String[] args)throws Exception{System.setOut(new PrintStream(System.out,true,"UTF-8"));String line=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8)).readLine();String password=new String(Base64.getDecoder().decode(line),StandardCharsets.UTF_8);create(new File(args[0]),new File(args[1]),password,Integer.parseInt(args[2]),()->false,System.out::println);}
}
