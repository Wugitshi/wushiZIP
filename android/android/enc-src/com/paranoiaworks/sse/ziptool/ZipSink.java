package com.paranoiaworks.sse.ziptool;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Where a {@link ZipWriter} writes. A patchable sink (a real file) lets the writer go back and fill in
 * each local header once the entry is written - no data descriptors and a single read of every file,
 * Stored ones included. A plain stream cannot, so the writer then uses data descriptors (Deflate,
 * zstd) or reads a Stored file twice (CRC first).
 *
 * @author Paranoia Works
 */
public interface ZipSink extends Closeable {

    void write(byte[] b, int off, int len) throws IOException;

    /** Bytes written so far = offset of the next byte. */
    long position();

    /** True if {@link #patch} works. */
    boolean canPatch();

    /** Overwrite {@code len} bytes at {@code pos} (an already written position). */
    void patch(long pos, byte[] b, int off, int len) throws IOException;

    /** Push buffered bytes to the target. */
    void flush() throws IOException;

    /** Sequential sink over an OutputStream; cannot patch. Closing it closes the stream. */
    static ZipSink ofStream(OutputStream out) {
        return new StreamSink(out);
    }

    /** Patchable sink over a FileChannel positioned at 0 of an empty file. {@code owner} is closed
     *  together with the sink (the RandomAccessFile or descriptor behind the channel), may be null. */
    static ZipSink ofChannel(FileChannel channel, Closeable owner) {
        return new ChannelSink(channel, owner);
    }

    final class StreamSink implements ZipSink {
        private final OutputStream out;
        private final byte[] buf = new byte[1 << 16];
        private int count;
        private long position;

        StreamSink(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (len >= buf.length) {
                flushBuffer();
                out.write(b, off, len);
            } else {
                if (len > buf.length - count) flushBuffer();
                System.arraycopy(b, off, buf, count, len);
                count += len;
            }
            position += len;
        }

        private void flushBuffer() throws IOException {
            if (count > 0) {
                out.write(buf, 0, count);
                count = 0;
            }
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public boolean canPatch() {
            return false;
        }

        @Override
        public void patch(long pos, byte[] b, int off, int len) {
            throw new UnsupportedOperationException("stream sink cannot patch");
        }

        @Override
        public void flush() throws IOException {
            flushBuffer();
            out.flush();
        }

        @Override
        public void close() throws IOException {
            try {
                flush();
            } finally {
                out.close();
            }
        }
    }

    final class ChannelSink implements ZipSink {
        private final FileChannel channel;
        private final Closeable owner;
        private final ByteBuffer buf = ByteBuffer.allocate(1 << 16);
        private long position;

        ChannelSink(FileChannel channel, Closeable owner) {
            this.channel = channel;
            this.owner = owner;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int n = Math.min(len, buf.remaining());
                buf.put(b, off, n);
                off += n;
                len -= n;
                position += n;
                if (!buf.hasRemaining()) flushBuffer();
            }
        }

        private void flushBuffer() throws IOException {
            buf.flip();
            long at = position - buf.remaining();
            while (buf.hasRemaining()) {
                at += channel.write(buf, at);
            }
            buf.clear();
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public boolean canPatch() {
            return true;
        }

        @Override
        public void patch(long pos, byte[] b, int off, int len) throws IOException {
            if (pos < 0 || pos + len > position) throw new IOException("patch outside the written range");
            flushBuffer();
            ByteBuffer bb = ByteBuffer.wrap(b, off, len);
            long at = pos;
            while (bb.hasRemaining()) {
                at += channel.write(bb, at);
            }
        }

        @Override
        public void flush() throws IOException {
            flushBuffer();
        }

        @Override
        public void close() throws IOException {
            try {
                flushBuffer();
                // A reused target could be longer than what was written now.
                if (channel.size() > position) channel.truncate(position);
                channel.force(false);
            } finally {
                try {
                    channel.close();
                } finally {
                    if (owner != null) owner.close();
                }
            }
        }
    }
}
