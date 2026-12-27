package com.azp.defog;

import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;

import com.azp.defog.ui.Btn;
import com.azp.defog.ui.LogPanel;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;

import android.content.DialogInterface;

/** 运行日志查看页：出问题时一键复制，贴到 QQ 群里给作者看。 */
public class LogActivity extends BaseActivity {

    private LogPanel panel;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        String path;
        try { path = RunLog.file().getAbsolutePath(); } catch (Throwable t) { path = "日志文件尚未创建"; }
        Page p = Page.create(this, "运行日志", path);
        LinearLayout body = p.fill(true);

        body.addView(Ui.note(this, "chat", Ui.Tone.PRIMARY,
                "遇到问题时，点「复制全部」，粘贴到 QQ 群 " + QQ_GROUP + " 或私信给作者。日志只保存在本机。"),
                Ui.row(0, 4, 0, 12));

        panel = new LogPanel(this, 0, false);
        body.addView(panel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actions = Ui.hbox(this);
        Btn copy = new Btn(this, Btn.Kind.PRIMARY, "复制全部", "copy");
        copy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { panel.copyAll(); }
        });
        Btn clear = new Btn(this, Btn.Kind.DANGER_SOFT, "清空", "trash");
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClear(); }
        });
        actions.addView(copy, Ui.weight(1));
        actions.addView(Ui.space(this, 10, 1));
        actions.addView(clear, Ui.weight(1));
        body.addView(actions, Ui.row(0, 12, 0, 0));

        setContentView(p.root);
        reload();
    }

    private void reload() {
        String all;
        try { all = RunLog.readAll(); } catch (Throwable t) { all = ""; }
        if (all == null || all.trim().isEmpty()) all = "（还没有日志。去用一次功能，这里就会有记录。）";
        panel.setAll(all);
    }

    private void confirmClear() {
        new UiDialog.Builder(this)
                .setTitle("清空运行日志？")
                .setTone(UiDialog.Tone.DANGER)
                .setIcon("trash")
                .setMessage("会删掉本机上保存的全部日志，之后无法恢复。")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try { RunLog.clear(); } catch (Throwable ignored) { }
                        reload();
                        toast("已清空");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
