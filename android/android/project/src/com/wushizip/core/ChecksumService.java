package com.wushizip.core;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.zip.CRC32;
import sse.org.bouncycastle.crypto.Digest;
import sse.org.bouncycastle.crypto.digests.Blake2bDigest;
import sse.org.bouncycastle.crypto.digests.Blake3Digest;
import sse.org.bouncycastle.crypto.digests.SHA3Digest;

/** Streams several common checksums in one pass without writing a checksum file. */
public final class ChecksumService {
    private static final long CRC64_POLY = 0x42F0E1EBA9EA3693L;
    private static final long[] CRC64_TABLE = createCrc64Table();
    private ChecksumService() {}

    public static LinkedHashMap<String,String> calculate(InputStream input, BooleanSupplier cancelled, LongConsumer progress) throws Exception {
        if (input == null) throw new IOException("无法打开所选文件");
        BooleanSupplier stop = cancelled == null ? () -> false : cancelled;
        LinkedHashMap<String,MessageDigest> standard = new LinkedHashMap<>();
        standard.put("MD5", MessageDigest.getInstance("MD5"));
        standard.put("SHA-1", MessageDigest.getInstance("SHA-1"));
        standard.put("SHA-256", MessageDigest.getInstance("SHA-256"));
        standard.put("SHA-512", MessageDigest.getInstance("SHA-512"));
        LinkedHashMap<String,Digest> extended = new LinkedHashMap<>();
        extended.put("SHA3-256", new SHA3Digest(256));
        extended.put("SHA3-512", new SHA3Digest(512));
        extended.put("BLAKE2b-256", new Blake2bDigest(256));
        extended.put("BLAKE2b-512", new Blake2bDigest(512));
        extended.put("BLAKE3", new Blake3Digest());
        CRC32 crc32 = new CRC32();
        long crc64 = 0, total = 0;
        byte[] buffer = new byte[1024 * 1024];
        int count;
        try (InputStream stream = input) {
            while ((count = stream.read(buffer)) != -1) {
                if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消校验码计算");
                for (MessageDigest digest : standard.values()) digest.update(buffer, 0, count);
                for (Digest digest : extended.values()) digest.update(buffer, 0, count);
                crc32.update(buffer, 0, count);
                for (int i = 0; i < count; i++) crc64 = CRC64_TABLE[(int)(((crc64 >>> 56) ^ buffer[i]) & 0xff)] ^ (crc64 << 8);
                total += count;
                if (progress != null) progress.accept(total);
            }
        }
        LinkedHashMap<String,String> results = new LinkedHashMap<>();
        results.put("CRC-32", String.format(Locale.ROOT, "%08X", crc32.getValue()));
        results.put("CRC-64/ECMA-182", String.format(Locale.ROOT, "%016X", crc64));
        for (Map.Entry<String,MessageDigest> entry : standard.entrySet()) results.put(entry.getKey(), hex(entry.getValue().digest()));
        for (Map.Entry<String,Digest> entry : extended.entrySet()) {
            byte[] value = new byte[entry.getValue().getDigestSize()];
            entry.getValue().doFinal(value, 0);
            results.put(entry.getKey(), hex(value));
            Arrays.fill(value, (byte)0);
        }
        Arrays.fill(buffer, (byte)0);
        return results;
    }

    private static long[] createCrc64Table() {
        long[] table = new long[256];
        for (int i = 0; i < table.length; i++) {
            long value = ((long)i) << 56;
            for (int bit = 0; bit < 8; bit++) value = (value & Long.MIN_VALUE) != 0 ? (value << 1) ^ CRC64_POLY : value << 1;
            table[i] = value;
        }
        return table;
    }
    private static String hex(byte[] bytes) {
        char[] output = new char[bytes.length * 2];
        char[] digits = "0123456789ABCDEF".toCharArray();
        for (int i = 0; i < bytes.length; i++) { output[i * 2] = digits[(bytes[i] >>> 4) & 15]; output[i * 2 + 1] = digits[bytes[i] & 15]; }
        Arrays.fill(bytes, (byte)0);
        return new String(output);
    }
}
