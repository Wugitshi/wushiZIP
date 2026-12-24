package com.paranoiaworks.sse.compress;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;

import com.paranoiaworks.sse.CompressionPlugin;

import io.github.flanglet.kanzi.io.CompressedInputStream;
import io.github.flanglet.kanzi.io.CompressedOutputStream;

/**
 * Experimental Kanzi 2.5 codec for the Text Encryptor, used as a drop-in alternative to LZMA in the
 * Version-3 payload. Optimised for MAXIMUM ratio on text of any length and for minimal overhead:
 *
 * <ul>
 *   <li><b>Headerless / RAW.</b> Kanzi's {@code headerless} mode is used, so none of the 14–20 byte
 *       stream header (magic, version, transform/entropy ids, block size, checksum…) is emitted. We
 *       carry the few parameters the decoder needs ourselves in a tiny prefix.</li>
 *   <li><b>Per-text tuning.</b> Several text-oriented {@code transform&entropy} pipelines are tried
 *       and the smallest output wins (dynamic level selection across text sizes). A 1-byte config id
 *       records the winner so decompression can reconstruct the exact pipeline.</li>
 *   <li><b>Single block.</b> The block size is derived from the input length (multiple of 16, &ge;
 *       the Kanzi minimum), so short text stays in one block — best ratio, smallest buffers.</li>
 * </ul>
 *
 * <p>Wrapped output layout (inside the EAX-protected payload):
 * {@code [1 byte configId][varint originalLength][headerless Kanzi bitstream]}.
 * configId is 0..N-1 (&lt; 0x5D), so the wrapped blob never collides with the LZMA sniff marker
 * {@code 5D 00 00 10 00} — the engine can always tell the two codecs apart.
 */
public final class KanziCompressionPlugin implements CompressionPlugin {

    /** Kanzi current bitstream format version (required for headerless decode). */
    private static final int BS_VERSION = 6;
    /** Kanzi minimum block size. */
    private static final int MIN_BLOCK = 1024;
    /**
     * Maximum block size. Capped at 32 MB — comfortably above the app's file-payload limits (e.g. the
     * Android GUI caps payloads at 10 MB) — so a single Kanzi block never exceeds what a memory-constrained
     * decoder can hold: the web build runs on wasm32 (4 GB linear-memory ceiling) and the BWT-based configs
     * need ~6-7x the block size in RAM. The cap is part of the on-disk contract (encoder and decoder both
     * derive the block size from it via {@link #blockSizeFor}), so a larger input simply splits into
     * multiple &le;32 MB blocks that every platform decodes identically.
     */
    private static final int MAX_BLOCK = 32 * 1024 * 1024;

    /**
     * Candidate {@code {transform, entropy}} pipelines, strongest-for-text first. Index == configId,
     * so this list is an on-disk contract: APPEND only, never reorder or remove.
     */
    private static final String[][] CONFIGS = {
        {"TEXT+UTF",                "TPAQX"}, // 0: word dictionary + strongest CM, no BWT — great for short/medium text
        {"TEXT+UTF+BWT+RANK+ZRLT",  "TPAQX"}, // 1: + BWT — pays off on larger text
        {"LZP+TEXT+UTF+BWT+LZP",    "CM"},    // 2: preset level-7 lineage
        {"EXE+RLT+TEXT+UTF+DNA",    "TPAQX"}, // 3: preset level-9 lineage
    };

    @Override
    public byte[] compress(byte[] data) throws Exception {
        if (data == null || data.length == 0) return data;
        final int blockSize = blockSizeFor(data.length);

        byte[] best = null;
        int bestId = -1;
        for (int id = 0; id < CONFIGS.length; id++) {
            try {
                byte[] c = encodeHeaderless(data, CONFIGS[id][0], CONFIGS[id][1], blockSize);
                if (best == null || c.length < best.length) { best = c; bestId = id; }
            } catch (Throwable t) {
                // This pipeline can't handle this particular input (e.g. a transform bailed) — skip it.
            }
        }
        if (best == null) return data; // nothing worked → caller stores the payload uncompressed

        ByteArrayOutputStream wrapped = new ByteArrayOutputStream(best.length + 6);
        wrapped.write(bestId & 0xFF);
        writeVarInt(wrapped, data.length);
        wrapped.write(best, 0, best.length);
        return wrapped.toByteArray();
    }

    @Override
    public byte[] decompress(byte[] blob) throws Exception {
        if (blob == null || blob.length == 0) return blob;
        int[] pos = { 0 };
        int configId = blob[pos[0]++] & 0xFF;
        if (configId >= CONFIGS.length) throw new IllegalArgumentException("Unknown Kanzi config id " + configId);
        int origLen = readVarInt(blob, pos);
        int blockSize = blockSizeFor(origLen);
        String[] cfg = CONFIGS[configId];
        return decodeHeaderless(blob, pos[0], blob.length - pos[0], cfg[0], cfg[1], blockSize, origLen);
    }

    // ---- Kanzi headerless block I/O --------------------------------------------------------------

    private static byte[] encodeHeaderless(byte[] data, String transform, String entropy, int blockSize) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(64, data.length / 2));
        Map<String, Object> ctx = baseCtx(transform, entropy, blockSize);
        ctx.put("fileSize", (long) data.length);
        CompressedOutputStream cos = new CompressedOutputStream(baos, ctx);
        cos.write(data, 0, data.length);
        cos.close();
        return baos.toByteArray();
    }

    private static byte[] decodeHeaderless(byte[] comp, int off, int len, String transform, String entropy,
                                           int blockSize, int origLen) throws Exception {
        ByteArrayInputStream bais = new ByteArrayInputStream(comp, off, len);
        Map<String, Object> ctx = baseCtx(transform, entropy, blockSize);
        ctx.put("bsVersion", BS_VERSION);          // required on the decode side in headerless mode
        ctx.put("outputSize", (long) origLen);     // headerless has no header: tell the decoder the exact length
        CompressedInputStream cis = new CompressedInputStream(bais, ctx);
        // Read EXACTLY origLen bytes. Bounded by the known length so a mis-detected end-of-stream can
        // never spin (read() returning 0 instead of -1 would otherwise loop forever at 100% CPU).
        byte[] out = new byte[origLen];
        int got = 0;
        while (got < origLen) {
            int r = cis.read(out, got, origLen - got);
            if (r <= 0) break;
            got += r;
        }
        cis.close();
        if (got != origLen) throw new java.io.IOException("Kanzi decode produced " + got + " of " + origLen + " bytes");
        return out;
    }

    private static Map<String, Object> baseCtx(String transform, String entropy, int blockSize) {
        Map<String, Object> ctx = new HashMap<String, Object>();
        ctx.put("transform", transform);
        ctx.put("entropy", entropy);
        ctx.put("blockSize", Integer.valueOf(blockSize));
        ctx.put("checksum", Integer.valueOf(0));
        ctx.put("headerless", Boolean.TRUE);
        ctx.put("jobs", Integer.valueOf(1));
        return ctx;
    }

    private static int blockSizeFor(int len) {
        long v = ((long) Math.max(1, len) + 15L) & ~15L; // round up to a multiple of 16
        if (v < MIN_BLOCK) v = MIN_BLOCK;
        if (v > MAX_BLOCK) v = MAX_BLOCK;
        return (int) v;
    }

    // ---- varint (LEB128) -------------------------------------------------------------------------

    private static void writeVarInt(ByteArrayOutputStream o, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) { o.write((v & 0x7F) | 0x80); v >>>= 7; }
        o.write(v);
    }

    private static int readVarInt(byte[] b, int[] pos) {
        int v = 0, shift = 0, x;
        do {
            x = b[pos[0]++] & 0xFF;
            v |= (x & 0x7F) << shift;
            shift += 7;
        } while ((x & 0x80) != 0);
        return v;
    }
}
