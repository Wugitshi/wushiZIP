package com.paranoiaworks.sse;

import io.airlift.compress.zstd.ZstdDecompressor;

/**
 * Pure-Java Zstandard <b>decode</b> fallback (no native libzstd required), backed by a vendored
 * decode-only subset of aircompressor 0.27 (Apache-2.0; see {@code io/airlift/compress/README.PFTE.txt}).
 *
 * <p>Reached from {@link NativeZstd#decompress} when the native codec (folded into {@code pwncenc})
 * is absent or fails, so a ZIP method-93 (zstd) entry always opens. Decode only - there is no
 * pure-Java encoder (encode stays native; the engine writes DEFLATE when native zstd is missing).
 *
 * <p><b>Platform note:</b> aircompressor uses {@code sun.misc.Unsafe} with unaligned reads. It is
 * correct on the JVM (desktop) and on Android (libcore Unsafe). It must <b>not</b> run under
 * J2ObjC/jre_emul, whose Unsafe implements {@code getInt}/{@code getLong} as aligned atomics and
 * corrupts the unaligned accesses - the Apple build uses the native {@code ZstdBridge} exclusively
 * and never calls this path.
 *
 * @author Paranoia Works
 */
public final class ZstdFallback {

    private ZstdFallback() {}

    /** True iff the vendored pure-Java decoder is present and its Unsafe bootstrap succeeded. */
    private static final boolean AVAILABLE;

    static {
        boolean ok;
        try {
            // Touch the decoder so its UnsafeUtil static initializer runs now (it throws
            // IncompatibleJvmException on a JVM without usable Unsafe / non-little-endian). The
            // alignment-sensitive 64-bit reads/writes go through UnsafeUtil.getLong/putLong, which
            // split into two unaligned-safe 32-bit ops on 32-bit ARM - so this fallback is usable on
            // armv7 (armeabi-v7a) too, not just x86/x86_64/arm64 (it no longer SIGBUS-faults on LDRD).
            new ZstdDecompressor();
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
        AVAILABLE = ok;
    }

    /** True if the pure-Java zstd decoder is usable on this runtime. */
    public static boolean isAvailable() { return AVAILABLE; }

    /**
     * Decompress a single standalone Zstandard frame whose exact decompressed length is
     * {@code originalSize} (carried by the ZIP method-93 entry header).
     *
     * @return the decompressed bytes, or {@code null} if the pure-Java decoder is unavailable.
     * @throws io.airlift.compress.MalformedInputException if the frame is corrupt or its content
     *         size does not fit {@code originalSize}.
     */
    public static byte[] decompress(byte[] input, int originalSize) {
        if (!AVAILABLE) return null;
        byte[] out = new byte[originalSize];
        int n = new ZstdDecompressor().decompress(input, 0, input.length, out, 0, out.length);
        if (n == originalSize) return out;
        // Defensive: the ZIP-declared size should equal the frame content size. If a shorter frame
        // ever slips through, hand back exactly what was produced so the caller's CRC check decides.
        byte[] trimmed = new byte[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    /**
     * Decode exactly one streamed Zstandard frame from {@code in} (the method-93 data-descriptor format,
     * where the compressed size is not known up front), leaving {@code in} positioned on the first byte
     * after the frame (the data descriptor). Pure-Java fallback for the native streaming decoder; <b>buffers
     * the whole decoded frame in memory</b>, so it is capped at ~2 GB - prefer {@link #newStreamDecoder} for
     * entries that may be large. Returns {@code null} if the decoder is unavailable.
     */
    public static byte[] decompressStreamFrame(java.io.InputStream in) throws java.io.IOException {
        if (!AVAILABLE) {
            return null;
        }
        return io.airlift.compress.zstd.StreamDecoderBridge.decodeFrame(in);
    }

    /**
     * Open a CONSTANT-MEMORY streaming decoder over one method-93 Zstandard frame in {@code in}. Pull decoded
     * bytes with {@link StreamDecoder#read}; it never buffers the whole frame, so it has no ~2 GB ceiling and
     * decodes arbitrarily large entries (e.g. multi-GB video) - the pure-Java mirror of the native streaming
     * decompressor. On end-of-frame {@code in} is left on the first byte after the frame (the data
     * descriptor); the decoder never over-reads. Returns {@code null} if the pure-Java decoder is unavailable.
     */
    public static StreamDecoder newStreamDecoder(java.io.InputStream in) {
        if (!AVAILABLE) {
            return null;
        }
        return new StreamDecoder(in);
    }

    /** Pull-based, constant-memory view over one streamed zstd frame (pure-Java fallback). Not thread-safe. */
    public static final class StreamDecoder {
        private final io.airlift.compress.zstd.StreamDecoderBridge.FrameDecoder d;

        StreamDecoder(java.io.InputStream in) {
            this.d = new io.airlift.compress.zstd.StreamDecoderBridge.FrameDecoder(in);
        }

        /** Pull up to {@code len} decoded bytes into {@code dst[off..]}; returns the count, or -1 at frame end. */
        public int read(byte[] dst, int off, int len) throws java.io.IOException {
            return d.read(dst, off, len);
        }

        /** Compressed bytes pulled from the stream since the last call (resets to 0) - for progress accounting. */
        public long takeInputConsumed() {
            return d.takeInputConsumed();
        }
    }
}
