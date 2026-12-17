package com.wushizip.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import sse.org.bouncycastle.crypto.*;
import sse.org.bouncycastle.crypto.digests.*;
import sse.org.bouncycastle.crypto.engines.*;
import sse.org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import sse.org.bouncycastle.crypto.generators.SCrypt;
import sse.org.bouncycastle.crypto.modes.CBCBlockCipher;
import sse.org.bouncycastle.crypto.modes.SICBlockCipher;
import sse.org.bouncycastle.crypto.paddings.ISO10126d2Padding;
import sse.org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher;
import sse.org.bouncycastle.crypto.params.*;

/**
 * File-only SSE/Paranoia v2/v3/v4 adapter. Format and crypto implementations
 * originate from Paranoia Works' GPL-3.0 Android F-version source (1fed856).
 * No Android UI, AWT, native crypto library, or license-unlock logic is used.
 */
public final class EncAdapter {
    private static final long MAX_OUTPUT = 50L * 1024 * 1024 * 1024;
    private static final int[] KEY_SIZES = {32,32,32,32,32,32,56,128,64,256};
    private static final int[] NONCE_SIZES = {16,16,16,8,16,8,8,128,32,192};
    public interface ZipExtractor { void extract(File zip,File output,BooleanSupplier cancelled) throws Exception; }
    private static volatile ZipExtractor zipExtractor;
    /** Optional Android native-7z extraction, useful for the newest Zstd-compressed ENC payloads. */
    public static void setZipExtractor(ZipExtractor extractor) { zipExtractor=extractor; }
    private EncAdapter() {}

    public static void decrypt(File input, File output, String password, BooleanSupplier cancelled) throws Exception {
        Objects.requireNonNull(password, "password");
        BooleanSupplier stop = cancelled == null ? () -> false : cancelled;
        check(stop);
        if (!input.isFile() || input.length() < 72) throw new IOException("ENC 文件不完整。");
        if (!output.isDirectory() && !output.mkdirs()) throw new IOException("无法创建 ENC 输出目录。");
        byte[] header, salt;
        try (InputStream in = new FileInputStream(input)) { header = read(in,8); salt = read(in,32); }
        int version = header[5] & 255, algorithm = header[6] & 255;
        if (!new String(header,0,5,StandardCharsets.US_ASCII).equals("SSEFE") || version < 2 || version > 4)
            throw new IOException("仅支持 Paranoia/SSE ENC 格式 v2、v3、v4。");
        if (algorithm >= KEY_SIZES.length || version == 2 && algorithm == 9)
            throw new IOException("此 ENC 加密算法不受支持。");
        File stage = new File(output, ".wushizip-enc-" + UUID.randomUUID());
        if (!stage.mkdir()) throw new IOException("无法创建 ENC 临时目录。");
        byte[] passwordBytes = passwordCodePoints(password).getBytes(StandardCharsets.UTF_8);
        byte[][] keys = null;
        try {
            File zip = new File(stage, "payload.zip");
            if (version == 2) {
                SkeinDigest digest = new SkeinDigest(SkeinDigest.SKEIN_1024,1024);
                byte[] hash = digest(digest,passwordBytes,128);
                try {
                    byte[] derived = SCrypt.generate(hash,salt,2048,8,10,KEY_SIZES[algorithm]+NONCE_SIZES[algorithm]);
                    try { keys = new byte[][] {Arrays.copyOfRange(derived,0,KEY_SIZES[algorithm]),Arrays.copyOfRange(derived,KEY_SIZES[algorithm],derived.length)}; }
                    finally { wipe(derived); }
                } finally { wipe(hash); }
                decryptV2(input,zip,keys,algorithm,stop);
            } else {
                byte[] memory = hkdf(new SkeinDigest(SkeinDigest.SKEIN_1024,1024),passwordBytes,"memorySalt","memoryInfo",256);
                byte[] argon = null;
                try {
                    int tm = header[7] & 15, mm = (header[7] >>> 4) & 15;
                    long iterations = 10L << tm, kib = 10240L << mm;
                    if (kib * 1024 > Runtime.getRuntime().maxMemory() / 2 || kib > Integer.MAX_VALUE || iterations > Integer.MAX_VALUE)
                        throw new IOException("ENC 的密钥派生内存参数超过当前设备能力。");
                    at.gadermaier.argon2.Argon2 kdf = at.gadermaier.argon2.Argon2Factory.create();
                    kdf.setType(at.gadermaier.argon2.model.Argon2Type.Argon2id); kdf.setIterations((int)iterations);
                    kdf.setMemoryInKiB((int)kib); kdf.setParallelism(4); kdf.setOutputLength(256);
                    // The vendored Argon2 implementation clears its input arrays.
                    // Preserve the file salt for the authenticated header.
                    check(stop); argon = kdf.hashBytes(memory.clone(),salt.clone()); check(stop);
                    keys = new byte[][] {hkdf(new SHA3Digest(512),argon,"encKeySalt","encKeyInfo",KEY_SIZES[algorithm]),
                        hkdf(new SHA3Digest(512),argon,"nonceSalt","nonceInfo",NONCE_SIZES[algorithm]),
                        hkdf(new SHA3Digest(512),argon,"authKeySalt","authKeyInfo",version == 3 ? 64 : 32)};
                } finally { wipe(memory); wipe(argon); }
                decryptV3Plus(input,zip,header,salt,keys,algorithm,version,stop);
            }
            check(stop);
            File extracted = new File(stage,"files"); if (!extracted.mkdir()) throw new IOException("无法创建解密文件目录。");
            ZipExtractor configured=zipExtractor;
            if(configured==null)extractZip(zip,extracted,stop);else configured.extract(zip,extracted,stop);
            check(stop); merge(extracted,output,stop);
        } finally {
            wipe(passwordBytes); wipe(salt);
            if (keys != null) for (byte[] key : keys) wipe(key);
            remove(stage);
        }
    }

    // Official conversion iterates UTF-16 positions (including the second surrogate position).
    private static String passwordCodePoints(String text) {
        StringBuilder converted = new StringBuilder();
        for (int i=0;i<text.length();i++) { int point = text.codePointAt(i); if (point < 32 || point > 126) converted.append(point); else converted.append(text.charAt(i)); }
        return converted.toString();
    }
    private static byte[] digest(Digest digest,byte[] input,int size) { byte[] result=new byte[size];digest.update(input,0,input.length);digest.doFinal(result,0);return result; }
    private static byte[] hkdf(Digest digest,byte[] input,String salt,String info,int size) {
        HKDFBytesGenerator generator=new HKDFBytesGenerator(digest);
        generator.init(new HKDFParameters(input,salt.getBytes(StandardCharsets.UTF_8),info.getBytes(StandardCharsets.UTF_8)));
        byte[] result=new byte[size];generator.generateBytes(result,0,size);return result;
    }
    private static BlockCipher cipher(int code) throws IOException {
        switch(code) {
            case 0:return new AESEngine();case 1:return new RC6Engine();case 2:return new SerpentEngineBC();
            case 3:case 6:return new BlowfishEngine();case 4:return new TwofishEngine();case 5:return new GOST28147Engine();
            case 7:return new ThreefishEngine(1024);case 8:return new Shacal2Engine();default:throw new IOException("不支持的 ENC 加密算法。");
        }
    }
    private static SICBlockCipher[] ctr(byte[] key,byte[] nonce,int code) throws IOException {
        if(code != 9) { SICBlockCipher stream=new SICBlockCipher(cipher(code));stream.init(false,new ParametersWithIV(new KeyParameter(key),nonce));return new SICBlockCipher[]{stream}; }
        int[] algorithms={7,2,0,8},keySizes={128,32,32,64},nonceSizes={128,16,16,32};
        SICBlockCipher[] streams=new SICBlockCipher[4]; int keyOffset=0,nonceOffset=0;
        for(int i=0;i<4;i++) {
            byte[] partKey=Arrays.copyOfRange(key,keyOffset,keyOffset+keySizes[i]),partNonce=Arrays.copyOfRange(nonce,nonceOffset,nonceOffset+nonceSizes[i]);
            SICBlockCipher stream=new SICBlockCipher(cipher(algorithms[i]));stream.init(false,new ParametersWithIV(new KeyParameter(partKey),partNonce));streams[3-i]=stream;
            wipe(partKey);wipe(partNonce);keyOffset+=keySizes[i];nonceOffset+=nonceSizes[i];
        }
        return streams;
    }
    private static void transform(SICBlockCipher[] streams,byte[] bytes,int count) { for(SICBlockCipher stream:streams)stream.processBytes(bytes,0,count,bytes,0); }
    private static void passwordCheck(byte[] code) throws IOException {
        for(byte b:code)if(!((b>='a'&&b<='z')||(b>='0'&&b<='9')))throw new IOException("ENC 密码不正确或文件已损坏。");
    }
    private static void decryptV3Plus(File input,File zip,byte[] header,byte[] salt,byte[][] keys,int algorithm,int version,BooleanSupplier stop) throws Exception {
        long remaining=input.length()-40-32;
        if(remaining<32)throw new IOException("ENC 密文不完整。");
        Digest mac;
        if(version==4){Blake3Digest digest=new Blake3Digest();digest.init(Blake3Parameters.key(keys[2]));mac=digest;}
        else mac=new Blake2bDigest(keys[2],32,null,null);
        mac.update(keys[1],0,keys[1].length);mac.update(header,0,header.length);mac.update(salt,0,salt.length);
        SICBlockCipher[] streams=ctr(keys[0],keys[1],algorithm);
        try(InputStream in=new BufferedInputStream(new FileInputStream(input));OutputStream out=new BufferedOutputStream(new FileOutputStream(zip))) {
            read(in,40);byte[] code=read(in,32);mac.update(code,0,32);transform(streams,code,32);passwordCheck(code);wipe(code);remaining-=32;
            byte[] buffer=new byte[131072];
            while(remaining>0){check(stop);int count=(int)Math.min(buffer.length,remaining);readFully(in,buffer,count);mac.update(buffer,0,count);transform(streams,buffer,count);out.write(buffer,0,count);remaining-=count;}
            byte[] actual=new byte[32];mac.doFinal(actual,0);byte[] expected=read(in,32);
            if(!MessageDigest.isEqual(expected,actual))throw new IOException("ENC 完整性校验失败。");
            wipe(buffer);wipe(expected);wipe(actual);
        }
    }
    private static void decryptV2(File input,File zip,byte[][] keys,int algorithm,BooleanSupplier stop) throws Exception {
        File raw=new File(zip.getParentFile(),"v2.raw");
        BufferedBlockCipher cipher=new PaddedBufferedBlockCipher(new CBCBlockCipher(cipher(algorithm)),new ISO10126d2Padding());
        cipher.init(false,new ParametersWithIV(new KeyParameter(keys[0]),keys[1]));
        try {
            try(InputStream in=new BufferedInputStream(new FileInputStream(input));OutputStream out=new BufferedOutputStream(new FileOutputStream(raw))) {
                read(in,40);byte[] buffer=new byte[131072],decoded=new byte[cipher.getOutputSize(buffer.length)];int count;
                while((count=in.read(buffer))!=-1){check(stop);int produced=cipher.processBytes(buffer,0,count,decoded,0);out.write(decoded,0,produced);}
                int produced=cipher.doFinal(decoded,0);out.write(decoded,0,produced);wipe(buffer);wipe(decoded);
            }
            if(raw.length()<64)throw new IOException("ENC 文件不完整。");
            try(RandomAccessFile in=new RandomAccessFile(raw,"r")) {
                byte[] first=new byte[32],last=new byte[32];in.readFully(first);passwordCheck(first);in.seek(raw.length()-32);in.readFully(last);
                if(!MessageDigest.isEqual(first,last))throw new IOException("ENC 尾部校验失败。");
                in.seek(32);long remaining=raw.length()-64;
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(zip))) {byte[] buffer=new byte[131072];while(remaining>0){check(stop);int count=(int)Math.min(buffer.length,remaining);in.readFully(buffer,0,count);out.write(buffer,0,count);remaining-=count;}}
                wipe(first);wipe(last);
            }
        } catch(InvalidCipherTextException error) {throw new IOException("ENC 密码不正确或文件已损坏。",error);}
        finally {if(raw.exists()&&!raw.delete())raw.deleteOnExit();}
    }

    private static void extractZip(File zip,File output,BooleanSupplier stop) throws Exception {
        String root=output.getCanonicalPath()+File.separator;long total=0;int entries=0;
        try(ZipArchiveInputStream in=new ZipArchiveInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipArchiveEntry entry=in.getNextZipEntry();
            while(entry!=null) {
                check(stop);if(++entries>100000)throw new IOException("ENC 条目数量过多。");
                String name=entry.getName().replace('\\','/');
                if(name.length()==0||name.startsWith("/")||name.indexOf(':')>=0||name.indexOf('\0')>=0||Arrays.asList(name.split("/")).contains("..")||(entry.getUnixMode()&0170000)==0120000)throw new IOException("ENC 包含不安全文件路径。");
                File target=new File(output,name);if(!target.getCanonicalPath().startsWith(root))throw new IOException("ENC 路径超出输出目录。");
                if(entry.isDirectory()){if(!target.isDirectory()&&!target.mkdirs())throw new IOException("无法创建 ENC 文件夹。");entry=in.getNextZipEntry();continue;}
                File parent=target.getParentFile();if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("无法创建 ENC 输出目录。");
                target=unique(target);CRC32 crc=new CRC32();long size=0;
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(target))){byte[] buffer=new byte[131072];int count;while((count=in.read(buffer))!=-1){check(stop);size+=count;total+=count;if(total>MAX_OUTPUT)throw new IOException("ENC 解密内容超过50GB。");crc.update(buffer,0,count);out.write(buffer,0,count);}}
                ZipArchiveEntry finished=entry;entry=in.getNextZipEntry();
                if(finished.getSize()>=0&&finished.getSize()!=size||finished.getCrc()>=0&&finished.getCrc()!=crc.getValue())throw new IOException("ENC 文件 CRC 或大小校验失败。");
            }
        }
        if(entries==0)throw new IOException("ENC 未包含可读取文件。");
    }
    private static File unique(File file) {
        if(!file.exists())return file;String name=file.getName();int dot=name.lastIndexOf('.');String stem=dot>0?name.substring(0,dot):name,ext=dot>0?name.substring(dot):"";int index=2;File result;
        do{result=new File(file.getParentFile(),stem+" ("+index+++")"+ext);}while(result.exists());return result;
    }
    private static void merge(File source,File output,BooleanSupplier stop) throws IOException {
        File[] files=source.listFiles();if(files==null)throw new IOException("无法读取 ENC 结果。");
        for(File file:files){check(stop);File target=new File(output,file.getName());if(file.isDirectory()){if(target.exists()&&!target.isDirectory())target=unique(target);if(!target.isDirectory()&&!target.mkdirs())throw new IOException("无法创建 ENC 结果目录。");merge(file,target,stop);}else{target=unique(target);if(!file.renameTo(target))throw new IOException("无法保存 ENC 解密结果。");}}
    }
    private static void check(BooleanSupplier stop) throws InterruptedIOException {if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消。");}
    private static byte[] read(InputStream in,int count) throws IOException {byte[] result=new byte[count];readFully(in,result,count);return result;}
    private static void readFully(InputStream in,byte[] bytes,int count) throws IOException {int done=0;while(done<count){int read=in.read(bytes,done,count-done);if(read<0)throw new EOFException("ENC 文件不完整。");done+=read;}}
    private static void wipe(byte[] bytes){if(bytes!=null)Arrays.fill(bytes,(byte)0);}
    private static void remove(File file){if(file.isDirectory()){File[] files=file.listFiles();if(files!=null)for(File child:files)remove(child);}if(file.exists()&&!file.delete())file.deleteOnExit();}
}
