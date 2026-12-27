package com.azp.defog;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** 联网检查工具版本（version.json）。拉不到就用本地缓存，缓存也没有就返回 null。 */
public final class UpdateCheck {

    /** 版本文件（国内可用源，按顺序尝试，谁先成用谁） */
    public static final String[] SOURCES = {
            "https://gh-proxy.com/https://raw.githubusercontent.com/cvbnmzx3004-prog/Azur-Promilia-Update/main/version.json",
            "https://ghproxy.net/https://raw.githubusercontent.com/cvbnmzx3004-prog/Azur-Promilia-Update/main/version.json",
            "https://cdn.jsdmirror.com/gh/cvbnmzx3004-prog/Azur-Promilia-Update@main/version.json",
            "https://jsd.onmicrosoft.cn/gh/cvbnmzx3004-prog/Azur-Promilia-Update@main/version.json",
            "https://fastly.jsdelivr.net/gh/cvbnmzx3004-prog/Azur-Promilia-Update@main/version.json",
            "https://raw.githubusercontent.com/cvbnmzx3004-prog/Azur-Promilia-Update/main/version.json"
    };

    /** 下载入口：作者的网盘 */
    public static final String RELEASES = "https://pan.quark.cn/s/85c2869422c3";

    public static final class Info {
        public int code;
        public String name = "";
        public String url = RELEASES;
        public String changelog = "";
        public boolean force;
        public boolean fromCache;
    }

    public interface Cb { void done(Info info); }

    private UpdateCheck() { }

    /** 取版本号的"基版本"：1.0I → 1.0，只保留 整数.一位小数 */
    public static String base(String name) {
        if (name == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\s*(\\d+)\\.(\\d)").matcher(name.trim());
        return m.find() ? (m.group(1) + "." + m.group(2)) : name.trim();
    }

    /** 远端基版本是否比本机新（只比 整数.一位小数，字母后缀忽略） */
    public static boolean baseNewer(String remote, String local) {
        String a = base(remote), b = base(local);
        try {
            String[] pa = a.split("\\."), pb = b.split("\\.");
            int ma = Integer.parseInt(pa[0]), mi = Integer.parseInt(pa[1]);
            int na = Integer.parseInt(pb[0]), ni = Integer.parseInt(pb[1]);
            if (ma != na) return ma > na;
            return mi > ni;
        } catch (Exception e) {
            return false;
        }
    }

    /** 本机 versionName */
    public static String localName(Context ctx) {
        try { return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    public static int localCode(Context ctx) {
        try { return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode; }
        catch (Exception e) { return 0; }
    }

    public static Info cached(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences("azp_update", Context.MODE_PRIVATE);
            String raw = p.getString("json", null);
            if (raw == null) return null;
            Info i = parse(raw);
            i.fromCache = true;
            return i;
        } catch (Exception e) { return null; }
    }

    private static Info parse(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            Info i = new Info();
            i.code = o.optInt("versionCode", 0);
            i.name = o.optString("versionName", "");
            String u = o.optString("url", "");
            if (!u.isEmpty()) i.url = u;
            i.changelog = o.optString("changelog", "");
            i.force = o.optBoolean("force", false);
            return i;
        } catch (Exception e) { return null; }
    }

    /** 后台拉取，回调在主线程；失败时给缓存（可能为 null） */
    private static Info fetch(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestProperty("Cache-Control", "no-cache");
            c.connect();
            if (c.getResponseCode() != 200) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return parse(sb.toString());
        } catch (Throwable t) {
            return null;
        }
    }

    public static void check(final Context ctx, final Cb cb) {
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            public void run() {
                Info info = null;
                for (String src : SOURCES) {
                    info = fetch(src);
                    if (info != null) break;
                }
                if (info == null) info = cached(ctx);
                final Info f = info;
                ui.post(new Runnable() { public void run() { cb.done(f); } });
            }
        }).start();
    }

}
