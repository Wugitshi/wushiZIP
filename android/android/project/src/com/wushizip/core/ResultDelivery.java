package com.wushizip.core;

import java.io.*;
import java.util.function.BooleanSupplier;

/** Copies a result into a public destination without risking its only complete copy. */
public final class ResultDelivery<T> {
    public interface Destination<T> {
        T create(T parent, String name, boolean directory) throws Exception;
        OutputStream open(T file) throws Exception;
        long size(T file) throws Exception;
        void delete(T file) throws Exception;
    }

    private final Destination<T> destination;
    private final BooleanSupplier cancelled;

    public ResultDelivery(Destination<T> destination, BooleanSupplier cancelled) {
        this.destination = destination;
        this.cancelled = cancelled;
    }

    public T export(File folder, T parent) throws Exception {
        check();
        if (!folder.isDirectory()) throw new IOException("解压结果目录不存在");
        T target = destination.create(parent, folder.getName(), true);
        if (target == null) throw new IOException("无法创建输出文件夹");
        try {
            copyChildren(folder, target, new byte[1024 * 1024]);
            check();
            return target;
        } catch (Exception error) {
            // Only the new incomplete destination belongs to this operation.
            // Never remove an existing destination or the private recovery copy.
            try { destination.delete(target); } catch (Exception cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    private void copyChildren(File folder, T parent, byte[] buffer) throws Exception {
        File[] children = folder.listFiles();
        if (children == null) throw new IOException("无法读取解压结果：" + folder.getName());
        for (File child : children) {
            check();
            T target = destination.create(parent, child.getName(), child.isDirectory());
            if (target == null) throw new IOException("无法创建输出文件：" + child.getName());
            if (child.isDirectory()) {
                copyChildren(child, target, buffer);
            } else {
                long copied = 0, expected = child.length();
                try (InputStream input = new BufferedInputStream(new FileInputStream(child));
                     OutputStream output = destination.open(target)) {
                    if (output == null) throw new IOException("无法写入输出文件：" + child.getName());
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        check();
                        output.write(buffer, 0, count);
                        copied += count;
                    }
                    output.flush();
                }
                if (copied != expected || child.length() != expected)
                    throw new IOException("导出时源文件发生变化：" + child.getName());
                long savedSize = destination.size(target);
                if (savedSize >= 0 && savedSize != copied)
                    throw new IOException("输出文件不完整：" + child.getName());
            }
        }
    }

    private void check() throws InterruptedIOException {
        if (cancelled.getAsBoolean()) throw new InterruptedIOException("已取消导出");
    }

    /** Call only after export has returned successfully and its URI was recorded. */
    public static void release(File resultsRoot, File folder) throws IOException {
        File root = resultsRoot.getCanonicalFile(), target = folder.getCanonicalFile();
        if (!target.getPath().startsWith(root.getPath() + File.separator))
            throw new IOException("拒绝清理结果目录以外的文件");
        removeInside(root, target);
    }

    private static void removeInside(File root, File file) throws IOException {
        File target = file.getCanonicalFile();
        if (!target.getPath().startsWith(root.getPath() + File.separator))
            throw new IOException("拒绝清理结果目录以外的文件");
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children == null) throw new IOException("无法清理应用内副本");
            for (File child : children) removeInside(root, child);
        }
        if (target.exists() && !target.delete()) throw new IOException("无法清理应用内副本：" + target.getName());
    }
}
