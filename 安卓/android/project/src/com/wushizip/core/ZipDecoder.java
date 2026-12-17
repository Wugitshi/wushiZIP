package com.wushizip.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.apache.commons.compress.compressors.deflate64.Deflate64CompressorInputStream;

/** ZIP decoding with explicit password bytes. No Android API or native dependency. */
public final class ZipDecoder {
    private static final long SIZE_LIMIT = 50L * 1024L * 1024L * 1024L;
    private static final int ENTRY_LIMIT = 100000;
    private static final long CENTRAL_LIMIT = 32L * 1024L * 1024L;
    private static final long NAME_LIMIT = 8L * 1024L * 1024L;
    private static final int BUFFER_SIZE = 64 * 1024;

    private ZipDecoder() { }
    public static final class PasswordException extends IOException {
        PasswordException(String message) { super(message); }
    }
    private static final class Progress {
        private final Consumer<String> logger;
        private final long total;
        long completed, lastReport;
        String phase;
        Progress(Consumer<String> logger,long total){this.logger=logger;this.total=total;}
        void report(long done,boolean force){
            if(logger==null)return;long now=System.nanoTime();if(!force&&now-lastReport<200000000L)return;lastReport=now;
            int percent=total==0?100:(int)Math.max(0,Math.min(100,(completed+done)*100.0/total));logger.accept(phase+"（"+percent+"%）");
        }
    }

    /** Returns false only when the input is not recognized as ZIP. */
    public static boolean extract(File input, File output, String password, Charset encoding,
                                  BooleanSupplier cancelled) throws Exception {
        return extract(input,output,password,encoding,cancelled,null);
    }
    public static boolean extract(File input, File output, String password, Charset encoding,
                                  BooleanSupplier cancelled, Consumer<String> logger) throws Exception {
        checkCancelled(cancelled);
        if (input == null || !input.isFile()) throw new IOException("输入文件不存在。");
        if (output == null) throw new IOException("未指定输出目录。");
        if (encoding == null) encoding = StandardCharsets.UTF_8;
        List<Entry> entries = readDirectory(input, cancelled);
        if (entries == null) return false;

        if (Files.isSymbolicLink(output.toPath())) throw new IOException("输出目录包含文件系统链接。");
        File root = output.getCanonicalFile();
        long total = 0, largestCompressed = 0, totalWork = 0;
        for (Entry entry : entries) {
            checkCancelled(cancelled);
            entry.target = safeTarget(root, entry.name, entry.directory);
            if (entry.size < 0 || entry.compressedSize < 0) throw new IOException("ZIP 大小记录无效。");
            total = add(total, entry.size);
            totalWork=add(totalWork,entry.encrypted()?entry.compressedSize:0);
            if(!entry.encrypted()||entry.actualMethod!=0)totalWork=add(totalWork,entry.size);
            if (total > SIZE_LIMIT) throw new IOException("单层解压大小超过 50 GB。");
            if (entry.directory && entry.size != 0) throw new IOException("ZIP 目录条目包含异常数据。");
            if ((entry.flags & 0x40) != 0) throw new IOException("当前版本不支持 PKWARE Strong Encryption。");
            if (entry.method == 99 && (entry.strength < 1 || entry.strength > 3
                    || entry.aesVersion < 1 || entry.aesVersion > 2 || (entry.flags & 1) == 0))
                throw new IOException("ZIP AES 参数无效。");
            if (entry.method == 99 && entry.compressedSize < (entry.strength == 1 ? 8 : entry.strength == 2 ? 12 : 16) + 12L)
                throw new IOException("ZIP AES 内容不完整。");
            if (entry.method != 99 && entry.encrypted() && entry.compressedSize < 12)
                throw new IOException("ZipCrypto 内容不完整。");
            if (entry.actualMethod != 0 && entry.actualMethod != 8 && entry.actualMethod != 9 && entry.actualMethod != 12)
                throw new IOException("当前 Android ZIP 解码支持存储、Deflate、Deflate64 和 BZip2；不支持此压缩方法（编号 "
                        + entry.actualMethod + "）。");
            if (entry.encrypted() && entry.actualMethod != 0) largestCompressed = Math.max(largestCompressed, entry.compressedSize);
        }
        makeDirectory(root, root);
        long free = root.getUsableSpace();
        long required = add(add(total, largestCompressed), 64L * 1024L * 1024L);
        if (free > 0 && free < required) throw new IOException("输出磁盘空间不足。");

        byte[] passwordBytes = passwordBytes(password == null ? "" : password, encoding);
        Progress progress=new Progress(logger,totalWork);
        try {
            for (Entry entry : entries) {
                checkCancelled(cancelled);
                if (entry.directory && !entry.encrypted() && entry.compressedSize == 0) {
                    if (entry.crc != 0) throw new IOException("ZIP 目录 CRC 记录无效。");
                    makeDirectory(root, entry.target); continue;
                }
                if (!entry.directory) makeDirectory(root, entry.target.getParentFile());
                File target = entry.directory ? entry.target : uniqueFile(entry.target);
                File compressed = null;
                progress.phase=(entry.encrypted()?"解密并校验 ZIP：":"解压并校验 ZIP：")+entry.name;
                progress.report(0,true);
                try {
                    InputStream packed;
                    if (entry.encrypted()) {
                        if(entry.actualMethod==0&&!entry.directory){
                            if(entry.method==99)decryptAes(input,entry,target,passwordBytes,cancelled,true,progress);
                            else decryptZipCrypto(input,entry,target,passwordBytes,cancelled,true,progress);
                            progress.completed+=entry.compressedSize;progress.report(0,true);continue;
                        }
                        compressed = File.createTempFile(".wushizip-packed-", ".tmp", root);
                        if (entry.method == 99) decryptAes(input, entry, compressed, passwordBytes, cancelled,false,progress);
                        else decryptZipCrypto(input, entry, compressed, passwordBytes, cancelled,false,progress);
                        progress.completed+=entry.compressedSize;progress.phase="解压并校验 ZIP："+entry.name;progress.report(0,true);
                        packed = new BufferedInputStream(new FileInputStream(compressed), BUFFER_SIZE);
                    } else {
                        packed = new RangeInputStream(input, entry.dataStart, entry.compressedSize, cancelled);
                    }
                    try (InputStream decoded = decode(packed, entry.actualMethod)) {
                        if (entry.directory) {
                            byte[] buffer = new byte[1024]; int count;
                            while ((count = decoded.read(buffer)) != -1) {
                                checkCancelled(cancelled);
                                if (count > 0) throw new IOException("ZIP 目录条目包含异常数据。");
                            }
                            if ((entry.method != 99 || entry.aesVersion != 2) && entry.crc != 0)
                                throw new IOException("ZIP 目录 CRC 记录无效。");
                        } else copyVerified(decoded, target, entry, cancelled,progress);
                    }
                    progress.completed+=entry.size;progress.report(0,true);
                    if (entry.directory) makeDirectory(root, target);
                } finally {
                    if (compressed != null) Files.deleteIfExists(compressed.toPath());
                }
            }
            return true;
        } finally { Arrays.fill(passwordBytes, (byte) 0); }
    }

    private static InputStream decode(InputStream packed, int method) throws IOException {
        try {
            if (method == 0) return packed;
            if (method == 8) return new StrictInflaterStream(packed);
            if (method == 9) return new Deflate64CompressorInputStream(packed);
            if (method == 12) return new BZip2CompressorInputStream(packed, false);
            throw new IOException("不支持的 ZIP 压缩方法。");
        } catch (IOException error) { try { packed.close(); } catch (IOException ignored) { } throw error; }
    }

    private static final class StrictInflaterStream extends InflaterInputStream {
        StrictInflaterStream(InputStream packed) { super(packed, new Inflater(true), BUFFER_SIZE); }
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, length);
            if (count == -1 && !inf.finished()) throw new IOException("ZIP Deflate 数据不完整。");
            return count;
        }
        public void close() throws IOException { try { super.close(); } finally { inf.end(); } }
    }

    static byte[] passwordBytes(String password, Charset encoding) throws IOException {
        String name = encoding.name().toUpperCase(Locale.ROOT).replace('_', '-');
        // Windows wushiZIP's generic UTF-16/UTF-32 names mean little endian,
        // without a BOM. Explicit big-endian selections remain big endian.
        if ("UTF-16".equals(name)) encoding = Charset.forName("UTF-16LE");
        else if ("UTF-32".equals(name)) encoding = Charset.forName("UTF-32LE");
        try {
            ByteBuffer bytes = encoding.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(password));
            byte[] result = new byte[bytes.remaining()]; bytes.get(result); return result;
        } catch (CharacterCodingException error) {
            throw new IOException("密码包含所选编码不能表示的字符。", error);
        }
    }

    private static void copyVerified(InputStream input, File target, Entry entry,
                                     BooleanSupplier cancelled,Progress progress) throws IOException {
        boolean created = false, complete = false;
        CRC32 crc = new CRC32(); long written = 0;
        try {
            OutputStream opened = Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            created = true;
            try (OutputStream out = new BufferedOutputStream(opened, BUFFER_SIZE)) {
                byte[] buffer = new byte[BUFFER_SIZE]; int count;
                while ((count = input.read(buffer)) != -1) {
                    checkCancelled(cancelled);
                    if (count == 0) continue;
                    if (written > entry.size - count) throw new IOException("ZIP 文件大小超出目录记录。");
                    out.write(buffer, 0, count); crc.update(buffer, 0, count); written += count;
                    progress.report(written,false);
                }
                if (written != entry.size) throw new IOException("ZIP 文件大小校验失败。");
                if ((entry.method != 99 || entry.aesVersion != 2) && crc.getValue() != entry.crc)
                    throw new IOException("ZIP CRC 完整性校验失败。");
            }
            complete = true;
        } finally {
            if (created && !complete) Files.deleteIfExists(target.toPath());
        }
    }

    private static void decryptAes(File input, Entry entry, File output, byte[] password,
                                   BooleanSupplier cancelled,boolean stored,Progress progress) throws Exception {
        int keySize = entry.strength == 1 ? 16 : entry.strength == 2 ? 24 : 32;
        int saltSize = keySize / 2;
        long encryptedSize = entry.compressedSize - saltSize - 12;
        if (encryptedSize < 0) throw new IOException("ZIP AES 内容不完整。");
        if(stored&&encryptedSize!=entry.size)throw new IOException("ZIP 文件大小校验失败。");
        byte[] derived = null, key = null, authKey = null;
        boolean created=false,complete=false;CRC32 crc=new CRC32();
        try (RandomAccessFile source = new RandomAccessFile(input, "r")) {
            source.seek(entry.dataStart);
            byte[] salt = read(source, saltSize), verifier = read(source, 2);
            derived = pbkdf2(password, salt, 1000, 2 * keySize + 2, cancelled);
            if (!MessageDigest.isEqual(verifier, Arrays.copyOfRange(derived, 2 * keySize, 2 * keySize + 2)))
                throw new PasswordException("ZIP 密码或密码编码不正确。");
            key = Arrays.copyOfRange(derived, 0, keySize);
            authKey = Arrays.copyOfRange(derived, keySize, 2 * keySize);
            Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            Mac mac = hmac(authKey);
            byte[] cipher = new byte[BUFFER_SIZE], counters = new byte[BUFFER_SIZE], stream = new byte[BUFFER_SIZE];
            long counter = 1;
            OutputStream opened=stored?Files.newOutputStream(output.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE):new FileOutputStream(output);created=true;
            try (OutputStream destination = new BufferedOutputStream(opened, BUFFER_SIZE)) {
                while (encryptedSize > 0) {
                    checkCancelled(cancelled);
                    int count = (int) Math.min(cipher.length, encryptedSize); source.readFully(cipher, 0, count);
                    mac.update(cipher, 0, count);
                    int aligned = (count + 15) & ~15;
                    for (int at = 0; at < aligned; at += 16) {
                        if (counter > 0xffffffffL) throw new IOException("ZIP AES 计数器超出支持范围。");
                        putLittle32(counters, at, counter++);
                    }
                    int produced = aes.doFinal(counters, 0, aligned, stream, 0);
                    if (produced != aligned) throw new IOException("ZIP AES 密钥流长度异常。");
                    for (int at = 0; at < count; at++) cipher[at] ^= stream[at];
                    if(stored&&entry.aesVersion!=2)crc.update(cipher,0,count);
                    destination.write(cipher, 0, count); encryptedSize -= count;
                    progress.report(entry.compressedSize-encryptedSize,false);
                }
                byte[] expected = read(source, 10), actual = mac.doFinal();
                if (!MessageDigest.isEqual(expected, Arrays.copyOf(actual, 10)))
                    throw new IOException("ZIP AES 完整性校验失败。");
                if(stored&&entry.aesVersion!=2&&crc.getValue()!=entry.crc)throw new IOException("ZIP CRC 完整性校验失败。");
            }
            complete=true;
        } catch (GeneralSecurityException error) {
            throw new IOException("无法初始化 ZIP AES 解密组件。", error);
        } finally {
            if(stored&&created&&!complete)Files.deleteIfExists(output.toPath());
            if (derived != null) Arrays.fill(derived, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
            if (authKey != null) Arrays.fill(authKey, (byte) 0);
        }
    }

    private static byte[] pbkdf2(byte[] password, byte[] salt, int rounds, int size,
                                 BooleanSupplier cancelled) throws Exception {
        Mac mac = hmac(password); byte[] result = new byte[size];
        byte[] seed = Arrays.copyOf(salt, salt.length + 4);
        int written = 0;
        for (int block = 1; written < size; block++) {
            checkCancelled(cancelled);
            int end = salt.length;
            seed[end] = (byte) (block >>> 24); seed[end + 1] = (byte) (block >>> 16);
            seed[end + 2] = (byte) (block >>> 8); seed[end + 3] = (byte) block;
            byte[] u = mac.doFinal(seed), sum = u.clone();
            try {
                for (int round = 1; round < rounds; round++) {
                    if ((round & 63) == 0) checkCancelled(cancelled);
                    byte[] next = mac.doFinal(u); Arrays.fill(u, (byte) 0); u = next;
                    for (int at = 0; at < sum.length; at++) sum[at] ^= u[at];
                }
                int count = Math.min(sum.length, size - written);
                System.arraycopy(sum, 0, result, written, count); written += count;
            } catch (Exception error) {
                Arrays.fill(result, (byte) 0); throw error;
            } finally { Arrays.fill(u, (byte) 0); Arrays.fill(sum, (byte) 0); }
        }
        Arrays.fill(seed, (byte) 0); return result;
    }

    private static Mac hmac(byte[] key) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA1");
        // An empty HMAC key and a one-byte zero key pad to the same all-zero block.
        mac.init(new SecretKeySpec(key.length == 0 ? new byte[] {0} : key, "HmacSHA1")); return mac;
    }

    private static void decryptZipCrypto(File input, Entry entry, File output, byte[] password,
                                         BooleanSupplier cancelled,boolean stored,Progress progress) throws IOException {
        if (entry.compressedSize < 12) throw new IOException("ZipCrypto 内容不完整。");
        if(stored&&entry.compressedSize-12!=entry.size)throw new IOException("ZIP 文件大小校验失败。");
        ZipCrypto keys = new ZipCrypto();
        boolean created=false,complete=false;CRC32 crc=new CRC32();
        try (RandomAccessFile source = new RandomAccessFile(input, "r")) {
            for (byte value : password) keys.update(value & 255);
            source.seek(entry.dataStart); byte[] header = read(source, 12);
            for (int at = 0; at < header.length; at++) header[at] = keys.decrypt(header[at]);
            int expected = (entry.flags & 8) != 0 ? entry.localTime >>> 8 : (int) (entry.crc >>> 24);
            if ((header[11] & 255) != (expected & 255)) throw new PasswordException("ZIP 密码或密码编码不正确。");
            long remaining = entry.compressedSize - 12;
            OutputStream opened=stored?Files.newOutputStream(output.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE):new FileOutputStream(output);created=true;
            try (OutputStream destination = new BufferedOutputStream(opened, BUFFER_SIZE)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                while (remaining > 0) {
                    checkCancelled(cancelled);
                    int count = (int) Math.min(buffer.length, remaining); source.readFully(buffer, 0, count);
                    for (int at = 0; at < count; at++) buffer[at] = keys.decrypt(buffer[at]);
                    if(stored)crc.update(buffer,0,count);
                    destination.write(buffer, 0, count); remaining -= count;
                    progress.report(entry.compressedSize-remaining,false);
                }
                if(stored&&crc.getValue()!=entry.crc)throw new IOException("ZIP CRC 完整性校验失败。");
            }
            complete=true;
        } finally { keys.clear();if(stored&&created&&!complete)Files.deleteIfExists(output.toPath()); }
    }

    private static final class ZipCrypto {
        private int first = 0x12345678, second = 0x23456789, third = 0x34567890;
        private static final int[] CRC_TABLE = table();
        private static int[] table() {
            int[] values = new int[256];
            for (int at = 0; at < 256; at++) {
                int value = at;
                for (int bit = 0; bit < 8; bit++) value = (value >>> 1) ^ ((value & 1) == 0 ? 0 : 0xedb88320);
                values[at] = value;
            }
            return values;
        }
        void update(int value) {
            first = (first >>> 8) ^ CRC_TABLE[(first ^ value) & 255];
            second = (second + (first & 255)) * 134775813 + 1;
            third = (third >>> 8) ^ CRC_TABLE[(third ^ (second >>> 24)) & 255];
        }
        byte decrypt(byte value) {
            int temp = (third & 0xffff) | 2;
            int plain = (value & 255) ^ (((temp * (temp ^ 1)) >>> 8) & 255);
            update(plain); return (byte) plain;
        }
        void clear() { first = second = third = 0; }
    }

    private static final class Entry {
        String name;
        long localOffset, dataStart, boundary, compressedSize, size, crc;
        int flags, method, actualMethod, aesVersion, strength, localTime;
        boolean directory;
        File target;
        boolean encrypted() { return method == 99 || (flags & 1) != 0; }
    }

    private static List<Entry> readDirectory(File input, BooleanSupplier cancelled) throws IOException {
        try (RandomAccessFile source = new RandomAccessFile(input, "r")) {
            ZipDirectory directory=ZipDirectory.inspect(input,cancelled);
            if(directory==null)return null;
            long centralStart=directory.centralStart,centralEnd=directory.centralEnd;
            long prefix=directory.prefix,count=directory.count;
            source.seek(centralStart); List<Entry> entries = new ArrayList<Entry>((int) count); long nameCharacters = 0;
            for (long index = 0; index < count; index++) {
                checkCancelled(cancelled);
                if (source.getFilePointer() > centralEnd - 46) throw new IOException("ZIP 中央目录不完整。");
                byte[] header = read(source, 46);
                if (u32(header, 0) != 0x02014b50L) throw new IOException("ZIP 中央目录记录无效。");
                Entry entry = new Entry();
                entry.flags = u16(header, 8); entry.method = u16(header, 10); entry.actualMethod = entry.method;
                entry.crc = u32(header, 16); entry.compressedSize = u32(header, 20); entry.size = u32(header, 24);
                long relativeLocal = u32(header, 42); int diskStart = u16(header, 34);
                int nameSize = u16(header, 28), extraSize = u16(header, 30), commentSize = u16(header, 32);
                long next = add(source.getFilePointer(), (long) nameSize + extraSize + commentSize);
                if (next > centralEnd) throw new IOException("ZIP 中央目录字段越界。");
                byte[] rawName = read(source, nameSize), extra = read(source, extraSize);
                String unicodeName = null;
                for (int at = 0; at + 4 <= extra.length;) {
                    int tag = u16(extra, at), size = u16(extra, at + 2), start = at + 4;
                    if (start + size > extra.length) throw new IOException("ZIP 扩展字段不完整。");
                    if (tag == 1) {
                        int cursor = start;
                        if (entry.size == 0xffffffffL) { entry.size = extraLong(extra, cursor, start + size); cursor += 8; }
                        if (entry.compressedSize == 0xffffffffL) { entry.compressedSize = extraLong(extra, cursor, start + size); cursor += 8; }
                        if (relativeLocal == 0xffffffffL) { relativeLocal = extraLong(extra, cursor, start + size); cursor += 8; }
                        if (diskStart == 0xffff) {
                            if (cursor + 4 > start + size) throw new IOException("ZIP64 磁盘记录不完整。");
                            diskStart = (int) u32(extra, cursor);
                        }
                    } else if (tag == 0x9901 && size >= 7 && extra[start + 2] == 'A' && extra[start + 3] == 'E') {
                        entry.aesVersion = u16(extra, start); entry.strength = extra[start + 4] & 255;
                        entry.actualMethod = u16(extra, start + 5);
                    } else if (tag == 0x7075 && size >= 5 && extra[start] == 1) {
                        CRC32 nameCrc = new CRC32(); nameCrc.update(rawName);
                        if (nameCrc.getValue() == u32(extra, start + 1))
                            unicodeName = decodeName(Arrays.copyOfRange(extra, start + 5, start + size), StandardCharsets.UTF_8);
                    }
                    at = start + size;
                }
                if (diskStart != 0) throw new IOException("请先合并 ZIP 分卷后解压。");
                entry.localOffset = add(prefix, relativeLocal);
                if (entry.localOffset < prefix || entry.localOffset > centralStart - 30)
                    throw new IOException("ZIP 本地文件记录越界。");
                Charset nameEncoding = (entry.flags & 0x800) != 0 ? StandardCharsets.UTF_8
                        : Charset.isSupported("Cp437") ? Charset.forName("Cp437") : StandardCharsets.ISO_8859_1;
                entry.name = unicodeName != null ? unicodeName : decodeName(rawName, nameEncoding);
                nameCharacters = add(nameCharacters, entry.name.length());
                if (nameCharacters > NAME_LIMIT) throw new IOException("ZIP 文件名目录过大，请分批处理。");
                long attributes = u32(header, 38);
                int unixType = (int) ((attributes >>> 16) & 0xf000);
                if (unixType != 0 && unixType != 0x8000 && unixType != 0x4000)
                    throw new IOException("ZIP 包含文件系统链接或特殊文件。");
                entry.directory = entry.name.endsWith("/") || entry.name.endsWith("\\")
                        || (attributes & 0x10) != 0 || unixType == 0x4000;
                entries.add(entry); source.seek(next);
            }
            List<Entry> sorted = new ArrayList<Entry>(entries);
            Collections.sort(sorted, new Comparator<Entry>() {
                public int compare(Entry a, Entry b) { return Long.compare(a.localOffset, b.localOffset); }
            });
            for (int index = 0; index < sorted.size(); index++) {
                Entry entry = sorted.get(index);
                entry.boundary = index + 1 == sorted.size() ? centralStart : sorted.get(index + 1).localOffset;
                source.seek(entry.localOffset); byte[] local = read(source, 30);
                if (u32(local, 0) != 0x04034b50L || u16(local, 8) != entry.method
                        || (u16(local, 6) & 1) != (entry.flags & 1)) throw new IOException("ZIP 本地文件头不一致。");
                entry.localTime = u16(local, 10);
                entry.dataStart = add(entry.localOffset, 30L + u16(local, 26) + u16(local, 28));
                if (entry.dataStart > entry.boundary || entry.compressedSize > entry.boundary - entry.dataStart)
                    throw new IOException("ZIP 条目数据重叠或越界。");
            }
            return entries;
        }
    }

    private static String decodeName(byte[] name, Charset encoding) throws IOException {
        try {
            return encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(name)).toString();
        } catch (CharacterCodingException error) { throw new IOException("ZIP 文件名编码无效。", error); }
    }

    private static File safeTarget(File root, String name, boolean directory) throws IOException {
        String normalized = name.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.indexOf(':') >= 0)
            throw new IOException("ZIP 包含不安全的输出路径。");
        StringBuilder path = new StringBuilder();
        for (String part : normalized.split("/", -1)) {
            if (part.length() == 0 || ".".equals(part)) continue;
            String trimmed = part.replaceAll("[ .]+$", "");
            if ("..".equals(part) || trimmed.length() == 0 || part.indexOf('\0') >= 0
                    || trimmed.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(\\..*)?"))
                throw new IOException("ZIP 包含不安全或保留的输出路径。");
            for (int at = 0; at < part.length(); at++) if (part.charAt(at) < 32)
                throw new IOException("ZIP 文件名包含控制字符。");
            if (path.length() > 0) path.append(File.separatorChar); path.append(part);
        }
        if (path.length() == 0) {
            if (directory) return root;
            throw new IOException("ZIP 文件名为空。");
        }
        File target = new File(root, path.toString());
        File cursor = target;
        while (cursor != null && !cursor.equals(root)) {
            if (Files.isSymbolicLink(cursor.toPath())) throw new IOException("ZIP 输出路径包含文件系统链接。");
            cursor = cursor.getParentFile();
        }
        File canonical = target.getCanonicalFile();
        String prefix = root.getPath().endsWith(File.separator) ? root.getPath() : root.getPath() + File.separator;
        if (!canonical.getPath().startsWith(prefix)) throw new IOException("ZIP 输出路径超出任务目录。");
        return canonical;
    }

    private static void makeDirectory(File root, File directory) throws IOException {
        if (directory == null) throw new IOException("ZIP 输出目录无效。");
        if (Files.isSymbolicLink(directory.toPath())) throw new IOException("输出目录包含文件系统链接。");
        File canonical = directory.getCanonicalFile();
        String prefix = root.getPath().endsWith(File.separator) ? root.getPath() : root.getPath() + File.separator;
        if (!canonical.equals(root) && !canonical.getPath().startsWith(prefix))
            throw new IOException("ZIP 输出目录超出任务目录。");
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法创建 ZIP 输出目录。");
    }

    private static File uniqueFile(File file) {
        if (!file.exists()) return file;
        String name = file.getName(); int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        int number = 2; File candidate;
        do { candidate = new File(file.getParentFile(), stem + " (" + number++ + ")" + extension); }
        while (candidate.exists()); return candidate;
    }

    private static final class RangeInputStream extends InputStream {
        private final RandomAccessFile source;
        private final BooleanSupplier cancelled;
        private long remaining;
        RangeInputStream(File file, long start, long size, BooleanSupplier cancelled) throws IOException {
            source = new RandomAccessFile(file, "r"); source.seek(start); remaining = size; this.cancelled = cancelled;
        }
        public int read() throws IOException {
            byte[] value = new byte[1]; return read(value, 0, 1) == -1 ? -1 : value[0] & 255;
        }
        public int read(byte[] buffer, int offset, int length) throws IOException {
            checkCancelled(cancelled);
            if (length == 0) return 0;
            if (remaining == 0) return -1;
            int count = source.read(buffer, offset, (int) Math.min(length, remaining));
            if (count == -1) throw new IOException("ZIP 压缩数据不完整。");
            remaining -= count; return count;
        }
        public void close() throws IOException { source.close(); }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean()))
            throw new InterruptedIOException("处理已取消。");
    }
    private static byte[] read(RandomAccessFile source, int size) throws IOException {
        byte[] bytes = new byte[size]; source.readFully(bytes); return bytes;
    }
    private static int u16(byte[] bytes, int at) { return (bytes[at] & 255) | (bytes[at + 1] & 255) << 8; }
    private static long u32(byte[] bytes, int at) {
        return ((long) bytes[at] & 255) | ((long) bytes[at + 1] & 255) << 8
                | ((long) bytes[at + 2] & 255) << 16 | ((long) bytes[at + 3] & 255) << 24;
    }
    private static long u64(byte[] bytes, int at) throws IOException {
        if ((bytes[at + 7] & 128) != 0) throw new IOException("ZIP64 大小超出支持范围。");
        long value = 0;
        for (int byteIndex = 0; byteIndex < 8; byteIndex++) value |= ((long) bytes[at + byteIndex] & 255) << (byteIndex * 8);
        return value;
    }
    private static long extraLong(byte[] bytes, int at, int limit) throws IOException {
        if (at + 8 > limit) throw new IOException("ZIP64 扩展记录不完整。"); return u64(bytes, at);
    }
    private static void putLittle32(byte[] bytes, int at, long value) {
        bytes[at] = (byte) value; bytes[at + 1] = (byte) (value >>> 8);
        bytes[at + 2] = (byte) (value >>> 16); bytes[at + 3] = (byte) (value >>> 24);
    }
    private static long add(long a, long b) throws IOException {
        if (a < 0 || b < 0 || a > Long.MAX_VALUE - b) throw new IOException("ZIP 大小或位置溢出。"); return a + b;
    }
}
