package com.azp.defog;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.Toast;

import com.azp.defog.ui.Theme;
import com.azp.defog.ui.UiDialog;

/**
 * 所有页面的基类：统一主题、状态栏 / 导航栏、以及各页面都会用到的小动作
 * （提示、打开链接、复制群号、授权引导、检查更新）。
 */
public abstract class BaseActivity extends Activity {

    public static final String QQ_GROUP_1 = "105608408";
    public static final String QQ_GROUP_2 = "1138653614";
    /** 按钮默认复制 2 群群号（1 群已满） */
    public static final String QQ_GROUP = QQ_GROUP_2;
    public static final String QQ_GROUPS = "1 群 " + QQ_GROUP_1 + "（已满） / 2 群 " + QQ_GROUP_2;
    public static final String BILI_URL = "https://space.bilibili.com/178541178";

    private boolean builtDark;

    /** 页面顶部是否是大幅美术（首页）。是的话状态栏图标用白色 */
    protected boolean heroTop() {
        return false;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Theme.apply(this);
        builtDark = Theme.dark;
        styleWindow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 在「关于」里切换了深浅色，回到旧页面时按新配色重建
        Theme.apply(this);
        if (Theme.dark != builtDark) recreate();
    }

    private void styleWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Theme.BG));
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Theme.BG);
        int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (!Theme.dark) {
            f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (!heroTop()) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        w.getDecorView().setSystemUiVisibility(f);
    }

    // ---------------- 通用动作（可在任意线程调用）----------------

    protected void toast(final String s) {
        runOnUiThread(new Runnable() {
            @Override public void run() { Toast.makeText(BaseActivity.this, s, Toast.LENGTH_SHORT).show(); }
        });
    }

    protected void openUrl(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { toast("打不开浏览器：" + url); }
    }

    protected void copyQQ() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("qq", QQ_GROUP));
        toast("2 群群号已复制：" + QQ_GROUP);
    }

    /** 权限引导：已就绪就提示，Shizuku 在运行就弹授权框，否则讲清楚怎么装 */
    protected void requestShizuku() {
        Shell.detect();
        if (Shell.mode == Shell.Mode.ROOT) { toast("已 root，无需 Shizuku"); onPermChanged(); return; }
        if (Shell.shizukuPermitted()) { toast("Shizuku 已授权"); onPermChanged(); return; }
        if (Shell.shizukuBinder()) {
            Shell.requestShizuku();
            toast("已弹出授权框，点「允许」后返回本页");
            onPermChanged();
            return;
        }
        new UiDialog.Builder(this)
                .setTitle("没连上 Shizuku")
                .setTone(UiDialog.Tone.WARN)
                .setMessage("需要先装并启动 Shizuku：\n\n"
                        + "1) 应用商店 / 官网安装「Shizuku」；\n"
                        + "2) 打开它，按提示用「无线调试」启动（或重启手机后它自启）；\n"
                        + "3) 回到本工具点「去授权」，弹框选「允许」。\n\n"
                        + "已经 root 的机器不需要装 Shizuku。")
                .setPositiveButton("知道了", null)
                .show();
        onPermChanged();
    }

    /** 权限状态可能变了，子类刷新自己的状态卡 */
    protected void onPermChanged() { }

    protected void checkUpdate() {
        toast("正在检查更新…");
        UpdateCheck.check(this, new UpdateCheck.Cb() {
            @Override public void done(final UpdateCheck.Info info) {
                String localName = UpdateCheck.localName(BaseActivity.this);
                if (info == null) {
                    new UiDialog.Builder(BaseActivity.this)
                            .setTitle("检查失败")
                            .setTone(UiDialog.Tone.WARN)
                            .setMessage("没能获取版本信息（可能没网）。\n\n"
                                    + "可以自己去看有没有新版：\n"
                                    + "· 作者网盘（点「去网盘」）\n"
                                    + "· B站主页\n"
                                    + "· QQ 群 " + QQ_GROUPS + "（点「加 QQ 群」复制 2 群群号）")
                            .setPositiveButton("去网盘", new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) { openUrl(UpdateCheck.RELEASES); }
                            })
                            .setNeutralButton("加 QQ 群", new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) { copyQQ(); }
                            })
                            .setNegativeButton("取消", null).show();
                    return;
                }
                if (info.code > UpdateCheck.localCode(BaseActivity.this)) {
                    new UiDialog.Builder(BaseActivity.this)
                            .setTitle("建议更新到 " + info.name)
                            .setIcon("update")
                            .setMessage((info.changelog == null || info.changelog.isEmpty() ? "" : info.changelog + "\n\n")
                                    + "当前版本：" + localName + "\n"
                                    + "最新版本：" + info.name
                                    + (info.fromCache ? "\n（离线缓存，联网后可再确认）" : "")
                                    + "\n\n获取方式：作者网盘 / B站主页 / QQ 群 " + QQ_GROUPS)
                            .setPositiveButton("去网盘", new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) { openUrl(UpdateCheck.RELEASES); }
                            })
                            .setNeutralButton("加 QQ 群", new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) { copyQQ(); }
                            })
                            .setNegativeButton("稍后", null).show();
                } else {
                    new UiDialog.Builder(BaseActivity.this)
                            .setTitle("已是最新版 " + localName)
                            .setIcon("check")
                            .setMessage("当前已是最新版本（" + localName + "）。\n\n"
                                    + "有问题可以去 QQ 群 " + QQ_GROUPS + " 反馈。")
                            .setPositiveButton("好", null).show();
                }
            }
        });
    }
}
