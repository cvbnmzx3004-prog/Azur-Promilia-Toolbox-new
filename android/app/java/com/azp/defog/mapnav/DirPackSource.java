package com.azp.defog.mapnav;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 文件夹来源（已解压的星图项目，或包含它的上层文件夹） */
public final class DirPackSource implements PackSource {

    public static final int MAX_FILES = 300000;
    private final File dir;

    public DirPackSource(File dir) { this.dir = dir; }

    @Override public String label() { return dir.getName(); }

    @Override public Map<String, Long> index() throws IOException {
        if (!dir.isDirectory()) throw new IOException("不是文件夹：" + dir);
        Map<String, Long> out = new LinkedHashMap<String, Long>();
        ArrayDeque<File> stack = new ArrayDeque<File>();
        ArrayDeque<String> pre = new ArrayDeque<String>();
        stack.push(dir); pre.push("");
        while (!stack.isEmpty()) {
            File d = stack.pop(); String p = pre.pop();
            File[] fs = d.listFiles();
            if (fs == null) continue;
            Arrays.sort(fs);
            for (File f : fs) {
                String n = f.getName();
                if (n.equals("node_modules") || n.equals(".git")) continue;
                if (f.isFile() && n.toLowerCase(Locale.ROOT).endsWith(".exe")) continue;  // 导入不需要 exe
                if (f.isDirectory()) { stack.push(f); pre.push(p + n + "/"); }
                else {
                    out.put(p + n, f.length());
                    if (out.size() >= MAX_FILES) return out;
                }
            }
        }
        return out;
    }

    @Override public InputStream open(String path) throws IOException {
        File f = new File(dir, path);
        // 防止 .. 跳出所选文件夹
        if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath())) throw new IOException("路径不在所选文件夹内：" + path);
        return new FileInputStream(f);
    }

    @Override public void close() { }
}
