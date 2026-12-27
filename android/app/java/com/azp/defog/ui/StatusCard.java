package com.azp.defog.ui;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.Shell;

import static com.azp.defog.ui.Theme.dp;

/**
 * 「连接状态」卡片：Shizuku / root 是否就绪、所有文件访问是否授予。
 * full=false 时是精简版（只有一行状态），用在子页面。
 * 状态读自 {@link Shell}；调用 {@link #refresh()} 重新读取并重绘。
 */
public class StatusCard extends LinearLayout {

    private final boolean full;
    private final Runnable onAction;
    private final LinearLayout host;

    public StatusCard(Context c, boolean full, Runnable onAction) {
        super(c);
        this.full = full;
        this.onAction = onAction;
        setOrientation(VERTICAL);
        Ui.card(this, 20);
        setPadding(dp(16), dp(14), dp(16), dp(14));
        host = this;
        refresh();
    }

    /** 所有文件访问（Android 11+） */
    public static boolean allFilesOk() {
        if (Build.VERSION.SDK_INT < 30) return true;
        try { return Environment.isExternalStorageManager(); } catch (Throwable t) { return true; }
    }

    public static boolean ready() {
        return Shell.mode == Shell.Mode.SHIZUKU || Shell.mode == Shell.Mode.ROOT;
    }

    public void refresh() {
        Context c = getContext();
        host.removeAllViews();

        boolean ok = ready();
        boolean binder = !ok && Shell.shizukuBinder();
        String title, desc, btn;
        if (Shell.mode == Shell.Mode.SHIZUKU) { title = "Shizuku 已授权"; desc = "可以开始使用下面的功能"; btn = "重新检测"; }
        else if (Shell.mode == Shell.Mode.ROOT) { title = "已 root，自动使用 su"; desc = "不需要 Shizuku，可以开始"; btn = "重新检测"; }
        else if (binder) { title = "还没有授权"; desc = "Shizuku 已运行，点右侧授权本工具"; btn = "去授权"; }
        else { title = "未连接 Shizuku"; desc = "读不到 Android/data，需先安装并启动 Shizuku"; btn = "怎么做"; }

        LinearLayout row = Ui.hbox(c);
        row.addView(Ui.tile(c, ok ? "shield" : "lock", ok ? Ui.Tone.OK : Ui.Tone.WARN, 40, 22));
        row.addView(Ui.space(c, 12, 1));
        LinearLayout m = Ui.vbox(c);
        m.addView(Ui.bold(c, title, 15, Theme.INK));
        TextView d = Ui.text(c, desc, 12.5f, Theme.INK2);
        m.addView(d, Ui.row(0, 3, 0, 0));
        row.addView(m, Ui.weight(1));

        if (onAction != null) {
            Btn b = new Btn(c, ok ? Btn.Kind.TONAL : Btn.Kind.PRIMARY, btn, null, true);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onAction.run(); }
            });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36));
            bp.leftMargin = dp(8);
            row.addView(b, bp);
        }
        host.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        if (full) {
            FlowLayout pills = new FlowLayout(c, 6, 6);
            pills.addView(Ui.pill(c, ok ? (Shell.mode == Shell.Mode.ROOT ? "root" : "Shizuku") : "Shizuku 未授权",
                    ok ? Ui.Tone.OK : Ui.Tone.WARN, ok ? "check" : "warn"));
            boolean files = allFilesOk();
            pills.addView(Ui.pill(c, files ? "所有文件访问" : "所有文件访问：未授予",
                    files ? Ui.Tone.OK : Ui.Tone.WARN, files ? "check" : "warn"));
            pills.addView(Ui.pill(c, "反虚化 / 画质 全程离线", Ui.Tone.NEUTRAL, "lock"));
            host.addView(pills, Ui.row(0, 12, 0, 0));
        }
    }
}
