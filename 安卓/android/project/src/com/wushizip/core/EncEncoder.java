package com.wushizip.core;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.*;
import sse.org.bouncycastle.crypto.Digest;
import sse.org.bouncycastle.crypto.digests.*;
import sse.org.bouncycastle.crypto.engines.AESEngine;
import sse.org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import sse.org.bouncycastle.crypto.modes.SICBlockCipher;
import sse.org.bouncycastle.crypto.params.*;

/** SSEFE v3: AES-256 CTR, Argon2id and keyed BLAKE2b authentication. */
public final class EncEncoder {
    private static byte[] hkdf(Digest digest,byte[] bytes,String salt,String info,int size){HKDFBytesGenerator generator=new HKDFBytesGenerator(digest);generator.init(new HKDFParameters(bytes,salt.getBytes(StandardCharsets.UTF_8),info.getBytes(StandardCharsets.UTF_8)));byte[] result=new byte[size];generator.generateBytes(result,0,size);return result;}
    private static void check(BooleanSupplier stop)throws IOException{if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");}
    private static void wipe(byte[] bytes){if(bytes!=null)Arrays.fill(bytes,(byte)0);}
    public static void encrypt(File zip,File output,String password,BooleanSupplier stop,Consumer<String> logger)throws Exception{
        if(password==null||password.isEmpty())throw new IOException("ENC 必须设置密码");check(stop);StringBuilder converted=new StringBuilder();
        for(int i=0;i<password.length();i++){int point=password.codePointAt(i);if(point<32||point>126)converted.append(point);else converted.append(password.charAt(i));}
        byte[] bytes=converted.toString().getBytes(StandardCharsets.UTF_8),salt=new byte[32],header={'S','S','E','F','E',3,0,0};new SecureRandom().nextBytes(salt);
        byte[] memory=null,argon=null,key=null,nonce=null,auth=null;boolean created=false,complete=false;
        try{
            memory=hkdf(new SkeinDigest(SkeinDigest.SKEIN_1024,1024),bytes,"memorySalt","memoryInfo",256);
            at.gadermaier.argon2.Argon2 kdf=at.gadermaier.argon2.Argon2Factory.create();kdf.setType(at.gadermaier.argon2.model.Argon2Type.Argon2id);kdf.setIterations(10);kdf.setMemoryInKiB(10240);kdf.setParallelism(4);kdf.setOutputLength(256);
            check(stop);argon=kdf.hashBytes(memory.clone(),salt.clone());check(stop);
            key=hkdf(new SHA3Digest(512),argon,"encKeySalt","encKeyInfo",32);nonce=hkdf(new SHA3Digest(512),argon,"nonceSalt","nonceInfo",16);auth=hkdf(new SHA3Digest(512),argon,"authKeySalt","authKeyInfo",64);
            SICBlockCipher cipher=new SICBlockCipher(new AESEngine());cipher.init(true,new ParametersWithIV(new KeyParameter(key),nonce));
            Blake2bDigest mac=new Blake2bDigest(auth,32,null,null);mac.update(nonce,0,nonce.length);mac.update(header,0,header.length);mac.update(salt,0,salt.length);
            byte[] code=new byte[32];SecureRandom random=new SecureRandom();String alphabet="abcdefghijklmnopqrstuvwxyz0123456789";for(int i=0;i<code.length;i++)code[i]=(byte)alphabet.charAt(random.nextInt(alphabet.length()));
            OutputStream opened=Files.newOutputStream(output.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);created=true;
            try(InputStream input=new BufferedInputStream(new FileInputStream(zip));OutputStream out=new BufferedOutputStream(opened)){
                out.write(header);out.write(salt);cipher.processBytes(code,0,code.length,code,0);mac.update(code,0,code.length);out.write(code);wipe(code);
                byte[] buffer=new byte[131072];int count;long done=0,last=0;while((count=input.read(buffer))!=-1){check(stop);cipher.processBytes(buffer,0,count,buffer,0);mac.update(buffer,0,count);out.write(buffer,0,count);done+=count;if(logger!=null&&done-last>=1024*1024){last=done;logger.accept("ENC 加密（"+(int)(done*100.0/Math.max(1,zip.length()))+"%）");}}
                check(stop);byte[] tag=new byte[32];mac.doFinal(tag,0);out.write(tag);wipe(tag);wipe(buffer);
            }complete=true;if(logger!=null)logger.accept("ENC 加密（100%）");
        }finally{wipe(bytes);wipe(memory);wipe(argon);wipe(key);wipe(nonce);wipe(auth);if(created&&!complete)Files.deleteIfExists(output.toPath());}
    }
}
