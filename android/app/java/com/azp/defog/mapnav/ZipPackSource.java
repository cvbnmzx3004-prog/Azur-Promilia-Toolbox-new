package com.azp.defog.mapnav;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** zip 压缩包来源。ZipFile 按需读目录，不整包解压（几百 MB 的包也只读用得到的部分） */
public class ZipPackSource implements PackSource {

    private final File file;
    private final String label;
    private ZipFile zf;
    private final Map<String, String> real = new HashMap<String, String>();   // 规范化路径 → zip 里的原名

    public ZipPackSource(File file) { this(file, file.getName()); }

    public ZipPackSource(File file, String label) {
        this.file = file; this.label = label;
    }

    private ZipFile zip() throws IOException {
        if (zf == null) zf = new ZipFile(file);
        return zf;
    }

    @Override public String label() { return label; }

    @Override public Map<String, Long> index() throws IOException {
        Map<String, Long> out = new LinkedHashMap<String, Long>();
        Enumeration<? extends ZipEntry> en = zip().entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String n = e.getName().replace('\\', '/');
            while (n.startsWith("/")) n = n.substring(1);
            if (n.isEmpty() || n.contains("../")) continue;      // 不认带 .. 的路径（只读，不会写出去，但也别当真）
            // 新版 Windows 构建包含有大量 exe（启动器、门禁、导出工具等），导入只需要地图图片与点位
            if (n.toLowerCase(Locale.ROOT).endsWith(".exe")) continue;
            out.put(n, e.getSize());
            real.put(n, e.getName());
        }
        return out;
    }

    @Override public InputStream open(String path) throws IOException {
        if (real.isEmpty()) index();
        String r = real.get(path);
        ZipEntry e = zip().getEntry(r != null ? r : path);
        if (e == null) throw new IOException("压缩包里没有 " + path);
        return zip().getInputStream(e);
    }

    @Override public void close() throws IOException {
        if (zf != null) { zf.close(); zf = null; }
    }
}
