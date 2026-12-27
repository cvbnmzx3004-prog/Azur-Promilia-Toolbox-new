package com.azp.defog.performance;

import android.content.DialogInterface;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.BaseActivity;
import com.azp.defog.LogActivity;
import com.azp.defog.PerfTargets;
import com.azp.defog.RunLog;
import com.azp.defog.Shell;
import com.azp.defog.Tool;
import com.azp.defog.UpdateCheck;
import com.azp.defog.ui.Btn;
import com.azp.defog.ui.FlowLayout;
import com.azp.defog.ui.LogPanel;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Segmented;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;

import java.io.File;

import static com.azp.defog.ui.Theme.dp;

/**
 * 性能优化（精简版）：只保留「帧率请求」和「解锁画质选项」两块。
 * 画质设置子菜单（清单/滑条/预设）已移除。
 *
 * 注意：本类「界面」部分（onCreate / refreshInfo / runJob / line）是新设计；
 * 中间的帧率请求、解锁画质、还原等逻辑保持原样，没有改动。
 */
public class PerformanceActivity extends BaseActivity {

    private static final String TABLE_NAME = "pmymgpo3dfnnidiucucv4w.r";

    /** 记住上次定位到的目标表格绝对路径：换版本、换文件名都不影响还原 */
    private static final String PREF_PERF = "azp_perf";
    private String targetKey() { return "table_" + pkgName; }

    private void saveTargetPath(String p) {
        try { getSharedPreferences(PREF_PERF, MODE_PRIVATE).edit().putString(targetKey(), p).apply(); }
        catch (Throwable ignored) { }
    }

    private String loadTargetPath() {
        try { return getSharedPreferences(PREF_PERF, MODE_PRIVATE).getString(targetKey(), null); }
        catch (Throwable t) { return null; }
    }

    private TextView vModel, vOs, vHz, vShell, vTarget;
    private LogPanel logPanel;
    private LinearLayout logHeader;
    private View statePill;
    private View unlockBtn, revertBtn;
    private final java.util.List<View> fpsChips = new java.util.ArrayList<>();
    private Page page;
    private volatile boolean busy = false;
    private String pkgName = Tool.PKGS[0].pkg;
    private String pkgLabel = Tool.PKGS[0].name;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        page = Page.create(this, "改帧率、画质解锁", "性能优化 · 解锁隐藏画质 · 请求系统帧率");
        page.bar.addAction("log", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(PerformanceActivity.this, LogActivity.class)); }
        });
        LinearLayout c = page.content;

        // ---- 设备信息 ----
        LinearLayout info = Ui.vbox(this);
        Ui.card(info, 20);
        info.setPadding(dp(12), dp(12), dp(12), dp(12));
        vModel = new TextView(this); vOs = new TextView(this); vHz = new TextView(this); vShell = new TextView(this);
        LinearLayout r1 = Ui.hbox(this), r2 = Ui.hbox(this);
        r1.addView(kv("机型", vModel), Ui.weight(1));
        r1.addView(Ui.space(this, 8, 1));
        r1.addView(kv("系统", vOs), Ui.weight(1));
        r2.addView(kv("屏幕刷新率", vHz), Ui.weight(1));
        r2.addView(Ui.space(this, 8, 1));
        r2.addView(kv("提权", vShell), Ui.weight(1));
        info.addView(r1, Ui.row(0, 0, 0, 8));
        info.addView(r2, Ui.row(0, 0, 0, 0));
        c.addView(info, Ui.row(0, 4, 0, 0));

        // ---- 目标服务器 ----
        c.addView(Ui.section(this, "目标服务器", null));
        String[] labels = new String[Tool.PKGS.length];
        String[] subs = new String[Tool.PKGS.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = Tool.PKGS[i].name.replace("安卓", "");
            subs[i] = "jp".equals(Tool.PKGS[i].id) ? "待适配" : null;
        }
        Segmented seg = new Segmented(this, labels, subs);
        seg.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                pkgName = Tool.PKGS[i].pkg;
                pkgLabel = Tool.PKGS[i].name;
                refreshInfo();
            }
        });
        seg.select(0);
        c.addView(seg, Ui.row(0, 0, 0, 0));
        vTarget = Ui.text(this, "", 11, Theme.INK3);
        vTarget.setTypeface(Theme.MONO);
        c.addView(vTarget, Ui.row(4, 8, 4, 0));

        // ---- 画质选项解锁 ----
        c.addView(Ui.section(this, "画质选项解锁", null));
        LinearLayout q = Ui.vbox(this);
        Ui.card(q, 20);
        q.setPadding(dp(16), dp(14), dp(16), dp(16));
        q.addView(Ui.text(this, "打开游戏里被隐藏的 5 个选项，之后在「设置 → 画质」自行关闭，换取更流畅的帧数：", 12.5f, Theme.INK2));
        FlowLayout opts = new FlowLayout(this, 6, 6);
        for (String s : new String[]{"景深", "光柱", "光晕", "屏幕扭曲", "阴影类型"}) opts.addView(Ui.pill(this, s, Ui.Tone.PRIMARY));
        q.addView(opts, Ui.row(0, 10, 0, 14));
        Btn unlock = new Btn(this, Btn.Kind.GOLD, "解锁画质选项", "wand");
        unlock.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmUnlock(); }
        });
        q.addView(unlock, Ui.row(0, 0, 0, 0));
        Btn revert = new Btn(this, Btn.Kind.OUTLINE, "还原画质配置（用备份覆盖回去）", "undo");
        revert.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmRevert(); }
        });
        q.addView(revert, Ui.row(0, 8, 0, 0));
        unlockBtn = unlock;
        revertBtn = revert;
        c.addView(q);

        // ---- 帧率请求 ----
        c.addView(Ui.section(this, "帧率请求", "非游戏内设置"));
        LinearLayout f = Ui.vbox(this);
        Ui.card(f, 20);
        f.setPadding(dp(16), dp(14), dp(16), dp(16));
        f.addView(Ui.note(this, "warn", Ui.Tone.WARN,
                "走的是 Android GameManager 系统接口，不等于游戏内解锁；游戏自己锁 30/60 时突破不了，部分 ROM 会直接忽略。"));
        FlowLayout chips = new FlowLayout(this, 8, 8);
        int[] rates = {30, 45, 60, 90, 120};
        for (final int fps : rates) {
            View chip = chip(fps + "", false);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { confirmFps(fps); }
            });
            chips.addView(chip);
            fpsChips.add(chip);
        }
        View reset = chip("恢复默认", true);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmResetFps(); }
        });
        chips.addView(reset);
        fpsChips.add(reset);
        f.addView(chips, Ui.row(0, 12, 0, 0));
        c.addView(f);

        // ---- 运行日志 ----
        logHeader = Ui.section(this, "运行日志", null);
        c.addView(logHeader);
        logPanel = new LogPanel(this, 220, true);
        c.addView(logPanel, Ui.row(0, 0, 0, 0));
        setState(false);

        setContentView(page.root);

        Shell.detect();
        refreshInfo();
        line("提示：帧率走的是 Android 系统的 GameManager 接口，不等于游戏内解锁。");
    }

    // ---------------- 界面小件 ----------------

    private View kv(String label, TextView value) {
        LinearLayout t = Ui.vbox(this);
        t.setBackground(Ui.round(Theme.SURFACE2, 14));
        t.setPadding(dp(12), dp(9), dp(12), dp(9));
        t.addView(Ui.text(this, label, 11, Theme.INK3));
        value.setTextSize(13.5f);
        value.setTypeface(Theme.BOLD);
        value.setTextColor(Theme.INK);
        value.setIncludeFontPadding(false);
        value.setSingleLine(true);
        t.addView(value, Ui.row(0, 3, 0, 0));
        return t;
    }

    private View chip(String text, boolean dashed) {
        TextView t = Ui.bold(this, text, 13.5f, Theme.INK2);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), 0, dp(16), 0);
        t.setBackground(dashed ? Ui.dashed(Theme.STROKE, 19) : Ui.round(Theme.SURFACE, 19, Theme.STROKE, 1.5f));
        t.setMinHeight(dp(38));
        t.setMinWidth(dp(54));
        Ui.ripple(t, 19);
        Ui.pressable(t);
        return t;
    }

    private void setState(boolean running) {
        if (statePill != null) logHeader.removeView(statePill);
        statePill = running ? Ui.pill(this, "运行中…", Ui.Tone.GOLD) : Ui.pill(this, "空闲", Ui.Tone.OK);
        logHeader.addView(statePill);
        page.setBusy(running);
        float a = running ? 0.5f : 1f;
        unlockBtn.setAlpha(a);
        revertBtn.setAlpha(a);
        for (View v : fpsChips) v.setAlpha(a);
    }

    // ---------------- 设备信息 ----------------

    private void refreshInfo() {
        final String model = Build.MANUFACTURER + " " + Build.MODEL;
        final String os = "Android " + Build.VERSION.RELEASE + " · API " + Build.VERSION.SDK_INT;
        final String hz = curHz() + " / 最高 " + maxHz() + " Hz";
        final String shell = Shell.detail;
        final boolean ok = Shell.mode == Shell.Mode.SHIZUKU || Shell.mode == Shell.Mode.ROOT;
        final String target = "目标：" + pkgLabel + "  " + pkgName;
        runOnUiThread(new Runnable() {
            public void run() {
                vModel.setText(model);
                vOs.setText(os);
                vHz.setText(hz);
                vShell.setText(shell);
                vShell.setTextColor(ok ? Theme.OK : Theme.WARN);
                vTarget.setText(target);
            }
        });
    }

    private String curHz() {
        try {
            if (Build.VERSION.SDK_INT >= 30) return String.valueOf(getDisplay().getMode().getRefreshRate());
            return String.valueOf(getWindowManager().getDefaultDisplay().getRefreshRate());
        } catch (Throwable t) { return "?"; }
    }

    private String maxHz() {
        try {
            android.view.Display d = Build.VERSION.SDK_INT >= 30 ? getDisplay() : getWindowManager().getDefaultDisplay();
            float max = d.getRefreshRate();
            for (android.view.Display.Mode m : d.getSupportedModes()) max = Math.max(max, m.getRefreshRate());
            return String.valueOf(Math.round(max));
        } catch (Throwable t) { return "?"; }
    }

    // ---------------- 帧率 ----------------

    private void confirmFps(final int fps) {
        new UiDialog.Builder(this).setTitle("确认设置帧率").setTone(UiDialog.Tone.INFO).setIcon("gauge")
                .setMessage("将向 Android GameManager 请求 " + fps + " FPS：\n" + pkgName
                        + "\n\n说明：\n· 这是系统级请求，不是游戏内设置；\n· 游戏自身若限制 30/60，这里不会突破；\n· 部分 ROM 不支持该接口。\n\n继续？")
                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doSetFps(fps); }
                })
                .setNegativeButton("取消", null).show();
    }

    private void confirmResetFps() {
        new UiDialog.Builder(this).setTitle("恢复默认帧率").setTone(UiDialog.Tone.INFO).setIcon("undo")
                .setMessage("将清除 " + pkgName + " 的 GameManager 帧率请求。继续？")
                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doResetFps(); }
                })
                .setNegativeButton("取消", null).show();
    }

    private void doSetFps(final int fps) {
        runJob(new Job() {
            public void run() throws Exception {
                String out = Shell.exec("cmd game set --fps " + fps + " " + pkgName + " 2>&1");
                line("[shell] cmd game set --fps " + fps + " → " + out.trim());
                String get = Shell.exec("cmd game get " + pkgName + " 2>&1");
                line("[shell] cmd game get → " + get.trim());
                if (get.contains("fps=" + fps)) line("已确认系统记录为 " + fps + " FPS");
                else line("系统未回显 fps=" + fps + "，可能是 ROM 不支持");
            }
        });
    }

    private void doResetFps() {
        runJob(new Job() {
            public void run() throws Exception {
                String out = Shell.exec("cmd game reset " + pkgName + " 2>&1");
                line("[shell] cmd game reset → " + out.trim());
            }
        });
    }

    // ---------------- 解锁画质选项 ----------------

    private String curServerId() {
        if (pkgName.contains("bilibili")) return "bili";
        if (pkgName.contains("jimi")) return "tw";
        if (pkgName.contains("Yostar")) return "jp";
        return "cn";
    }

    private String readGameVersion() {
        String v = readVersionOf(pkgName);
        if (!"?".equals(v)) return v;
        if ("bili".equals(curServerId())) {
            String cn = readVersionOf("com.manjuu.promilia");
            if (!"?".equals(cn)) { line("B服读不到版本号，沿用官服版本：" + cn); return cn; }
        }
        return "?";
    }

    private String readVersionOf(String pkg) {
        try {
            String res = Tool.resDirOf(pkg);
            if (res == null) return "?";
            String base = res + "/default_package/ManifestFiles";
            String out = Shell.exec("ls '" + base + "' 2>/dev/null");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{6,})").matcher(out);
            if (m.find()) return m.group(1);
        } catch (Throwable ignored) { }
        return "?";
    }



    /**
     * 按 optionData_total 结构扫描定位目标表格。
     * 不限制候选数量：游戏更新后容器会改名（3325092 的 pmymgpo3… 在 35102511 变成了 t5r6ehg…），
     * 900 多个 >5MB 的候选里目标可能在任意位置；旧版只取 find 的前 400 个，改名后落在后面就找不到。
     * 每批一次 shell 取 30 个候选的头部 70KB，再本地解密判表名，比逐个起 shell 快很多。
     */
    private String locateTable(PerfTargets.Entry pe) throws Exception {
        String res = Tool.resDirOf(pkgName);
        if (res == null) { line("  读不到游戏 .res 目录"); return null; }
        String base = res + "/";
        if (pe != null && pe.path != null && !pe.path.isEmpty()) {
            String rec = base + pe.path;
            String sz = Shell.exec("stat -c %s '" + rec + "' 2>/dev/null");
            try {
                long v = Long.parseLong(sz.trim());
                if (pe.size <= 0 || v == pe.size) { line("  记录路径可用，跳过扫描"); return rec; }
            } catch (Exception ignored) { }
        }
        line("  开始扫描定位…");
        String list = Shell.exec("find '" + base + "' -name '*.r' -type f -size +5000k -printf '%s\\t%p\\n' 2>/dev/null");
        final java.util.List<String> paths = new java.util.ArrayList<>();
        final java.util.List<Long> sizes = new java.util.ArrayList<>();
        for (String lineItem : list.split("\n")) {
            lineItem = lineItem.trim();
            if (lineItem.isEmpty()) continue;
            int tab = lineItem.indexOf('\t');
            if (tab <= 0) continue;
            long sz = 0;
            try { sz = Long.parseLong(lineItem.substring(0, tab).trim()); } catch (Exception ignored) { }
            sizes.add(sz);
            paths.add(lineItem.substring(tab + 1));
        }
        if (paths.isEmpty()) {
            line("  没扫到 >5MB 的 .r 候选（路径或权限有问题？先跑一次环境诊断）");
            return null;
        }

        // 登记过体积时，体积接近的排前面（改名后的表格体积通常变化不大）；没登记就按 find 顺序
        java.util.List<Integer> order = new java.util.ArrayList<>();
        for (int i = 0; i < paths.size(); i++) order.add(i);
        if (pe != null && pe.size > 0) {
            final long want = pe.size;
            java.util.Collections.sort(order, new java.util.Comparator<Integer>() {
                @Override public int compare(Integer a, Integer b) {
                    return Long.compare(Math.abs(sizes.get(a) - want), Math.abs(sizes.get(b) - want));
                }
            });
        }
        line("  候选 " + paths.size() + " 个，按头部内容核对（只读，不改文件）");

        File tmp = new File(getExternalFilesDir(null), "perf_locate");
        String ts = tmp.getAbsolutePath();
        Shell.exec("rm -rf '" + ts + "'; mkdir -p '" + ts + "'");
        final int BATCH = 30;
        int checked = 0, nextReport = 100;
        for (int start = 0; start < order.size(); start += BATCH) {
            int end = Math.min(order.size(), start + BATCH);
            StringBuilder cmd = new StringBuilder();
            for (int k = start; k < end; k++) {
                File pf = new File(tmp, "p" + (k - start) + ".bin");
                cmd.append("head -c 70000 '").append(paths.get(order.get(k))).append("' > '")
                   .append(pf.getAbsolutePath()).append("' 2>/dev/null; ");
            }
            Shell.exec(cmd.toString());
            for (int k = start; k < end; k++) {
                checked++;
                File probe = new File(tmp, "p" + (k - start) + ".bin");
                try {
                    if (probe.isFile() && probe.length() >= 50000) {
                        byte[] head = readFile(probe);
                        byte[] plain = azptool.MmapTable.decode(head);
                        azptool.MmapTable.Index ix = azptool.MmapTable.index(plain);
                        if (ix.tables.containsKey("optionData_total")) {
                            String hit = paths.get(order.get(k));
                            line("  命中：" + hit);
                            Shell.exec("rm -rf '" + ts + "'");
                            return hit;
                        }
                    }
                } catch (Throwable ignored) { }
                probe.delete();
            }
            if (checked >= nextReport) {
                line("  已核对 " + checked + " / " + order.size());
                nextReport += 100;
            }
        }
        Shell.exec("rm -rf '" + ts + "'");
        line("  候选 " + order.size() + " 个全部核对完，没有含 optionData_total 的表格");
        return null;
    }

    private void confirmUnlock() {
        new UiDialog.Builder(this).setTitle("确认解锁画质选项").setTone(UiDialog.Tone.WARN).setIcon("wand")
                .setMessage("将把 5 个被隐藏的画质项打开（只改 isActive，不动默认值）：\n\n"
                        + "· 景深 DoF (102)\n· 光柱 LightShaft (115)\n· 光晕 LensFlare (117)\n"
                        + "· 屏幕扭曲 UVDistort (118)\n· 阴影类型 ASM/CSM (123)\n\n"
                        + "修改前会备份原文件。继续？")
                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doUnlock(); }
                })
                .setNegativeButton("取消", null).show();
    }

    private void doUnlock() {
        runJob(new Job() {
            public void run() throws Exception {
                if (Shell.mode == Shell.Mode.APP) { line("没有 Shizuku/root，无法读取游戏目录"); return; }
                PerfTargets.load(PerformanceActivity.this);
                String ver = readGameVersion();
                PerfTargets.Entry pe = PerfTargets.exact(curServerId(), ver);
                line("游戏资源版本：" + ver + "（不限制版本，按结构扫描定位）");
                String src = locateTable(pe);
                if (src == null) { line("没找到含 optionData_total 的目标表格"); return; }
                line("目标文件：" + src);
                saveTargetPath(src);   // 记住它，之后还原时不再依赖版本登记

                File tmp = new File(getExternalFilesDir(null), "mmap_work");
                tmp.mkdirs();
                File local = new File(tmp, TABLE_NAME);
                String cp = Shell.exec("cp -f '" + src + "' '" + local.getAbsolutePath() + "' 2>&1");
                if (!local.isFile()) { line("复制失败：" + cp); return; }
                byte[] raw = readFile(local);
                line("原始大小 " + raw.length + " 字节");
                if (pe != null && pe.size > 0 && raw.length != pe.size) {
                    line(" 体积与登记不同（" + raw.length + " vs " + pe.size + "），仍按结构处理");
                }
                java.util.zip.CRC32 c0 = new java.util.zip.CRC32(); c0.update(raw);
                long crcBefore = c0.getValue();
                if (pe != null && pe.crc > 0 && crcBefore != pe.crc) {
                    line(" CRC 与登记不同，仍按结构处理");
                }

                byte[] plain = azptool.MmapTable.decode(raw);
                azptool.MmapTable.Index ix = azptool.MmapTable.index(plain);
                azptool.MmapTable.Table od = azptool.MmapTable.table(plain, ix, "optionData");
                if (od == null) { line("没有 optionData 表"); return; }
                line("optionData：行数 " + od.pks.length + "，每行 " + od.columns() + " 列");

                int[] ids = {102, 115, 117, 118, 123};
                int changed = 0, alreadyOn = 0;
                for (int id : ids) {
                    int before = azptool.MmapTable.get(plain, od, id, 2);
                    if (before < 0) { line("  id=" + id + " 不存在"); continue; }
                    if (before == 1) { line("  id=" + id + " 已开启"); alreadyOn++; continue; }
                    azptool.MmapTable.set(plain, od, id, 2, 1);
                    line("  id=" + id + " isActive " + before + " → 1");
                    changed++;
                }
                if (changed == 0) { line("没有需要修改的项"); return; }

                line("重新编码 + 配平 CRC …");
                byte[] out = azptool.MmapTable.balanceCrc(plain, raw, 192);
                java.util.zip.CRC32 c1 = new java.util.zip.CRC32(); c1.update(out);
                line("新大小 " + out.length + " / 新 CRC32 " + Long.toHexString(c1.getValue()));
                if (out.length != raw.length || c1.getValue() != crcBefore) { line("校验不一致，放弃写入"); return; }

                // 备份：文件此刻是官方原版（一个隐藏项都没开）就用当前版本覆盖旧备份，
                // 免得游戏更新后仍拿上一版的原文件去还原
                File dir = backupDir();
                dir.mkdirs();
                File bak = new File(dir, TABLE_NAME);
                if (alreadyOn == 0) {
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(bak);
                    fo.write(raw); fo.close();
                    line("已备份当前版本原文件：" + bak.getAbsolutePath());
                } else if (!bak.exists()) {
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(bak);
                    fo.write(raw); fo.close();
                    line("已备份（当前文件本来就改过一部分，备份的就是这个状态）：" + bak.getAbsolutePath());
                } else {
                    line("已有原文件备份，保留不动：" + bak.getAbsolutePath());
                    if (bak.length() != raw.length) {
                        line("  ⚠ 备份是别的版本（" + bak.length() + " 字节，当前 " + raw.length
                                + " 字节），还原前建议先手动删掉它再解锁一次以刷新备份");
                    }
                }

                File outFile = new File(tmp, "patched_" + TABLE_NAME);
                java.io.FileOutputStream fo = new java.io.FileOutputStream(outFile);
                fo.write(out); fo.close();
                String push = Shell.exec("cp -f '" + outFile.getAbsolutePath() + "' '" + src + "' 2>&1");
                line("写回：" + push.trim());
                line("完成。进游戏 → 设置 → 画质，查看新增选项。");
                outFile.delete();
                local.delete();
            }
        });
    }

    private File backupDir() {
        return new File(android.os.Environment.getExternalStorageDirectory(),
                "反虚化备份/性能/" + pkgLabel + "/原文件");
    }

    private void confirmRevert() {
        new UiDialog.Builder(this).setTitle("还原画质配置").setTone(UiDialog.Tone.WARN).setIcon("undo")
                .setMessage("用备份的原文件覆盖回游戏。\n\n会自动定位当前版本的目标文件（不要求版本已登记）：\n"
                        + "① 上次解锁时记录的路径\n② 表里登记的路径\n③ 按 optionData_total 结构扫描\n\n继续？")
                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doRevert(); }
                })
                .setNegativeButton("取消", null).show();
    }

    /** 还原：完全不看「当前资源版本是否登记过」，靠路径记录 + 结构扫描定位 */
    private void doRevert() {
        runJob(new Job() {
            public void run() throws Exception {
                if (Shell.mode == Shell.Mode.APP) { line("没有 Shizuku/root，写不进游戏目录"); return; }

                File bak = findBackup();
                if (bak == null) {
                    line("没有找到备份文件：" + TABLE_NAME);
                    line("  查过：" + new File(backupDir(), TABLE_NAME).getAbsolutePath());
                    line("  查过：反虚化备份/性能/*/原文件/" + TABLE_NAME);
                    line("  说明这次解锁之前没成功备份过，只能重新下载资源包或重新解锁一次");
                    return;
                }
                line("备份文件：" + bak.getAbsolutePath() + " · " + bak.length() + " 字节");

                String res = Tool.resDirOf(pkgName);
                if (res == null) { line("读不到游戏 .res 目录（Shizuku 授权掉了？）"); return; }

                String dst = resolveTable(res, bak);
                if (dst == null) {
                    line("✗ 没有找到含 optionData_total 的表格文件");
                    line("  扫描范围：" + res);
                    return;
                }
                line("目标文件：" + dst + "（当前版本 " + readGameVersion() + "，不看版本号）");

                long cur = -1;
                try {
                    cur = Long.parseLong(Shell.exec("stat -c %s '" + dst + "' 2>/dev/null").trim());
                } catch (Exception ignored) { }
                if (cur > 0 && cur != bak.length()) {
                    line("  ⚠ 备份与游戏内文件体积不同（备份 " + bak.length() + " / 游戏 " + cur
                            + "），备份可能是别的版本；仍按你的确认写回");
                }

                String r = Shell.exec("cp -f '" + bak.getAbsolutePath() + "' '" + dst + "' 2>&1");
                if (!r.trim().isEmpty()) line("[shell] " + r.trim());

                long got = -1;
                try {
                    got = Long.parseLong(Shell.exec("stat -c %s '" + dst + "' 2>/dev/null").trim());
                } catch (Exception ignored) { }
                if (got == bak.length()) {
                    saveTargetPath(dst);
                    line("✓ 已还原并校验通过：" + got + " 字节，与备份一致");
                    line(isOptionTable(dst) ? "✓ 结构校验通过：optionData_total 可正常解析"
                            : "⚠ 结构校验没通过：写回的文件可能不是有效的表格，建议重下资源包");
                    line("进游戏 → 设置 → 画质，隐藏选项应已回到默认状态。");
                } else {
                    line("⚠ 还原后体积不一致：游戏内 " + got + " / 备份 " + bak.length());
                    line("  可能是权限不足、磁盘满，或目标文件被系统缓存占用");
                }
            }
        });
    }

    /** 找备份：先按当前服，再扫所有服的画质备份目录，最后看私有目录 */
    private File findBackup() {
        File direct = new File(backupDir(), TABLE_NAME);
        if (direct.isFile()) return direct;

        File root = new File(android.os.Environment.getExternalStorageDirectory(), "反虚化备份/性能");
        File[] subs = root.listFiles();
        File best = null;
        if (subs != null) for (File s : subs) {
            File f = new File(new File(s, "原文件"), TABLE_NAME);
            if (f.isFile() && (best == null || f.lastModified() > best.lastModified())) best = f;
        }
        if (best != null) return best;

        File fb = getExternalFilesDir(null);
        if (fb != null) {
            File f = new File(new File(fb, "反虚化备份/性能/" + pkgLabel + "/原文件"), TABLE_NAME);
            if (f.isFile()) return f;
        }
        return null;
    }

    /** 定位目标表格：记录路径 → 登记路径 → 结构扫描，任何一步成功就返回 */
    private String resolveTable(String res, File bak) throws Exception {
        String base = res.endsWith("/") ? res : res + "/";

        // ① 上次解锁/还原时记下的绝对路径
        String saved = loadTargetPath();
        if (saved != null && saved.startsWith(base) && isOptionTable(saved)) {
            line("  ① 命中上次记录的路径");
            return saved;
        }

        // ② 表里登记的路径（这个版本正好登记过就白捡一次，没登记也不影响）
        PerfTargets.load(this);
        PerfTargets.Entry pe = PerfTargets.exact(curServerId(), readGameVersion());
        if (pe != null && pe.path != null && !pe.path.isEmpty()) {
            String rec = base + pe.path;
            if (isOptionTable(rec)) {
                line("  ② 命中表内登记路径");
                return rec;
            }
            line("  ② 登记路径已失效（文件改名或换版本），转结构扫描");
        }

        // ③ 结构扫描：只认 optionData_total，不认文件名、不认版本号
        line("  ③ 开始按结构扫描定位…（备份 " + bak.length() + " 字节）");
        return locateTable(pe);
    }

    /** 取头部解开看有没有 optionData_total 这张表 */
    private boolean isOptionTable(String path) {
        File probe = new File(getExternalFilesDir(null), "perf_probe.bin");
        try {
            Shell.exec("head -c 70000 '" + path + "' > '" + probe.getAbsolutePath() + "' 2>/dev/null");
            if (!probe.isFile() || probe.length() < 50000) return false;
            byte[] head = readFile(probe);
            byte[] plain = azptool.MmapTable.decode(head);
            azptool.MmapTable.Index ix = azptool.MmapTable.index(plain);
            return ix.tables.containsKey("optionData_total");
        } catch (Throwable t) {
            return false;
        } finally {
            probe.delete();
        }
    }

    // ---------------- 基础 ----------------

    private interface Job { void run() throws Exception; }

    private void runJob(final Job j) {
        if (busy) { toast("正在忙"); return; }
        busy = true;
        logPanel.clear();
        runOnUiThread(new Runnable() { public void run() { setState(true); } });
        new Thread(new Runnable() {
            public void run() {
                try { j.run(); }
                catch (Throwable t) { line("出错: " + t); }
                finally {
                    busy = false;
                    runOnUiThread(new Runnable() { public void run() { setState(false); refreshInfo(); } });
                }
            }
        }).start();
    }

    private static byte[] readFile(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        int off = 0, n;
        while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
        in.close();
        return buf;
    }

    private void line(String s) {
        RunLog.i("perf", s);
        logPanel.append(s);
    }
}
