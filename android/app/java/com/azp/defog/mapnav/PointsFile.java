package com.azp.defog.mapnav;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 读 PointsExport 写出的点位文件（<id>.pts）。几千个点，直接全读进内存（float 数组 + 少量字符串）。
 * 给以后的「怪群热力图」用：按分类取点、取游戏坐标，再用 MapCal.fromGame 换成世界坐标。纯 Java。
 */
public final class PointsFile {

    public static final class Cat {
        public int index;
        public String key = "", label = "", group = "";
        public int count;
    }

    public String mapId = "", source = "", license = "";
    /** 说明栏的长度上限；0 = 旧版导入的文件（上限 160，长名单被截断过） */
    public int noteMax;
    public final List<Cat> cats = new ArrayList<Cat>();
    public int n;
    public float[] x = new float[256], z = new float[256];
    public int[] cat = new int[256];
    public final List<String> name = new ArrayList<String>(), note = new ArrayList<String>();

    public static PointsFile read(InputStream in) throws IOException {
        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16);
        try {
            String head = br.readLine();
            if (head == null || !head.equals(PointsExport.HEAD)) throw new IOException("不是点位文件（文件头不对）");
            PointsFile f = new PointsFile();
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] p = line.split("\t", -1);
                if (p[0].equals("map") && p.length > 1) f.mapId = p[1];
                else if (p[0].equals("source") && p.length > 1) f.source = p[1];
                else if (p[0].equals("license") && p.length > 1) f.license = p[1];
                else if (p[0].equals("notemax") && p.length > 1) { try { f.noteMax = Integer.parseInt(p[1].trim()); } catch (NumberFormatException ignored) { } }
                else if (p[0].equals("C") && p.length >= 6) {
                    Cat c = new Cat();
                    c.index = Integer.parseInt(p[1]); c.key = p[2]; c.label = p[3]; c.group = p[4];
                    c.count = (int) Long.parseLong(p[5]);
                    f.cats.add(c);
                } else if (p[0].equals("P") && p.length >= 6) {
                    f.add(Integer.parseInt(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3]), p[4], p[5]);
                }
            }
            return f;
        } finally {
            try { br.close(); } catch (IOException ignored) { }
        }
    }

    private void add(int c, float px, float pz, String nm, String nt) {
        if (n == x.length) {
            x = java.util.Arrays.copyOf(x, n * 2); z = java.util.Arrays.copyOf(z, n * 2); cat = java.util.Arrays.copyOf(cat, n * 2);
        }
        x[n] = px; z[n] = pz; cat[n] = c; name.add(nm); note.add(nt);
        n++;
    }

    /** 某个分类（按 key）有多少点 */
    public int countOf(String key) {
        int ci = -1;
        for (Cat c : cats) if (c.key.equals(key)) { ci = c.index; break; }
        if (ci < 0) return 0;
        int k = 0;
        for (int i = 0; i < n; i++) if (cat[i] == ci) k++;
        return k;
    }
}
