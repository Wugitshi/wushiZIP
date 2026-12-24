package com.paranoiaworks.sse.ziptool;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns files and folders - given as {@link InNode}, so real files and SAF documents walk alike - into
 * the entries of a {@link ZipWriter}. Each root becomes a top-level entry: one folder gives
 * {@code Folder/...}, several items sit side by side at the root (what other tools produce for a
 * multi-item archive).
 *
 * @author Paranoia Works
 */
public final class ZipCompressor {

    private ZipCompressor() { }

    /** A file or folder to compress. */
    public interface InNode {
        String getName();

        boolean isDirectory();

        long length();

        long lastModified();

        /** The folder's content; null if it cannot be listed. */
        InNode[] listChildren() throws IOException;

        InputStream openStream() throws IOException;

        /** A stable identity (canonical path) to detect folder loops and the output file; may be null. */
        String getIdentity();
    }

    /** The walked tree, ready to write. */
    public static final class Prepared {
        final List<String> names = new ArrayList<String>();
        final List<InNode> nodes = new ArrayList<InNode>();    // null for folders
        final List<Long> sizes = new ArrayList<Long>();        // as seen by the walk
        final List<Long> folderTimes = new ArrayList<Long>();
        public int files;
        public int folders;
        public long totalBytes;
    }

    static final int MAX_DEPTH = 1000;

    /**
     * Walks {@code roots}. {@code excludeIdentity} (the archive being written, if it lies inside one of
     * the folders) is left out. Folders that cannot be listed stop the job.
     */
    public static Prepared prepare(List<InNode> roots, String excludeIdentity, ZipProgress progress) throws IOException {
        Prepared p = new Prepared();
        Set<String> onPath = new HashSet<String>();
        for (InNode root : roots) add(p, root, "", excludeIdentity, onPath, 0, progress != null ? progress : ZipProgress.NONE);
        return p;
    }

    private static void add(Prepared p, InNode node, String prefix, String exclude, Set<String> onPath, int depth,
                            ZipProgress progress) throws IOException {
        if (progress.isCancelled()) throw new ZipToolException(ZipToolException.Kind.CANCELLED);
        String id = node.getIdentity();
        if (id != null && id.equals(exclude)) return;
        String name = prefix + node.getName();
        if (!node.isDirectory()) {
            long size = node.length();
            p.names.add(name);
            p.nodes.add(node);
            p.sizes.add(size);
            p.folderTimes.add(0L);
            p.files++;
            p.totalBytes += size;
            return;
        }
        if (depth >= MAX_DEPTH || (id != null && !onPath.add(id))) return;   // a folder loop (symbolic links)
        p.names.add(name + "/");
        p.nodes.add(null);
        p.sizes.add(0L);
        p.folderTimes.add(node.lastModified());
        p.folders++;
        InNode[] children;
        try {
            children = node.listChildren();
        } catch (IOException | RuntimeException e) {
            throw new ZipToolException(ZipToolException.Kind.SOURCE_UNREADABLE, name, e);
        }
        if (children == null) throw new ZipToolException(ZipToolException.Kind.SOURCE_UNREADABLE, name);
        Arrays.sort(children, BY_NAME);
        for (InNode child : children) add(p, child, name + "/", exclude, onPath, depth + 1, progress);
        if (id != null) onPath.remove(id);
    }

    private static final Comparator<InNode> BY_NAME = new Comparator<InNode>() {
        @Override
        public int compare(InNode a, InNode b) {
            int c = a.getName().compareToIgnoreCase(b.getName());
            return c != 0 ? c : a.getName().compareTo(b.getName());
        }
    };

    /** Units of progress {@link #write} will report: every file's size, twice when it is read twice. */
    public static long workUnits(Prepared p, ZipWriter w) {
        long units = 0;
        for (int i = 0; i < p.names.size(); i++) {
            if (p.nodes.get(i) == null) continue;
            long size = p.sizes.get(i);
            units += w.needsPrePass(w.methodFor(p.names.get(i), size)) ? 2 * size : size;
        }
        return units;
    }

    /** Adds every prepared entry to {@code w}; the caller then calls {@link ZipWriter#finish()}. */
    public static void write(Prepared p, ZipWriter w) throws IOException {
        for (int i = 0; i < p.names.size(); i++) {
            final InNode n = p.nodes.get(i);
            if (n == null) {
                w.addDirectory(p.names.get(i), p.folderTimes.get(i));
                continue;
            }
            w.addFile(p.names.get(i), p.sizes.get(i), n.lastModified(), new ZipWriter.Input() {
                @Override
                public InputStream open() throws IOException {
                    return n.openStream();
                }
            });
        }
    }
}
