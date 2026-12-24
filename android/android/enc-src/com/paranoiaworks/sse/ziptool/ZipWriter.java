package com.paranoiaworks.sse.ziptool;

import com.paranoiaworks.sse.NativeZstd;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Writes a standard ZIP archive (PKWARE APPNOTE): Stored, Deflate and - only when asked for -
 * Zstandard (method 93). Independent of the File Encryptor's .enc engine.
 * <ul>
 *   <li>With a password ({@link #setPassword}) every file is encrypted with WinZip AES-256, as AE-2
 *       ({@link ZipEncryption}); folders are not.</li>
 *   <li>Names are UTF-8 with the language-encoding flag (bit 11) set.</li>
 *   <li>Folders and empty files are Stored. Everything else follows the mode: Store, Deflate, Auto
 *       (Stored for already-compressed file types, Deflate otherwise) or Zstandard.</li>
 *   <li>On a patchable sink the local header is completed after the data (no data descriptors, one
 *       read of every file). On a stream sink Deflate/zstd entries use data descriptors and Stored
 *       files are read twice (CRC first) - Stored entries with a data descriptor break common
 *       readers (java.util.zip.ZipInputStream among them).</li>
 *   <li>ZIP64 is used only where a size, offset or the entry count needs it.</li>
 *   <li>Times: DOS time (local) plus the UTC "UT" extra field (0x5455).</li>
 * </ul>
 * Not thread-safe. The caller owns the sink: {@link #finish()} writes the central directory,
 * {@link #close()} releases the codecs, neither closes the sink.
 *
 * @author Paranoia Works
 */
public final class ZipWriter implements Closeable {

    public static final int STORED = 0;
    public static final int DEFLATED = 8;
    public static final int ZSTD = 93;

    /** Compression modes - the same codes as the File Encryptor's compression picker. */
    public static final int MODE_STORE = 0;
    public static final int MODE_DEFLATE = 1;
    public static final int MODE_AUTO = 2;
    public static final int MODE_ZSTD = 3;

    static final long ZIP64_MAGIC = 0xFFFFFFFFL;
    static final int ZIP64_MAGIC_SHORT = 0xFFFF;
    /** Files at least this large get a ZIP64 extra in their local header up front. Deflate and zstd
     *  can grow incompressible data slightly, so the reserve starts 8 MiB below 4 GiB. */
    static final long ZIP64_LOCAL_THRESHOLD = ZIP64_MAGIC - (8L << 20);

    static final int LFH_SIG = 0x04034b50;
    static final int CFH_SIG = 0x02014b50;
    static final int DD_SIG = 0x08074b50;
    static final int EOCD_SIG = 0x06054b50;
    static final int ZIP64_EOCD_SIG = 0x06064b50;
    static final int ZIP64_LOCATOR_SIG = 0x07064b50;

    static final int FLAG_ENCRYPTED = 0x0001;
    static final int FLAG_DATA_DESCRIPTOR = 0x0008;
    static final int FLAG_UTF8 = 0x0800;

    /** Version made by: Unix host (3), APPNOTE 6.3 (63). */
    static final int VERSION_MADE_BY = (3 << 8) | 63;

    private static final int UNIX_FILE_MODE = 0100644;
    private static final int UNIX_DIR_MODE = 040755;
    private static final int DOS_DIR_ATTRIBUTE = 0x10;

    /** A source the writer may open more than once (a Stored file on a stream sink is read twice). */
    public interface Input {
        InputStream open() throws IOException;
    }

    private static final class CentralRecord {
        byte[] name;
        int versionNeeded;
        int flags;
        int method;             // as written: 99 for an AES entry
        int actualMethod;       // the compression (inside AES, if encrypted)
        boolean aes;
        long dosTime;
        long unixTime;      // seconds for the UT extra, or -1
        long crc;
        long compressedSize;
        long size;
        long offset;
        int externalAttributes;
    }

    private final ZipSink sink;
    private final int mode;
    private final ZipProgress progress;
    private final List<CentralRecord> records = new ArrayList<CentralRecord>();
    private final Set<String> names = new HashSet<String>();
    private final byte[] buf = new byte[1 << 16];
    private final byte[] codecOut = new byte[1 << 16];
    private final CRC32 crc32 = new CRC32();

    private String incompressible = "";
    private int deflateLevel = Deflater.DEFAULT_COMPRESSION;
    private int zstdLevel = 3;
    private int zstdWorkers = 0;
    private Deflater deflater;
    private NativeZstd.StreamCompressor zstd;
    private boolean finished;
    private byte[] password;
    private SecureRandom random;
    private ZipEncryption.AesEncryptor entryAes;    // the file being written, if encrypted

    public ZipWriter(ZipSink sink, int mode, ZipProgress progress) {
        this.sink = sink;
        this.mode = mode;
        this.progress = progress != null ? progress : ZipProgress.NONE;
    }

    /** File extensions stored without compression in {@link #MODE_AUTO}, as "|jpg|mp4|zip|" (lower case). */
    public void setIncompressibleExtensions(String pipeSeparated) {
        this.incompressible = pipeSeparated != null ? pipeSeparated.toLowerCase(Locale.ROOT) : "";
    }

    public void setDeflateLevel(int level) {
        this.deflateLevel = level;
    }

    public void setZstdLevel(int level) {
        this.zstdLevel = level;
    }

    public void setZstdWorkers(int workers) {
        this.zstdWorkers = workers;
    }

    /**
     * Encrypts every file added from now on with AES-256 (WinZip AE-2) under this password - its UTF-8 bytes
     * ({@link ZipEncryption#passwordBytes}). The writer keeps the array: the caller wipes it after the job.
     */
    public void setPassword(byte[] utf8Password) {
        this.password = utf8Password;
    }

    public boolean isEncrypting() {
        return password != null;
    }

    /** The method {@link #addFile} will use for this entry. */
    public int methodFor(String entryName, long size) {
        if (size == 0) return STORED;
        switch (mode) {
            case MODE_STORE:
                return STORED;
            case MODE_DEFLATE:
                return DEFLATED;
            case MODE_ZSTD:
                return NativeZstd.isNativeCodeAvailable() ? ZSTD : DEFLATED;
            default:
                return isIncompressible(entryName) ? STORED : DEFLATED;
        }
    }

    /** True when the entry is read twice (Stored on a stream sink, unencrypted): its size counts twice in the progress. */
    public boolean needsPrePass(int method) {
        return method == STORED && !sink.canPatch() && password == null;
    }

    private boolean isIncompressible(String entryName) {
        int slash = entryName.lastIndexOf('/');
        String leaf = entryName.substring(slash + 1);
        int dot = leaf.lastIndexOf('.');
        if (dot < 0 || dot == leaf.length() - 1) return false;
        String ext = leaf.substring(dot + 1).toLowerCase(Locale.ROOT);
        return incompressible.contains("|" + ext + "|");
    }

    /** A folder entry; {@code name} ends with '/' (added if missing). */
    public void addDirectory(String name, long lastModified) throws IOException {
        if (!name.endsWith("/")) name = name + "/";
        CentralRecord r = newRecord(name, lastModified);
        r.method = STORED;
        r.versionNeeded = 10;
        r.flags = FLAG_UTF8;
        r.crc = 0;
        r.size = 0;
        r.compressedSize = 0;
        r.externalAttributes = (UNIX_DIR_MODE << 16) | DOS_DIR_ATTRIBUTE;
        r.offset = sink.position();
        byte[] extra = localExtra(r, false);
        writeLocalHeader(r, r.crc, r.compressedSize, r.size, extra, false);
        records.add(r);
    }

    /**
     * A file entry of {@code size} bytes. The input must deliver exactly that many bytes (and, read a
     * second time, the same ones); otherwise the file changed while it was being compressed and
     * {@link ZipToolException.Kind#SOURCE_CHANGED} is thrown.
     */
    public void addFile(String name, long size, long lastModified, Input input) throws IOException {
        if (name.endsWith("/")) throw new IllegalArgumentException("file name ends with '/': " + name);
        CentralRecord r = newRecord(name, lastModified);
        final int method = methodFor(name, size);          // the compression - inside AES when encrypting
        r.actualMethod = method;
        r.aes = password != null;
        r.method = r.aes ? ZipEncryption.AES_METHOD : method;
        r.externalAttributes = UNIX_FILE_MODE << 16;
        final boolean patch = sink.canPatch();
        final boolean zip64Local = size >= ZIP64_LOCAL_THRESHOLD;
        final boolean dataDescriptor = !patch && method != STORED;
        r.flags = FLAG_UTF8 | (dataDescriptor ? FLAG_DATA_DESCRIPTOR : 0) | (r.aes ? FLAG_ENCRYPTED : 0);
        int needed = zip64Local ? 45 : (method == STORED ? 10 : 20);
        r.versionNeeded = r.aes ? Math.max(needed, ZipEncryption.AES_VERSION_NEEDED) : needed;
        final long overhead = r.aes ? ZipEncryption.aesOverhead(ZipEncryption.STRENGTH_256) : 0;

        // A Stored entry on a stream: the local header has to carry the CRC and the sizes. Plain, the file is
        // read once more for the CRC; with AES (AE-2) no CRC is stored and the sizes are known.
        long preCrc = 0;
        boolean preCrcKnown = false;
        if (!patch && method == STORED && size > 0 && !r.aes) {
            preCrc = crcPass(name, size, input);
            preCrcKnown = true;
        }

        r.offset = sink.position();
        byte[] extra = localExtra(r, zip64Local);
        boolean sizesKnown = method == STORED && (size == 0 || preCrcKnown || r.aes);
        writeLocalHeader(r, preCrcKnown ? preCrc : 0, sizesKnown ? size + overhead : 0, sizesKnown ? size : 0, extra, zip64Local);
        long dataStart = sink.position();

        // the data - encrypted on its way to the sink, between the salt and the authentication code
        crc32.reset();
        long read = 0;
        InputStream in = null;
        try {
            if (r.aes) {
                entryAes = new ZipEncryption.AesEncryptor(password, random());
                byte[] h = entryAes.header();
                sink.write(h, 0, h.length);
            }
            in = size > 0 ? openInput(name, input) : null;
            if (in != null) {
                if (method == DEFLATED) startDeflate();
                int n;
                while ((n = in.read(buf, 0, buf.length)) > 0) {
                    read += n;
                    if (read > size) throw new ZipToolException(ZipToolException.Kind.SOURCE_CHANGED, name);
                    crc32.update(buf, 0, n);
                    if (method == STORED) writeData(buf, 0, n);
                    else if (method == DEFLATED) deflate(buf, n);
                    else zstdWrite(buf, n);
                    progress.onBytes(n);
                    if (progress.isCancelled()) throw new ZipToolException(ZipToolException.Kind.CANCELLED);
                }
                if (method == DEFLATED) finishDeflate();
                else if (method == ZSTD) finishZstd();
            }
            if (read != size) throw new ZipToolException(ZipToolException.Kind.SOURCE_CHANGED, name);
            if (entryAes != null) {
                byte[] mac = entryAes.finish();
                sink.write(mac, 0, mac.length);
            }
        } finally {
            entryAes = null;
            if (in != null) in.close();
        }
        if (preCrcKnown && crc32.getValue() != preCrc) throw new ZipToolException(ZipToolException.Kind.SOURCE_CHANGED, name);
        r.crc = r.aes ? 0 : crc32.getValue();        // AE-2 stores no CRC (it would tell about the content): the MAC authenticates
        r.size = size;
        r.compressedSize = sink.position() - dataStart;
        if (!zip64Local && (r.compressedSize >= ZIP64_MAGIC || r.size >= ZIP64_MAGIC)) {
            throw new ZipToolException(ZipToolException.Kind.ZIP64_REQUIRED, name);
        }

        if (patch) {
            // complete the local header
            byte[] b4 = new byte[4];
            putInt(b4, 0, r.crc);
            sink.patch(r.offset + 14, b4, 0, 4);
            if (zip64Local) {
                byte[] b16 = new byte[16];
                putLong(b16, 0, r.size);
                putLong(b16, 8, r.compressedSize);
                // the ZIP64 extra is the first extra field: header 30 + name + id(2) + length(2)
                sink.patch(r.offset + 30 + r.name.length + 4, b16, 0, 16);
            } else {
                byte[] b8 = new byte[8];
                putInt(b8, 0, r.compressedSize);
                putInt(b8, 4, r.size);
                sink.patch(r.offset + 18, b8, 0, 8);
            }
        } else if (dataDescriptor) {
            byte[] dd = new byte[zip64Local ? 24 : 16];
            putInt(dd, 0, DD_SIG);
            putInt(dd, 4, r.crc);
            if (zip64Local) {
                putLong(dd, 8, r.compressedSize);
                putLong(dd, 16, r.size);
            } else {
                putInt(dd, 8, r.compressedSize);
                putInt(dd, 12, r.size);
            }
            sink.write(dd, 0, dd.length);
        }
        records.add(r);
    }

    /** Writes the central directory and the end records. The writer cannot be used afterwards. */
    public void finish() throws IOException {
        if (finished) return;
        finished = true;
        long cdStart = sink.position();
        for (CentralRecord r : records) writeCentralHeader(r);
        long cdEnd = sink.position();
        long cdSize = cdEnd - cdStart;
        int count = records.size();
        boolean zip64 = count >= ZIP64_MAGIC_SHORT || cdSize >= ZIP64_MAGIC || cdStart >= ZIP64_MAGIC;
        if (zip64) {
            byte[] e = new byte[56];
            putInt(e, 0, ZIP64_EOCD_SIG);
            putLong(e, 4, 44);                       // size of the record after this field
            putShort(e, 12, VERSION_MADE_BY);
            putShort(e, 14, 45);
            putInt(e, 16, 0);                        // this disk
            putInt(e, 20, 0);                        // disk with the central directory
            putLong(e, 24, count);
            putLong(e, 32, count);
            putLong(e, 40, cdSize);
            putLong(e, 48, cdStart);
            sink.write(e, 0, e.length);
            byte[] l = new byte[20];
            putInt(l, 0, ZIP64_LOCATOR_SIG);
            putInt(l, 4, 0);
            putLong(l, 8, cdEnd);                    // offset of the ZIP64 end record
            putInt(l, 16, 1);                        // total disks
            sink.write(l, 0, l.length);
        }
        byte[] e = new byte[22];
        putInt(e, 0, EOCD_SIG);
        putShort(e, 4, 0);
        putShort(e, 6, 0);
        putShort(e, 8, Math.min(count, ZIP64_MAGIC_SHORT));
        putShort(e, 10, Math.min(count, ZIP64_MAGIC_SHORT));
        putInt(e, 12, Math.min(cdSize, ZIP64_MAGIC));
        putInt(e, 16, Math.min(cdStart, ZIP64_MAGIC));
        putShort(e, 20, 0);                          // no comment
        sink.write(e, 0, e.length);
        sink.flush();
    }

    /** Number of entries written so far. */
    public int getEntryCount() {
        return records.size();
    }

    /** Releases the codecs; does not close the sink. */
    @Override
    public void close() {
        if (deflater != null) {
            deflater.end();
            deflater = null;
        }
        if (zstd != null) {
            zstd.close();
            zstd = null;
        }
    }

    // ------------------------------------------------------------------ entries

    private CentralRecord newRecord(String name, long lastModified) throws ZipToolException {
        if (name.length() == 0 || name.startsWith("/") || name.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("invalid entry name: " + name);
        }
        if (!names.add(name)) throw new IllegalArgumentException("duplicate entry name: " + name);
        CentralRecord r = new CentralRecord();
        r.name = name.getBytes(StandardCharsets.UTF_8);
        if (r.name.length > 0xFFFF) throw new ZipToolException(ZipToolException.Kind.NAME_TOO_LONG, name);
        long t = lastModified > 0 ? lastModified : System.currentTimeMillis();
        r.dosTime = dosTime(t);
        long seconds = t / 1000;
        r.unixTime = (lastModified > 0 && seconds <= Integer.MAX_VALUE) ? seconds : -1;
        return r;
    }

    private InputStream openInput(String name, Input input) throws IOException {
        try {
            InputStream in = input.open();
            if (in == null) throw new IOException("no stream");
            return in;
        } catch (ZipToolException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new ZipToolException(ZipToolException.Kind.SOURCE_UNREADABLE, name, e);
        }
    }

    private long crcPass(String name, long size, Input input) throws IOException {
        CRC32 c = new CRC32();
        long read = 0;
        InputStream in = openInput(name, input);
        try {
            int n;
            while ((n = in.read(buf, 0, buf.length)) > 0) {
                read += n;
                if (read > size) throw new ZipToolException(ZipToolException.Kind.SOURCE_CHANGED, name);
                c.update(buf, 0, n);
                progress.onBytes(n);
                if (progress.isCancelled()) throw new ZipToolException(ZipToolException.Kind.CANCELLED);
            }
        } finally {
            in.close();
        }
        if (read != size) throw new ZipToolException(ZipToolException.Kind.SOURCE_CHANGED, name);
        return c.getValue();
    }

    // ------------------------------------------------------------------ codecs

    private void startDeflate() {
        if (deflater == null) deflater = new Deflater(deflateLevel, true);
        else deflater.reset();
    }

    private void deflate(byte[] data, int len) throws IOException {
        deflater.setInput(data, 0, len);
        while (!deflater.needsInput()) {
            int n = deflater.deflate(codecOut, 0, codecOut.length);
            if (n > 0) writeData(codecOut, 0, n);
        }
    }

    private void finishDeflate() throws IOException {
        deflater.finish();
        while (!deflater.finished()) {
            int n = deflater.deflate(codecOut, 0, codecOut.length);
            if (n > 0) writeData(codecOut, 0, n);
        }
    }

    private void zstdWrite(byte[] data, int len) throws IOException {
        if (zstd == null) zstd = new NativeZstd.StreamCompressor(zstdLevel, zstdWorkers);
        byte[] out = zstd.update(data, 0, len);
        if (out.length > 0) writeData(out, 0, out.length);
    }

    private void finishZstd() throws IOException {
        if (zstd == null) zstd = new NativeZstd.StreamCompressor(zstdLevel, zstdWorkers);
        byte[] out = zstd.endFrame();        // keeps the context: the next entry starts a new frame
        if (out.length > 0) writeData(out, 0, out.length);
    }

    /** An entry's (compressed) data to the sink - encrypted in place first when the entry is. */
    private void writeData(byte[] b, int off, int len) throws IOException {
        if (entryAes != null) entryAes.encrypt(b, off, len);
        sink.write(b, off, len);
    }

    private SecureRandom random() {
        if (random == null) random = new SecureRandom();
        return random;
    }

    // ------------------------------------------------------------------ records

    private byte[] localExtra(CentralRecord r, boolean zip64) {
        int len = (zip64 ? 20 : 0) + (r.unixTime >= 0 ? 9 : 0) + (r.aes ? 11 : 0);
        byte[] x = new byte[len];
        int p = 0;
        if (zip64) {                         // first, so the patch offset is fixed
            putShort(x, p, 0x0001);
            putShort(x, p + 2, 16);
            // original and compressed size: zero for now (patched, or given by the data descriptor)
            p += 20;
        }
        if (r.unixTime >= 0) {
            putShort(x, p, 0x5455);
            putShort(x, p + 2, 5);
            x[p + 4] = 1;                    // modification time present
            putInt(x, p + 5, r.unixTime);
            p += 9;
        }
        if (r.aes) putAesExtra(x, p, r.actualMethod);
        return x;
    }

    /** The WinZip AES extra field (11 bytes): AE-2, AES-256, and the compression inside. */
    private static void putAesExtra(byte[] x, int p, int actualMethod) {
        putShort(x, p, ZipEncryption.AES_EXTRA_ID);
        putShort(x, p + 2, 7);
        putShort(x, p + 4, ZipEncryption.AE_2);
        x[p + 6] = 'A';
        x[p + 7] = 'E';
        x[p + 8] = (byte) ZipEncryption.STRENGTH_256;
        putShort(x, p + 9, actualMethod);
    }

    private void writeLocalHeader(CentralRecord r, long crc, long csize, long size, byte[] extra, boolean zip64) throws IOException {
        byte[] h = new byte[30];
        putInt(h, 0, LFH_SIG);
        putShort(h, 4, r.versionNeeded);
        putShort(h, 6, r.flags);
        putShort(h, 8, r.method);
        putInt(h, 10, r.dosTime);
        putInt(h, 14, crc);
        if (zip64) {
            putInt(h, 18, ZIP64_MAGIC);
            putInt(h, 22, ZIP64_MAGIC);
            putLong(extra, 4, size);         // known now only for a pre-read Stored entry, else 0
            putLong(extra, 12, csize);
        } else {
            putInt(h, 18, csize);
            putInt(h, 22, size);
        }
        putShort(h, 26, r.name.length);
        putShort(h, 28, extra.length);
        sink.write(h, 0, h.length);
        sink.write(r.name, 0, r.name.length);
        sink.write(extra, 0, extra.length);
    }

    private void writeCentralHeader(CentralRecord r) throws IOException {
        boolean bigSize = r.size >= ZIP64_MAGIC;
        boolean bigCsize = r.compressedSize >= ZIP64_MAGIC;
        boolean bigOffset = r.offset >= ZIP64_MAGIC;
        int zip64Len = (bigSize ? 8 : 0) + (bigCsize ? 8 : 0) + (bigOffset ? 8 : 0);
        int extraLen = (zip64Len > 0 ? 4 + zip64Len : 0) + (r.unixTime >= 0 ? 9 : 0) + (r.aes ? 11 : 0);
        byte[] x = new byte[extraLen];
        int p = 0;
        if (zip64Len > 0) {
            putShort(x, p, 0x0001);
            putShort(x, p + 2, zip64Len);
            p += 4;
            if (bigSize) { putLong(x, p, r.size); p += 8; }
            if (bigCsize) { putLong(x, p, r.compressedSize); p += 8; }
            if (bigOffset) { putLong(x, p, r.offset); p += 8; }
        }
        if (r.unixTime >= 0) {
            putShort(x, p, 0x5455);
            putShort(x, p + 2, 5);
            x[p + 4] = 1;
            putInt(x, p + 5, r.unixTime);
            p += 9;
        }
        if (r.aes) putAesExtra(x, p, r.actualMethod);
        int versionNeeded = zip64Len > 0 ? Math.max(r.versionNeeded, 45) : r.versionNeeded;

        byte[] h = new byte[46];
        putInt(h, 0, CFH_SIG);
        putShort(h, 4, VERSION_MADE_BY);
        putShort(h, 6, versionNeeded);
        putShort(h, 8, r.flags);
        putShort(h, 10, r.method);
        putInt(h, 12, r.dosTime);
        putInt(h, 16, r.crc);
        putInt(h, 20, bigCsize ? ZIP64_MAGIC : r.compressedSize);
        putInt(h, 24, bigSize ? ZIP64_MAGIC : r.size);
        putShort(h, 28, r.name.length);
        putShort(h, 30, x.length);
        putShort(h, 32, 0);                          // comment length
        putShort(h, 34, 0);                          // disk number start
        putShort(h, 36, 0);                          // internal attributes
        putInt(h, 38, r.externalAttributes & 0xFFFFFFFFL);
        putInt(h, 42, bigOffset ? ZIP64_MAGIC : r.offset);
        sink.write(h, 0, h.length);
        sink.write(r.name, 0, r.name.length);
        sink.write(x, 0, x.length);
    }

    /** MS-DOS date (high 16 bits) and time (low 16 bits) in local time, clamped to 1980..2107. */
    static long dosTime(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        int year = c.get(Calendar.YEAR);
        if (year < 1980) return (1 << 21) | (1 << 16);           // 1980-01-01 00:00:00
        if (year > 2107) return ((2107L - 1980) << 25) | (12 << 21) | (31 << 16) | (23 << 11) | (59 << 5) | 29;
        return ((long) (year - 1980) << 25)
                | ((c.get(Calendar.MONTH) + 1) << 21)
                | (c.get(Calendar.DAY_OF_MONTH) << 16)
                | (c.get(Calendar.HOUR_OF_DAY) << 11)
                | (c.get(Calendar.MINUTE) << 5)
                | (c.get(Calendar.SECOND) >> 1);
    }

    static void putShort(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    static void putInt(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    static void putLong(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) b[off + i] = (byte) (v >>> (8 * i));
    }
}
