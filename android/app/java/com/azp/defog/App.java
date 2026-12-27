package com.azp.defog;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

public class App extends Application {

    /** 处于 started 状态的本工具界面个数（主线程写，其它线程读） */
    private static volatile int started = 0;

    /**
     * 本工具的界面现在是不是在前台。
     * 取帧时用它判断「前台是不是工具自己」——比查系统的使用记录可靠，也不需要任何权限。
     */
    public static boolean uiVisible() {
        return started > 0;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        CrashLog.install();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { started++; }
            @Override public void onActivityResumed(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { if (started > 0) started--; }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }
}
