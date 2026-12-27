package com.azp.defog.stamina;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;

/** 把各资源的最后读数存成一个小 JSON，放在 App 私有目录。读写都走 tracker(Context)，别在别处直接 load/save。 */
public final class StaminaStore {

    private StaminaStore() { }

    private static StaminaTracker tracker;

    /** 进程内唯一的状态持有者：识别服务、体力页面、手动录入共用同一份，不会互相覆盖 */
    public static synchronized StaminaTracker tracker(Context c) {
        if (tracker == null) {
            final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            tracker = new StaminaTracker(new StaminaTracker.Store() {
                @Override public void load(StaminaState[] out) { StaminaStore.load(app, out); }
                @Override public void save(StaminaState[] st) { StaminaStore.save(app, st); }
            });
        }
        return tracker;
    }

    private static File file(Context c) {
        File d = new File(c.getFilesDir(), "stamina");
        if (!d.exists()) d.mkdirs();
        return new File(d, "state.json");
    }

    public static void load(Context c, StaminaState[] out) {
        File f = file(c);
        if (!f.isFile()) return;
        try {
            StringBuilder sb = new StringBuilder();
            InputStreamReader r = new InputStreamReader(new FileInputStream(f), "UTF-8");
            char[] buf = new char[2048];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            r.close();
            JSONObject o = new JSONObject(sb.toString());
            for (int i = 0; i < out.length; i++) {
                JSONObject e = o.optJSONObject("k" + i);
                if (e == null) continue;
                out[i].value = e.optInt("v", 0);
                out[i].time = e.optLong("t", 0);
                out[i].trusted = e.optBoolean("ok", false);
                out[i].phase = e.optBoolean("p", false);
            }
        } catch (Throwable ignored) { }
    }

    public static void save(Context c, StaminaState[] st) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < st.length; i++) {
                JSONObject e = new JSONObject();
                e.put("v", st[i].value);
                e.put("t", st[i].time);
                e.put("ok", st[i].trusted);
                e.put("p", st[i].phase);
                o.put("k" + i, e);
            }
            FileOutputStream fos = new FileOutputStream(file(c));
            OutputStreamWriter w = new OutputStreamWriter(fos, "UTF-8");
            w.write(o.toString());
            w.close();
        } catch (Throwable ignored) { }
    }
}
