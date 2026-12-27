package com.azp.defog;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/** 性能优化的「资源版本 → 目标表格文件」表（assets/perf_targets.txt）。 */
public final class PerfTargets {

    public static final class Entry {
        public String server, version, path;
        public long size;
        public long crc;
    }

    private static final List<Entry> ALL = new ArrayList<>();
    private static boolean loaded = false;

    private PerfTargets() { }

    public static void load(Context ctx) {
        if (loaded) return;
        loaded = true;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                ctx.getAssets().open("perf_targets.txt"), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t");
                if (p.length < 5) continue;
                Entry e = new Entry();
                e.server = p[0].trim();
                e.version = p[1].trim();
                e.path = p[2].trim();
                if (e.path.equals("-")) e.path = "";
                try { e.size = Long.parseLong(p[3].trim()); } catch (Exception ex) { e.size = 0; }
                try { e.crc = Long.parseLong(p[4].trim(), 16); } catch (Exception ex) { e.crc = 0; }
                ALL.add(e);
            }
        } catch (Exception ignored) { }
    }

    public static Entry exact(String server, String version) {
        for (Entry e : ALL) if (e.server.equals(server) && e.version.equals(version)) return e;
        // B服与官服资源同源：B服没登记这一版时，用官服那一行
        if ("bili".equals(server)) {
            for (Entry e : ALL) if ("cn".equals(e.server) && version.equals(e.version)) return e;
        }
        return null;
    }

    public static long latest(String server) {
        long max = -1;
        for (Entry e : ALL) if (e.server.equals(server)) max = Math.max(max, num(e.version));
        return max;
    }

    public static String latestText(String server) {
        String best = null;
        long max = -1;
        for (Entry e : ALL) if (e.server.equals(server) && num(e.version) > max) { max = num(e.version); best = e.version; }
        return best;
    }

    public static long num(String v) {
        try { return Long.parseLong(v.replaceAll("[^0-9]", "")); } catch (Exception e) { return -1; }
    }
}