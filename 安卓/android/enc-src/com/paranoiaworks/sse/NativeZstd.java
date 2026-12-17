package com.paranoiaworks.sse;

import java.util.Arrays;

/**
 * Native Zstandard (libzstd) bridge for the JVM (desktop + Android).
 *
 * <p>libzstd is pure C and is <b>folded into the {@code pwncenc} native library</b>, so this
 * loads the same {@code .so}/{@code .dll}/{@code .dylib} as {@link EncryptorNC} - one native
 * library carries both the ciphers and zstd (so Android keeps a single native object / C++
 * runtime). The one-shot API mirrors the ZIP method-93 use (compress / decompress a whole
 * entry or block). A load-time round-trip self-test gates {@link #isNativeCodeAvailable()}.
 *
 * <p>Native is the primary path - this is about speed. When the native library is absent,
 * {@link #decompress} falls back to the pure-Java decoder (aircompressor) so a zstd entry
 * always opens; {@link #compress} is native-only (the engine selects zstd encode only when
 * native is available, otherwise it writes DEFLATE).
 *
 * @author Paranoia Works
 */
public final class NativeZstd {

    private NativeZstd() {}

    /** Default compression level (1..22; higher = smaller + slower). */
    public static final int DEFAULT_LEVEL = 19;

    private static boolean loaded;

    static {
        boolean ok = false;
        try {
            System.loadLibrary("pwncenc");
            // Compressible probe so the round-trip exercises real (de)compression.
            byte[] original = new byte[262144];
            for (int i = 0; i < original.length; i++) original[i] = (byte) ((i * 31 + (i >> 7)) & 0x3F);
            byte[] c = compressNative(original, DEFAULT_LEVEL, 0);
            byte[] d = (c != null) ? decompressNative(c, original.length) : null;
            ok = c != null && d != null && c.length < original.length && Arrays.equals(original, d);
        } catch (Throwable e) {
            ok = false;
        }
        loaded = ok;
    }

    /** True if the native libzstd codec loaded and passed a load-time round-trip self-test. */
    public static boolean isNativeCodeAvailable() { return loaded; }

    private static native byte[] compressNative(byte[] input, int level, int workers);
    private static native byte[] decompressNative(byte[] input, int originalSize);

    // Streaming (constant-memory) native entry points - native ZSTD_CCtx*/ZSTD_DCtx* held via a long
    // handle. Used by the StreamCompressor / StreamDecompressor helpers below; the ZIP method-93 path
    // streams entries with a ZIP data descriptor instead of buffering the whole entry.
    private static native long   compressStreamCreate(int level, int workers);
    private static native byte[] compressStreamUpdate(long handle, byte[] input, int off, int len, boolean end);
    private static native void   compressStreamFree(long handle);
    private static native long   decompressStreamCreate();
    private static native byte[] decompressStreamUpdate(long handle, byte[] input, int off, int len, int[] status);
    private static native void   decompressStreamFree(long handle);

    /**
     * Compress {@code input} into a standalone Zstandard frame at {@code level} (1..22),
     * optionally multithreaded when {@code workers > 0} (parallelizes only for large inputs
     * and when the lib was built with multithreading; otherwise runs single-threaded).
     * Native-only; call when {@link #isNativeCodeAvailable()} is {@code true}.
     */
    public static byte[] compress(byte[] input, int level, int workers) {
        return compressNative(input, level, workers);
    }

    /**
     * Decompress a Zstandard frame whose exact decompressed size is {@code originalSize}
     * (carried by the ZIP entry header). Uses native libzstd when available; otherwise the
     * pure-Java fallback so a zstd-compressed file always opens.
     */
    public static byte[] decompress(byte[] input, int originalSize) {
        if (loaded) {
            byte[] out = decompressNative(input, originalSize);
            if (out != null) return out;
        }
        // Pure-Java fallback (vendored aircompressor decode subset) so a zstd (method-93) entry
        // always opens even without the native codec - e.g. a JVM where pwncenc failed to load, or
        // an Android build before its NDK zstd is wired. Apple never reaches here (native-only).
        byte[] out = ZstdFallback.decompress(input, originalSize);
        if (out != null) return out;
        throw new IllegalStateException("zstd decompression unavailable: native codec absent and pure-Java fallback failed");
    }

    private static final byte[] EMPTY = new byte[0];

    /**
     * Streaming zstd compressor (constant memory) - feed chunks via {@link #update}, then {@link #finish}
     * to flush and end the frame. Native-only; not thread-safe; one frame per instance. {@code workers > 0}
     * enables MT (the lib buffers internally, so output may arrive in bursts).
     */
    public static final class StreamCompressor implements java.io.Closeable {
        private long handle;
        public StreamCompressor(int level, int workers) {
            handle = compressStreamCreate(level, workers);
            if (handle == 0) throw new IllegalStateException("native zstd compress-stream create failed");
        }
        /** Compress {@code input[off..off+len)}; returns the compressed bytes produced so far (can be empty). */
        public byte[] update(byte[] input, int off, int len) {
            byte[] out = compressStreamUpdate(handle, input, off, len, false);
            if (out == null) throw new IllegalStateException("native zstd compress-stream update failed");
            return out;
        }
        /**
         * Flush and END the current frame; returns the final compressed bytes but KEEPS the context so the
         * next {@link #update} starts a NEW frame on the same allocated workspace. Reuse one StreamCompressor
         * across many frames (e.g. ZIP entries) instead of create/free per frame - the per-frame CCtx alloc
         * (workspace sized to the level, plus MT workers when {@code workers > 0}) otherwise dominates a
         * many-small-files job. zstd is multi-frame-capable on one context: after e_end the next compress call
         * begins a fresh, self-contained frame with the same (sticky) parameters.
         */
        public byte[] endFrame() {
            byte[] out = compressStreamUpdate(handle, EMPTY, 0, 0, true);
            if (out == null) throw new IllegalStateException("native zstd compress-stream endFrame failed");
            return out;
        }
        /** Flush and end the frame, then free the stream (= {@link #endFrame} + {@link #close}). */
        public byte[] finish() {
            byte[] out = endFrame();
            close();
            return out;
        }
        public void close() { if (handle != 0) { compressStreamFree(handle); handle = 0; } }
    }

    /**
     * Streaming zstd decompressor (constant memory). Feed compressed bytes via {@link #update}; it returns
     * BOUNDED decompressed output (a frame can expand a lot, so call repeatedly), and reports how many input
     * bytes it consumed ({@link #lastConsumed}) and whether the frame just ended ({@link #frameComplete}).
     * zstd frames are self-delimiting, so the reader stops at frame end and pushes back the rest.
     */
    public static final class StreamDecompressor implements java.io.Closeable {
        private long handle;
        private final int[] status = new int[2];
        public StreamDecompressor() {
            handle = decompressStreamCreate();
            if (handle == 0) throw new IllegalStateException("native zstd decompress-stream create failed");
        }
        /** Decode from {@code input[off..off+len)}; returns the decompressed output (bounded, can be empty). */
        public byte[] update(byte[] input, int off, int len) {
            byte[] out = decompressStreamUpdate(handle, input, off, len, status);
            if (out == null) throw new IllegalStateException("native zstd decompress-stream update failed (corrupt frame?)");
            return out;
        }
        /** Input bytes consumed by the last {@link #update}. */
        public int lastConsumed() { return status[0]; }
        /** True if the current zstd frame completed during the last {@link #update}. */
        public boolean frameComplete() { return status[1] != 0; }
        public void close() { if (handle != 0) { decompressStreamFree(handle); handle = 0; } }
    }
}
