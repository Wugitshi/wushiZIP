package com.wushizip.core;
import java.io.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

public final class ZipPasswordProbe {
    public static final class Candidate{public final String password;public final Charset encoding;Candidate(String p,Charset e){password=p;encoding=e;}}
    private static final class ByteArrayKey {
        private final byte[] bytes;
        private final int hash;
        // The hash selects a bucket; equals still compares the complete byte sequence.
        ByteArrayKey(byte[] value){bytes=value;hash=Arrays.hashCode(value);}
        @Override public int hashCode(){return hash;}
        @Override public boolean equals(Object other){return other instanceof ByteArrayKey&&Arrays.equals(bytes,((ByteArrayKey)other).bytes);}
        void clear(){Arrays.fill(bytes,(byte)0);}
    }
    private byte[] salt=new byte[0],verifier=new byte[0],header=new byte[0];private int keySize,checkByte;
    public boolean encrypted(){return keySize!=0||header.length!=0;}
    private static long le(byte[] b,int at,int count)throws IOException{if(at>b.length-count)throw new IOException("ZIP 记录不完整");long value=0;for(int i=0;i<count;i++)value|=(long)(b[at+i]&255)<<(8*i);if(value<0)throw new IOException("ZIP64 超限");return value;}
    private static byte[] read(RandomAccessFile file,int count)throws IOException{byte[] b=new byte[count];file.readFully(b);return b;}
    private static void check(BooleanSupplier stop)throws IOException{if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");}
    public static ZipPasswordProbe open(File file,BooleanSupplier stop)throws IOException{
        ZipDirectory directory=ZipDirectory.inspect(file,stop);if(directory==null)return null;ZipPasswordProbe crypto=null;
        try(RandomAccessFile in=new RandomAccessFile(file,"r")){in.seek(directory.centralStart);for(long i=0;i<directory.count;i++){check(stop);byte[] b=read(in,46);int flags=(int)le(b,8,2),method=(int)le(b,10,2);long packed=le(b,20,4),offset=le(b,42,4);in.skipBytes((int)le(b,28,2));byte[] extra=read(in,(int)le(b,30,2));in.skipBytes((int)le(b,32,2));long next=in.getFilePointer();int strength=0;
            for(int at=0;at+4<=extra.length;){int id=(int)le(extra,at,2),length=(int)le(extra,at+2,2),p=at+4;if(p+length>extra.length)throw new IOException("ZIP 扩展记录越界");if(id==0x9901&&length>=7)strength=extra[p+4];if(id==1){if(le(b,24,4)==0xffffffffL)p+=8;if(packed==0xffffffffL){packed=le(extra,p,8);p+=8;}if(offset==0xffffffffL)offset=le(extra,p,8);}at+=4+length;}
            if((flags&1)!=0){if((flags&0x40)!=0)return null;in.seek(directory.prefix+offset);byte[] local=read(in,30);if(le(local,0,4)!=0x04034b50L)throw new IOException("ZIP 本地记录无效");in.skipBytes((int)(le(local,26,2)+le(local,28,2)));ZipPasswordProbe probe=new ZipPasswordProbe();
                if(method==99){if(strength<1||strength>3)return null;probe.keySize=strength==1?16:strength==2?24:32;if(packed<probe.keySize/2+12)throw new IOException("ZIP AES 内容不完整");probe.salt=read(in,probe.keySize/2);probe.verifier=read(in,2);return probe;}
                if(packed<12)throw new IOException("ZIP 加密头不完整");probe.header=read(in,12);probe.checkByte=(int)((flags&8)!=0?le(b,12,2)>>>8:le(b,16,4)>>>24);if(crypto==null)crypto=probe;
            }in.seek(next);
        }}return crypto==null?new ZipPasswordProbe():crypto;
    }
    private static int crc(int crc,int value){crc^=value;for(int bit=0;bit<8;bit++)crc=(crc>>>1)^((crc&1)==0?0:0xedb88320);return crc;}
    public boolean matches(byte[] password,BooleanSupplier stop)throws Exception{
        check(stop);if(!encrypted())return true;if(keySize>0){int offset=2*keySize;byte[] seed=Arrays.copyOf(salt,salt.length+4);seed[seed.length-1]=(byte)(offset/20+1);Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(password.length==0?new byte[]{0}:password,"HmacSHA1"));byte[] u=mac.doFinal(seed),sum=u.clone(),next=new byte[20];
            try{for(int round=1;round<1000;round++){if((round&127)==0)check(stop);mac.update(u);mac.doFinal(next,0);for(int i=0;i<20;i++)sum[i]^=next[i];byte[] swap=u;u=next;next=swap;}return MessageDigest.isEqual(verifier,Arrays.copyOfRange(sum,offset%20,offset%20+2));}finally{Arrays.fill(u,(byte)0);Arrays.fill(sum,(byte)0);Arrays.fill(next,(byte)0);}}
        int a=0x12345678,b=0x23456789,c=0x34567890;for(byte value:password){a=crc(a,value&255);b=(b+(a&255))*134775813+1;c=crc(c,b>>>24);}int last=0;for(byte value:header){int temp=(c&65535)|2;last=(value&255)^((temp*(temp^1)>>>8)&255);a=crc(a,last);b=(b+(a&255))*134775813+1;c=crc(c,b>>>24);}return last==checkByte;
    }
    public interface VerifiedCandidate { boolean extract(Candidate candidate)throws Exception; }
    /** Try small batches and stop only after a candidate passes full extraction. */
    public static boolean find(ZipPasswordProbe probe,List<String> passwords,Function<String,List<Charset>> encodings,BooleanSupplier stop,Consumer<String> logger,VerifiedCandidate verified)throws Exception{
        if(!probe.encrypted())return verified.extract(new Candidate("",StandardCharsets.UTF_8));
        int workers=Math.max(1,Math.min(4,Runtime.getRuntime().availableProcessors()));
        ExecutorService pool=Executors.newFixedThreadPool(workers);Set<ByteArrayKey> seen=new HashSet<>();int checked=0;
        List<Candidate> batch=new ArrayList<>();List<byte[]> secrets=new ArrayList<>();
        try{
            for(String password:passwords)for(Charset encoding:encodings.apply(password)){
                check(stop);byte[] value;try{value=ZipDecoder.passwordBytes(password,encoding);}catch(IOException ignored){continue;}
                ByteArrayKey key=new ByteArrayKey(value.clone());if(!seen.add(key)){key.clear();Arrays.fill(value,(byte)0);continue;}
                batch.add(new Candidate(password,encoding));secrets.add(value);
                if(batch.size()>=workers*2){if(checkBatch(probe,batch,secrets,pool,stop,verified))return true;checked+=batch.size();if(logger!=null)logger.accept("密码预检："+checked+" 个候选");batch.clear();secrets.clear();}
            }
            return !batch.isEmpty()&&checkBatch(probe,batch,secrets,pool,stop,verified);
        }finally{pool.shutdownNow();try{pool.awaitTermination(5,TimeUnit.SECONDS);}finally{for(byte[] secret:secrets)Arrays.fill(secret,(byte)0);for(ByteArrayKey key:seen)key.clear();}}
    }
    private static boolean checkBatch(ZipPasswordProbe probe,List<Candidate> batch,List<byte[]> secrets,ExecutorService pool,BooleanSupplier stop,VerifiedCandidate verified)throws Exception{
        List<Future<Boolean>> tasks=new ArrayList<>();for(byte[] value:secrets)tasks.add(pool.submit(()->probe.matches(value,stop)));
        try{for(int i=0;i<tasks.size();i++){check(stop);if(tasks.get(i).get()&&verified.extract(batch.get(i)))return true;}return false;}
        finally{for(Future<Boolean> task:tasks)if(!task.isDone())task.cancel(true);for(Future<Boolean> task:tasks)try{task.get();}catch(Exception ignored){}for(byte[] value:secrets)Arrays.fill(value,(byte)0);}
    }
    public static List<Candidate> filter(ZipPasswordProbe probe,List<String> passwords,Function<String,List<Charset>> encodings,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        List<Candidate> result=new ArrayList<>();find(probe,passwords,encodings,stop,logger,candidate->{result.add(candidate);return false;});return result;
    }
}
