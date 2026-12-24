package com.paranoiaworks.sse.ziptool;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What an extraction will do, decided before anything is written: which entries are extracted and
 * where, which are skipped and why, and how the result is laid out.
 * <ul>
 *   <li>Everything under one top folder - that folder is extracted (a ZIP made from a folder gives
 *       the folder back).</li>
 *   <li>A single file at the root - that file is extracted.</li>
 *   <li>Anything else - a new folder named after the archive holds it all.</li>
 * </ul>
 * Paths are made safe ({@link ZipNames#sanitize}) and unique without regard to case: two entries that
 * differ only in case, or a file and a folder of the same name, would collide on FAT/exFAT and on
 * Android's shared storage - and silently overwrite each other.
 *
 * @author Paranoia Works
 */
public final class ZipExtractPlan {

    public enum Layout { SINGLE_ROOT_FOLDER, SINGLE_FILE, WRAPPED }

    /**
     * Why an entry is not extracted. ENCRYPTED: password-protected and no password given; WRONG_PASSWORD: the
     * password given does not open it; ENCRYPTION_UNSUPPORTED: PKWARE Strong Encryption or a malformed AES entry.
     */
    public enum SkipReason { UNSAFE_PATH, ENCRYPTED, UNSUPPORTED_METHOD, SYMLINK, MAC_METADATA, NO_NAME, PATH_TOO_LONG,
        WRONG_PASSWORD, ENCRYPTION_UNSUPPORTED }

    /**
     * Deeper or longer paths are skipped ({@link SkipReason#PATH_TOO_LONG}): no file system takes them - a whole
     * path is at most 4096 bytes on Android and Linux, 1024 on macOS - and the folders of the tree are walked
     * recursively, which a path thousands of folders deep would overflow.
     */
    public static final int MAX_DEPTH = 256;
    /** See {@link #MAX_DEPTH}: UTF-8 bytes of the path in the archive. */
    public static final int MAX_PATH_BYTES = 4096;

    /** An entry to extract. */
    public static final class Item {
        public final ZipReader.Entry entry;
        /** Path below the output root, '/'-separated; "" for the single file of {@link Layout#SINGLE_FILE}. */
        public final String path;
        public final boolean directory;
        /** The name as stored in the archive. */
        public final String archiveName;
        /** The path differs from the stored name beyond the layout (invalid characters, a taken name). */
        public final boolean renamed;

        Item(ZipReader.Entry entry, String path, boolean directory, String archiveName, boolean renamed) {
            this.entry = entry;
            this.path = path;
            this.directory = directory;
            this.archiveName = archiveName;
            this.renamed = renamed;
        }
    }

    /** An entry that is not extracted. */
    public static final class Skipped {
        public final ZipReader.Entry entry;
        public final String archiveName;
        public final SkipReason reason;

        Skipped(ZipReader.Entry entry, String archiveName, SkipReason reason) {
            this.entry = entry;
            this.archiveName = archiveName;
            this.reason = reason;
        }
    }

    public Layout layout;
    /** The top-level output item's name (before a taken-name suffix at the destination). */
    public String rootName;
    /** The folder entry the root folder comes from (its time), or null. */
    public ZipReader.Entry rootEntry;
    public final List<Item> items = new ArrayList<Item>();
    public final List<Skipped> skipped = new ArrayList<Skipped>();
    public int fileCount;
    public int dirCount;
    /** Sum of the files' declared sizes. */
    public long totalBytes;
    /** Sum of the files' compressed sizes (the extraction's units of progress). */
    public long totalCompressed;
    /** Some name needed the legacy code page. */
    public boolean legacyNames;
    /** Files among the items that are encrypted (ZipCrypto or AES): extracting them takes a password. */
    public int encryptedFiles;

    private ZipExtractPlan() { }

    /** Entry names that end in ".zip" lose it: "photos.zip" is extracted into "photos". */
    public static String baseName(String archiveFileName) {
        String n = archiveFileName != null ? archiveFileName : "";
        if (n.toLowerCase(Locale.ROOT).endsWith(".zip")) n = n.substring(0, n.length() - 4);
        n = n.trim();
        return n.length() == 0 ? "archive" : ZipNames.sanitizeComponent(n);
    }

    private static final class Candidate {
        ZipReader.Entry entry;
        String archiveName;
        List<String> components;
        boolean directory;
        boolean changed;
    }

    public static ZipExtractPlan build(List<ZipReader.Entry> entries, ZipNames.LegacyDecoder legacy, String archiveFileName) {
        ZipExtractPlan plan = new ZipExtractPlan();
        List<Candidate> candidates = new ArrayList<Candidate>();
        boolean[] usedLegacy = new boolean[1];

        for (ZipReader.Entry e : entries) {
            usedLegacy[0] = false;
            String name = ZipNames.decode(e, legacy, usedLegacy);
            if (usedLegacy[0]) plan.legacyNames = true;
            ZipNames.SafePath sp = ZipNames.sanitize(name, e.isFromDosHost());
            boolean dir = e.isDirectory();
            SkipReason reason = null;
            if (sp.unsafe) reason = SkipReason.UNSAFE_PATH;
            else if (sp.components.isEmpty()) reason = SkipReason.NO_NAME;
            else if (ZipNames.isMacMetadata(sp.components)) reason = SkipReason.MAC_METADATA;
            else if (tooLong(sp.components)) reason = SkipReason.PATH_TOO_LONG;
            else if (e.isSymlink()) reason = SkipReason.SYMLINK;
            else if (!dir && e.getEncryption() == ZipReader.Entry.ENCRYPTION_UNSUPPORTED) reason = SkipReason.ENCRYPTION_UNSUPPORTED;
            else if (!dir && !ZipReader.isSupportedMethod(e.getActualMethod())) reason = SkipReason.UNSUPPORTED_METHOD;
            if (reason != null) {
                plan.skipped.add(new Skipped(e, name, reason));
                continue;
            }
            Candidate c = new Candidate();
            c.entry = e;
            c.archiveName = name;
            c.components = sp.components;
            c.directory = dir;
            c.changed = sp.changed;
            candidates.add(c);
        }

        // ---- layout
        String top = null;
        boolean singleRoot = !candidates.isEmpty();
        for (Candidate c : candidates) {
            String first = ZipNames.key(c.components.get(0));
            if (top == null) top = first;
            if (!top.equals(first) || (!c.directory && c.components.size() < 2)) {
                singleRoot = false;
                break;
            }
        }
        int strip;
        if (singleRoot) {
            plan.layout = Layout.SINGLE_ROOT_FOLDER;
            plan.rootName = null;               // the first spelling, set below
            strip = 1;
        } else if (candidates.size() == 1 && !candidates.get(0).directory && candidates.get(0).components.size() == 1) {
            plan.layout = Layout.SINGLE_FILE;
            Candidate c = candidates.get(0);
            plan.rootName = c.components.get(0);
            plan.items.add(new Item(c.entry, "", false, c.archiveName, c.changed));
            plan.fileCount = 1;
            plan.totalBytes = c.entry.getSize();
            plan.totalCompressed = c.entry.getCompressedSize();
            if (c.entry.isEncrypted()) plan.encryptedFiles = 1;
            return plan;
        } else {
            plan.layout = Layout.WRAPPED;
            plan.rootName = baseName(archiveFileName);
            strip = 0;
        }

        // ---- folders first: every folder (explicit or implied by a file) gets one spelling
        Map<String, String> dirs = new HashMap<String, String>();   // key -> path as it will be created
        List<String> lastDirs = null;           // the folders of the entry before: walked already
        for (Candidate c : candidates) {
            if (singleRoot && plan.rootName == null) plan.rootName = c.components.get(0);
            int dirDepth = c.directory ? c.components.size() : c.components.size() - 1;
            List<String> dirParts = c.components.subList(strip, Math.max(strip, dirDepth));
            if (dirParts.equals(lastDirs)) continue;
            lastDirs = dirParts;
            String parent = "";
            for (int i = strip; i < dirDepth; i++) {
                String path = parent.length() == 0 ? c.components.get(i) : parent + "/" + c.components.get(i);
                String k = ZipNames.key(path);
                String existing = dirs.get(k);
                if (existing == null) {
                    dirs.put(k, path);
                    existing = path;
                }
                parent = existing;
            }
        }

        // ---- then the items, in archive order; a file whose path is taken gets a numbered name
        Set<String> files = new HashSet<String>();
        Set<String> emitted = new HashSet<String>();
        List<String> lastParentParts = null;    // files in a row in one folder: its path is looked up once
        String lastParent = null;
        for (Candidate c : candidates) {
            if (c.directory) {
                if (c.components.size() <= strip) {                 // the root folder's own entry
                    plan.rootEntry = c.entry;
                    continue;
                }
                String path = canonicalDir(dirs, c.components, strip, c.components.size());
                if (emitted.add(ZipNames.key(path))) {
                    plan.items.add(new Item(c.entry, path, true, c.archiveName, c.changed));
                    plan.dirCount++;
                }
                continue;
            }
            List<String> parentParts = c.components.subList(strip, c.components.size() - 1);
            if (!parentParts.equals(lastParentParts)) {
                lastParent = canonicalDir(dirs, c.components, strip, c.components.size() - 1);
                lastParentParts = parentParts;
            }
            String parent = lastParent;
            String leaf = c.components.get(c.components.size() - 1);
            String path = parent.length() == 0 ? leaf : parent + "/" + leaf;
            String key = ZipNames.key(path);
            boolean renamed = c.changed;
            for (int n = 1; dirs.containsKey(key) || files.contains(key); n++) {
                String numbered = ZipNames.numbered(leaf, false, n);
                path = parent.length() == 0 ? numbered : parent + "/" + numbered;
                key = ZipNames.key(path);
                renamed = true;
            }
            files.add(key);
            plan.items.add(new Item(c.entry, path, false, c.archiveName, renamed));
            plan.fileCount++;
            plan.totalBytes += c.entry.getSize();
            plan.totalCompressed += c.entry.getCompressedSize();
            if (c.entry.isEncrypted()) plan.encryptedFiles++;
        }
        // implied folders without an entry of their own are created on the way; count them too
        for (String k : dirs.keySet()) if (!emitted.contains(k)) plan.dirCount++;
        return plan;
    }

    /** Deeper than {@link #MAX_DEPTH} or longer than {@link #MAX_PATH_BYTES}. */
    static boolean tooLong(List<String> components) {
        if (components.size() > MAX_DEPTH) return true;
        long bytes = components.size() - 1;               // the separators
        for (String c : components) bytes += ZipNames.utf8Length(c);
        return bytes > MAX_PATH_BYTES;
    }

    /** The path of {@code components[strip..end)} with every folder in its first-seen spelling. */
    private static String canonicalDir(Map<String, String> dirs, List<String> components, int strip, int end) {
        String parent = "";
        for (int i = strip; i < end; i++) {
            String path = parent.length() == 0 ? components.get(i) : parent + "/" + components.get(i);
            String canonical = dirs.get(ZipNames.key(path));
            parent = canonical != null ? canonical : path;
        }
        return parent;
    }
}
