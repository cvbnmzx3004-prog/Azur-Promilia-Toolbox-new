package com.azp.defog.maplive;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

import com.azp.defog.vision.PerfGovernor;

/**
 * 读手机状态喂给 PerfGovernor：热状态（Android 10+）、省电模式、电量与是否在充电。
 * 只读系统公开接口，不需要任何额外权限；最多每 20 秒采一次，没有地方会因为它多唤醒 CPU。
 * 用户在设置里选的「识别频率」三档存在 azp_map 里。
 */
public final class PerfSampler {

    private static final long EVERY_MS = 20000;
    private static long last;

    private PerfSampler() { }

    /** 读出用户档位（App 启动 / 打开设置页时调一次） */
    public static void loadUserMode(Context c) {
        try {
            SharedPreferences sp = c.getApplicationContext().getSharedPreferences("azp_map", Context.MODE_PRIVATE);
            PerfGovernor.shared().setUserMode(sp.getInt("perf_mode", PerfGovernor.BALANCED));
        } catch (Throwable ignored) { }
    }

    /** 循环切换 省电 → 均衡 → 流畅，返回新的档位 */
    public static int cycleUserMode(Context c) {
        PerfGovernor g = PerfGovernor.shared();
        int m = (g.userMode() + 1) % 3;
        g.setUserMode(m);
        try {
            c.getApplicationContext().getSharedPreferences("azp_map", Context.MODE_PRIVATE).edit().putInt("perf_mode", m).apply();
        } catch (Throwable ignored) { }
        return m;
    }

    /** 到点就采一次；任何异常都吞掉（拿不到就当「没有额外限制」） */
    public static void refresh(Context c, long nowMs) {
        synchronized (PerfSampler.class) {
            if (nowMs - last < EVERY_MS && last != 0) return;
            last = nowMs;
        }
        int thermal = -1;
        boolean saver = false;
        int pct = -1;
        boolean charging = false;
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                saver = pm.isPowerSaveMode();
                if (Build.VERSION.SDK_INT >= 29) thermal = pm.getCurrentThermalStatus();
            }
        } catch (Throwable ignored) { }
        try {
            Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) pct = Math.round(100f * level / scale);
                int plug = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                charging = plug != 0;
            }
        } catch (Throwable ignored) { }
        PerfGovernor.shared().updateDevice(thermal, saver, pct, charging);
    }
}
