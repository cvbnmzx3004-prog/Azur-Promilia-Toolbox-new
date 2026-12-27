package com.azp.defog.maplive;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import com.azp.defog.mapnav.DirPackSource;
import com.azp.defog.mapnav.ExternalDocPath;
import com.azp.defog.mapnav.PackSource;
import com.azp.defog.mapnav.ZipPackSource;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;

/**
 * 把文件管理器里选的压缩包 / 文件夹（content:// 链接）变成 PackSource。读法按快慢依次试：
 *   1. 链接能还原成真实路径（内部存储、存储卡、下载目录）→ 直接按文件读，最快，不占额外空间；
 *   2. 压缩包的链接不能还原（别的文件提供方）→ 通过文件描述符 /proc/self/fd/N 当文件读，不复制；
 *   3. 还不行 → 复制到工具的缓存目录再读（压缩包有几百 MB，先检查空间，导入完删除）；
 *   文件夹还原不出路径 → 读不了（逐个文件走 ContentResolver 太慢、也不稳），提示改选压缩包或把文件夹放到手机存储里。
 */
public final class PackPicker {

    private PackPicker() { }

    public static PackSource open(Context c, Uri uri, boolean tree, java.util.List<String> notes) throws IOException {
        String path = pathOf(uri, tree);
        if (path != null) {
            File f = new File(path);
            if (tree && f.isDirectory() && f.canRead()) return new DirPackSource(f);
            if (!tree && f.isFile() && f.canRead()) return new ZipPackSource(f, f.getName());
            notes.add("按路径读不到 " + path + "（可能没有「所有文件访问」权限），换别的读法");
        }
        if (tree) {
            throw new IOException("读不了这个文件夹（它不在手机内部存储或存储卡的普通目录里）。请改选压缩包，或把星图文件夹放到手机存储（如 Download）里再选。");
        }
        String name = displayName(c, uri);
        // 2. 文件描述符
        try {
            final ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd != null) {
                final File fd = new File("/proc/self/fd/" + pfd.getFd());
                ZipPackSource z = new ZipPackSource(fd, name);
                try {
                    z.index();                                   // 能读出目录 = 可用
                    final ZipPackSource zz = z;
                    return new PackSource() {
                        @Override public String label() { return zz.label(); }
                        @Override public Map<String, Long> index() throws IOException { return zz.index(); }
                        @Override public InputStream open(String p) throws IOException { return zz.open(p); }
                        @Override public void close() throws IOException { try { zz.close(); } finally { pfd.close(); } }
                    };
                } catch (IOException e) {
                    try { z.close(); } catch (IOException ignored) { }
                    try { pfd.close(); } catch (IOException ignored) { }
                    notes.add("文件描述符读不了压缩包（" + e.getMessage() + "），改为复制到缓存");
                }
            }
        } catch (Throwable t) {
            notes.add("打不开文件描述符：" + t);
        }
        // 3. 复制到缓存
        long size = sizeOf(c, uri);
        File cache = c.getCacheDir();
        if (size > 0 && cache.getUsableSpace() < size + (64L << 20)) {
            throw new IOException("手机空间不够：这个压缩包有 " + (size >> 20) + " MB，缓存目录只剩 " + (cache.getUsableSpace() >> 20) + " MB。请先清理，或把压缩包放到内部存储的 Download 目录再选。");
        }
        final File tmp = new File(cache, "starmap-import.zip");
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("打不开所选文件");
        try {
            OutputStream out = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally { out.close(); }
        } finally { in.close(); }
        notes.add("已复制到缓存（导入完成后自动删除）");
        return new ZipPackSource(tmp, name) {
            @Override public void close() throws IOException {
                try { super.close(); } finally { tmp.delete(); }
            }
        };
    }

    static String pathOf(Uri uri, boolean tree) {
        try {
            String id = tree ? DocumentsContract.getTreeDocumentId(uri) : DocumentsContract.getDocumentId(uri);
            return ExternalDocPath.toPath(uri.getAuthority(), id, Environment.getExternalStorageDirectory().getAbsolutePath());
        } catch (Throwable t) {
            return null;
        }
    }

    static String displayName(Context c, Uri uri) {
        android.database.Cursor q = null;
        try {
            q = c.getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (q != null && q.moveToFirst()) return q.getString(0);
        } catch (Throwable ignored) {
        } finally { if (q != null) q.close(); }
        String p = uri.getLastPathSegment();
        return p == null ? "星图压缩包" : p;
    }

    static long sizeOf(Context c, Uri uri) {
        android.database.Cursor q = null;
        try {
            q = c.getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.SIZE}, null, null, null);
            if (q != null && q.moveToFirst() && !q.isNull(0)) return q.getLong(0);
        } catch (Throwable ignored) {
        } finally { if (q != null) q.close(); }
        return -1;
    }
}
