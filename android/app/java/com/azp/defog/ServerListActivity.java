package com.azp.defog;

import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.ui.ArtView;
import com.azp.defog.ui.FlowLayout;
import com.azp.defog.ui.IconView;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.StatusCard;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;

import static com.azp.defog.ui.Theme.dp;

/** 反虚化入口：先确认权限，再选服务器。 */
public class ServerListActivity extends BaseActivity {

    private StatusCard status;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        Page p = Page.create(this, "反虚化", "选择要处理的服务器");
        p.bar.addAction("log", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(ServerListActivity.this, LogActivity.class)); }
        });

        status = new StatusCard(this, false, new Runnable() {
            @Override public void run() { requestShizuku(); }
        });
        p.add(status, Ui.row(0, 4, 0, 0));

        p.add(Ui.section(this, "服务器", Tool.PKGS.length + " 个"));
        int idx = 0;
        for (final Tool.Pkg pkg : Tool.PKGS) {
            View row = serverRow(pkg);
            p.add(row, Ui.row(0, 0, 0, 10));
            Ui.enter(row, idx++);
        }

        p.add(Ui.note(this, "folder", Ui.Tone.PRIMARY,
                "备份目录：/sdcard/反虚化备份/<服务器>\n原文件目录：…/<服务器>/原文件\n反虚化功能全程离线。"), Ui.row(0, 6, 0, 0));

        setContentView(p.root);
        RunLog.init(this);
        askStorage();
    }

    private View serverRow(final Tool.Pkg pkg) {
        LinearLayout row = Ui.hbox(this);
        Ui.card(row, 20);
        row.setPadding(dp(11), dp(11), dp(14), dp(11));

        // 方块徽标：槽位 server_<id>
        FrameLayout badge = new FrameLayout(this);
        Ui.clipRound(badge, 17);
        badge.addView(new ArtView(this, "server_" + pkg.id), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        TextView g = Ui.bold(this, glyph(pkg.id), 23, Color.WHITE);
        g.setShadowLayer(dp(3), 0, dp(1), 0x47000000);
        badge.addView(g, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        row.addView(badge, Ui.size(56, 56));

        LinearLayout m = Ui.vbox(this);
        m.addView(Ui.bold(this, pkg.name, 16, Theme.INK));
        TextView code = Ui.oneLine(Ui.text(this, pkg.pkg, 11, Theme.INK3));
        code.setTypeface(Theme.MONO);
        m.addView(code, Ui.row(0, 3, 0, 0));
        FlowLayout pills = new FlowLayout(this, 5, 4);
        pills.addView(Ui.pill(this, "反虚化", Ui.Tone.PRIMARY));
        if ("jp".equals(pkg.id)) pills.addView(Ui.pill(this, "画质 待适配", Ui.Tone.WARN));
        else pills.addView(Ui.pill(this, "画质", Ui.Tone.PRIMARY));
        m.addView(pills, Ui.row(0, 7, 0, 0));
        LinearLayout.LayoutParams mp = Ui.weight(1);
        mp.leftMargin = dp(13);
        row.addView(m, mp);

        row.addView(new IconView(this, "chevron", 20, Theme.INK3, 2f), Ui.size(20, 20));

        Ui.ripple(row, 20);
        Ui.pressable(row);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!Shell.shizukuPermitted() && Shell.mode != Shell.Mode.ROOT) {
                    warnNoPerm();
                    return;
                }
                Intent i = new Intent(ServerListActivity.this, ServerActivity.class);
                i.putExtra("pkgId", pkg.id);
                startActivity(i);
            }
        });
        return row;
    }

    private static String glyph(String id) {
        if ("cn".equals(id)) return "国";
        if ("bili".equals(id)) return "B";
        if ("tw".equals(id)) return "台";
        return "日";
    }

    private void askStorage() {
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        java.util.List<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
        if (android.os.Build.VERSION.SDK_INT <= 29
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1001);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Shell.detect();
        if (status != null) status.refresh();
    }

    @Override
    protected void onPermChanged() {
        if (status != null) status.refresh();
    }

    private void warnNoPerm() {
        new UiDialog.Builder(this)
                .setTitle("还没有 Shizuku 权限")
                .setTone(UiDialog.Tone.WARN)
                .setIcon("lock")
                .setMessage("没有权限就读不到游戏的 Android/data 目录。\n先完成授权，再回来选服务器。")
                .setPositiveButton("去授权", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { requestShizuku(); }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
