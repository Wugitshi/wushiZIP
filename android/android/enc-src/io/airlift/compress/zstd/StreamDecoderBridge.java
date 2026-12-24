package io.airlift.compress.zstd;

import io.airlift.compress.MalformedInputException;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import static io.airlift.compress.zstd.UnsafeUtil.ARRAY_BYTE_BASE_OFFSET;

/**
 * [PFTE] Public bridge over the (package-private) {@link ZstdIncrementalFrameDecompressor}: decodes exactly
 * ONE Zstandard frame from a stream. It feeds the incremental decoder precisely {@code getInputRequired()}
 * bytes at a time, so the underlying stream is left positioned on the first byte AFTER the frame (the ZIP
 * data descriptor) - no over-read, nothing to push back.
 *
 * <p>This is the pure-Java decode FALLBACK used only when the native codec is absent. Use {@link FrameDecoder}
 * for constant-memory streaming (no whole-frame buffer, so no ~2 GB ceiling - required for large entries like
 * multi-GB video); {@link #decodeFrame} is the buffer-it-all convenience for small frames. The
 * alignment-sensitive 64-bit reads happen inside {@link ZstdFrameDecompressor} via {@link UnsafeUtil#getLong},
 * so both are correct on 32-bit ARM too.
 *
 * @author Paranoia Works
 */
public final class StreamDecoderBridge {

    private StreamDecoderBridge() {}

    /**
     * Decode one zstd frame from {@code in}, buffering the WHOLE decoded frame into a {@code byte[]} - so it
     * is capped at ~2 GB by the JVM's max array length. Kept for callers that want the bytes in one shot and
     * know the frame is small; for unbounded entries use the streaming {@link FrameDecoder}, which has no such
     * ceiling. On return {@code in} is positioned right after the frame.
     */
    public static byte[] decodeFrame(InputStream in) throws IOException {
        FrameDecoder dec = new FrameDecoder(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] tmp = new byte[1 << 16];
        int n;
        while ((n = dec.read(tmp, 0, tmp.length)) >= 0) {
            if (n > 0) {
                out.write(tmp, 0, n);
            }
        }
        return out.toByteArray();
    }

    /**
     * Pull-based, CONSTANT-MEMORY decoder for exactly ONE streamed zstd frame. Unlike {@link #decodeFrame}
     * it never materializes the whole frame, so it has no ~2 GB array ceiling - this is what lets the
     * pure-Java fallback decode arbitrarily large entries (e.g. multi-GB video). It feeds the incremental
     * decoder precisely {@link ZstdIncrementalFrameDecompressor#getInputRequired()} bytes at a time, so it
     * never over-reads: when the frame ends, {@code in} is positioned on the first byte AFTER the frame
     * (the ZIP data descriptor) - nothing to push back. Not thread-safe; one frame per instance.
     */
    public static final class FrameDecoder {
        private final ZstdIncrementalFrameDecompressor dec = new ZstdIncrementalFrameDecompressor();
        private final InputStream in;
        private byte[] inBuf = new byte[1 << 17];   // >= one max zstd block; grown if a step ever needs more
        private int inPos = 0, inLen = 0;
        private long inConsumed = 0;                 // compressed bytes pulled from `in` not yet reported to caller
        private byte[] outBuf = new byte[1 << 16];
        private int outPos = 0, outLen = 0;         // decoded bytes in outBuf not yet handed to the caller
        private boolean frameEnded = false;
        private boolean atStop = false;             // frame's stopping point seen on a step that also output
        private int noProgress = 0;

        public FrameDecoder(InputStream in) {
            this.in = in;
        }

        /**
         * Pull up to {@code len} decoded bytes into {@code dst[off..]}; returns the count produced (always
         * &gt; 0 unless {@code len == 0}), or -1 once the frame is fully drained.
         */
        public int read(byte[] dst, int off, int len) throws IOException {
            if (len <= 0) {
                return 0;
            }
            while (outPos >= outLen) {
                if (frameEnded) {
                    return -1;
                }
                fillNextChunk();
            }
            int n = Math.min(len, outLen - outPos);
            System.arraycopy(outBuf, outPos, dst, off, n);
            outPos += n;
            return n;
        }

        /**
         * Compressed bytes pulled from the underlying stream since the last call, then resets to 0. The ZIP
         * layer feeds this to {@code count()}/{@code getBytesRead()} so decrypt progress advances during a
         * fallback decode, exactly like the native streaming path (which counts each compressed chunk read).
         */
        public long takeInputConsumed() {
            long c = inConsumed;
            inConsumed = 0;
            return c;
        }

        /** Advance the decoder until it produces a chunk of output (outLen &gt; 0) or the frame ends. */
        private void fillNextChunk() throws IOException {
            outPos = outLen = 0;
            while (true) {
                // The stopping point was reached on a PRIOR step that also produced output (already
                // served). End now WITHOUT calling the decoder again: a further getInputRequired() would
                // start reading the next frame's header and over-read past the frame (EOF on a bare
                // frame; the ZIP data descriptor otherwise). This is the must-not-over-read contract.
                if (atStop) {
                    frameEnded = true;
                    return;
                }
                int req = dec.getInputRequired();
                if (inLen - inPos < req) {
                    // compact the unconsumed prefix, then read EXACTLY the shortfall (no over-read)
                    if (inPos > 0) {
                        System.arraycopy(inBuf, inPos, inBuf, 0, inLen - inPos);
                        inLen -= inPos; inPos = 0;
                    }
                    if (req > inBuf.length) {
                        inBuf = Arrays.copyOf(inBuf, Math.max(req, inBuf.length * 2));
                    }
                    while (inLen - inPos < req) {
                        int n = in.read(inBuf, inLen, req - (inLen - inPos));
                        if (n < 0) {
                            throw new EOFException("Truncated zstd frame");
                        }
                        inLen += n;
                        inConsumed += n;
                    }
                }
                int needOut = dec.getRequestedOutputSize();
                if (needOut > outBuf.length) {
                    outBuf = new byte[needOut];
                }
                dec.partialDecompress(inBuf, ARRAY_BYTE_BASE_OFFSET + inPos, ARRAY_BYTE_BASE_OFFSET + inLen,
                        outBuf, 0, outBuf.length);
                inPos += dec.getInputConsumed();
                int produced = dec.getOutputBufferUsed();
                // Record the stopping point for THIS step before returning any output - a stopping point
                // can be reported while output is still pending in the decoder's window, so also require
                // getRequestedOutputSize() == 0.
                atStop = dec.isAtStoppingPoint() && dec.getRequestedOutputSize() == 0;
                if (produced > 0) {
                    outPos = 0; outLen = produced;
                    return;
                }
                if (atStop) {
                    frameEnded = true;
                    return;
                }
                if (dec.getInputConsumed() == 0 && produced == 0
                        && dec.getInputRequired() == 0 && dec.getRequestedOutputSize() == 0) {
                    if (++noProgress > 4) {
                        throw new MalformedInputException(0, "zstd stream decode made no progress");
                    }
                } else {
                    noProgress = 0;
                }
            }
        }
    }
}
