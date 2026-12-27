package com.azp.defog.overlay;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.azp.defog.Shell;
import com.azp.defog.stamina.GameWatch;

/** 「显示在其他应用上层」（SYSTEM_ALERT_WINDOW）权限：查询、跳设置页、有 Shizuku / root 时一键授权。 */
public final class OverlayPermission {

    private OverlayPermission() { }

    public static boolean granted(Context c) {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            return Settings.canDrawOverlays(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 系统的「显示在其他应用上层」设置页（直接定位到本应用） */
    public static Intent settingsIntent(Context c) {
        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    /** Shizuku / root 能不能代为授权 */
    public static boolean canGrantViaShell() {
        return GameWatch.shellReady();
    }

    /**
     * 用 appops 授权（shell 身份可以改这一项）。会执行 shell，必须在后台线程调用。
     * @return 授权后系统是不是认了（部分 ROM 要在设置页再确认一次，那就返回 false，调用方改走设置页）
     */
    public static boolean grantViaShell(Context c) {
        try {
            Shell.exec("appops set " + c.getPackageName() + " SYSTEM_ALERT_WINDOW allow");
        } catch (Throwable t) {
            return false;
        }
        return granted(c);
    }
}
