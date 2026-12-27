package com.azp.defog.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 图片槽位加载器。
 *
 * 界面里每一处「可以放图」的位置都有一个槽位名，例如：
 *   hero               首页顶部横幅
 *   card_<功能id>       功能卡片背景（也用作该功能页的顶部图）
 *   server_cn / bili / tw / jp   服务器方块
 *   about              关于页横幅
 * 在 android/app/assets/art/ 里放同名文件（slot.jpg / slot.webp / slot.png）就会自动替换；
 * 没有文件时回退到 {@link SkyArt} 的程序化画面。不放任何图片也完全能用。
 *
 * assets/art/art.txt（可选，手动维护）每行：
 *   槽位 TAB 焦点x TAB 焦点y TAB 署名/来源
 * 焦点用于居中裁切（0~1），署名会列在「关于」页的素材致谢里。
 */
public final class Art {

    private Art() { }

    private static final String DIR = "art";
    private static final String[] EXT = {".jpg", ".webp", ".png", ".jpeg"};

    private static Set<String> files;
    private static final Map<String, float[]> FOCUS = new HashMap<>();
    private static final List<String[]> CREDITS = new ArrayList<>();

    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(24 * 1024 * 1024) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };

    private static synchronized void init(Context ctx) {
        if (files != null) return;
        files = new HashSet<>();
        try {
            String[] ls = ctx.getAssets().list(DIR);
            if (ls != null) for (String f : ls) files.add(f);
        } catch (Exception ignored) { }
        if (files.contains("art.txt")) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    ctx.getAssets().open(DIR + "/art.txt"), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    String[] p = line.split("\t");
                    if (p.length < 1) continue;
                    String slot = p[0].trim();
                    float fx = 0.5f, fy = 0.4f;
                    try { if (p.length > 1) fx = Float.parseFloat(p[1].trim()); } catch (Exception ignored) { }
                    try { if (p.length > 2) fy = Float.parseFloat(p[2].trim()); } catch (Exception ignored) { }
                    FOCUS.put(slot, new float[]{fx, fy});
                    if (p.length > 3 && !p[3].trim().isEmpty() && fileFor(slot) != null) {
                        CREDITS.add(new String[]{slot, p[3].trim()});
                    }
                }
            } catch (Exception ignored) { }
        }
    }

    private static String fileFor(String slot) {
        for (String e : EXT) if (files.contains(slot + e)) return slot + e;
        return null;
    }

    /** 这个槽位有没有真实图片 */
    public static boolean has(Context ctx, String slot) {
        init(ctx);
        return fileFor(slot) != null;
    }

    /** 是否带了任何真实图片（关于页决定要不要显示素材致谢） */
    public static boolean anyArt(Context ctx) {
        init(ctx);
        for (String f : files) {
            for (String e : EXT) if (f.endsWith(e)) return true;
        }
        return false;
    }

    public static List<String[]> credits(Context ctx) {
        init(ctx);
        return CREDITS;
    }

    public static float[] focus(Context ctx, String slot) {
        init(ctx);
        float[] f = FOCUS.get(slot);
        return f == null ? new float[]{0.5f, 0.4f} : f;
    }

    /** 读取真实图片，缩到不比目标宽很多；没有文件返回 null */
    public static Bitmap load(Context ctx, String slot, int targetW) {
        init(ctx);
        String f = fileFor(slot);
        if (f == null) return null;
        String key = f + "@" + targetW;
        Bitmap hit = CACHE.get(key);
        if (hit != null) return hit;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = ctx.getAssets().open(DIR + "/" + f);
            BitmapFactory.decodeStream(in, null, o);
            in.close();
            int sample = 1;
            while (o.outWidth / (sample * 2) >= targetW * 1.2f && sample < 16) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            in = ctx.getAssets().open(DIR + "/" + f);
            Bitmap b = BitmapFactory.decodeStream(in, null, o2);
            in.close();
            if (b != null) CACHE.put(key, b);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    // 程序化画面缓存（按槽位+尺寸+深浅）
    private static final LruCache<String, Bitmap> SKY =
            new LruCache<String, Bitmap>(16 * 1024 * 1024) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };

    public static Bitmap sky(String slot, int w, int h, boolean dark) {
        String key = slot + "|" + w + "x" + h + "|" + dark;
        Bitmap b = SKY.get(key);
        if (b == null) {
            b = SkyArt.render(slot, w, h, dark);
            SKY.put(key, b);
        }
        return b;
    }
}
