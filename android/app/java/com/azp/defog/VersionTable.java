package com.azp.defog;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置「资源版本 → 目标容器名单」表（assets/targets.txt）。
 * 版本对不上就不动手：旧的提示升级游戏，新的提示等工具更新或走深度扫描。
 */
public final class VersionTable {

    public static final class Entry {
        public String serverId, version;
        public List<String> files = new ArrayList<>();
    }

    private static final Map<String, List<Entry>> TABLE = new LinkedHashMap<>();

    private VersionTable() { }

    public static void load(Context ctx) {
        if (!TABLE.isEmpty()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                ctx.getAssets().open("targets.txt"), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t");
                if (p.length < 3) continue;
                Entry e = new Entry();
                e.serverId = p[0].trim();
                e.version = p[1].trim();
                e.files.addAll(Arrays.asList(p[2].split(",")));
                List<Entry> list = TABLE.get(e.serverId);
                if (list == null) { list = new ArrayList<>(); TABLE.put(e.serverId, list); }
                list.add(e);
            }
        } catch (Exception ignored) { }
    }

    public static Entry exact(String serverId, String version) {
        List<Entry> l = TABLE.get(serverId);
        if (l == null) return null;
        for (Entry e : l) if (e.version.equals(version)) return e;
        return null;
    }

    /** 已内置的最高版本（用来判断“游戏太新”还是“游戏太旧”） */
    public static long latest(String serverId) {
        long max = -1;
        List<Entry> l = TABLE.get(serverId);
        if (l != null) for (Entry e : l) max = Math.max(max, num(e.version));
        return max;
    }

    public static String latestText(String serverId) {
        String best = null;
        long max = -1;
        List<Entry> l = TABLE.get(serverId);
        if (l != null) for (Entry e : l) if (num(e.version) > max) { max = num(e.version); best = e.version; }
        return best == null ? "未知" : best;
    }

    // ---------------- 深度扫描后写入的本地预设 ----------------

    private static final String PREF = "azp_custom_targets";

    /** 读出某服某版本的本地预设（深度扫描得到），没有就返回 null */
    public static Entry custom(Context ctx, String serverId, String version) {
        try {
            android.content.SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String key = serverId + "|" + version;
            String raw = p.getString(key, null);
            if (raw == null || raw.isEmpty()) return null;
            Entry e = new Entry();
            e.serverId = serverId;
            e.version = version;
            e.files.addAll(Arrays.asList(raw.split(",")));
            return e;
        } catch (Exception e) {
            return null;
        }
    }

    /** 深度扫描后把「版本 → 文件名」写进本地预设 */
    public static void saveCustom(Context ctx, String serverId, String version, List<String> files) {
        try {
            android.content.SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            StringBuilder sb = new StringBuilder();
            for (String f : files) { if (sb.length() > 0) sb.append(','); sb.append(f); }
            p.edit().putString(serverId + "|" + version, sb.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** 本地预设里最新的版本号（没有返回 null） */
    public static String customLatest(Context ctx, String serverId) {
        try {
            android.content.SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String best = null;
            long max = -1;
            for (String k : p.getAll().keySet()) {
                if (!k.startsWith(serverId + "|")) continue;
                String ver = k.substring(serverId.length() + 1);
                if (num(ver) > max) { max = num(ver); best = ver; }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** 本地预设里该服出现过的所有版本号 */
    public static List<String> customVersions(Context ctx, String serverId) {
        List<String> out = new ArrayList<>();
        try {
            android.content.SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            for (String k : p.getAll().keySet()) {
                if (!k.startsWith(serverId + "|")) continue;
                out.add(k.substring(serverId.length() + 1));
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** 版本号字符串里数字最大的那个；空表返回 null（「未知」这类非数字版本也能取到） */
    public static String newest(List<String> versions) {
        String best = null;
        long max = Long.MIN_VALUE;
        for (String v : versions) {
            long n = num(v);
            if (best == null || n > max) { max = n; best = v; }
        }
        return best;
    }

    /** 内置表里该服所有版本登记过的容器名（跨版本并集，版本号对不上时兜底） */
    public static List<String> anyFiles(String serverId) {
        List<String> out = new ArrayList<>();
        List<Entry> l = TABLE.get(serverId);
        if (l != null) for (Entry e : l) for (String f : e.files) if (!out.contains(f)) out.add(f);
        return out;
    }

    /** 本地预设里该服所有版本出现过的容器名（跨版本并集） */
    public static List<String> anyCustomFiles(Context ctx, String serverId) {
        List<String> out = new ArrayList<>();
        for (String v : customVersions(ctx, serverId)) {
            Entry e = custom(ctx, serverId, v);
            if (e == null) continue;
            for (String f : e.files) if (!out.contains(f)) out.add(f);
        }
        return out;
    }

    public static long num(String v) {
        try { return Long.parseLong(v.replaceAll("[^0-9]", "")); } catch (Exception e) { return -1; }
    }
}