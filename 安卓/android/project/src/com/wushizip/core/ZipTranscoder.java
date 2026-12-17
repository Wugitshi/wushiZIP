package com.wushizip.core;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

/** Encrypts native ZIP compressed streams without changing their codec. */
public final class ZipTranscoder {
    private static final class Entry {
        byte[] name, metadata; int flags,method,time,date,version,attributes,aes;
        long crc,size,packed,source,offset; boolean directory;
    }
    private static final class Counted extends FilterOutputStream {
        long position; Counted(OutputStream out){super(out);}
        public void write(int value)throws IOException{out.write(value);position++;}
        public void write(byte[] value,int at,int count)throws IOException{out.write(value,at,count);position+=count;}
    }
    private static void check(BooleanSupplier stop)throws IOException {
        if(Thread.currentThread().isInterrupted()||stop.getAsBoolean())throw new InterruptedIOException("已取消");
    }
    private static long value(byte[] data,int at,int size)throws IOException {
        if(at<0||at>data.length-size)throw new IOException("ZIP 记录不完整");
        long result=0;for(int i=0;i<size;i++)result|=(long)(data[at+i]&255)<<(8*i);
        if(result<0)throw new IOException("ZIP64 大小超限");return result;
    }
    private static void le(OutputStream out,long value,int size)throws IOException{for(int i=0;i<size;i++)out.write((int)(value>>>(8*i))&255);}
    private static byte[] read(RandomAccessFile in,int size)throws IOException{byte[] data=new byte[size];in.readFully(data);return data;}
    private static List<Entry> entries(File file,boolean encrypt,BooleanSupplier stop)throws IOException {
        ZipDirectory directory=ZipDirectory.inspect(file,stop);if(directory==null)throw new IOException("ZIP 目录无效");
        List<Entry> entries=new ArrayList<>();try(RandomAccessFile in=new RandomAccessFile(file,"r")){
            in.seek(directory.centralStart);
            for(long index=0;index<directory.count;index++){
                check(stop);byte[] header=read(in,46);Entry e=new Entry();e.flags=(int)value(header,8,2);e.method=(int)value(header,10,2);
                e.version=(int)value(header,6,2);e.time=(int)value(header,12,2);e.date=(int)value(header,14,2);e.crc=value(header,16,4);
                e.packed=value(header,20,4);e.size=value(header,24,4);long offset=value(header,42,4);e.attributes=(int)value(header,38,4);
                e.name=read(in,(int)value(header,28,2));byte[] extra=read(in,(int)value(header,30,2));in.skipBytes((int)value(header,32,2));long next=in.getFilePointer();
                ByteArrayOutputStream metadata=new ByteArrayOutputStream();
                for(int at=0;at<extra.length;){int id=(int)value(extra,at,2),length=(int)value(extra,at+2,2);if(at+4+length>extra.length)throw new IOException("ZIP 扩展记录越界");int p=at+4;
                    if(id==1){if(e.size==0xffffffffL){e.size=value(extra,p,8);p+=8;}if(e.packed==0xffffffffL){e.packed=value(extra,p,8);p+=8;}if(offset==0xffffffffL)offset=value(extra,p,8);}
                    else if(id==0x9901){if(length!=7||value(extra,p+4,1)!=3||extra[p+2]!='A'||extra[p+3]!='E')throw new IOException("ZIP AES 参数不支持");e.aes=(int)value(extra,p,2);e.method=(int)value(extra,p+5,2);}
                    else metadata.write(extra,at,4+length);at+=4+length;
                }
                e.metadata=metadata.toByteArray();e.directory=e.name.length>0&&e.name[e.name.length-1]=='/';
                if(encrypt&&(e.flags&1)!=0)throw new IOException("输入 ZIP 已经加密");
                if(!encrypt&&!e.directory&&((e.flags&1)==0||e.aes!=1))throw new IOException("ZIP 原始编码解密需要 AE-1 AES256 条目");
                long local=directory.prefix+offset;if(local<0||local>directory.centralStart-30)throw new IOException("ZIP 本地记录越界");in.seek(local);byte[] localHeader=read(in,30);
                if(value(localHeader,0,4)!=0x04034b50L)throw new IOException("ZIP 本地记录无效");e.source=local+30+value(localHeader,26,2)+value(localHeader,28,2);
                if(e.size<0||e.packed<0||e.source>directory.centralStart-e.packed)throw new IOException("ZIP 数据越界");
                if(e.directory&&(e.size!=0||e.packed!=0))throw new IOException("ZIP 文件夹数据无效");
                if(!encrypt&&!e.directory&&e.packed<28)throw new IOException("ZIP AES 数据不完整");
                entries.add(e);in.seek(next);
            }
        }return entries;
    }
    private static byte[] derive(byte[] password,byte[] salt)throws Exception {
        Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(password,"HmacSHA1"));byte[] result=new byte[66],seed=Arrays.copyOf(salt,salt.length+4);int offset=0;
        for(int block=1;offset<66;block++){seed[seed.length-1]=(byte)block;byte[] value=mac.doFinal(seed),sum=value.clone();for(int round=1;round<1000;round++){value=mac.doFinal(value);for(int i=0;i<sum.length;i++)sum[i]^=value[i];}int count=Math.min(sum.length,66-offset);System.arraycopy(sum,0,result,offset,count);offset+=count;Arrays.fill(value,(byte)0);Arrays.fill(sum,(byte)0);}return result;
    }
    private static byte[] extra(Entry e,boolean central,boolean encrypt)throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();boolean wide=e.size>=0xffffffffL||e.packed>=0xffffffffL||central&&e.offset>=0xffffffffL;
        if(wide){le(out,1,2);le(out,central?24:16,2);le(out,e.size,8);le(out,e.packed,8);if(central)le(out,e.offset,8);}
        out.write(e.metadata);if(encrypt&&!e.directory){le(out,0x9901,2);le(out,7,2);le(out,1,2);out.write('A');out.write('E');out.write(3);le(out,e.method,2);}
        if(out.size()>65535)throw new IOException("ZIP 扩展字段过长");return out.toByteArray();
    }
    private static void crypt(RandomAccessFile in,Counted out,Entry e,long count,byte[] password,boolean encrypt,BooleanSupplier stop)throws Exception {
        in.seek(e.source);byte[] salt=encrypt?new byte[16]:read(in,16);if(encrypt)new SecureRandom().nextBytes(salt);byte[] keys=derive(password,salt);
        try{
            if(encrypt){out.write(salt);out.write(keys,64,2);}else if(!MessageDigest.isEqual(read(in,2),Arrays.copyOfRange(keys,64,66)))throw new IOException("ZIP 密码不正确");
            Cipher aes=Cipher.getInstance("AES/ECB/NoPadding");aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(Arrays.copyOf(keys,32),"AES"));Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(Arrays.copyOfRange(keys,32,64),"HmacSHA1"));
            byte[] data=new byte[65536],counters=new byte[65536];long counter=1;
            while(count>0){check(stop);int size=(int)Math.min(data.length,count);in.readFully(data,0,size);if(!encrypt)mac.update(data,0,size);int aligned=(size+15)&~15;
                for(int at=0;at<aligned;at+=16){if(counter>0xffffffffL)throw new IOException("ZIP AES 计数器超限");for(int i=0;i<4;i++)counters[at+i]=(byte)(counter>>>(8*i));counter++;}
                byte[] stream=aes.doFinal(counters,0,aligned);for(int i=0;i<size;i++)data[i]^=stream[i];if(encrypt)mac.update(data,0,size);out.write(data,0,size);Arrays.fill(stream,(byte)0);count-=size;
            }
            byte[] authentication=Arrays.copyOf(mac.doFinal(),10);if(encrypt)out.write(authentication);else if(!MessageDigest.isEqual(authentication,read(in,10)))throw new IOException("ZIP AES 内容校验失败");
            Arrays.fill(data,(byte)0);Arrays.fill(counters,(byte)0);
        }finally{Arrays.fill(keys,(byte)0);}
    }
    public static void transform(File source,File target,String password,Charset encoding,boolean encrypt,BooleanSupplier stop,Consumer<String> logger)throws Exception {
        if(password==null||password.isEmpty())throw new IOException("加密 ZIP 必须设置密码");String name=encoding.name();if(name.equalsIgnoreCase("UTF-16"))encoding=Charset.forName("UTF-16LE");if(name.equalsIgnoreCase("UTF-32"))encoding=Charset.forName("UTF-32LE");java.nio.ByteBuffer buffer=encoding.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(password));byte[] bytes=new byte[buffer.remaining()];buffer.get(bytes);try{transformBytes(source,target,bytes,encrypt,stop,logger);}finally{Arrays.fill(bytes,(byte)0);}
    }
    public static void transformBytes(File source,File target,byte[] bytes,boolean encrypt,BooleanSupplier stop,Consumer<String> logger)throws Exception {
        if(bytes.length==0)throw new IOException("加密 ZIP 必须设置密码");List<Entry> entries=entries(source,encrypt,stop);byte[] passwordBytes=bytes.clone();boolean created=false,complete=false;
        try{OutputStream opened=Files.newOutputStream(target.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);created=true;
            try(RandomAccessFile in=new RandomAccessFile(source,"r");Counted out=new Counted(new BufferedOutputStream(opened,131072))){int index=0;
                for(Entry e:entries){check(stop);long raw=e.directory?0:encrypt?e.packed:e.packed-28;e.packed=e.directory?0:encrypt?Math.addExact(raw,28):raw;e.offset=out.position;
                    boolean wide=e.size>=0xffffffffL||e.packed>=0xffffffffL;int flags=(e.flags&~9)|(encrypt&&!e.directory?1:0),method=encrypt&&!e.directory?99:e.method;byte[] extra=extra(e,false,encrypt);
                    le(out,0x04034b50L,4);le(out,Math.max(e.version,wide?45:20),2);le(out,flags,2);le(out,method,2);le(out,e.time,2);le(out,e.date,2);le(out,e.crc,4);le(out,wide?0xffffffffL:e.packed,4);le(out,wide?0xffffffffL:e.size,4);le(out,e.name.length,2);le(out,extra.length,2);out.write(e.name);out.write(extra);
                    if(!e.directory)crypt(in,out,e,raw,passwordBytes,encrypt,stop);if(logger!=null)logger.accept("ZIP 编码加密（"+(++index*100/Math.max(1,entries.size()))+"%）");
                }
                long central=out.position;for(Entry e:entries){check(stop);boolean wide=e.size>=0xffffffffL||e.packed>=0xffffffffL||e.offset>=0xffffffffL;byte[] extra=extra(e,true,encrypt);
                    le(out,0x02014b50L,4);le(out,20,2);le(out,Math.max(e.version,wide?45:20),2);le(out,(e.flags&~9)|(encrypt&&!e.directory?1:0),2);le(out,encrypt&&!e.directory?99:e.method,2);le(out,e.time,2);le(out,e.date,2);le(out,e.crc,4);le(out,wide?0xffffffffL:e.packed,4);le(out,wide?0xffffffffL:e.size,4);le(out,e.name.length,2);le(out,extra.length,2);le(out,0,2);le(out,0,2);le(out,0,2);le(out,e.attributes,4);le(out,wide?0xffffffffL:e.offset,4);out.write(e.name);out.write(extra);
                }
                long size=out.position-central;boolean wide=entries.size()>=65535||central>=0xffffffffL||size>=0xffffffffL;
                if(wide){long offset=out.position;le(out,0x06064b50L,4);le(out,44,8);le(out,45,2);le(out,45,2);le(out,0,4);le(out,0,4);le(out,entries.size(),8);le(out,entries.size(),8);le(out,size,8);le(out,central,8);le(out,0x07064b50L,4);le(out,0,4);le(out,offset,8);le(out,1,4);}
                le(out,0x06054b50L,4);le(out,0,4);le(out,wide?65535:entries.size(),2);le(out,wide?65535:entries.size(),2);le(out,wide?0xffffffffL:size,4);le(out,wide?0xffffffffL:central,4);le(out,0,2);check(stop);
            }complete=true;
        }finally{Arrays.fill(passwordBytes,(byte)0);if(created&&!complete)Files.deleteIfExists(target.toPath());}
    }
    public static void main(String[] args)throws Exception {
        System.setOut(new PrintStream(System.out,true,"UTF-8"));String line=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8)).readLine();byte[] bytes=Base64.getDecoder().decode(line);if(args[0].endsWith("-bytes")){try{transformBytes(new File(args[1]),new File(args[2]),bytes,args[0].equals("encrypt-bytes"),()->false,System.out::println);}finally{Arrays.fill(bytes,(byte)0);}return;}String password=new String(bytes,StandardCharsets.UTF_8);Arrays.fill(bytes,(byte)0);
        transform(new File(args[1]),new File(args[2]),password,Charset.forName(args.length>3?args[3]:"UTF-8"),args[0].equals("encrypt"),()->false,System.out::println);
    }
}
