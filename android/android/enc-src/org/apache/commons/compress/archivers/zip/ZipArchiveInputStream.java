/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.commons.compress.archivers.zip;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipException;

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;

import static org.apache.commons.compress.archivers.zip.ZipConstants.DWORD;
import static org.apache.commons.compress.archivers.zip.ZipConstants.SHORT;
import static org.apache.commons.compress.archivers.zip.ZipConstants.WORD;
import static org.apache.commons.compress.archivers.zip.ZipConstants.ZIP64_MAGIC;

/**
 * Implements an input stream that can read Zip archives.
 *
 * <p>Note that {@link ZipArchiveEntry#getSize()} may return -1 if the
 * DEFLATE algorithm is used, as the size information is not available
 * from the header.</p>
 *
 * <p>The {@link ZipFile} class is preferred when reading from files.</p>
 *
 * <p>As of Apache Commons Compress it transparently supports Zip64
 * extensions and thus individual entries and archives larger than 4
 * GB or with more than 65536 entries.</p>
 *
 * @see ZipFile
 * @NotThreadSafe
 */
public class ZipArchiveInputStream extends ArchiveInputStream {

    /**
     * The zip encoding to use for filenames and the file comment.
     */
    private final ZipEncoding zipEncoding;

    /**
     * Whether to look for and use Unicode extra fields.
     */
    private final boolean useUnicodeExtraFields;

    /**
     * Wrapped stream, will always be a PushbackInputStream.
     */
    private final InputStream in;

    /**
     * Inflater used for all deflated entries.
     */
    private final Inflater inf = new Inflater(true);

    /**
     * Calculates checkusms for all entries.
     */
    private final CRC32 crc = new CRC32();

    /**
     * Buffer used to read from the wrapped stream.
     */
    private final Buffer buf = new Buffer();
    /**
     * The entry that is currently being read.
     */
    private CurrentEntry current = null;
    /**
     * Whether the stream has been closed.
     */
    private boolean closed = false;
    /**
     * Whether the stream has reached the central directory - and thus
     * found all entries.
     */
    private boolean hitCentralDirectory = false;
    /**
     * Whether the last getNextZipEntry() that returned null stopped at a record that is neither a local file
     * header nor the central directory - a damaged archive rather than a finished one (see skipToNextEntry).
     */
    private boolean unexpectedRecord = false;
    /**
     * Where the local file header of the entry getNextZipEntry() returned last starts (as getBytesRead() counts).
     */
    private long localHeaderOffset = -1;
    /**
     * When reading a stored entry that uses the data descriptor this
     * stream has to read the full entry and caches it.  This is the
     * cache.
     */
    private ByteArrayInputStream lastStoredEntry = null;

    /** Constant-memory pure-Java streaming decoder for the current ZSTD (method 93) entry (fallback path). */
    private com.paranoiaworks.sse.ZstdFallback.StreamDecoder zstdFallbackDec = null;

    // Streaming decode state for the current ZSTD (method 93) entry. NATIVE path = constant memory: read
    // compressed in chunks, feed the native StreamDecompressor, push back the over-read at the frame end.
    // FALLBACK path (native absent) = the pure-Java incremental decoder, also streamed at constant memory
    // (zstdFallbackDec; no whole-frame buffer, so multi-GB entries are fine). Both leave `in` right after
    // the frame. The compressed size is NOT in the local header (data descriptor).
    private static final int ZSTD_READ_CHUNK = 16384;   // native read size + the pushback headroom (constructor)
    private boolean zstdEntryStarted = false;           // native-vs-fallback decided for this entry
    private com.paranoiaworks.sse.NativeZstd.StreamDecompressor zstdDec = null;
    private byte[] zstdIn = null; private int zstdInPos = 0, zstdInLen = 0;
    private byte[] zstdOut = null; private int zstdOutPos = 0, zstdOutLen = 0;
    private boolean zstdFrameDone = false;
    private static final byte[] EMPTY_BYTES = new byte[0];

    /**
     * Whether the stream will try to read STORED entries that use a
     * data descriptor.
     */
    private boolean allowStoredEntriesWithDataDescriptor = false;

    private static final int LFH_LEN = 30;
    /*
      local file header signature     4 bytes  (0x04034b50)
      version needed to extract       2 bytes
      general purpose bit flag        2 bytes
      compression method              2 bytes
      last mod file time              2 bytes
      last mod file date              2 bytes
      crc-32                          4 bytes
      compressed size                 4 bytes
      uncompressed size               4 bytes
      file name length                2 bytes
      extra field length              2 bytes
    */

    private static final long TWO_EXP_32 = ZIP64_MAGIC + 1;

    private static final int CFH_LEN = 46;

    // Salvage (see skipToNextEntry): a damaged entry can lead its decoder past the entry's real end - a garbage
    // stored-block length reaches 64 KB further, a damaged zstd block up to 128 KB - so a salvageable stream
    // remembers what it last read and searches that again. The pushback buffer has to take all of it, plus the
    // search window handed back on top.
    private static final int SALVAGE_HISTORY = 262144;
    private static final int SKIP_SCAN_CHUNK = 8192;
    private static final int SKIP_MAX_NAME = 4096;
    private static final int SALVAGE_PUSHBACK = SALVAGE_HISTORY + 32768;

    /** What a salvageable stream last read (null for an ordinary one). */
    private final HistoryInputStream history;

    public ZipArchiveInputStream(InputStream inputStream) {
        this(inputStream, ZipEncodingHelper.UTF8, true);
    }

    /**
     * @param salvageable whether the stream may have to be salvaged with skipToNextEntry() - it then keeps
     * the last {@value #SALVAGE_HISTORY} bytes it read
     */
    public ZipArchiveInputStream(InputStream inputStream, boolean salvageable) {
        this(inputStream, ZipEncodingHelper.UTF8, true, false, salvageable);
    }

    /**
     * @param encoding the encoding to use for file names, use null
     * for the platform's default encoding
     * @param useUnicodeExtraFields whether to use InfoZIP Unicode
     * Extra Fields (if present) to set the file names.
     */
    public ZipArchiveInputStream(InputStream inputStream,
                                 String encoding,
                                 boolean useUnicodeExtraFields) {
        this(inputStream, encoding, useUnicodeExtraFields, false);
    }

    /**
     * @param encoding the encoding to use for file names, use null
     * for the platform's default encoding
     * @param useUnicodeExtraFields whether to use InfoZIP Unicode
     * Extra Fields (if present) to set the file names.
     * @param allowStoredEntriesWithDataDescriptor whether the stream
     * will try to read STORED entries that use a data descriptor
     * @since Apache Commons Compress 1.1
     */
    public ZipArchiveInputStream(InputStream inputStream,
                                 String encoding,
                                 boolean useUnicodeExtraFields,
                                 boolean allowStoredEntriesWithDataDescriptor) {
        this(inputStream, encoding, useUnicodeExtraFields, allowStoredEntriesWithDataDescriptor, false);
    }

    private ZipArchiveInputStream(InputStream inputStream,
                                  String encoding,
                                  boolean useUnicodeExtraFields,
                                  boolean allowStoredEntriesWithDataDescriptor,
                                  boolean salvageable) {
        zipEncoding = ZipEncodingHelper.getZipEncoding(encoding);
        this.useUnicodeExtraFields = useUnicodeExtraFields;
        history = salvageable ? new HistoryInputStream(inputStream, SALVAGE_HISTORY) : null;
        in = salvageable ? new PushbackInputStream(history, SALVAGE_PUSHBACK)
                         : new PushbackInputStream(inputStream, Math.max(buf.buf.length, ZSTD_READ_CHUNK));
        this.allowStoredEntriesWithDataDescriptor =
            allowStoredEntriesWithDataDescriptor;
    }

    public ZipArchiveEntry getNextZipEntry() throws IOException {
        unexpectedRecord = false;
        if (closed || hitCentralDirectory) {
            return null;
        }
        if (current != null) {
            closeEntry();
        }
        byte[] lfh = new byte[LFH_LEN];
        try {
            readFully(lfh);
        } catch (EOFException e) {
            return null;
        }
        ZipLong sig = new ZipLong(lfh);
        if (sig.equals(ZipLong.CFH_SIG)) {
            hitCentralDirectory = true;
            pushback(lfh, 0, LFH_LEN);   // for readCentralDirectory()
            return null;
        }
        if (!sig.equals(ZipLong.LFH_SIG)) {
            pushback(lfh, 0, LFH_LEN);   // for skipToNextEntry(), which searches from here
            unexpectedRecord = true;
            return null;
        }
        localHeaderOffset = getBytesRead() - LFH_LEN;

        int off = WORD;
        current = new CurrentEntry();

        int versionMadeBy = ZipShort.getValue(lfh, off);
        off += SHORT;
        current.entry.setPlatform((versionMadeBy >> ZipFile.BYTE_SHIFT)
                                  & ZipFile.NIBLET_MASK);

        final GeneralPurposeBit gpFlag = GeneralPurposeBit.parse(lfh, off);
        final boolean hasUTF8Flag = gpFlag.usesUTF8ForNames();
        final ZipEncoding entryEncoding =
            hasUTF8Flag ? ZipEncodingHelper.UTF8_ZIP_ENCODING : zipEncoding;
        current.hasDataDescriptor = gpFlag.usesDataDescriptor();
        current.entry.setGeneralPurposeBit(gpFlag);

        off += SHORT;

        current.entry.setMethod(ZipShort.getValue(lfh, off));
        off += SHORT;

        long time = ZipUtil.dosToJavaTime(ZipLong.getValue(lfh, off));
        current.entry.setTime(time);
        off += WORD;

        ZipLong size = null, cSize = null;
        if (!current.hasDataDescriptor) {
            current.entry.setCrc(ZipLong.getValue(lfh, off));
            off += WORD;

            cSize = new ZipLong(lfh, off);
            off += WORD;

            size = new ZipLong(lfh, off);
            off += WORD;
        } else {
            off += 3 * WORD;
        }

        int fileNameLen = ZipShort.getValue(lfh, off);

        off += SHORT;

        int extraLen = ZipShort.getValue(lfh, off);
        off += SHORT;

        byte[] fileName = new byte[fileNameLen];
        readFully(fileName);
        current.entry.setName(entryEncoding.decode(fileName), fileName);

        byte[] extraData = new byte[extraLen];
        readFully(extraData);
        current.entry.setExtra(extraData);

        if (!hasUTF8Flag && useUnicodeExtraFields) {
            ZipUtil.setNameAndCommentFromExtraFields(current.entry, fileName,
                                                     null);
        }

        processZip64Extra(size, cSize);
        return current.entry;
    }

    /**
     * Records whether a Zip64 extra is present and sets the size
     * information from it if sizes are 0xFFFFFFFF and the entry
     * doesn't use a data descriptor.
     */
    private void processZip64Extra(ZipLong size, ZipLong cSize) {
        Zip64ExtendedInformationExtraField z64 =
            (Zip64ExtendedInformationExtraField)
            current.entry.getExtraField(Zip64ExtendedInformationExtraField
                                        .HEADER_ID);
        current.usesZip64 = z64 != null;
        if (!current.hasDataDescriptor) {
            if (current.usesZip64 && (cSize.equals(ZipLong.ZIP64_MAGIC)
                                      || size.equals(ZipLong.ZIP64_MAGIC))
                ) {
                current.entry.setCompressedSize(z64.getCompressedSize() // z64 cannot be null here
                                                .getLongValue());
                current.entry.setSize(z64.getSize().getLongValue());
            } else {
                current.entry.setCompressedSize(cSize.getValue());
                current.entry.setSize(size.getValue());
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    public ArchiveEntry getNextEntry() throws IOException {
        return getNextZipEntry();
    }

    /**
     * Whether this class is able to read the given entry.
     *
     * <p>May return false if it is set up to use encryption or a
     * compression method that hasn't been implemented yet.</p>
     * @since Apache Commons Compress 1.1
     */
    @Override
    public boolean canReadEntryData(ArchiveEntry ae) {
        if (ae instanceof ZipArchiveEntry) {
            ZipArchiveEntry ze = (ZipArchiveEntry) ae;
            return ZipUtil.canHandleEntryData(ze)
                && supportsDataDescriptorFor(ze);

        }
        return false;
    }

    @Override
    public int read(byte[] buffer, int start, int length) throws IOException {
        if (closed) {
            throw new IOException("The stream is closed");
        }
        if (inf.finished() || current == null) {
            return -1;
        }

        // avoid int overflow, check null buffer
        if (start <= buffer.length && length >= 0 && start >= 0
            && buffer.length - start >= length) {
            ZipUtil.checkRequestedFeatures(current.entry);
            if (!supportsDataDescriptorFor(current.entry)) {
                throw new UnsupportedZipFeatureException(UnsupportedZipFeatureException
                                                         .Feature
                                                         .DATA_DESCRIPTOR,
                                                         current.entry);
            }

            if (current.entry.getMethod() == ZipArchiveOutputStream.ZSTD) {
                return readZstd(buffer, start, length);
            }
            if (current.entry.getMethod() == ZipArchiveOutputStream.STORED) {
                return readStored(buffer, start, length);
            }
            return readDeflated(buffer, start, length);
        }
        throw new ArrayIndexOutOfBoundsException();
    }

    /**
     * Implementation of read for STORED entries.
     */
    private int readStored(byte[] buffer, int start, int length)
        throws IOException {

        if (current.hasDataDescriptor) {
            if (lastStoredEntry == null) {
                readStoredEntry();
            }
            return lastStoredEntry.read(buffer, start, length);
        }

        long csize = current.entry.getSize();
        if (current.bytesRead >= csize) {
            return -1;
        }

        if (buf.offsetInBuffer >= buf.lengthOfLastRead) {
            buf.offsetInBuffer = 0;
            if ((buf.lengthOfLastRead = in.read(buf.buf)) == -1) {
                return -1;
            }
            count(buf.lengthOfLastRead);
            current.bytesReadFromStream += buf.lengthOfLastRead;
        }

        int toRead = length > buf.lengthOfLastRead
            ? buf.lengthOfLastRead - buf.offsetInBuffer
            : length;
        if ((csize - current.bytesRead) < toRead) {
            // if it is smaller than toRead then it fits into an int
            toRead = (int) (csize - current.bytesRead);
        }
        System.arraycopy(buf.buf, buf.offsetInBuffer, buffer, start, toRead);
        buf.offsetInBuffer += toRead;
        current.bytesRead += toRead;
        crc.update(buffer, start, toRead);
        return toRead;
    }

    /**
     * Implementation of read for DEFLATED entries.
     */
    private int readDeflated(byte[] buffer, int start, int length)
        throws IOException {
        if (inf.needsInput()) {
            fill();
            if (buf.lengthOfLastRead > 0) {
                current.bytesReadFromStream += buf.lengthOfLastRead;
            }
        }
        int read = 0;
        try {
            read = inf.inflate(buffer, start, length);
        } catch (DataFormatException e) {
            throw new ZipException(e.getMessage());
        }
        if (read == 0) {
            if (inf.finished()) {
                return -1;
            } else if (buf.lengthOfLastRead == -1) {
                throw new IOException("Truncated ZIP file");
            }
        }
        crc.update(buffer, start, read);
        return read;
    }

    /**
     * Implementation of read for ZSTD (method 93) entries. The entry is a streamed zstd frame followed by
     * a ZIP data descriptor (the compressed size is NOT in the local header). With the native codec we
     * stream-decode at constant memory, pushing back any bytes read past the frame end; without it we fall
     * back to the pure-Java incremental decoder, which decodes the whole frame into a buffer.
     */
    private int readZstd(byte[] buffer, int start, int length) throws IOException {
        if (!zstdEntryStarted) {
            zstdEntryStarted = true;
            if (com.paranoiaworks.sse.NativeZstd.isNativeCodeAvailable()) {
                zstdDec = new com.paranoiaworks.sse.NativeZstd.StreamDecompressor();
                zstdIn = new byte[ZSTD_READ_CHUNK];
                zstdInPos = zstdInLen = 0;
                zstdOut = EMPTY_BYTES; zstdOutPos = zstdOutLen = 0;
                zstdFrameDone = false;
            } else {
                // pure-Java fallback: stream the frame at constant memory (no whole-frame buffer, so no
                // ~2 GB ceiling); like the native path it leaves `in` right after the frame on end.
                zstdFallbackDec = com.paranoiaworks.sse.ZstdFallback.newStreamDecoder(in);
                if (zstdFallbackDec == null) {
                    throw new IOException("zstd decompression unavailable for entry " + current.entry.getName());
                }
            }
        }
        if (zstdDec == null) {                 // fallback: stream from the pure-Java decoder
            int r;
            try {
                r = zstdFallbackDec.read(buffer, start, length);
            } finally {
                // Count the compressed bytes the decoder pulled from `in`, so getBytesRead() advances and
                // decrypt progress moves during a large fallback decode (mirrors the native branch's count()) -
                // also when the frame turns out damaged: a salvage searches on from the true position.
                long consumed = zstdFallbackDec.takeInputConsumed();
                if (consumed > 0) { count(consumed); current.bytesReadFromStream += consumed; }
            }
            if (r > 0) { crc.update(buffer, start, r); current.bytesRead += r; }
            return r;
        }
        // native streaming: refill the pending decompressed-output buffer when exhausted, then serve
        while (zstdOutPos >= zstdOutLen) {
            if (zstdFrameDone) {
                return -1;
            }
            if (zstdInPos >= zstdInLen) {
                zstdInLen = in.read(zstdIn);
                zstdInPos = 0;
                if (zstdInLen <= 0) {
                    throw new IOException("Truncated zstd entry: " + current.entry.getName());
                }
                count(zstdInLen);
                current.bytesReadFromStream += zstdInLen;
            }
            zstdOut = zstdDec.update(zstdIn, zstdInPos, zstdInLen - zstdInPos);
            zstdInPos += zstdDec.lastConsumed();
            if (zstdDec.frameComplete()) {
                zstdFrameDone = true;
                int leftover = zstdInLen - zstdInPos;       // data descriptor + next entry
                if (leftover > 0) {
                    pushback(zstdIn, zstdInPos, leftover);
                    current.bytesReadFromStream -= leftover;
                }
            }
            zstdOutPos = 0; zstdOutLen = zstdOut.length;
        }
        int n = Math.min(length, zstdOutLen - zstdOutPos);
        System.arraycopy(zstdOut, zstdOutPos, buffer, start, n);
        zstdOutPos += n;
        crc.update(buffer, start, n);
        current.bytesRead += n;
        return n;
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            in.close();
            inf.end();
        }
    }

    /**
     * Skips over and discards value bytes of data from this input
     * stream.
     *
     * <p>This implementation may end up skipping over some smaller
     * number of bytes, possibly 0, if and only if it reaches the end
     * of the underlying stream.</p>
     *
     * <p>The actual number of bytes skipped is returned.</p>
     *
     * @param value the number of bytes to be skipped.
     * @return the actual number of bytes skipped.
     * @throws IOException - if an I/O error occurs.
     * @throws IllegalArgumentException - if value is negative.
     */
    @Override
    public long skip(long value) throws IOException {
        if (value >= 0) {
            long skipped = 0;
            byte[] b = new byte[1024];
            while (skipped < value) {
                long rem = value - skipped;
                int x = read(b, 0, (int) (b.length > rem ? rem : b.length));
                if (x == -1) {
                    return skipped;
                }
                skipped += x;
            }
            return skipped;
        }
        throw new IllegalArgumentException();
    }

    /**
     * Checks if the signature matches what is expected for a zip file.
     * Does not currently handle self-extracting zips which may have arbitrary
     * leading content.
     * 
     * @param signature
     *            the bytes to check
     * @param length
     *            the number of bytes to check
     * @return true, if this stream is a zip archive stream, false otherwise
     */
    public static boolean matches(byte[] signature, int length) {
        if (length < ZipArchiveOutputStream.LFH_SIG.length) {
            return false;
        }

        return checksig(signature, ZipArchiveOutputStream.LFH_SIG) // normal file
            || checksig(signature, ZipArchiveOutputStream.EOCD_SIG); // empty zip
    }

    private static boolean checksig(byte[] signature, byte[] expected){
        for (int i = 0; i < expected.length; i++) {
            if (signature[i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Closes the current ZIP archive entry and positions the underlying
     * stream to the beginning of the next entry. All per-entry variables
     * and data structures are cleared.
     * <p>
     * If the compressed size of this entry is included in the entry header,
     * then any outstanding bytes are simply skipped from the underlying
     * stream without uncompressing them. This allows an entry to be safely
     * closed even if the compression method is unsupported.
     * <p>
     * In case we don't know the compressed size of this entry or have
     * already buffered too much data from the underlying stream to support
     * uncompression, then the uncompression process is completed and the
     * end position of the stream is adjusted based on the result of that
     * process.
     *
     * @throws IOException if an error occurs
     */
    private void closeEntry() throws IOException {
        if (closed) {
            throw new IOException("The stream is closed");
        }
        if (current == null) {
            return;
        }

        // Ensure all entry bytes are read
        if (current.bytesReadFromStream <= current.entry.getCompressedSize()
            && !current.hasDataDescriptor) {
            drainCurrentEntryData();
        } else if (current.entry.getMethod() == ZipArchiveOutputStream.ZSTD) {
            // streamed zstd: read to the frame end. readZstd() already pushed back any over-read (native
            // path) or left `in` exactly after the frame (fallback path), so there is nothing to push back.
            skip(Long.MAX_VALUE);
        } else {
            skip(Long.MAX_VALUE);

            long inB =
                current.entry.getMethod() == ZipArchiveOutputStream.DEFLATED
                ? getBytesInflated() : current.bytesRead;

            // this is at most a single read() operation and can't
            // exceed the range of int
            int diff = (int) (current.bytesReadFromStream - inB);

            // Pushback any required bytes
            if (diff > 0) {
                pushback(buf.buf, buf.lengthOfLastRead - diff, diff);
            }
        }

        if (lastStoredEntry == null && current.hasDataDescriptor) {
            readDataDescriptor();
        }

        resetEntryState();
    }

    /** Forgets the current entry: its decoder, buffers and checksum. */
    private void resetEntryState() {
        inf.reset();
        buf.reset();
        crc.reset();
        current = null;
        lastStoredEntry = null;
        zstdFallbackDec = null;   // pure-Java, no native handle to free; drop the reference for the next entry
        if (zstdDec != null) { zstdDec.close(); zstdDec = null; }
        zstdEntryStarted = false;
        zstdIn = null; zstdOut = null;
        zstdInPos = zstdInLen = zstdOutPos = zstdOutLen = 0;
        zstdFrameDone = false;
    }

    // ---- Salvage of a damaged archive (Paranoia Works) ----------------------------------------------------------
    //
    // The stream above reads entry after entry and has no way past a broken one. These let a reader keep what it
    // can: abandon the broken entry, find the next record that looks genuine, and at the end read the archive's
    // own list of entries to learn what could not be found. An intact archive never needs any of it.

    /** Decides whether a record found by {@link #skipToNextEntry} belongs to the archive being read. */
    public interface EntryNameFilter {
        boolean accept(String name);
    }

    /** {@link #skipToNextEntry}: the stream ended first. */
    public static final int SKIP_END = 0;
    /** {@link #skipToNextEntry}: a local file header was found; getNextZipEntry() reads it. */
    public static final int SKIP_FOUND_ENTRY = 1;
    /** {@link #skipToNextEntry}: the central directory was found; readCentralDirectory() reads it. */
    public static final int SKIP_FOUND_CENTRAL_DIRECTORY = 2;

    /**
     * Whether the last getNextZipEntry() that returned null stopped at something that is neither a local file
     * header nor the central directory: the archive is damaged there, it has not ended.
     */
    public boolean stoppedAtUnexpectedRecord() {
        return unexpectedRecord;
    }

    /** Whether the last getNextZipEntry() that returned null stopped at the central directory. */
    public boolean reachedCentralDirectory() {
        return hitCentralDirectory;
    }

    /**
     * Where the local file header of the entry getNextZipEntry() returned last starts, as getBytesRead() counts -
     * the offset the archive's central directory gives for it, unless the header was found inside something else.
     */
    public long getLocalHeaderOffset() {
        return localHeaderOffset;
    }

    /**
     * Abandons the current entry - its data failed to decode, or getNextZipEntry() failed or stopped at an
     * unexpected record - and searches for the next local file header or central directory header that looks
     * genuine and whose name {@code filter} accepts. Only for a stream constructed salvageable.
     * <p>
     * The search starts at {@code searchFrom} (an offset in the archive, as {@link #getBytesRead()} counts),
     * or at the oldest byte still remembered when that is further back: a damaged entry's decoder may have read
     * well past the entry's real end, through the header that follows it. A found record sits at
     * getBytesRead() on return; to search on past it, pass that + 1.
     *
     * @return {@link #SKIP_FOUND_ENTRY}, {@link #SKIP_FOUND_CENTRAL_DIRECTORY} or {@link #SKIP_END}
     */
    public int skipToNextEntry(EntryNameFilter filter, long searchFrom) throws IOException {
        if (closed) {
            throw new IOException("The stream is closed");
        }
        if (history == null) {
            throw new IllegalStateException("not a salvageable stream");
        }
        if (current != null) {
            resetEntryState();   // whatever its decoder holds unread is in the history too
        }
        unexpectedRecord = false;
        hitCentralDirectory = false;

        // Go back: the pushback buffer holds what follows getBytesRead() already, so handing back the
        // remembered bytes in front of it makes the stream continue from the start of the search.
        long from = Math.max(searchFrom, history.oldest());
        long now = getBytesRead();
        if (from < now && now <= history.position()) {
            byte[] back = new byte[(int) (now - from)];
            history.copy(from, back);
            pushback(back, 0, back.length);
        }

        byte[] win = new byte[CFH_LEN + SKIP_MAX_NAME + SKIP_SCAN_CHUNK];
        int len = 0;
        boolean eof = false;
        while (true) {
            if (!eof) {
                int r = in.read(win, len, Math.min(SKIP_SCAN_CHUNK, win.length - len));
                if (r < 0) {
                    eof = true;
                } else {
                    count(r);
                    len += r;
                }
            }
            int keepFrom = -1;
            for (int i = 0; i + WORD <= len; i++) {
                if (win[i] != 'P' || win[i + 1] != 'K') {
                    continue;
                }
                int found = win[i + 2] == 3 && win[i + 3] == 4 ? SKIP_FOUND_ENTRY
                    : win[i + 2] == 1 && win[i + 3] == 2 ? SKIP_FOUND_CENTRAL_DIRECTORY : SKIP_END;
                if (found == SKIP_END) {
                    continue;
                }
                // a central directory header is a local one with "version made by" inserted after the signature
                int fixed = found == SKIP_FOUND_ENTRY ? LFH_LEN : CFH_LEN;
                int base = found == SKIP_FOUND_ENTRY ? i : i + SHORT;
                if (i + fixed > len) {
                    keepFrom = i;
                    break;
                }
                int needed = ZipShort.getValue(win, base + 4);
                int flags = ZipShort.getValue(win, base + 6);
                int method = ZipShort.getValue(win, base + 8);
                int nameLen = ZipShort.getValue(win, base + 26);
                if (needed > 63 || (flags & 1) != 0
                    || (method != ZipArchiveOutputStream.STORED && method != ZipArchiveOutputStream.DEFLATED
                        && method != ZipArchiveOutputStream.ZSTD)
                    || nameLen == 0 || nameLen > SKIP_MAX_NAME) {
                    continue;
                }
                if (i + fixed + nameLen > len) {
                    keepFrom = i;
                    break;
                }
                byte[] rawName = new byte[nameLen];
                System.arraycopy(win, i + fixed, rawName, 0, nameLen);
                String name;
                try {
                    name = (GeneralPurposeBit.parse(win, base + 6).usesUTF8ForNames()
                            ? ZipEncodingHelper.UTF8_ZIP_ENCODING : zipEncoding).decode(rawName);
                } catch (IOException e) {
                    continue;
                }
                if (!filter.accept(name)) {
                    continue;
                }
                pushback(win, i, len - i);
                return found;
            }
            if (eof) {
                return SKIP_END;
            }
            if (keepFrom < 0) {
                keepFrom = Math.max(0, len - (WORD - 1));   // the tail may hold the start of a signature
            }
            System.arraycopy(win, keepFrom, win, 0, len - keepFrom);
            len -= keepFrom;
        }
    }

    /**
     * Reads the central directory the stream is at - after getNextZipEntry() returned null there, or
     * skipToNextEntry() found it - and returns what it lists: each name with the offset of its local file header
     * ({@link ZipConstants#ZIP64_MAGIC} when that is in a ZIP64 field). Stops quietly at the first record that is
     * not a central directory header, so a damaged directory yields what precedes the damage.
     */
    public Map<String, Long> readCentralDirectory() throws IOException {
        Map<String, Long> entries = new LinkedHashMap<String, Long>();
        byte[] cfh = new byte[CFH_LEN];
        try {
            while (true) {
                readFully(cfh);
                if (!ZipLong.CFH_SIG.equals(new ZipLong(cfh))) {
                    break;
                }
                byte[] rawName = new byte[ZipShort.getValue(cfh, 28)];
                readFully(rawName);
                readFully(new byte[ZipShort.getValue(cfh, 30) + ZipShort.getValue(cfh, 32)]);   // extra + comment
                try {
                    entries.put((GeneralPurposeBit.parse(cfh, 8).usesUTF8ForNames()
                                 ? ZipEncodingHelper.UTF8_ZIP_ENCODING : zipEncoding).decode(rawName),
                                ZipLong.getValue(cfh, 42));
                } catch (IOException e) {
                    // an undecodable name is still not one this stream will see again; skip it
                }
            }
        } catch (EOFException e) {
            // the directory is cut short; what was read stands
        }
        hitCentralDirectory = true;
        return entries;
    }

    /** Passes reads through and remembers the last bytes, so a salvage can search them again. */
    private static final class HistoryInputStream extends FilterInputStream {
        private final byte[] ring;
        private long position = 0;   // bytes read through so far

        HistoryInputStream(InputStream in, int size) {
            super(in);
            ring = new byte[size];
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                ring[(int) (position++ % ring.length)] = (byte) b;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            for (int done = 0; done < n; ) {
                int at = (int) ((position + done) % ring.length);
                int k = Math.min(n - done, ring.length - at);
                System.arraycopy(b, off + done, ring, at, k);
                done += k;
            }
            if (n > 0) {
                position += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            // through read(), so nothing escapes the history
            byte[] scratch = new byte[(int) Math.min(n, 8192)];
            long skipped = 0;
            while (skipped < n) {
                int r = read(scratch, 0, (int) Math.min(scratch.length, n - skipped));
                if (r < 0) {
                    break;
                }
                skipped += r;
            }
            return skipped;
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        long position() {
            return position;
        }

        /** The offset of the oldest byte still remembered. */
        long oldest() {
            return Math.max(0, position - ring.length);
        }

        /** Copies the remembered bytes from offset {@code from} on into {@code dst}. */
        void copy(long from, byte[] dst) {
            for (int done = 0; done < dst.length; ) {
                int at = (int) ((from + done) % ring.length);
                int k = Math.min(dst.length - done, ring.length - at);
                System.arraycopy(ring, at, dst, done, k);
                done += k;
            }
        }
    }

    /**
     * Read all data of the current entry from the underlying stream
     * that hasn't been read, yet.
     */
    private void drainCurrentEntryData() throws IOException {
        long remaining = current.entry.getCompressedSize()
            - current.bytesReadFromStream;
        while (remaining > 0) {
            long n = in.read(buf.buf, 0, (int) Math.min(buf.buf.length,
                                                        remaining));
            if (n < 0) {
                throw new EOFException(
                                       "Truncated ZIP entry: " + current.entry.getName());
            } else {
                count(n);
                remaining -= n;
            }
        }
    }

    /**
     * Get the number of bytes Inflater has actually processed.
     *
     * <p>for Java &lt; Java7 the getBytes* methods in
     * Inflater/Deflater seem to return unsigned ints rather than
     * longs that start over with 0 at 2^32.</p>
     *
     * <p>The stream knows how many bytes it has read, but not how
     * many the Inflater actually consumed - it should be between the
     * total number of bytes read for the entry and the total number
     * minus the last read operation.  Here we just try to make the
     * value close enough to the bytes we've read by assuming the
     * number of bytes consumed must be smaller than (or equal to) the
     * number of bytes read but not smaller by more than 2^32.</p>
     */
    private long getBytesInflated() {
        long inB = inf.getBytesRead();
        if (current.bytesReadFromStream >= TWO_EXP_32) {
            while (inB + TWO_EXP_32 <= current.bytesReadFromStream) {
                inB += TWO_EXP_32;
            }
        }
        return inB;
    }

    private void fill() throws IOException {
        if (closed) {
            throw new IOException("The stream is closed");
        }
        if ((buf.lengthOfLastRead = in.read(buf.buf)) > 0) {
            count(buf.lengthOfLastRead);
            inf.setInput(buf.buf, 0, buf.lengthOfLastRead);
        }
    }

    private void readFully(byte[] b) throws IOException {
        int count = 0, x = 0;
        while (count != b.length) {
            count += x = in.read(b, count, b.length - count);
            if (x == -1) {
                throw new EOFException();
            }
            count(x);
        }
    }

    private void readDataDescriptor() throws IOException {
        byte[] b = new byte[WORD];
        readFully(b);
        ZipLong val = new ZipLong(b);
        if (ZipLong.DD_SIG.equals(val)) {
            // data descriptor with signature, skip sig
            readFully(b);
            val = new ZipLong(b);
        }
        current.entry.setCrc(val.getValue());

        // When the local header carried a ZIP64 extra field the sizes are ALWAYS eight bytes each
        // (APPNOTE 4.3.9.2; our own writer always pairs them) - read them deterministically. The
        // signature-peek heuristic below could otherwise (~1 in 2^31 per entry) mistake a >= 4 GiB
        // uncompressed size whose low 32 bits equal a record signature for 4-byte fields and derail
        // the whole stream on the next getNextZipEntry().
        if (current.usesZip64) {
            b = new byte[2 * DWORD];
            readFully(b);
            current.entry.setCompressedSize(ZipEightByteInteger.getLongValue(b));
            current.entry.setSize(ZipEightByteInteger.getLongValue(b, DWORD));
            return;
        }

        // if there is a ZIP64 extra field, sizes are eight bytes
        // each, otherwise four bytes each.  Unfortunately some
        // implementations - namely Java7 - use eight bytes without
        // using a ZIP64 extra field -
        // http://bugs.sun.com/bugdatabase/view_bug.do?bug_id=7073588

        // just read 16 bytes and check whether bytes nine to twelve
        // look like one of the signatures of what could follow a data
        // descriptor (ignoring archive decryption headers for now).
        // If so, push back eight bytes and assume sizes are four
        // bytes, otherwise sizes are eight bytes each.
        b = new byte[2 * DWORD];
        readFully(b);
        ZipLong potentialSig = new ZipLong(b, DWORD);
        if (potentialSig.equals(ZipLong.CFH_SIG)
            || potentialSig.equals(ZipLong.LFH_SIG)) {
            pushback(b, DWORD, DWORD);
            current.entry.setCompressedSize(ZipLong.getValue(b));
            current.entry.setSize(ZipLong.getValue(b, WORD));
        } else {
            current.entry
                .setCompressedSize(ZipEightByteInteger.getLongValue(b));
            current.entry.setSize(ZipEightByteInteger.getLongValue(b, DWORD));
        }
    }

    /**
     * Whether this entry requires a data descriptor this library can work with.
     *
     * @return true if allowStoredEntriesWithDataDescriptor is true,
     * the entry doesn't require any data descriptor or the method is
     * DEFLATED.
     */
    private boolean supportsDataDescriptorFor(ZipArchiveEntry entry) {
        return allowStoredEntriesWithDataDescriptor ||
            !entry.getGeneralPurposeBit().usesDataDescriptor()
            || entry.getMethod() == ZipArchiveEntry.DEFLATED
            || entry.getMethod() == ZipArchiveOutputStream.ZSTD;
    }

    /**
     * Caches a stored entry that uses the data descriptor.
     *
     * <ul>
     *   <li>Reads a stored entry until the signature of a local file
     *     header, central directory header or data descriptor has been
     *     found.</li>
     *   <li>Stores all entry data in lastStoredEntry.</p>
     *   <li>Rewinds the stream to position at the data
     *     descriptor.</li>
     *   <li>reads the data descriptor</li>
     * </ul>
     *
     * <p>After calling this method the entry should know its size,
     * the entry's data is cached and the stream is positioned at the
     * next local file or central directory header.</p>
     */
    private void readStoredEntry() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int off = 0;
        boolean done = false;

        // length of DD without signature
        int ddLen = current.usesZip64 ? WORD + 2 * DWORD : 3 * WORD;

        while (!done) {
            int r = in.read(buf.buf, off,
                            ZipArchiveOutputStream.BUFFER_SIZE - off);
            if (r <= 0) {
                // read the whole archive without ever finding a
                // central directory
                throw new IOException("Truncated ZIP file");
            }
            if (r + off < 4) {
                // buf is too small to check for a signature, loop
                off += r;
                continue;
            }

            done = bufferContainsSignature(bos, off, r, ddLen);
            if (!done) {
                off = cacheBytesRead(bos, off, r, ddLen);
            }
        }

        byte[] b = bos.toByteArray();
        lastStoredEntry = new ByteArrayInputStream(b);
    }

    private static final byte[] LFH = ZipLong.LFH_SIG.getBytes();
    private static final byte[] CFH = ZipLong.CFH_SIG.getBytes();
    private static final byte[] DD = ZipLong.DD_SIG.getBytes();

    /**
     * Checks whether the current buffer contains the signature of a
     * &quot;data decsriptor&quot;, &quot;local file header&quot; or
     * &quot;central directory entry&quot;.
     *
     * <p>If it contains such a signature, reads the data descriptor
     * and positions the stream right after the data descriptor.</p>
     */
    private boolean bufferContainsSignature(ByteArrayOutputStream bos,
                                            int offset, int lastRead,
                                            int expectedDDLen)
        throws IOException {
        boolean done = false;
        int readTooMuch = 0;
        for (int i = 0; !done && i < lastRead - 4; i++) {
            if (buf.buf[i] == LFH[0] && buf.buf[i + 1] == LFH[1]) {
                if ((buf.buf[i + 2] == LFH[2] && buf.buf[i + 3] == LFH[3])
                    || (buf.buf[i] == CFH[2] && buf.buf[i + 3] == CFH[3])) {
                    // found a LFH or CFH:
                    readTooMuch = offset + lastRead - i - expectedDDLen;
                    done = true;
                }
                else if (buf.buf[i + 2] == DD[2] && buf.buf[i + 3] == DD[3]) {
                    // found DD:
                    readTooMuch = offset + lastRead - i;
                    done = true;
                }
                if (done) {
                    // * push back bytes read in excess as well as the data
                    //   descriptor
                    // * copy the remaining bytes to cache
                    // * read data descriptor
                    pushback(buf.buf, offset + lastRead - readTooMuch,
                             readTooMuch);
                    bos.write(buf.buf, 0, i);
                    readDataDescriptor();
                }
            }
        }
        return done;
    }

    /**
     * If the last read bytes could hold a data descriptor and an
     * incomplete signature then save the last bytes to the front of
     * the buffer and cache everything in front of the potential data
     * descriptor into the given ByteArrayOutputStream.
     *
     * <p>Data descriptor plus incomplete signature (3 bytes in the
     * worst case) can be 20 bytes max.</p>
     */
    private int cacheBytesRead(ByteArrayOutputStream bos, int offset,
                               int lastRead, int expecteDDLen) {
        final int cacheable = offset + lastRead - expecteDDLen - 3;
        if (cacheable > 0) {
            bos.write(buf.buf, 0, cacheable);
            System.arraycopy(buf.buf, cacheable, buf.buf, 0,
                             expecteDDLen + 3);
            offset = expecteDDLen + 3;
        } else {
            offset += lastRead;
        }
        return offset;
    }

    private void pushback(byte[] buf, int offset, int length)
        throws IOException {
        ((PushbackInputStream) in).unread(buf, offset, length);
        pushedBackBytes(length);
    }

    /**
     * Structure collecting information for the entry that is
     * currently being read.
     */
    private static final class CurrentEntry {
        /**
         * Current ZIP entry.
         */
        private final ZipArchiveEntry entry = new ZipArchiveEntry();
        /**
         * Does the entry use a data descriptor?
         */
        private boolean hasDataDescriptor;
        /**
         * Does the entry have a ZIP64 extended information extra field.
         */
        private boolean usesZip64;
        /**
         * Number of bytes of entry content read by the client if the
         * entry is STORED.
         */
        private long bytesRead;
        /**
         * Number of bytes of entry content read so from the stream.
         *
         * <p>This may be more than the actual entry's length as some
         * stuff gets buffered up and needs to be pushed back when the
         * end of the entry has been reached.</p>
         */
        private long bytesReadFromStream;
    }

    /**
     * Contains a temporary buffer used to read from the wrapped
     * stream together with some information needed for internal
     * housekeeping.
     */
    private static final class Buffer {
        /**
         * Buffer used as temporary buffer when reading from the stream.
         */
        private final byte[] buf = new byte[ZipArchiveOutputStream.BUFFER_SIZE];
        /**
         * {@link #buf buf} may contain data the client hasnt read, yet,
         * this is the first byte that hasn't been read so far.
         */
        private int offsetInBuffer = 0;
        /**
         * Number of bytes read from the wrapped stream into {@link #buf
         * buf} with the last read operation.
         */
        private int lengthOfLastRead = 0;
        /**
         * Reset internal housekeeping.
         */
        private void reset() {
            offsetInBuffer = lengthOfLastRead = 0;
        }
    }
}
