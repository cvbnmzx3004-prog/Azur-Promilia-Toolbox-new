package com.azp.defog.localize;

import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import com.azp.defog.BaseActivity;
import com.azp.defog.LogActivity;
import com.azp.defog.RunLog;
import com.azp.defog.Shell;
import com.azp.defog.ui.Btn;
import com.azp.defog.ui.LogPanel;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Segmented;
import com.azp.defog.ui.StatusCard;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.Iterator;

import static com.azp.defog.ui.Theme.dp;

/** 简中化（台服）/ 汉化（日服）。 */
public class LocalizeActivity extends BaseActivity {

    private static boolean busy;   // 页面重建时任务还在跑，不允许再开一个
    private static final String PRESET_URL = "https://pan.quark.cn/s/e2306010bf2a";

    private interface Job { JSONObject run(LocEngine e) throws Exception; }
    private interface Done { void done(JSONObject r); }

    private LocEngine.Edition edition = LocEngine.Edition.TW;
    private Page page;
    private StatusCard shell;
    private LinearLayout stateBox, resultBox, presetBox;
    private Btn applyBtn, restoreBtn;
    private Switch compact;
    private LogPanel logPanel;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null && "jp".equals(b.getString("edition"))) edition = LocEngine.Edition.JP;

        page = Page.create(this, "简中化 · 汉化", "安卓台服 / 安卓日服");
        page.bar.addAction("log", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(LocalizeActivity.this, LogActivity.class)); }
        });

        shell = new StatusCard(this, false, new Runnable() {
            @Override public void run() { requestShizuku(); }
        });
        page.add(shell, Ui.row(0, 4, 0, 0));

        Segmented seg = new Segmented(this, new String[]{"台服 · 简中化", "日服 · 汉化"},
                new String[]{"繁体 → 简体", "日文 → 简中"});
        seg.select(edition.ordinal());
        seg.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                if (busy) { toast("任务进行中"); return; }
                edition = LocEngine.Edition.values()[i];
                showEdition();
            }
        });
        page.add(seg, Ui.row(0, 14, 0, 0));

        stateBox = card();
        page.add(stateBox, Ui.row(0, 12, 0, 0));

        LinearLayout opt = card();
        LinearLayout row = Ui.hbox(this);
        LinearLayout tx = Ui.vbox(this);
        tx.addView(Ui.bold(this, "补全长句（实验）", 14.5f, Theme.INK));
        tx.addView(Ui.text(this, "简中比原文长时，挪动相邻文字腾位置。关闭则这类句子保留原文。首次开启请确认声音和剧情正常。", 12, Theme.INK2), Ui.row(0, 4, 0, 0));
        row.addView(tx, Ui.weight(1));
        compact = new Switch(this);
        compact.setChecked(getPreferences(MODE_PRIVATE).getBoolean("compact", false));
        row.addView(compact);
        opt.addView(row);
        page.add(opt, Ui.row(0, 10, 0, 0));

        applyBtn = new Btn(this, Btn.Kind.GOLD, "一键汉化", "wand");
        applyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmApply(); }
        });
        page.add(applyBtn, Ui.row(0, 14, 0, 0));
        restoreBtn = new Btn(this, Btn.Kind.OUTLINE, "还原原文", "undo");
        restoreBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmRestore(); }
        });
        page.add(restoreBtn, Ui.row(0, 8, 0, 0));

        resultBox = card();
        resultBox.setVisibility(View.GONE);
        page.add(resultBox, Ui.row(0, 12, 0, 0));

        presetBox = Ui.vbox(this);
        page.add(presetBox);

        logPanel = new LogPanel(this, 180, true);
        page.add(logPanel, Ui.row(0, 14, 0, 0));

        page.add(Ui.note(this, "warn", Ui.Tone.WARN,
                "修改游戏资源可能违反游戏用户协议，风险自负。游戏更新或“修复资源”后需要重新应用。图片里的文字不会改变。"), Ui.row(0, 12, 0, 0));

        setContentView(page.root);
        RunLog.init(this);
        Shell.detect();
        showEdition();
    }

    private LinearLayout card() {
        LinearLayout l = Ui.vbox(this);
        Ui.card(l, 20);
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        return l;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("edition", edition.id);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Shell.detect();
        shell.refresh();
    }

    @Override
    protected void onPermChanged() {
        shell.refresh();
        showEdition();
    }

    // ---------------- 界面状态 ----------------

    private void showEdition() {
        resultBox.setVisibility(View.GONE);
        boolean jp = edition == LocEngine.Edition.JP;
        applyBtn.setLabel(jp ? "一键汉化" : "一键简中化");
        buildPresetSection(jp);

        boolean installed = LocEngine.installed(this, edition.pkg);
        boolean ready = StatusCard.ready();
        setEnabled(installed && ready && !busy);
        if (!installed) { showState("未安装" + edition.label, "先安装游戏并下载完资源", Ui.Tone.NEUTRAL, "未安装"); return; }
        if (!ready) { showState(edition.label + "已安装", "授权后才能读取游戏资源", Ui.Tone.WARN, "待授权"); return; }
        if (busy) { showState("处理中…", "请不要打开游戏", Ui.Tone.PRIMARY, "进行中"); return; }

        final LocEngine.Edition asked = edition;
        showState("正在读取状态…", edition.pkg, Ui.Tone.NEUTRAL, "检测中");
        start(new Job() {
            @Override public JSONObject run(LocEngine e) throws Exception { return e.status(asked); }
        }, new Done() {
            @Override public void done(JSONObject r) { showStatus(r.optString("state")); }
        }, false);
    }

    private void showStatus(String state) {
        if ("applied".equals(state)) showState(edition == LocEngine.Edition.JP ? "汉化已生效" : "简中化已生效", "游戏更新后回到这里重新应用", Ui.Tone.OK, "已应用");
        else if ("outdated".equals(state) || "partial".equals(state)) showState("游戏资源有变化", "游戏更新或修复过，重新应用即可", Ui.Tone.WARN, "需重新应用");
        else showState("尚未处理", "原文件会先备份，随时可以还原", Ui.Tone.PRIMARY, "原版");
    }

    private void showState(String title, String desc, Ui.Tone tone, String tag) {
        stateBox.removeAllViews();
        LinearLayout row = Ui.hbox(this);
        row.addView(Ui.tile(this, "chat", tone, 44, 24));
        row.addView(Ui.space(this, 12, 1));
        LinearLayout tx = Ui.vbox(this);
        tx.addView(Ui.bold(this, title, 16, Theme.INK));
        tx.addView(Ui.text(this, desc, 12.5f, Theme.INK2), Ui.row(0, 4, 0, 0));
        row.addView(tx, Ui.weight(1));
        row.addView(Ui.pill(this, tag, tone));
        stateBox.addView(row);
    }

    private static final int PICK_PRESET = 41;

    private void buildPresetSection(boolean jp) {
        presetBox.removeAllViews();
        presetBox.addView(Ui.section(this, "译文预设", "新剧情 · 新活动"));
        LinearLayout c = card();
        String imported = presetInfo(new File(LocEngine.DIR, "preset_cn.tsv"));
        String builtin = null;
        try (InputStream in = getAssets().open("loc_preset_cn.tsv")) { builtin = presetInfo(in); }
        catch (IOException ignored) { }
        c.addView(Ui.bold(this, "国服官方译文预设", 14.5f, Theme.INK));
        c.addView(Ui.text(this, "内置：" + (builtin == null ? "无" : builtin)
                + "\n导入：" + (imported == null ? "无" : imported), 12.5f, Theme.INK2), Ui.row(0, 6, 0, 0));
        c.addView(Ui.text(this, jp
                ? "游戏更新后导入新预设，再点“一键汉化”。没有预设的句子保留日文。"
                : "有国服官方译文的句子用官方译文，其余用繁简转换，没有预设也能用。", 12.5f, Theme.INK2), Ui.row(0, 8, 0, 0));
        Btn download = new Btn(this, Btn.Kind.TONAL, "最新预设文件下载（夸克网盘）", "link", true);
        download.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PRESET_URL)));
                } catch (Exception e) {
                    toast("打开网盘链接失败: " + e.getMessage());
                }
            }
        });
        c.addView(download, Ui.row(0, 12, 0, 0));
        Btn imp = new Btn(this, Btn.Kind.TONAL, "导入预设 preset_cn.tsv", "folder", true);
        imp.setEnabled(StatusCard.ready() && !busy);
        imp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, PICK_PRESET);
            }
        });
        c.addView(imp, Ui.row(0, 12, 0, 0));
        presetBox.addView(c);
    }

    private static String presetInfo(File f) {
        try (InputStream in = new FileInputStream(f)) { return presetInfo(in); }
        catch (IOException e) { return null; }
    }

    /** 读预设开头的信息行；不是预设文件返回 null */
    private static String presetInfo(InputStream in) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        if (!"AZPPRESET1".equals(r.readLine())) return null;
        String date = "", rows = "?";
        for (String l = r.readLine(); l != null && l.startsWith("I\t"); l = r.readLine()) {
            String[] f = l.split("\t", 3);
            if (f.length < 3) continue;
            if ("date".equals(f[1])) date = f[2];
            if ("rows".equals(f[1])) rows = f[2];
        }
        return date + " · " + rows + " 行";
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK_PRESET || result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        task("导入预设", new Job() {
            @Override public JSONObject run(LocEngine e) throws Exception {
                File tmp = new File(getExternalFilesDir(null), "import_preset.tsv");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                }
                if (presetInfo(tmp) == null) throw new IOException("这个文件不是星原探测器生成的预设");
                e.importPreset(tmp);
                return new JSONObject().put("ok", true);
            }
        }, new Done() {
            @Override public void done(JSONObject r) {
                buildPresetSection(edition == LocEngine.Edition.JP);
                showResult("预设已导入", "点下面的按钮写入游戏。");
            }
        });
    }

    private void setEnabled(boolean e) {
        applyBtn.setEnabled(e);
        restoreBtn.setEnabled(e);
    }

    private void showResult(String title, CharSequence body) {
        resultBox.removeAllViews();
        resultBox.addView(Ui.bold(this, title, 15, Theme.INK));
        TextView t = Ui.text(this, body, 12.5f, Theme.INK2);
        t.setTextIsSelectable(true);
        resultBox.addView(t, Ui.row(0, 6, 0, 0));
        resultBox.setVisibility(View.VISIBLE);
    }

    // ---------------- 动作 ----------------

    private void confirmApply() {
        final LocEngine.Edition e = edition;
        final boolean reorder = compact.isChecked();
        getPreferences(MODE_PRIVATE).edit().putBoolean("compact", reorder).apply();
        new UiDialog.Builder(this)
                .setTitle(e == LocEngine.Edition.JP ? "汉化日服" : "简中化台服")
                .setTone(UiDialog.Tone.WARN)
                .setMessage("• 会关闭正在运行的" + e.label + "游戏\n"
                        + "• 原文件备份到 Download/AzurPromiliaLoc/backup_" + e.id + "\n"
                        + "• 文件大小和 CRC32 保持不变\n"
                        + (reorder ? "• 已开启补全长句（实验）\n" : "")
                        + "• 处理期间请不要打开游戏")
                .setPositiveButton("开始", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        task("汉化" + e.label, new Job() {
                            @Override public JSONObject run(LocEngine x) throws Exception { return x.apply(e, reorder); }
                        }, new Done() {
                            @Override public void done(JSONObject r) { showApplied(r); showStatus("applied"); }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showApplied(JSONObject r) {
        int total = r.optInt("total_rows"), done = r.optInt("done_rows");
        StringBuilder s = new StringBuilder();
        s.append("文本 ").append(done).append(" / ").append(total).append(" 行");
        if (total > 0) s.append(String.format(java.util.Locale.ROOT, "（%.1f%%）", done * 100.0 / total));
        s.append("\n静态界面 ").append(r.optInt("ui_done")).append(" 条");
        JSONObject left = r.optJSONObject("left_rows");
        if (left != null && left.length() > 0) {
            s.append("\n\n保留原文：");
            for (Iterator<String> it = left.keys(); it.hasNext(); ) {
                String k = it.next();
                s.append("\n• ").append(k).append(" ").append(left.optInt(k)).append(" 行");
            }
            s.append("\n\n清单：Download/AzurPromiliaLoc/untranslated_").append(edition.id)
                    .append(".tsv\n在第三列填上译文，另存为 custom_").append(edition.id).append(".tsv，再点一次即可生效。");
        }
        if (!r.optString("ui_note").isEmpty()) s.append("\n\n").append(r.optString("ui_note"));
        showResult("完成", s);
    }

    private void confirmRestore() {
        final LocEngine.Edition e = edition;
        new UiDialog.Builder(this)
                .setTitle("还原" + e.label + "原文")
                .setMessage("从备份写回原文件。游戏更新过的文件不会被覆盖。")
                .setPositiveButton("还原", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        task("还原" + e.label, new Job() {
                            @Override public JSONObject run(LocEngine x) throws Exception { return x.restore(e); }
                        }, new Done() {
                            @Override public void done(JSONObject r) { showResult("已还原", r.optString("message")); showStatus("none"); }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void task(String name, Job job, Done done) {
        if (busy) { toast("任务进行中"); return; }
        logPanel.clear();
        logPanel.append("===== " + name + " =====");
        resultBox.setVisibility(View.GONE);
        start(job, done, true);
    }

    /** @param loud false 用于静默读状态：失败只记日志，不弹窗 */
    private void start(final Job job, final Done done, final boolean loud) {
        if (busy) return;
        busy = true;
        setEnabled(false);
        page.setBusy(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final LocEngine engine = new LocEngine(this, new Shell.Line() {
            @Override public void line(String s) { logPanel.append(s); }
        });
        new Thread(new Runnable() {
            @Override public void run() {
                JSONObject r = null;
                String error = null;
                try {
                    r = job.run(engine);
                    if (!r.optBoolean("ok")) error = r.optString("message", "未知错误");
                } catch (Throwable t) {
                    error = t.getMessage() != null ? t.getMessage() : t.toString();
                }
                finish(r, error, done, loud);
            }
        }, "localize").start();
    }

    private void finish(final JSONObject r, final String error, final Done done, final boolean loud) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                busy = false;
                page.setBusy(false);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                setEnabled(LocEngine.installed(LocalizeActivity.this, edition.pkg) && StatusCard.ready());
                if (isDestroyed()) return;
                if (error == null) { done.done(r); return; }
                RunLog.i("loc", "失败: " + error);
                logPanel.append("失败：" + error);
                if (loud) showResult("没有完成", error);
                else showState("读取状态失败", error, Ui.Tone.BAD, "异常");
            }
        });
    }
}
