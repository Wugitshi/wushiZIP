package com.wushizip.android;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import com.wushizip.core.ResultDelivery;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** SAF output and browsing. A document grant alone does not grant access to its siblings. */
final class ResultStorage implements ResultDelivery.Destination<Uri> {
    private final Context context;
    private final ContentResolver resolver;

    ResultStorage(Context context) { this.context = context; resolver = context.getContentResolver(); }

    Uri outputParent(String chosenTree, Uri source) {
        if (!chosenTree.isEmpty()) {
            Uri tree = Uri.parse(chosenTree);
            return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        }
        // ExternalStorageProvider documents use volume:path IDs. Other providers
        // have opaque IDs; asking the user for a directory is safer than guessing.
        if (source == null || !"com.android.externalstorage.documents".equals(source.getAuthority()) ||
            !DocumentsContract.isDocumentUri(context, source)) return null;
        String id = DocumentsContract.getDocumentId(source);
        int colon = id.indexOf(':'), slash = id.lastIndexOf('/');
        if (colon < 0) return null;
        String parentId = slash > colon ? id.substring(0, slash) : id.substring(0, colon + 1);
        List<Uri> grants = new ArrayList<>();
        if (DocumentsContract.isTreeUri(source) && context.checkUriPermission(source, android.os.Process.myPid(),
            android.os.Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED) grants.add(source);
        for (UriPermission permission : resolver.getPersistedUriPermissions())
            if (permission.isWritePermission()) grants.add(permission.getUri());
        for (Uri grant : grants) {
            if (!DocumentsContract.isTreeUri(grant) || !Objects.equals(source.getAuthority(), grant.getAuthority())) continue;
            String rootId = DocumentsContract.getTreeDocumentId(grant);
            String prefix = rootId.endsWith(":") || rootId.endsWith("/") ? rootId : rootId + "/";
            if (parentId.equals(rootId) || parentId.startsWith(prefix))
                return DocumentsContract.buildDocumentUriUsingTree(grant, parentId);
        }
        return null;
    }

    Uri export(File folder, Uri parent, BooleanSupplier stop) throws Exception {
        if (parent == null) throw new IOException("请授权一个系统输出文件夹");
        return new ResultDelivery<Uri>(this, stop).export(folder, parent);
    }

    public Uri create(Uri parent, String name, boolean directory) throws Exception {
        return DocumentsContract.createDocument(resolver, parent, directory ? DocumentsContract.Document.MIME_TYPE_DIR : mime(name), name);
    }
    public OutputStream open(Uri file) throws Exception { return resolver.openOutputStream(file, "w"); }
    public long size(Uri file) throws Exception {
        try (Cursor cursor = resolver.query(file, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() && !cursor.isNull(0) ? cursor.getLong(0) : -1;
        }
    }
    public void delete(Uri file) throws Exception {
        if (!DocumentsContract.deleteDocument(resolver, file)) throw new IOException("无法移除未完成的导出文件");
    }

    static String mime(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    static final class Entry {
        final Uri uri; final String name, mime;
        Entry(Uri uri, String name, String mime) { this.uri = uri; this.name = name; this.mime = mime; }
        boolean isDirectory() { return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime); }
    }

    List<Entry> children(Uri parent) throws IOException {
        boolean tree = DocumentsContract.isTreeUri(parent);
        String id = DocumentsContract.getDocumentId(parent);
        Uri children = tree ? DocumentsContract.buildChildDocumentsUriUsingTree(parent, id) : DocumentsContract.buildChildDocumentsUri(parent.getAuthority(), id);
        List<Entry> entries = new ArrayList<>();
        try (Cursor cursor = resolver.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) throw new IOException("无法读取输出目录");
            while (cursor.moveToNext()) {
                Uri uri = tree ? DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0)) :
                    DocumentsContract.buildDocumentUri(parent.getAuthority(), cursor.getString(0));
                entries.add(new Entry(uri, cursor.getString(1), cursor.getString(2)));
            }
        }
        entries.sort(Comparator.comparing((Entry entry) -> !entry.isDirectory()).thenComparing(entry -> entry.name));
        return entries;
    }

    void collect(Uri parent, List<Uri> files) throws IOException {
        for (Entry entry : children(parent)) {
            if (entry.isDirectory()) collect(entry.uri, files); else files.add(entry.uri);
            if (files.size() > 100000) throw new IOException("结果文件过多，请从系统文件管理器中分享");
        }
    }
}
