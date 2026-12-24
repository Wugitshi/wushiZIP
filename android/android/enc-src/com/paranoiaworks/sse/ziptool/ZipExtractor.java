package com.paranoiaworks.sse.ziptool;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Extracts a ZIP according to its {@link ZipExtractPlan} into a destination folder given as
 * {@link OutDir} - real files on the desktop and on Android, SAF documents on Android. The top-level
 * item is always new: a taken name gets a {@code _(n)} suffix, nothing at the destination is
 * overwritten.
 *
 * @author Paranoia Works
 */
public final class ZipExtractor {

    private ZipExtractor() { }

    /** A folder the extraction writes into. */
    public interface OutDir {
        String getName();

        /** True if a file or folder of this name exists here (the file system's own notion of case). */
        boolean exists(String name) throws IOException;

        /**
         * Creates the folder (or returns it if it is already there); never null. A path the file system
         * cannot take for its length: {@link ZipToolException.Kind#PATH_TOO_LONG} (the entry is skipped).
         */
        OutDir createDir(String name) throws IOException;

        /** Creates a new, empty file; never null. A path too long: as {@link #createDir}. */
        OutFile createFile(String name) throws IOException;

        void setLastModified(long time);
    }

    /** A file the extraction writes. */
    public interface OutFile {
        String getName();

        OutputStream openOutputStream() throws IOException;

        boolean delete();

        void setLastModified(long time);
    }

    public static final class Options {
        public ZipNames.LegacyDecoder legacyDecoder = ZipNames.CP437;
        /** Free bytes at the destination, -1 if unknown (then only a write error stops a full disk). */
        public long usableSpace = -1;
        public boolean restoreTimes = true;
        /** For encrypted entries: the password's UTF-8 bytes, or null (they are skipped then). The caller wipes it. */
        public byte[] password;
    }

    /** {@link #writeEntry} outcomes. */
    private static final int WRITTEN = 0, SKIPPED = 1, CANCELLED = 2;

    /** What happened. Filled while working, so it is meaningful after an exception too. */
    public static final class Result {
        public ZipExtractPlan plan;
        /** The one top-level item written (a selection of several leaves it null - see {@link #outputs}). */
        public String outputName;
        public boolean outputIsDirectory;
        /** Every top-level item written, under the name it got at the destination. */
        public final List<String> outputs = new ArrayList<String>();
        public int filesWritten;
        /** Files the extraction set out to write (all of the plan, or all of the selection). */
        public int filesPlanned;
        public int dirsCreated;
        /** Folders in the output, the top-level folder included - what a report counts. */
        public int folders;
        /** Where it all went, for a report on several top-level items (set by the caller, if at all). */
        public String destination;
        /** Item path (as written) and the damage kind. */
        public final List<String[]> damaged = new ArrayList<String[]>();
        /** Entries in scope that were not extracted, and why. */
        public final List<ZipExtractPlan.Skipped> skipped = new ArrayList<ZipExtractPlan.Skipped>();
        /** Name in the archive and the path written, for every item whose name had to change. */
        public final List<String[]> renamed = new ArrayList<String[]>();
        public boolean cancelled;
        public String legacyCharset;
        public boolean trailingData;
        public long prefixLength;
    }

    /** Free-space margin: a little more than the data, for directory blocks and such. */
    static final long SPACE_MARGIN = 1 << 20;

    public static ZipExtractPlan plan(ZipReader reader, String archiveFileName, Options o) {
        return ZipExtractPlan.build(reader.getEntries(), o.legacyDecoder, archiveFileName);
    }

    /**
     * Extracts {@code plan} (from {@link #plan}) into {@code destination}. A cancellation ends normally
     * with {@code result.cancelled}; the file being written at that moment is deleted. Damaged entries
     * are kept as far as they could be decoded and listed in {@code result.damaged}.
     */
    public static void extract(ZipReader reader, ZipExtractPlan plan, OutDir destination, Options o,
                               ZipProgress progress, Result result) throws IOException {
        if (progress == null) progress = ZipProgress.NONE;
        result.plan = plan;
        result.trailingData = reader.hasTrailingData();
        result.prefixLength = reader.getPrefixLength();
        if (plan.legacyNames) result.legacyCharset = o.legacyDecoder.getName();
        result.skipped.addAll(plan.skipped);
        result.filesPlanned = plan.fileCount;
        if (plan.items.isEmpty() && plan.rootEntry == null) {
            throw new ZipToolException(ZipToolException.Kind.NOTHING_TO_EXTRACT);
        }
        if (o.usableSpace >= 0 && plan.totalBytes + SPACE_MARGIN > o.usableSpace) {
            throw new ZipToolException(ZipToolException.Kind.NO_SPACE, plan.totalBytes + "/" + o.usableSpace);
        }

        boolean singleFile = plan.layout == ZipExtractPlan.Layout.SINGLE_FILE;
        String rootName = plan.rootName;
        for (int n = 1; destination.exists(rootName); n++) rootName = ZipNames.numbered(plan.rootName, !singleFile, n);
        result.outputName = rootName;
        result.outputIsDirectory = !singleFile;

        if (singleFile) {
            ZipExtractPlan.Item item = plan.items.get(0);
            OutFile f = destination.createFile(rootName);
            result.outputName = f.getName();
            result.outputs.add(f.getName());
            int status = writeEntry(reader, item, f, f.getName(), o, progress, result);
            if (status == WRITTEN) {
                result.filesWritten++;
                if (item.renamed) result.renamed.add(new String[]{item.archiveName, f.getName()});
            } else {
                result.outputs.clear();             // the file is gone again
                result.outputName = null;
            }
            return;
        }

        OutDir root = destination.createDir(rootName);
        result.outputName = root.getName();
        result.outputs.add(root.getName());
        Map<String, OutDir> folders = new HashMap<String, OutDir>();
        folders.put("", root);
        List<Object[]> folderTimes = new ArrayList<Object[]>();   // {OutDir, time}
        try {
            for (ZipExtractPlan.Item item : plan.items) {
                if (progress.isCancelled()) {
                    result.cancelled = true;
                    return;
                }
                OutFile f;
                try {
                    if (item.directory) {
                        OutDir d = folder(folders, item.path, result);
                        folderTimes.add(new Object[]{d, item.entry.getLastModified()});
                        if (item.renamed) result.renamed.add(new String[]{item.archiveName, item.path});
                        continue;
                    }
                    int slash = item.path.lastIndexOf('/');
                    OutDir parent = folder(folders, slash < 0 ? "" : item.path.substring(0, slash), result);
                    f = parent.createFile(item.path.substring(slash + 1));
                } catch (ZipToolException e) {
                    if (!skipTooLong(e, item, result)) throw e;
                    continue;
                }
                if (writeEntry(reader, item, f, item.path, o, progress, result) == WRITTEN) {
                    result.filesWritten++;
                    if (item.renamed) result.renamed.add(new String[]{item.archiveName, item.path});
                }
                if (result.cancelled) return;
            }
        } finally {
            result.folders = result.dirsCreated + 1;        // the output folder itself counts, as Compress counts it
        }
        if (o.restoreTimes) {
            // deepest first: setting a folder's time must come after everything inside it is written
            for (int i = folderTimes.size() - 1; i >= 0; i--) {
                ((OutDir) folderTimes.get(i)[0]).setLastModified((Long) folderTimes.get(i)[1]);
            }
            if (plan.rootEntry != null) root.setLastModified(plan.rootEntry.getLastModified());
        }
    }

    /**
     * Extracts {@code selected} - nodes of one folder of {@code tree} - into {@code destination}: each under
     * its own name, numbered when that name is taken there, a folder with everything below it. Nothing at
     * the destination is touched. Otherwise as {@link #extract}: damaged entries are kept and listed, a
     * cancellation ends normally with the file being written deleted, and what is in the selection but
     * cannot be extracted (password-protected, unsupported method) is listed in {@code result.skipped}.
     */
    public static void extractSelection(ZipReader reader, ZipTree tree, List<ZipTree.Node> selected,
                                        OutDir destination, Options o, ZipProgress progress, Result result) throws IOException {
        if (progress == null) progress = ZipProgress.NONE;
        result.plan = tree.plan;
        result.trailingData = reader.hasTrailingData();
        result.prefixLength = reader.getPrefixLength();
        if (tree.plan.legacyNames) result.legacyCharset = o.legacyDecoder.getName();
        boolean anything = false;
        for (ZipTree.Node n : selected) {
            collectSkipped(n, result.skipped);
            if (n.isExtractable()) anything = true;
            result.filesPlanned += n.directory ? n.files : (n.item != null ? 1 : 0);
        }
        if (!anything) throw new ZipToolException(ZipToolException.Kind.NOTHING_TO_EXTRACT);
        long bytes = ZipTree.size(selected);
        if (o.usableSpace >= 0 && bytes + SPACE_MARGIN > o.usableSpace) {
            throw new ZipToolException(ZipToolException.Kind.NO_SPACE, bytes + "/" + o.usableSpace);
        }

        List<Object[]> folderTimes = new ArrayList<Object[]>();   // {OutDir, time}
        java.util.Set<String> taken = new java.util.HashSet<String>();
        boolean firstIsDirectory = false;
        try {
            for (ZipTree.Node n : selected) {
                if (!n.isExtractable()) continue;
                if (progress.isCancelled()) {
                    result.cancelled = true;
                    return;
                }
                String out = n.name;
                for (int k = 1; destination.exists(out) || taken.contains(ZipNames.key(out)); k++) out = ZipNames.numbered(n.name, n.directory, k);
                taken.add(ZipNames.key(out));
                if (n.directory) {
                    OutDir d;
                    try {
                        d = destination.createDir(out);
                    } catch (ZipToolException e) {
                        if (!skipTooLong(e, n, result)) throw e;
                        continue;
                    }
                    if (result.outputs.isEmpty()) firstIsDirectory = true;
                    out = d.getName();
                    result.outputs.add(out);
                    result.dirsCreated++;
                    if (!out.equals(n.name)) result.renamed.add(new String[]{n.getPath(), out});
                    if (n.ownEntry && n.time >= 0) folderTimes.add(new Object[]{d, n.time});
                    if (!extractFolder(reader, n, d, out, folderTimes, o, progress, result)) return;
                } else {
                    OutFile f;
                    try {
                        f = destination.createFile(out);
                    } catch (ZipToolException e) {
                        if (!skipTooLong(e, n, result)) throw e;
                        continue;
                    }
                    if (result.outputs.isEmpty()) firstIsDirectory = false;
                    out = f.getName();
                    result.outputs.add(out);
                    if (writeEntry(reader, n.item, f, out, o, progress, result) == WRITTEN) {
                        result.filesWritten++;
                        if (!out.equals(n.name) || n.item.renamed) result.renamed.add(new String[]{n.item.archiveName, out});
                    } else {
                        result.outputs.remove(result.outputs.size() - 1);    // cancelled or skipped: the file is gone again
                    }
                    if (result.cancelled) return;
                }
            }
        } finally {
            if (result.outputs.size() == 1) {
                result.outputName = result.outputs.get(0);
                result.outputIsDirectory = firstIsDirectory;
            }
            result.folders = result.dirsCreated;
        }
        if (o.restoreTimes) {
            for (int i = folderTimes.size() - 1; i >= 0; i--) {
                ((OutDir) folderTimes.get(i)[0]).setLastModified((Long) folderTimes.get(i)[1]);
            }
        }
    }

    /** A selected folder's content, depth first; false when cancelled. */
    private static boolean extractFolder(ZipReader reader, ZipTree.Node folder, OutDir dir, String path,
                                         List<Object[]> folderTimes, Options o, ZipProgress progress, Result result) throws IOException {
        for (ZipTree.Node c : folder.getChildren()) {
            if (progress.isCancelled()) {
                result.cancelled = true;
                return false;
            }
            if (!c.isExtractable()) continue;                // not extractable: listed in result.skipped already
            String childPath = path + "/" + c.name;
            if (c.directory) {
                OutDir d;
                try {
                    d = dir.createDir(c.name);
                } catch (ZipToolException e) {
                    if (!skipTooLong(e, c, result)) throw e;
                    continue;
                }
                result.dirsCreated++;
                if (c.item != null && c.item.renamed) result.renamed.add(new String[]{c.item.archiveName, childPath});
                if (c.ownEntry && c.time >= 0) folderTimes.add(new Object[]{d, c.time});
                if (!extractFolder(reader, c, d, childPath, folderTimes, o, progress, result)) return false;
            } else {
                OutFile f;
                try {
                    f = dir.createFile(c.name);
                } catch (ZipToolException e) {
                    if (!skipTooLong(e, c, result)) throw e;
                    continue;
                }
                if (writeEntry(reader, c.item, f, childPath, o, progress, result) == WRITTEN) {
                    result.filesWritten++;
                    if (c.item.renamed) result.renamed.add(new String[]{c.item.archiveName, childPath});
                }
                if (result.cancelled) return false;
            }
        }
        return true;
    }

    /** The not extractable entries in this subtree. */
    private static void collectSkipped(ZipTree.Node n, List<ZipExtractPlan.Skipped> into) {
        if (n.skipped != null) into.add(n.skipped);
        for (ZipTree.Node c : n.getChildren()) collectSkipped(c, into);
    }

    /** An item whose output path the file system refuses as too long: listed as skipped, the rest goes on. */
    private static boolean skipTooLong(ZipToolException e, ZipExtractPlan.Item item, Result result) {
        if (e.getKind() != ZipToolException.Kind.PATH_TOO_LONG) return false;
        result.skipped.add(new ZipExtractPlan.Skipped(item.entry, item.archiveName, ZipExtractPlan.SkipReason.PATH_TOO_LONG));
        return true;
    }

    /** {@link #skipTooLong(ZipToolException, ZipExtractPlan.Item, Result)} for a node of a selection: a folder lists its content. */
    private static boolean skipTooLong(ZipToolException e, ZipTree.Node n, Result result) {
        if (e.getKind() != ZipToolException.Kind.PATH_TOO_LONG) return false;
        listTooLong(n, result);
        return true;
    }

    private static void listTooLong(ZipTree.Node n, Result result) {
        boolean listed = n.item != null && (!n.directory || n.files == 0);    // a file, or an empty folder of its own
        if (listed) result.skipped.add(new ZipExtractPlan.Skipped(n.item.entry, n.item.archiveName, ZipExtractPlan.SkipReason.PATH_TOO_LONG));
        for (ZipTree.Node c : n.getChildren()) listTooLong(c, result);
    }

    /** The folder for {@code path}, creating the missing ones - each folder is looked up once. */
    private static OutDir folder(Map<String, OutDir> folders, String path, Result result) throws IOException {
        OutDir d = folders.get(path);
        if (d != null) return d;
        int slash = path.lastIndexOf('/');
        OutDir parent = folder(folders, slash < 0 ? "" : path.substring(0, slash), result);
        d = parent.createDir(path.substring(slash + 1));
        folders.put(path, d);
        result.dirsCreated++;
        return d;
    }

    /**
     * Writes one entry into {@code f} (created by the caller). SKIPPED: an encrypted entry without the password, or
     * with a wrong one - {@code f} is deleted again and the entry listed in {@code result.skipped}. CANCELLED: the
     * same, and {@code result.cancelled}. {@code shownPath} names the entry in reports.
     */
    private static int writeEntry(ZipReader reader, ZipExtractPlan.Item item, OutFile f, String shownPath, Options o,
                                  ZipProgress progress, Result result) throws IOException {
        InputStream in = null;
        OutputStream out = null;
        boolean ok = false;
        try {
            try {
                in = reader.openEntry(item.entry, progress, o.password);      // a wrong password fails here, before any output
            } catch (ZipToolException e) {
                ZipExtractPlan.SkipReason why = e.getKind() == ZipToolException.Kind.ENTRY_WRONG_PASSWORD ? ZipExtractPlan.SkipReason.WRONG_PASSWORD
                        : e.getKind() == ZipToolException.Kind.ENTRY_ENCRYPTED ? ZipExtractPlan.SkipReason.ENCRYPTED : null;
                if (why == null) throw e;
                f.delete();
                result.skipped.add(new ZipExtractPlan.Skipped(item.entry, item.archiveName, why));
                return SKIPPED;
            }
            out = f.openOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf, 0, buf.length)) > 0) out.write(buf, 0, n);
            ok = true;
        } catch (ZipToolException e) {
            if (e.getKind() == ZipToolException.Kind.CANCELLED) {
                closeQuietly(out);
                out = null;
                f.delete();
                result.cancelled = true;
                return CANCELLED;
            }
            if (!e.isEntryProblem()) throw e;
            // damaged: keep what was decoded, say so
            result.damaged.add(new String[]{shownPath, e.getKind().name()});
            ok = true;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { }
            }
            if (out != null) out.close();      // a write error on close (full disk) is not swallowed
        }
        if (ok && o.restoreTimes) f.setLastModified(item.entry.getLastModified());
        return WRITTEN;
    }

    private static void closeQuietly(OutputStream out) {
        if (out == null) return;
        try {
            out.close();
        } catch (IOException ignored) {
            // being deleted anyway
        }
    }
}
