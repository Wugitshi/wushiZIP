package com.paranoiaworks.sse.ziptool;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An archive as folders and files - for browsing it and for extracting a part of it
 * ({@link ZipExtractor#extractSelection}).
 * <p>
 * Built on an extraction plan, so every name shown is the name an extraction writes: made safe and
 * unique regardless of case ({@link ZipExtractPlan}). The tree starts at the archive's own root - a
 * ZIP of one folder shows that folder - whatever layout a full extraction would use. Encrypted files are
 * ordinary nodes ({@link Node#encrypted}; extracting them takes the password). Entries in an encryption or a
 * compression method this reader lacks are shown as well (they are in the archive, and their absence would
 * be the bigger surprise) but are not extractable. Unsafe paths, links and Mac metadata are not shown at all.
 *
 * @author Paranoia Works
 */
public final class ZipTree {

    /** A file or a folder of the archive. */
    public static final class Node {
        public final String name;
        public final boolean directory;
        public final Node parent;
        /** File: the entry to extract. Folder: the folder's own entry, or null when only implied by its content. */
        public ZipExtractPlan.Item item;
        /** A file that is shown but cannot be extracted (unsupported encryption or compression method). */
        public ZipExtractPlan.Skipped skipped;
        /** File: encrypted (ZipCrypto or AES) - extracting it takes the password. */
        public boolean encrypted;
        /** Folder: encrypted files below it. */
        public int encryptedFiles;
        /** File: its size. Folder: the size of the extractable files below it. */
        public long size;
        /** Folder: the number of extractable files below it. */
        public int files;
        /** Last-modified time; -1 when there is none (a folder without an entry of its own). */
        public long time = -1;
        /** Plan items in this subtree, the node's own included - what extracting it would write. */
        int items;
        /** Compressed bytes of the extractable files in this subtree (the units of progress). */
        long compressed;
        boolean ownEntry;                       // a folder with an entry of its own (also an empty one)
        private List<Node> children;            // folders only
        private Map<String, Node> byKey;        // folders only: children by case-insensitive name
        private boolean sorted;

        Node(String name, boolean directory, Node parent) {
            this.name = name;
            this.directory = directory;
            this.parent = parent;
            if (directory) {
                children = new ArrayList<Node>();
                byKey = new HashMap<String, Node>();
            }
        }

        /** Folders first, then by name regardless of case - the order of the file list. */
        public List<Node> getChildren() {
            if (children == null) return Collections.emptyList();
            if (!sorted) {
                Collections.sort(children, ORDER);
                sorted = true;
            }
            return Collections.unmodifiableList(children);
        }

        /** Something extracting this node would write. */
        public boolean isExtractable() {
            return directory ? (items > 0 || ownEntry) : item != null;
        }

        /** The path from the archive's root, '/'-separated; "" for the root itself. */
        public String getPath() {
            if (parent == null) return "";
            String p = parent.getPath();
            return p.length() == 0 ? name : p + "/" + name;
        }

        Node child(String name) {
            return byKey != null ? byKey.get(ZipNames.key(name)) : null;
        }

        void add(Node n) {
            children.add(n);
            byKey.put(ZipNames.key(n.name), n);
            sorted = false;
        }
    }

    private static final Comparator<Node> ORDER = new Comparator<Node>() {
        @Override
        public int compare(Node a, Node b) {
            if (a.directory != b.directory) return a.directory ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        }
    };

    public final ZipExtractPlan plan;
    public final Node root;
    /** Entries shown as not extractable (unsupported encryption or compression method). */
    public int notExtractable;
    private String lastFolderPath;              // building: the folder of the item before, looked up once
    private Node lastFolder;
    private Calendar calendar;                  // building: DOS times converted with one calendar

    private ZipTree(ZipExtractPlan plan) {
        this.plan = plan;
        this.root = new Node("", true, null);
    }

    public static ZipTree build(ZipExtractPlan plan) {
        ZipTree t = new ZipTree(plan);
        t.calendar = Calendar.getInstance();
        for (ZipExtractPlan.Item it : plan.items) t.addItem(t.browsePath(it), it);
        if (plan.layout == ZipExtractPlan.Layout.SINGLE_ROOT_FOLDER && plan.rootName != null) {
            Node rootFolder = t.folder(t.root, plan.rootName);
            if (rootFolder != null && plan.rootEntry != null) {
                rootFolder.ownEntry = true;
                rootFolder.time = plan.rootEntry.getLastModified(t.calendar);
            }
        }
        for (ZipExtractPlan.Skipped s : plan.skipped) {
            if (s.reason != ZipExtractPlan.SkipReason.ENCRYPTED && s.reason != ZipExtractPlan.SkipReason.ENCRYPTION_UNSUPPORTED
                    && s.reason != ZipExtractPlan.SkipReason.UNSUPPORTED_METHOD) continue;
            ZipNames.SafePath sp = ZipNames.sanitize(s.archiveName, s.entry.isFromDosHost());
            if (sp.unsafe || sp.components.isEmpty()) continue;
            if (t.addSkipped(sp.components, s)) t.notExtractable++;
        }
        aggregate(t.root);
        t.calendar = null;                      // building only
        t.lastFolder = null;
        t.lastFolderPath = null;
        return t;
    }

    /** The node at {@code path} (as {@link Node#getPath} gives it), or null. */
    public Node find(String path) {
        Node n = root;
        if (path == null || path.length() == 0) return n;
        for (String part : path.split("/", -1)) {
            n = n.child(part);
            if (n == null) return null;
        }
        return n;
    }

    /** Compressed bytes of the extractable files in these nodes - the extraction's units of progress. */
    public static long compressedSize(List<Node> nodes) {
        long sum = 0;
        for (Node n : nodes) sum += n.compressed;
        return sum;
    }

    /** Sizes of the extractable files in these nodes. */
    public static long size(List<Node> nodes) {
        long sum = 0;
        for (Node n : nodes) sum += n.size;
        return sum;
    }

    /** Encrypted files in these nodes: if any, extracting them takes the password. */
    public static int encryptedFiles(List<Node> nodes) {
        int sum = 0;
        for (Node n : nodes) sum += n.directory ? n.encryptedFiles : (n.encrypted && n.item != null ? 1 : 0);
        return sum;
    }

    // ------------------------------------------------------------------ building

    /** A plan item's path from the archive's root (the plan's own paths start below a single root folder). */
    private String browsePath(ZipExtractPlan.Item it) {
        switch (plan.layout) {
            case SINGLE_ROOT_FOLDER: return plan.rootName + "/" + it.path;
            case SINGLE_FILE: return plan.rootName;
            default: return it.path;
        }
    }

    private void addItem(String path, ZipExtractPlan.Item it) {
        int slash = path.lastIndexOf('/');
        String folderPath = slash < 0 ? "" : path.substring(0, slash);
        Node folder;
        if (lastFolder != null && folderPath.equals(lastFolderPath)) {
            folder = lastFolder;
        } else {
            folder = root;
            if (slash >= 0) {
                for (String part : folderPath.split("/", -1)) {
                    folder = folder(folder, part);
                    if (folder == null) return;             // cannot happen with a plan's unique paths
                }
            }
            lastFolderPath = folderPath;
            lastFolder = folder;
        }
        String leaf = path.substring(slash + 1);
        if (it.directory) {
            Node d = folder(folder, leaf);
            if (d == null) return;
            d.item = it;
            d.ownEntry = true;
            d.time = it.entry.getLastModified(calendar);
            return;
        }
        Node f = new Node(leaf, false, folder);
        f.item = it;
        f.encrypted = it.entry.isEncrypted();
        f.size = it.entry.getSize();
        f.time = it.entry.getLastModified(calendar);
        folder.add(f);
    }

    /** The child folder of this name, created if missing; null if a file has the name. */
    private Node folder(Node parent, String name) {
        Node n = parent.child(name);
        if (n == null) {
            n = new Node(name, true, parent);
            parent.add(n);
            return n;
        }
        return n.directory ? n : null;
    }

    /** Shows a not extractable file where its path puts it (numbered if that name is taken). */
    private boolean addSkipped(List<String> components, ZipExtractPlan.Skipped s) {
        Node folder = root;
        for (int i = 0; i < components.size() - 1; i++) {
            folder = folder(folder, components.get(i));
            if (folder == null) return false;               // goes "through" a file: not worth showing
        }
        String leaf = components.get(components.size() - 1);
        String name = leaf;
        for (int n = 1; folder.child(name) != null; n++) name = ZipNames.numbered(leaf, false, n);
        Node f = new Node(name, false, folder);
        f.skipped = s;
        f.size = s.entry.getSize();
        f.time = s.entry.getLastModified(calendar);
        folder.add(f);
        return true;
    }

    private static void aggregate(Node folder) {
        long size = 0, compressed = 0;
        int files = 0, items = folder.item != null ? 1 : 0, encrypted = 0;
        for (Node c : folder.children) {
            if (c.directory) {
                aggregate(c);
                size += c.size;
                files += c.files;
                items += c.items;
                compressed += c.compressed;
                encrypted += c.encryptedFiles;
            } else if (c.item != null) {
                c.items = 1;
                c.compressed = c.item.entry.getCompressedSize();
                size += c.size;
                files++;
                items++;
                compressed += c.compressed;
                if (c.encrypted) encrypted++;
            }
        }
        folder.size = size;
        folder.files = files;
        folder.items = items;
        folder.compressed = compressed;
        folder.encryptedFiles = encrypted;
    }
}
