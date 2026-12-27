package com.azp.defog;

import android.os.Bundle;
import android.util.Log;

/**
 * 包一层 ShizukuProvider：
 *  - onCreate 失败不会拖死进程；
 *  - call()（Shizuku 送 binder 进来时走这里）也兜住异常，避免 binder 线程整个崩掉。
 */
public class SafeShizukuProvider extends rikka.shizuku.ShizukuProvider {
    private static final String TAG = "azp-shizuku";

    @Override
    public boolean onCreate() {
        try {
            return super.onCreate();
        } catch (Throwable t) {
            Log.w(TAG, "Shizuku provider 初始化失败（已忽略）: " + t);
            CrashLog.write(getContext(), "ShizukuProvider.onCreate", t);
            return true;
        }
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        try {
            return super.call(method, arg, extras);
        } catch (Throwable t) {
            Log.w(TAG, "Shizuku provider call 失败（已忽略）: " + t);
            CrashLog.write(getContext(), "ShizukuProvider.call/" + method, t);
            return null;
        }
    }
}
