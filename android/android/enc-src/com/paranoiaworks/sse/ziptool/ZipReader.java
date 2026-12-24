package com.paranoiaworks.sse.ziptool;

import com.paranoiaworks.sse.NativeZstd;
import com.paranoiaworks.sse.ZstdFallback;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Reads a standard ZIP archive through its central directory - not by walking local headers, so it
 * copes with what streaming readers trip over: Stored entries with data descriptors, prepended data
 * (self-extractors), trailing data, local headers that disagree with the directory, entries that are
 * skipped. Decodes Stored, Deflate and Zstandard (all frames of an entry, skippable frames included), and
 * with a password decrypts WinZip AES and traditional ZipCrypto entries ({@link ZipEncryption}).
 * Independent of the File Encryptor's .enc engine.
 * <p>
 * Defensive by design - the archive comes from anywhere:
 * <ul>
 *   <li>entries whose data would overlap (shared or "quoted" local headers - malformed archives and
 *       zip bombs) are refused as a whole;</li>
 *   <li>an entry never yields more than its declared size, and its CRC-32 and size are checked;</li>
 *   <li>split archives and an oversized central directory are refused.</li>
 * </ul>
 * Names are left raw ({@link Entry#getRawName()}); {@link ZipNames} decodes and sanitizes them.
 *
 * @author Paranoia Works
 */
public final class ZipReader implements Closeable {

    /** The largest central directory accepted (bytes) - it is read into memory. */
    static final int MAX_CENTRAL_DIRECTORY = 128 << 20;
    /** The most entries accepted. */
    static final int MAX_ENTRIES = 1000000;
    /** How far before the end the end record is looked for when the archive is followed by other data. */
    static final long MAX_TRAILING_SCAN = 16L << 20;

    static final int LFH_SIG = 0x04034b50;
    static final int CFH_SIG = 0x02014b50;
    static final int EOCD_SIG = 0x06054b50;
    static final int ZIP64_EOCD_SIG = 0x06064b50;
    static final int ZIP64_LOCATOR_SIG = 0x07064b50;

    /** One central-directory record. */
    public static final class Entry {
        /** {@link #getEncryption()}: not encrypted. */
        public static final int ENCRYPTION_NONE = 0;
        /** Traditional PKWARE encryption - read with a password. */
        public static final int ENCRYPTION_ZIPCRYPTO = 1;
        /** WinZip AES (method 99 with its extra field) - read with a password. */
        public static final int ENCRYPTION_AES = 2;
        /** PKWARE Strong Encryption, or an AES entry without a usable extra field: not readable here. */
        public static final int ENCRYPTION_UNSUPPORTED = 3;

        final int index;
        final byte[] rawName;
        final int versionMadeBy;
        final int versionNeeded;
        final int flags;
        final int method;
        final long dosTime;
        final long crc;
        final long compressedSize;
        final long size;
        final long externalAttributes;
        final long localHeaderOffset;   // in the file, the prefix already added
        long unixTime = -1;             // seconds, from the UT extra field
        String unicodePath;             // Info-ZIP Unicode Path extra (0x7075), when its CRC matches
        long boundary;                  // the next local header or the central directory: the data must end before it
        int aesVendor;                  // WinZip AES extra (0x9901): AE-1 / AE-2, 0 when absent
        int aesStrength;                // 1, 2, 3 = AES-128, -192, -256
        int aesMethod;                  // the compression inside AES

        Entry(int index, byte[] rawName, int versionMadeBy, int versionNeeded, int flags, int method,
              long dosTime, long crc, long compressedSize, long size, long externalAttributes, long localHeaderOffset) {
            this.index = index;
            this.rawName = rawName;
            this.versionMadeBy = versionMadeBy;
            this.versionNeeded = versionNeeded;
            this.flags = flags;
            this.method = method;
            this.dosTime = dosTime;
            this.crc = crc;
            this.compressedSize = compressedSize;
            this.size = size;
            this.externalAttributes = externalAttributes;
            this.localHeaderOffset = localHeaderOffset;
        }

        /** Position in the central directory. */
        public int getIndex() { return index; }
        public byte[] getRawName() { return rawName.clone(); }
        public int getMethod() { return method; }
        public int getFlags() { return flags; }
        public long getCrc() { return crc; }
        public long getCompressedSize() { return compressedSize; }
        public long getSize() { return size; }
        public long getExternalAttributes() { return externalAttributes; }
        public int getHostOs() { return versionMadeBy >>> 8; }
        public String getUnicodePathExtra() { return unicodePath; }

        public boolean hasUtf8Flag() {
            return (flags & 0x0800) != 0;
        }

        /** Traditional PKWARE encryption (flag bit 0) or WinZip AES (method 99). */
        public boolean isEncrypted() {
            return (flags & 0x0001) != 0 || method == ZipEncryption.AES_METHOD;
        }

        /** One of the ENCRYPTION_ constants. */
        public int getEncryption() {
            if (!isEncrypted()) return ENCRYPTION_NONE;
            if ((flags & 0x0040) != 0) return ENCRYPTION_UNSUPPORTED;          // PKWARE Strong Encryption
            if (method == ZipEncryption.AES_METHOD) {
                boolean usable = (aesVendor == ZipEncryption.AE_1 || aesVendor == ZipEncryption.AE_2)
                        && ZipEncryption.saltLength(aesStrength) > 0;
                return usable ? ENCRYPTION_AES : ENCRYPTION_UNSUPPORTED;
            }
            return ENCRYPTION_ZIPCRYPTO;
        }

        /** Encrypted in a way this reader can decrypt (with the right password). */
        public boolean isDecryptable() {
            int enc = getEncryption();
            return enc == ENCRYPTION_ZIPCRYPTO || enc == ENCRYPTION_AES;
        }

        /** The compression method of the data - inside the encryption for an AES entry. */
        public int getActualMethod() {
            return method == ZipEncryption.AES_METHOD && aesVendor != 0 ? aesMethod : method;
        }

        /** AES key bits (128, 192, 256), 0 for an entry that is not AES. */
        public int getAesBits() {
            return getEncryption() == ENCRYPTION_AES ? 64 + 64 * aesStrength : 0;
        }

        /** Archives made on MS-DOS, OS/2, Windows NTFS or VFAT: '\' is a path separator there. */
        public boolean isFromDosHost() {
            int h = getHostOs();
            return h == 0 || h == 6 || h == 10 || h == 14;
        }

        private int unixMode() {
            int h = getHostOs();
            return (h == 3 || h == 19) ? (int) (externalAttributes >>> 16) & 0xFFFF : 0;
        }

        public boolean isDirectory() {
            if (rawName.length > 0) {
                byte last = rawName[rawName.length - 1];
                if (last == '/' || (last == '\\' && isFromDosHost())) return true;
            }
            int mode = unixMode();
            if (mode != 0) return (mode & 0170000) == 0040000;
            return isFromDosHost() && (externalAttributes & 0x10) != 0;
        }

        public boolean isSymlink() {
            return (unixMode() & 0170000) == 0120000;
        }

        /** Last modification time in milliseconds: the UTC extra field if present, else the DOS time. */
        public long getLastModified() {
            if (unixTime >= 0) return unixTime * 1000L;
            return dosToJava(dosTime);
        }

        /** {@link #getLastModified()} for many entries: {@code c} (default time zone) is reused. */
        long getLastModified(Calendar c) {
            if (unixTime >= 0) return unixTime * 1000L;
            return dosToJava(dosTime, c);
        }
    }

    private final ZipSource src;
    private final List<Entry> entries;
    private final long prefixLength;
    private final boolean trailingData;
    private final boolean countMismatch;

    private ZipReader(ZipSource src, List<Entry> entries, long prefixLength, boolean trailingData, boolean countMismatch) {
        this.src = src;
        this.entries = entries;
        this.prefixLength = prefixLength;
        this.trailingData = trailingData;
        this.countMismatch = countMismatch;
    }

    /** The entries in central-directory order. */
    public List<Entry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    /** Bytes before the archive proper (a self-extractor stub), 0 normally. */
    public long getPrefixLength() {
        return prefixLength;
    }

    /** Something follows the archive (the end record is not at the end of the file). */
    public boolean hasTrailingData() {
        return trailingData;
    }

    /** The end record's entry count disagrees with the directory (the directory wins). */
    public boolean hasCountMismatch() {
        return countMismatch;
    }

    /** Stored, Deflate, Zstandard (93, and the deprecated 20). */
    public static boolean isSupportedMethod(int method) {
        return method == 0 || method == 8 || method == 93 || method == 20;
    }

    /** Closes the source. */
    @Override
    public void close() throws IOException {
        src.close();
    }

    // ------------------------------------------------------------------ opening

    public static ZipReader open(ZipSource src) throws IOException {
        long len = src.length();
        if (len < 22) throw new ZipToolException(ZipToolException.Kind.NOT_ZIP);

        // 1) the end record: exactly at the end (its comment reaching the last byte) ...
        int tailLen = (int) Math.min(len, 22 + 0xFFFF);
        byte[] tail = new byte[tailLen];
        src.readFully(len - tailLen, tail, 0, tailLen);
        long eocd = -1;
        Directory d = null;
        ZipToolException firstProblem = null;
        for (int i = tailLen - 22; i >= 0 && d == null; i--) {
            // the comment may itself contain the signature: only a record whose directory checks out counts
            if (getInt(tail, i) == EOCD_SIG && i + 22 + getShort(tail, i + 20) == tailLen) {
                try {
                    d = locateDirectory(src, len - tailLen + i);
                    if (d != null) eocd = len - tailLen + i;
                } catch (ZipToolException e) {
                    if (firstProblem == null) firstProblem = e;   // e.g. a split archive: report that
                }
            }
        }
        // ... or, with something appended after the archive, the last one whose directory checks out
        boolean trailing = false;
        if (d == null) {
            eocd = findEocdBeforeTrailingData(src, len);
            if (eocd >= 0) {
                d = locateDirectory(src, eocd);
                trailing = true;
            }
        }
        if (d == null) {
            if (firstProblem != null) throw firstProblem;
            throw new ZipToolException(ZipToolException.Kind.NOT_ZIP);
        }

        // 2) the central directory
        if (d.size > MAX_CENTRAL_DIRECTORY) throw new ZipToolException(ZipToolException.Kind.CORRUPT, "central directory too large");
        byte[] cd = new byte[(int) d.size];
        src.readFully(d.start, cd, 0, cd.length);
        List<Entry> list = new ArrayList<Entry>();
        int p = 0;
        while (p + 46 <= cd.length && getInt(cd, p) == CFH_SIG) {
            if (list.size() >= MAX_ENTRIES) throw new ZipToolException(ZipToolException.Kind.CORRUPT, "too many entries");
            int madeBy = getShort(cd, p + 4);
            int needed = getShort(cd, p + 6);
            int flags = getShort(cd, p + 8);
            int method = getShort(cd, p + 10);
            long dosTime = getUInt(cd, p + 12);
            long crc = getUInt(cd, p + 16);
            long csize = getUInt(cd, p + 20);
            long usize = getUInt(cd, p + 24);
            int nameLen = getShort(cd, p + 28);
            int extraLen = getShort(cd, p + 30);
            int commentLen = getShort(cd, p + 32);
            int diskStart = getShort(cd, p + 34);
            long extAttr = getUInt(cd, p + 38);
            long offset = getUInt(cd, p + 42);
            int nameAt = p + 46;
            int extraAt = nameAt + nameLen;
            int end = extraAt + extraLen + commentLen;
            if (end > cd.length) throw new ZipToolException(ZipToolException.Kind.CORRUPT, "central directory record cut short");
            byte[] name = new byte[nameLen];
            System.arraycopy(cd, nameAt, name, 0, nameLen);

            long unixTime = -1;
            String unicodePath = null;
            int aesVendor = 0, aesStrength = 0, aesMethod = 0;
            for (int x = extraAt; x + 4 <= extraAt + extraLen; ) {
                int id = getShort(cd, x);
                int sz = getShort(cd, x + 2);
                int data = x + 4;
                if (data + sz > extraAt + extraLen) break;          // a damaged extra: ignore the rest
                if (id == 0x0001) {                                  // ZIP64: present only for the saturated fields
                    int q = data;
                    if (usize == 0xFFFFFFFFL && q + 8 <= data + sz) { usize = getLong(cd, q); q += 8; }
                    if (csize == 0xFFFFFFFFL && q + 8 <= data + sz) { csize = getLong(cd, q); q += 8; }
                    if (offset == 0xFFFFFFFFL && q + 8 <= data + sz) { offset = getLong(cd, q); q += 8; }
                    if (diskStart == 0xFFFF && q + 4 <= data + sz) { diskStart = (int) getUInt(cd, q); }
                } else if (id == 0x5455 && sz >= 5 && (cd[data] & 1) != 0) {
                    unixTime = getUInt(cd, data + 1);
                    if (unixTime >= 0x80000000L) unixTime -= 0x100000000L; // signed 32-bit seconds
                    if (unixTime < 0) unixTime = -1;
                } else if (id == 0x7075 && sz >= 5 && cd[data] == 1) {
                    long nameCrc = getUInt(cd, data + 1);
                    CRC32 c = new CRC32();
                    c.update(name, 0, name.length);
                    if (c.getValue() == nameCrc) {
                        unicodePath = new String(cd, data + 5, sz - 5, StandardCharsets.UTF_8);
                    }
                } else if (id == ZipEncryption.AES_EXTRA_ID && sz >= 7 && cd[data + 2] == 'A' && cd[data + 3] == 'E') {
                    aesVendor = getShort(cd, data);
                    aesStrength = cd[data + 4] & 0xFF;
                    aesMethod = getShort(cd, data + 5);
                }
                x = data + sz;
            }
            if (diskStart != 0) throw new ZipToolException(ZipToolException.Kind.SPLIT_ARCHIVE);
            if (usize < 0 || csize < 0 || offset < 0) throw new ZipToolException(ZipToolException.Kind.CORRUPT, "negative size");
            Entry e = new Entry(list.size(), name, madeBy, needed, flags, method, dosTime, crc, csize, usize, extAttr, offset + d.prefix);
            e.unixTime = unixTime;
            e.unicodePath = unicodePath;
            e.aesVendor = aesVendor;
            e.aesStrength = aesStrength;
            e.aesMethod = aesMethod;
            list.add(e);
            p = end;
        }
        boolean mismatch = list.size() != d.count && !(d.count == 0xFFFF && list.size() >= 0xFFFF);
        if (list.isEmpty() && d.count != 0) throw new ZipToolException(ZipToolException.Kind.CORRUPT, "empty central directory");

        // 3) every entry's data must end before the next local header (or the directory): no sharing, no overlap
        List<Entry> byOffset = new ArrayList<Entry>(list);
        Collections.sort(byOffset, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return a.localHeaderOffset < b.localHeaderOffset ? -1 : (a.localHeaderOffset == b.localHeaderOffset ? 0 : 1);
            }
        });
        for (int i = 0; i < byOffset.size(); i++) {
            Entry e = byOffset.get(i);
            long next = i + 1 < byOffset.size() ? byOffset.get(i + 1).localHeaderOffset : d.start;
            if (e.localHeaderOffset < 0 || e.localHeaderOffset + 30 > d.start) {
                throw new ZipToolException(ZipToolException.Kind.CORRUPT, "local header outside the archive");
            }
            if (e.localHeaderOffset + 30 + e.compressedSize > next) {
                throw new ZipToolException(ZipToolException.Kind.OVERLAPPING_ENTRIES);
            }
            e.boundary = next;
        }
        return new ZipReader(src, list, d.prefix, trailing, mismatch);
    }

    private static final class Directory {
        long start;     // where the central directory really is
        long size;
        long count;
        long prefix;    // bytes before the archive proper
    }

    /** Reads the end record at {@code eocd} (and its ZIP64 companion) and finds the central directory. */
    private static Directory locateDirectory(ZipSource src, long eocd) throws IOException {
        byte[] e = new byte[22];
        src.readFully(eocd, e, 0, 22);
        long disk = getShort(e, 4);
        long cdDisk = getShort(e, 6);
        long count = getShort(e, 10);
        long cdSize = getUInt(e, 12);
        long cdOffset = getUInt(e, 16);
        long cdEnd = eocd;

        if (eocd >= 20) {
            byte[] loc = new byte[20];
            src.readFully(eocd - 20, loc, 0, 20);
            if (getInt(loc, 0) == ZIP64_LOCATOR_SIG) {
                if (getUInt(loc, 16) > 1) throw new ZipToolException(ZipToolException.Kind.SPLIT_ARCHIVE);
                long stated = getLong(loc, 8);
                long expected = eocd - 20 - 56;      // right before the locator (no extensible data)
                long at = -1;
                if (stated >= 0 && stated + 56 <= eocd - 20 && sigAt(src, stated, ZIP64_EOCD_SIG)) at = stated;
                else if (expected >= 0 && sigAt(src, expected, ZIP64_EOCD_SIG)) at = expected;
                if (at >= 0) {
                    byte[] z = new byte[56];
                    src.readFully(at, z, 0, 56);
                    disk = getUInt(z, 16);
                    cdDisk = getUInt(z, 20);
                    count = getLong(z, 32);
                    cdSize = getLong(z, 40);
                    cdOffset = getLong(z, 48);
                    cdEnd = at;
                } else if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
                    throw new ZipToolException(ZipToolException.Kind.CORRUPT, "ZIP64 end record missing");
                }
            }
        }
        if (disk != 0 || cdDisk != 0) throw new ZipToolException(ZipToolException.Kind.SPLIT_ARCHIVE);
        if (cdSize < 0 || cdOffset < 0 || count < 0 || cdSize > cdEnd) return null;

        Directory d = new Directory();
        d.size = cdSize;
        d.count = count;
        if (count == 0 && cdSize == 0) {
            d.start = cdEnd;
            d.prefix = cdEnd - cdOffset > 0 ? cdEnd - cdOffset : 0;
            return d;
        }
        long actual = cdEnd - cdSize;
        if (cdOffset + cdSize <= cdEnd && sigAt(src, cdOffset, CFH_SIG)) {
            d.start = cdOffset;                  // where it says (maybe with a gap before the end record)
            d.prefix = 0;
        } else if (actual > cdOffset && sigAt(src, actual, CFH_SIG)) {
            d.start = actual;                    // shifted by data in front of the archive
            d.prefix = actual - cdOffset;
        } else {
            return null;
        }
        return d;
    }

    /** The end record of an archive that has other data appended, found by scanning back and checking. */
    private static long findEocdBeforeTrailingData(ZipSource src, long len) throws IOException {
        final long lowest = Math.max(0, len - MAX_TRAILING_SCAN);
        final int chunk = 1 << 20;
        byte[] b = new byte[chunk + 3];
        long hi = len - 22;                      // highest possible record start (inclusive)
        while (hi >= lowest) {
            long lo = Math.max(lowest, hi - chunk + 1);
            src.readFully(lo, b, 0, (int) (hi - lo + 4));
            for (long pos = hi; pos >= lo; pos--) {
                if (getInt(b, (int) (pos - lo)) != EOCD_SIG) continue;
                try {
                    if (locateDirectory(src, pos) != null) return pos;
                } catch (ZipToolException e) {
                    // not this one - keep looking
                }
            }
            hi = lo - 1;
        }
        return -1;
    }

    private static boolean sigAt(ZipSource src, long pos, int sig) throws IOException {
        if (pos < 0 || pos + 4 > src.length()) return false;
        byte[] b = new byte[4];
        src.readFully(pos, b, 0, 4);
        return getInt(b, 0) == sig;
    }

    // ------------------------------------------------------------------ entry data

    /**
     * The decoded data of {@code e}. The stream ends with a {@link ZipToolException} of an ENTRY_ kind
     * instead of -1 when the data is damaged (CRC, size, truncation, undecodable) - everything handed
     * out before that is what the archive holds up to the damage. An encrypted entry needs
     * {@link #openEntry(Entry, ZipProgress, byte[])}.
     */
    public InputStream openEntry(Entry e, ZipProgress progress) throws IOException {
        return openEntry(e, progress, null);
    }

    /**
     * {@link #openEntry(Entry, ZipProgress)}, decrypting with {@code password} (UTF-8 bytes) where the entry is
     * encrypted. A password that does not fit fails right here - {@link ZipToolException.Kind#ENTRY_WRONG_PASSWORD},
     * before anything is decoded; an AES entry whose authentication code does not match fails at the end of the
     * stream ({@link ZipToolException.Kind#ENTRY_AUTH_FAILED}).
     */
    public InputStream openEntry(Entry e, ZipProgress progress, byte[] password) throws IOException {
        if (progress == null) progress = ZipProgress.NONE;
        int enc = e.getEncryption();
        if (enc == Entry.ENCRYPTION_UNSUPPORTED || (enc != Entry.ENCRYPTION_NONE && password == null)) {
            throw new ZipToolException(ZipToolException.Kind.ENTRY_ENCRYPTED);
        }
        int method = e.getActualMethod();
        if (!isSupportedMethod(method)) throw new ZipToolException(ZipToolException.Kind.ENTRY_UNSUPPORTED_METHOD, methodName(method));
        byte[] h = new byte[30];
        src.readFully(e.localHeaderOffset, h, 0, 30);
        if (getInt(h, 0) != LFH_SIG) throw new ZipToolException(ZipToolException.Kind.ENTRY_DATA_ERROR, "local header missing");
        int localFlags = getShort(h, 6);
        if (enc == Entry.ENCRYPTION_NONE && (localFlags & 0x0001) != 0) throw new ZipToolException(ZipToolException.Kind.ENTRY_ENCRYPTED);
        long dataStart = e.localHeaderOffset + 30 + getShort(h, 26) + getShort(h, 28);
        // the archive passed the overlap check in open(), so this header's own lengths are wrong: damage,
        // and only this entry's - it is not read at all, so nothing is decoded twice
        if (dataStart + e.compressedSize > e.boundary) throw new ZipToolException(ZipToolException.Kind.ENTRY_DATA_ERROR, "local header damaged");

        long dataLength = e.compressedSize;
        ZipEncryption.Decryptor decryptor = null;
        ZipEncryption.AesDecryptor aes = null;
        if (enc == Entry.ENCRYPTION_AES) {
            int header = ZipEncryption.saltLength(e.aesStrength) + ZipEncryption.VERIFIER_LENGTH;
            if (dataLength < header + ZipEncryption.MAC_LENGTH) throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
            byte[] sv = new byte[header];
            src.readFully(dataStart, sv, 0, header);
            aes = ZipEncryption.AesDecryptor.create(password, e.aesStrength, sv);
            if (aes == null) throw new ZipToolException(ZipToolException.Kind.ENTRY_WRONG_PASSWORD);
            progress.onBytes(header);
            dataStart += header;
            dataLength -= header + ZipEncryption.MAC_LENGTH;
            decryptor = aes;
        } else if (enc == Entry.ENCRYPTION_ZIPCRYPTO) {
            if (dataLength < ZipEncryption.ZIPCRYPTO_HEADER_LENGTH) throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
            byte[] header = new byte[ZipEncryption.ZIPCRYPTO_HEADER_LENGTH];
            src.readFully(dataStart, header, 0, header.length);
            // the check byte: the CRC's high byte - or, with a data descriptor, the high byte of the DOS time (as 7-Zip)
            int check = (localFlags & 0x0008) != 0 ? h[11] & 0xFF : (int) ((e.crc >>> 24) & 0xFF);
            ZipEncryption.ZipCryptoDecryptor zc = new ZipEncryption.ZipCryptoDecryptor(password);
            if (!zc.checkHeader(header, check)) throw new ZipToolException(ZipToolException.Kind.ENTRY_WRONG_PASSWORD);
            progress.onBytes(header.length);
            dataStart += header.length;
            dataLength -= header.length;
            decryptor = zc;
        }
        return new EntryStream(src, dataStart, dataLength, method, e, decryptor, aes, progress);
    }

    /**
     * True when {@code password} opens this archive's encrypted files, judged by up to {@code max} of them (their
     * verifier or check byte - nothing is decoded). True as well when no file is encrypted in a readable way.
     */
    public boolean checkPassword(byte[] password, int max) throws IOException {
        int checked = 0;
        for (Entry e : entries) {
            if (checked >= max) break;
            if (e.isDirectory() || !e.isDecryptable()) continue;
            try {
                openEntry(e, ZipProgress.NONE, password).close();
                checked++;
            } catch (ZipToolException x) {
                if (x.getKind() == ZipToolException.Kind.ENTRY_WRONG_PASSWORD) return false;
                // damaged or an unsupported method: no verdict on the password from this one
            }
        }
        return true;
    }

    /** Files encrypted in a way this reader can decrypt with the right password. */
    public int countDecryptable() {
        int n = 0;
        for (Entry e : entries) if (!e.isDirectory() && e.isDecryptable()) n++;
        return n;
    }

    /** A readable name for a compression method, for reports. */
    public static String methodName(int m) {
        switch (m) {
            case 0: return "Stored";
            case 1: return "Shrink";
            case 2: case 3: case 4: case 5: return "Reduce";
            case 6: return "Implode";
            case 8: return "Deflate";
            case 9: return "Deflate64";
            case 10: return "PKWARE Implode";
            case 12: return "BZip2";
            case 14: return "LZMA";
            case 16: return "IBM CMPSC";
            case 18: return "IBM TERSE";
            case 19: return "IBM LZ77";
            case 20: case 93: return "Zstandard";
            case 94: return "MP3";
            case 95: return "XZ";
            case 96: return "JPEG";
            case 97: return "WavPack";
            case 98: return "PPMd";
            case 99: return "AES";
            default: return "method " + m;
        }
    }

    /** Decodes one entry - decrypting it first, if it is encrypted; checks size and CRC (or the AES MAC) at the end. */
    private static final class EntryStream extends InputStream {
        private static final byte[] EMPTY = new byte[0];
        private final ZipSource src;
        private final Entry e;
        private final int method;
        private final ZipProgress progress;
        private final ZipEncryption.Decryptor decryptor;     // null for a plain entry
        private final ZipEncryption.AesDecryptor aes;        // the AES one, whose MAC follows the data
        private final CRC32 crc = new CRC32();
        private final byte[] in = new byte[1 << 16];
        private long pos;               // next compressed byte
        private long remaining;         // compressed bytes not yet read
        private long produced;
        private boolean done;
        private boolean oversize;       // the declared size was reached with more data to come

        // Deflate
        private Inflater inflater;
        private boolean dummyByteGiven;
        // zstd, native
        private NativeZstd.StreamDecompressor zstd;
        private int inPos, inLen;
        private byte[] out = EMPTY;
        private int outPos;
        private boolean frameOpen;      // a frame has started and not yet completed
        // zstd, pure Java
        private BoundedSourceStream bounded;
        private ZstdFallback.StreamDecoder fallback;

        EntryStream(ZipSource src, long dataStart, long dataLength, int method, Entry e,
                    ZipEncryption.Decryptor decryptor, ZipEncryption.AesDecryptor aes, ZipProgress progress) throws IOException {
            this.src = src;
            this.e = e;
            this.method = method;
            this.decryptor = decryptor;
            this.aes = aes;
            this.progress = progress;
            this.pos = dataStart;
            this.remaining = dataLength;
            if (method == 8) {
                inflater = new Inflater(true);
            } else if (method == 93 || method == 20) {
                if (NativeZstd.isNativeCodeAvailable()) {
                    zstd = new NativeZstd.StreamDecompressor();
                } else if (ZstdFallback.isAvailable()) {
                    bounded = new BoundedSourceStream();
                } else {
                    throw new ZipToolException(ZipToolException.Kind.ENTRY_UNSUPPORTED_METHOD, "Zstandard");
                }
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (oversize) {
                oversize = false;
                done = true;
                throw new ZipToolException(ZipToolException.Kind.ENTRY_SIZE_MISMATCH);
            }
            if (done) return -1;
            if (len == 0) return 0;
            if (progress.isCancelled()) throw new ZipToolException(ZipToolException.Kind.CANCELLED);
            int n;
            try {
                if (method == 0) n = readStored(b, off, len);
                else if (method == 8) n = readDeflated(b, off, len);
                else if (zstd != null) n = readZstdNative(b, off, len);
                else n = readZstdFallback(b, off, len);
            } catch (ZipToolException x) {
                throw x;
            } catch (DataFormatException x) {
                throw new ZipToolException(ZipToolException.Kind.ENTRY_DATA_ERROR, x.getMessage());
            } catch (RuntimeException x) {
                throw new ZipToolException(ZipToolException.Kind.ENTRY_DATA_ERROR, String.valueOf(x.getMessage()));
            }
            if (n < 0) {
                done = true;
                verify();
                return -1;
            }
            if (produced + n > e.size) {
                // more than declared (a zip-bomb trait): hand out up to the declared size only, then fail
                int allowed = (int) (e.size - produced);
                if (allowed > 0) {
                    crc.update(b, off, allowed);
                    produced += allowed;
                    oversize = true;
                    return allowed;
                }
                done = true;
                throw new ZipToolException(ZipToolException.Kind.ENTRY_SIZE_MISMATCH);
            }
            crc.update(b, off, n);
            produced += n;
            return n;
        }

        private void verify() throws IOException {
            if (produced != e.size) throw new ZipToolException(ZipToolException.Kind.ENTRY_SIZE_MISMATCH);
            if (aes != null) {
                // the MAC covers all of the ciphertext - also bytes the decoder did not need
                while (remaining > 0) readRaw(in, 0, (int) Math.min(in.length, remaining));
                byte[] mac = new byte[ZipEncryption.MAC_LENGTH];
                src.readFully(pos, mac, 0, mac.length);
                progress.onBytes(mac.length);
                if (!aes.verify(mac)) throw new ZipToolException(ZipToolException.Kind.ENTRY_AUTH_FAILED);
                if (e.aesVendor == ZipEncryption.AE_2) return;           // AE-2 stores no CRC
            }
            if (crc.getValue() != e.crc) throw new ZipToolException(ZipToolException.Kind.ENTRY_CRC_MISMATCH);
        }

        /** The next {@code n} bytes of the entry's data, decrypted. */
        private void readRaw(byte[] b, int off, int n) throws IOException {
            src.readFully(pos, b, off, n);
            pos += n;
            remaining -= n;
            progress.onBytes(n);
            if (decryptor != null) decryptor.decrypt(b, off, n);
        }

        /** Next chunk of compressed bytes into {@code in}; 0 at the end of the entry's data. */
        private int fill() throws IOException {
            if (remaining <= 0) return 0;
            int n = (int) Math.min(in.length, remaining);
            readRaw(in, 0, n);
            return n;
        }

        private int readStored(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int n = (int) Math.min(len, remaining);
            readRaw(b, off, n);
            return n;
        }

        private int readDeflated(byte[] b, int off, int len) throws IOException, DataFormatException {
            while (true) {
                if (inflater.finished()) return -1;
                if (inflater.needsInput()) {
                    int n = fill();
                    if (n > 0) {
                        inflater.setInput(in, 0, n);
                    } else if (!dummyByteGiven) {
                        // the raw inflater may want one extra byte to see the end of the last block
                        dummyByteGiven = true;
                        inflater.setInput(new byte[1], 0, 1);
                    } else {
                        throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
                    }
                }
                if (inflater.needsDictionary()) throw new ZipToolException(ZipToolException.Kind.ENTRY_DATA_ERROR, "dictionary");
                int r = inflater.inflate(b, off, len);
                if (r > 0) return r;
            }
        }

        private int readZstdNative(byte[] b, int off, int len) throws IOException {
            while (outPos >= out.length) {
                if (inPos >= inLen) {
                    inLen = fill();
                    inPos = 0;
                }
                if (inLen > 0 && inPos < inLen) {
                    out = zstd.update(in, inPos, inLen - inPos);
                    inPos += zstd.lastConsumed();
                    frameOpen = !zstd.frameComplete();
                    outPos = 0;
                } else {
                    // all input given: drain what the decoder still holds, then the frame must be complete
                    if (!frameOpen) return -1;
                    out = zstd.update(EMPTY, 0, 0);
                    outPos = 0;
                    frameOpen = !zstd.frameComplete();
                    if (out.length == 0 && frameOpen) throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
                }
            }
            int n = Math.min(len, out.length - outPos);
            System.arraycopy(out, outPos, b, off, n);
            outPos += n;
            return n;
        }

        private int readZstdFallback(byte[] b, int off, int len) throws IOException {
            while (true) {
                if (fallback == null) {
                    if (bounded.available() <= 0) return -1;
                    long magic = bounded.peekInt();
                    if (magic < 0) throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
                    if ((magic & 0xFFFFFFF0L) == 0x184D2A50L) {           // skippable frame
                        bounded.skipFully(4);
                        long size = bounded.readUInt();
                        if (size < 0) throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
                        bounded.skipFully(size);
                        continue;
                    }
                    fallback = ZstdFallback.newStreamDecoder(bounded);
                    if (fallback == null) throw new ZipToolException(ZipToolException.Kind.ENTRY_UNSUPPORTED_METHOD, "Zstandard");
                }
                int r;
                try {
                    r = fallback.read(b, off, len);
                } catch (java.io.EOFException x) {
                    throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
                }
                if (r > 0) return r;
                if (r < 0) {
                    fallback = null;                                       // next frame, if any
                    continue;
                }
            }
        }

        @Override
        public void close() {
            done = true;
            if (inflater != null) {
                inflater.end();
                inflater = null;
            }
            if (zstd != null) {
                zstd.close();
                zstd = null;
            }
        }

        /** The entry's compressed bytes as a stream, for the pure-Java zstd decoder. */
        private final class BoundedSourceStream extends InputStream {
            private final byte[] peek = new byte[4];
            private int peeked;     // bytes in peek[] not yet handed out

            @Override
            public int available() {
                long a = remaining + peeked;
                return a > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) a;
            }

            /** The next 4 bytes as a little-endian int without consuming them; -1 if fewer remain. */
            long peekInt() throws IOException {
                while (peeked < 4) {
                    if (remaining <= 0) return -1;
                    readRaw(peek, peeked, 1);
                    peeked++;
                }
                return getUInt(peek, 0);
            }

            long readUInt() throws IOException {
                byte[] b4 = new byte[4];
                for (int i = 0; i < 4; i++) {
                    int c = read();
                    if (c < 0) return -1;
                    b4[i] = (byte) c;
                }
                return getUInt(b4, 0);
            }

            void skipFully(long n) throws IOException {
                while (n > 0 && peeked > 0) {
                    System.arraycopy(peek, 1, peek, 0, peeked - 1);
                    peeked--;
                    n--;
                }
                if (n > remaining) throw new ZipToolException(ZipToolException.Kind.ENTRY_TRUNCATED);
                if (decryptor == null) {
                    pos += n;
                    remaining -= n;
                    progress.onBytes(n);
                    return;
                }
                // encrypted: the cipher (and the MAC) must see every byte, skipped ones included
                byte[] scratch = new byte[(int) Math.min(1 << 16, n)];
                while (n > 0) {
                    int k = (int) Math.min(scratch.length, n);
                    readRaw(scratch, 0, k);
                    n -= k;
                }
            }

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                if (peeked > 0) {
                    int n = Math.min(len, peeked);
                    System.arraycopy(peek, 0, b, off, n);
                    System.arraycopy(peek, n, peek, 0, peeked - n);
                    peeked -= n;
                    return n;
                }
                if (remaining <= 0) return -1;
                int n = (int) Math.min(len, remaining);
                readRaw(b, off, n);
                return n;
            }
        }
    }

    // ------------------------------------------------------------------ little-endian helpers

    static int getShort(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    static int getInt(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    static long getUInt(byte[] b, int off) {
        return getInt(b, off) & 0xFFFFFFFFL;
    }

    static long getLong(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }

    /** MS-DOS date/time (local time) to milliseconds. */
    static long dosToJava(long dos) {
        return dosToJava(dos, Calendar.getInstance());
    }

    /** {@link #dosToJava(long)} with a calendar of the default time zone to reuse (a new one per entry is slow on Android). */
    static long dosToJava(long dos, Calendar c) {
        c.clear();
        int year = (int) ((dos >>> 25) & 0x7F) + 1980;
        int month = (int) ((dos >>> 21) & 0x0F) - 1;
        int day = (int) ((dos >>> 16) & 0x1F);
        int hour = (int) ((dos >>> 11) & 0x1F);
        int minute = (int) ((dos >>> 5) & 0x3F);
        int second = (int) ((dos << 1) & 0x3E);
        c.set(year, Math.max(0, Math.min(11, month)), Math.max(1, day), hour, minute, second);
        return c.getTimeInMillis();
    }
}
