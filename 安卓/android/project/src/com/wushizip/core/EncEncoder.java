package com.wushizip.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.*;
import sse.org.bouncycastle.crypto.BlockCipher;
import sse.org.bouncycastle.crypto.Digest;
import sse.org.bouncycastle.crypto.digests.*;
import sse.org.bouncycastle.crypto.engines.*;
import sse.org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import sse.org.bouncycastle.crypto.modes.SICBlockCipher;
import sse.org.bouncycastle.crypto.params.*;

/** Paranoia/SSE v3 and v4 file encryption. */
public final class EncEncoder {
    private static final int[] KEY_SIZES = {32,32,32,32,32,32,56,128,64,256};
    private static final int[] NONCE_SIZES = {16,16,16,8,16,8,8,128,32,192};
    private EncEncoder() {}
    private static byte[] hkdf(Digest digest,byte[] bytes,String salt,String info,int size){HKDFBytesGenerator generator=new HKDFBytesGenerator(digest);generator.init(new HKDFParameters(bytes,salt.getBytes(StandardCharsets.UTF_8),info.getBytes(StandardCharsets.UTF_8)));byte[] result=new byte[size];generator.generateBytes(result,0,size);return result;}
    private static void check(BooleanSupplier stop)throws IOException{if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");}
    private static void wipe(byte[] bytes){if(bytes!=null)Arrays.fill(bytes,(byte)0);}
    private static BlockCipher cipher(int code)throws IOException{
        switch(code){case 0:return new AESEngine();case 1:return new RC6Engine();case 2:return new SerpentEngineBC();case 3:case 6:return new BlowfishEngine();case 4:return new TwofishEngine();case 5:return new GOST28147Engine();case 7:return new ThreefishEngine(1024);case 8:return new Shacal2Engine();default:throw new IOException("不支持的 ENC 加密算法");}
    }
    private static SICBlockCipher[] streams(byte[] key,byte[] nonce,int code)throws IOException{
        if(code!=9){SICBlockCipher stream=new SICBlockCipher(cipher(code));stream.init(true,new ParametersWithIV(new KeyParameter(key),nonce));return new SICBlockCipher[]{stream};}
        int[] algorithms={7,2,0,8},keySizes={128,32,32,64},nonceSizes={128,16,16,32};SICBlockCipher[] result=new SICBlockCipher[4];int keyOffset=0,nonceOffset=0;
        for(int i=0;i<4;i++){byte[] partKey=Arrays.copyOfRange(key,keyOffset,keyOffset+keySizes[i]),partNonce=Arrays.copyOfRange(nonce,nonceOffset,nonceOffset+nonceSizes[i]);SICBlockCipher stream=new SICBlockCipher(cipher(algorithms[i]));stream.init(true,new ParametersWithIV(new KeyParameter(partKey),partNonce));result[3-i]=stream;wipe(partKey);wipe(partNonce);keyOffset+=keySizes[i];nonceOffset+=nonceSizes[i];}
        return result;
    }
    private static void transform(SICBlockCipher[] streams,byte[] bytes,int count){for(SICBlockCipher stream:streams)stream.processBytes(bytes,0,count,bytes,0);}

    public static void encrypt(File zip,File output,String password,BooleanSupplier stop,Consumer<String> logger)throws Exception{encrypt(zip,output,password,3,0,stop,logger);}
    public static void encrypt(File zip,File output,String password,int version,int algorithm,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        if(password==null||password.isEmpty())throw new IOException("ENC 必须设置密码");
        if((version!=3&&version!=4)||algorithm<0||algorithm>=KEY_SIZES.length)throw new IOException("ENC 版本或算法无效");
        check(stop);StringBuilder converted=new StringBuilder();for(int i=0;i<password.length();i++){int point=password.codePointAt(i);if(point<32||point>126)converted.append(point);else converted.append(password.charAt(i));}
        byte[] bytes=converted.toString().getBytes(StandardCharsets.UTF_8),salt=new byte[32],header={'S','S','E','F','E',(byte)version,(byte)algorithm,0};new SecureRandom().nextBytes(salt);
        byte[] memory=null,argon=null,key=null,nonce=null,auth=null;boolean created=false,complete=false;
        try{
            memory=hkdf(new SkeinDigest(SkeinDigest.SKEIN_1024,1024),bytes,"memorySalt","memoryInfo",256);
            at.gadermaier.argon2.Argon2 kdf=at.gadermaier.argon2.Argon2Factory.create();kdf.setType(at.gadermaier.argon2.model.Argon2Type.Argon2id);kdf.setIterations(10);kdf.setMemoryInKiB(10240);kdf.setParallelism(4);kdf.setOutputLength(256);
            check(stop);argon=kdf.hashBytes(memory.clone(),salt.clone());check(stop);
            key=hkdf(new SHA3Digest(512),argon,"encKeySalt","encKeyInfo",KEY_SIZES[algorithm]);nonce=hkdf(new SHA3Digest(512),argon,"nonceSalt","nonceInfo",NONCE_SIZES[algorithm]);auth=hkdf(new SHA3Digest(512),argon,"authKeySalt","authKeyInfo",version==3?64:32);
            SICBlockCipher[] cipher=streams(key,nonce,algorithm);Digest mac;
            if(version==4){Blake3Digest digest=new Blake3Digest();digest.init(Blake3Parameters.key(auth));mac=digest;}else mac=new Blake2bDigest(auth,32,null,null);
            mac.update(nonce,0,nonce.length);mac.update(header,0,header.length);mac.update(salt,0,salt.length);
            byte[] code=new byte[32];SecureRandom random=new SecureRandom();String alphabet="abcdefghijklmnopqrstuvwxyz0123456789";for(int i=0;i<code.length;i++)code[i]=(byte)alphabet.charAt(random.nextInt(alphabet.length()));
            OutputStream opened=Files.newOutputStream(output.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);created=true;
            try(InputStream input=new BufferedInputStream(new FileInputStream(zip));OutputStream out=new BufferedOutputStream(opened)){
                out.write(header);out.write(salt);transform(cipher,code,code.length);mac.update(code,0,code.length);out.write(code);wipe(code);
                byte[] buffer=new byte[131072];int count;long done=0,last=0;while((count=input.read(buffer))!=-1){check(stop);transform(cipher,buffer,count);mac.update(buffer,0,count);out.write(buffer,0,count);done+=count;if(logger!=null&&done-last>=1024*1024){last=done;logger.accept("ENC 加密（"+(int)(done*100.0/Math.max(1,zip.length()))+"%）");}}
                check(stop);byte[] tag=new byte[32];mac.doFinal(tag,0);out.write(tag);wipe(tag);wipe(buffer);
            }
            complete=true;if(logger!=null)logger.accept("ENC 加密（100%）");
        }finally{wipe(bytes);wipe(memory);wipe(argon);wipe(key);wipe(nonce);wipe(auth);if(created&&!complete)Files.deleteIfExists(output.toPath());}
    }
}
