package com.paranoiaworks.sse.ziptool;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Random-access read view of a ZIP file. The reader works from the central directory at the end of
 * the file, so it needs positional reads - a plain stream is not enough.
 *
 * @author Paranoia Works
 */
public interface ZipSource extends Closeable {

    long length() throws IOException;

    /** Read exactly {@code len} bytes at {@code pos}; EOFException when the file is shorter. */
    void readFully(long pos, byte[] b, int off, int len) throws IOException;

    @Override
    default void close() throws IOException { }

    /** A ZipSource over a local file (desktop, tests, real files on Android). */
    static ZipSource ofFile(File file) throws IOException {
        return new FileSource(new RandomAccessFile(file, "r"));
    }

    final class FileSource implements ZipSource {
        private final RandomAccessFile raf;
        private final long length;

        public FileSource(RandomAccessFile raf) throws IOException {
            this.raf = raf;
            this.length = raf.length();
        }

        @Override
        public long length() {
            return length;
        }

        @Override
        public synchronized void readFully(long pos, byte[] b, int off, int len) throws IOException {
            if (pos < 0 || len < 0 || pos + len > length) {
                throw new EOFException("read beyond the file: " + pos + "+" + len + " > " + length);
            }
            raf.seek(pos);
            raf.readFully(b, off, len);
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }
}
