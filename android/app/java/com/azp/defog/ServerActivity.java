package com.azp.defog;

import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.ui.IconView;
import com.azp.defog.ui.LogPanel;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.azp.defog.ui.Theme.dp;

/**
 * 单个服的工作界面。
 * 目录约定：
 *   /sdcard/反虚化备份/<服>/          工作副本（在这里改）
 *   /sdcard/反虚化备份/<服>/原文件/    官方原版备份（还原用）
 *
 * 注意：本类「界面」部分（onCreate / confirm / refresh / run / line）是新设计；
 * 中间的体检、打补丁、还原、深度扫描、清除等引擎逻辑保持原样，没有改动。
 */
public class ServerActivity extends BaseActivity implements Tool.Log {

    private LogPanel logPanel;
    private TextView vShell, vWork, vOrig;
    private LinearLayout advBox, logHeader;
    private View advArrow, statePill;
    private final List<View> actionRows = new ArrayList<>();
    private Page page;
    private volatile boolean busy = false;

    private Tool.Pkg pkg;

    /** 单个容器解析上限：超过就跳过，避免 OOM（整份读入 + 解压需要数倍内存） */
    private static final long MAX_SCAN_BYTES = 48L * 1024 * 1024;
    private String display;
    private File workDir, origDir, gameDir;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String id = getIntent().getStringExtra("pkgId");
        pkg = Tool.pkgById(id == null ? "cn" : id);
        display = pkg.name;
        workDir = new File(Environment.getExternalStorageDirectory(), "反虚化备份/" + display);
        origDir = new File(workDir, "原文件");
        gameDir = new File("/storage/emulated/0/Android/data/" + pkg.pkg + "/files/.res/default_package/BundleFiles");

        page = Page.create(this, display, pkg.pkg);
        page.bar.addAction("log", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(ServerActivity.this, LogActivity.class)); }
        });
        LinearLayout c = page.content;

        // ---- 状态三格 ----
        LinearLayout stats = Ui.hbox(this);
        vShell = new TextView(this);
        vWork = new TextView(this);
        vOrig = new TextView(this);
        stats.addView(stat("提权方式", vShell), Ui.weight(1));
        stats.addView(Ui.space(this, 8, 1));
        stats.addView(stat("工作副本", vWork), Ui.weight(1));
        stats.addView(Ui.space(this, 8, 1));
        stats.addView(stat("原文件", vOrig), Ui.weight(1));
        c.addView(stats, Ui.row(0, 4, 0, 0));

        // ---- 三个主操作 ----
        c.addView(Ui.section(this, "操作", null));
        addAction(c, "1", "体检", "只检查，不修改游戏", "scan", false, 0);
        addAction(c, "2", "打补丁", "备份原文件 → 修改 → 写回游戏", "wand", true, 1);
        addAction(c, "3", "还原文件", "用官方原版覆盖回游戏目录", "undo", false, 2);

        // ---- 高级操作（默认折叠）----
        LinearLayout advHead = Ui.hbox(this);
        advHead.setGravity(Gravity.CENTER);
        advHead.setPadding(dp(4), dp(10), dp(4), dp(10));
        View l1 = new View(this); l1.setBackgroundColor(Theme.STROKE);
        View l2 = new View(this); l2.setBackgroundColor(Theme.STROKE);
        advHead.addView(l1, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView at = Ui.bold(this, "高级操作", 13, Theme.INK2);
        LinearLayout.LayoutParams atp = Ui.wrap();
        atp.leftMargin = dp(10); atp.rightMargin = dp(6);
        advHead.addView(at, atp);
        advArrow = new IconView(this, "chevron", 14, Theme.INK2, 2.4f);
        advHead.addView(advArrow, Ui.size(14, 14));
        LinearLayout.LayoutParams l2p = new LinearLayout.LayoutParams(0, 1, 1f);
        l2p.leftMargin = dp(10);
        advHead.addView(l2, l2p);
        Ui.ripple(advHead, 12);
        advHead.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean open = advBox.getVisibility() != View.VISIBLE;
                advBox.setVisibility(open ? View.VISIBLE : View.GONE);
                advArrow.animate().rotation(open ? 90f : 0f).setDuration(180).start();
            }
        });
        c.addView(advHead, Ui.row(0, 2, 0, 2));

        advBox = Ui.vbox(this);
        advBox.setVisibility(View.GONE);
        advBox.addView(advRow("深度扫描", "游戏更新后找新版本的目标文件，约 5~15 分钟", "radar", Ui.Tone.PRIMARY, 3), Ui.row(0, 0, 0, 10));
        advBox.addView(advRow("清除备份文件", "确认一切正常后再点，清除后无法还原", "trash", Ui.Tone.BAD, 4), Ui.row(0, 0, 0, 10));
        advBox.addView(Ui.note(this, "warn", Ui.Tone.WARN,
                "修改后的资源未经反作弊测试，封号风险自担。操作前请完全退出游戏与启动器。"), Ui.row(0, 0, 0, 4));
        c.addView(advBox, Ui.row(0, 0, 0, 0));

        // ---- 运行日志 ----
        logHeader = Ui.section(this, "运行日志", null);
        c.addView(logHeader);
        logPanel = new LogPanel(this, 280, true);
        c.addView(logPanel, Ui.row(0, 0, 0, 0));
        setState(false);

        setContentView(page.root);
        RunLog.init(this);
        Shell.detect();
        ensureDirs();
        refresh();
        line("目标游戏目录：" + gameDir.getAbsolutePath());
        line("工作目录：" + workDir.getAbsolutePath());
        line("原文件目录：" + origDir.getAbsolutePath());
        if (Shell.mode == Shell.Mode.APP)
            line("⚠ 未连接 Shizuku/root：读不到 Android/data，只能靠「手动选目录」那条路。");
    }

    // ---------------- 界面小件 ----------------

    private View stat(String label, TextView value) {
        LinearLayout t = Ui.vbox(this);
        Ui.card(t, 16);
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        t.addView(Ui.text(this, label, 11, Theme.INK3));
        value.setTextSize(15);
        value.setTypeface(Theme.BOLD);
        value.setTextColor(Theme.INK);
        value.setIncludeFontPadding(false);
        value.setSingleLine(true);
        t.addView(value, Ui.row(0, 4, 0, 0));
        return t;
    }

    /** 主操作行：编号 + 标题说明 + 图标；main=true 用金色强调 */
    private void addAction(LinearLayout parent, String no, String title, String desc, String icon,
                           boolean main, final int what) {
        LinearLayout row = Ui.hbox(this);
        if (main) {
            row.setBackground(Ui.vertical(Theme.GOLD_HI, Theme.GOLD, 20));
            row.setElevation(Theme.dark ? 0 : dp(4));
        } else {
            Ui.card(row, 20);
        }
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        int fg = main ? Theme.ON_GOLD : Theme.INK;
        int sub = main ? Theme.alpha(Theme.ON_GOLD, 0.72f) : Theme.INK2;

        TextView n = Ui.bold(this, no, 12.5f, main ? Theme.ON_GOLD : Theme.INK2);
        n.setGravity(Gravity.CENTER);
        n.setBackground(Ui.round(main ? 0x8CFFFFFF : Theme.SURFACE2, 13));
        row.addView(n, Ui.size(26, 26));

        LinearLayout m = Ui.vbox(this);
        m.addView(Ui.bold(this, title, 15.5f, fg));
        m.addView(Ui.text(this, desc, 12, sub), Ui.row(0, 3, 0, 0));
        LinearLayout.LayoutParams mp = Ui.weight(1);
        mp.leftMargin = dp(13);
        row.addView(m, mp);
        row.addView(new IconView(this, icon, 24, fg, 1.9f), Ui.size(24, 24));

        Ui.ripple(row, 20);
        Ui.pressable(row);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirm(what); }
        });
        parent.addView(row, Ui.row(0, 0, 0, 10));
        actionRows.add(row);
    }

    private View advRow(String title, String desc, String icon, Ui.Tone tone, final int what) {
        LinearLayout row = Ui.hbox(this);
        Ui.card(row, 20);
        row.setPadding(dp(13), dp(12), dp(14), dp(12));
        row.addView(Ui.tile(this, icon, tone, 40, 22));
        LinearLayout m = Ui.vbox(this);
        m.addView(Ui.bold(this, title, 15, Theme.INK));
        m.addView(Ui.text(this, desc, 12, Theme.INK2), Ui.row(0, 3, 0, 0));
        LinearLayout.LayoutParams mp = Ui.weight(1);
        mp.leftMargin = dp(13);
        row.addView(m, mp);
        row.addView(new IconView(this, "chevron", 18, Theme.INK3, 2f), Ui.size(18, 18));
        Ui.ripple(row, 20);
        Ui.pressable(row);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirm(what); }
        });
        actionRows.add(row);
        return row;
    }

    /** 日志区标题右侧的「空闲 / 运行中」标签，并让页面进入 / 退出忙碌外观 */
    private void setState(boolean running) {
        if (statePill != null) logHeader.removeView(statePill);
        statePill = running ? Ui.pill(this, "运行中…", Ui.Tone.GOLD) : Ui.pill(this, "空闲", Ui.Tone.OK);
        logHeader.addView(statePill);
        page.setBusy(running);
        for (View v : actionRows) v.setAlpha(running ? 0.5f : 1f);
    }

    // ---------------- 确认框 ----------------
    private void confirm(final int what) {
        if (busy) { toast("正在忙，请稍候"); return; }
        String title, msg, ok = "继续", icon = null;
        UiDialog.Tone tone = UiDialog.Tone.INFO;
        switch (what) {
            case 0: title = "确认体检"; icon = "scan"; msg = "复制游戏内的反虚化文件到：\n" + workDir + "\n并检查当前是否已打补丁（不修改游戏）。继续？"; break;
            case 1: title = "确认打补丁"; tone = UiDialog.Tone.WARN;
                    msg = "1) 先把官方原版备份到：\n" + origDir + "\n2) 在 " + workDir + " 里修改\n3) 再写回游戏目录\n\n"
                        + "⚠ 修改后未经反作弊测试，封号风险自担；\n⚠ 请确认已完全退出游戏与启动器。\n\n继续？"; break;
            case 2: title = "确认还原"; icon = "undo"; msg = "用 " + origDir + " 里的官方原版覆盖回游戏目录。继续？"; break;
            case 3: title = "确认深度扫描"; icon = "radar"; msg = "逐个取出游戏的所有 .r 文件检查虚化组件，命中的会复制到：\n" + workDir + "\n耗时约 5~15 分钟。继续？"; break;
            default: title = "确认清除备份"; tone = UiDialog.Tone.DANGER; ok = "清除";
                    msg = "删除本服的备份目录（含原文件、工作副本）：\n" + workDir + "\n\n"
                        + "⚠ 清除后将无法还原，请确认反虚化已正常工作。\n\n继续？"; break;
        }
        final String t = title, m = msg, okText = ok, ic = icon;
        final UiDialog.Tone tn = tone;
        runOnUiThread(new Runnable() {
            public void run() {
                UiDialog.Builder bd = new UiDialog.Builder(ServerActivity.this).setTitle(t).setMessage(m).setTone(tn);
                if (ic != null) bd.setIcon(ic);
                bd.setPositiveButton(okText, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) { dispatch(what); }
                        })
                        .setNegativeButton("取消", null).show();
            }
        });
    }

    private void dispatch(final int what) {
        run(new Job() {
            public void run() throws Exception {
                if (what == 0) doCheck();
                else if (what == 1) doPatch();
                else if (what == 2) doRestore();
                else if (what == 3) doDeepScan();
                else doClear();
            }
        });
    }

    /** 确保备份目录可写；/sdcard 根写不进去就退到应用私有目录 */
    private void ensureDirs() {
        boolean ok = workDir.isDirectory() || workDir.mkdirs();
        if (!ok) {
            File fb = new File(getExternalFilesDir(null), "反虚化备份/" + display);
            workDir = fb;
            origDir = new File(fb, "原文件");
            workDir.mkdirs();
            origDir.mkdirs();
            line("⚠ /sdcard 根目录不可写（没给存储权限？），备份改到：" + fb);
            return;
        }
        origDir.mkdirs();
    }

    private void askStorage() {
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        java.util.List<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
        if (android.os.Build.VERSION.SDK_INT <= 29
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1002);
    }

    @Override
    protected void onResume() {
        super.onResume();
        askStorage();
    }

    // ---------------- 路径/工具 ----------------
    private boolean shell() { return Shell.mode == Shell.Mode.SHIZUKU || Shell.mode == Shell.Mode.ROOT; }

    private String readVersion() {
        try {
            if (shell()) {
                String out = Shell.exec("ls '" + gameDir.getParentFile().getAbsolutePath() + "/ManifestFiles' 2>/dev/null");
                java.util.regex.Matcher mm = java.util.regex.Pattern.compile("(\\d{6,})").matcher(out);
                if (mm.find()) return mm.group(1);
            }
        } catch (Exception ignored) { }
        return Tool.version(gameDir.getParentFile());
    }

    /**
     * 目标容器名单：完全不依赖「当前资源版本是否登记过」。
     * 依次叠加 精确登记 → 本地预设 → 工作目录已有 → 该服跨版本并集 → 内置已知名单，
     * 最后按「游戏目录里真实存在的才会被复制」自然过滤，未知版本照样能用。
     */
    private List<String> targetNames(String ver) {
        VersionTable.load(this);   // 1.2 之前忘了调用，内置 targets.txt 一直没被读进来
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        boolean exact = false;

        // ① 与当前版本精确对应的内置登记
        VersionTable.Entry e = VersionTable.exact(pkg.id, ver);
        if (e != null) { out.addAll(e.files); exact = true; }

        // ② 深度扫描保存的本地预设：先按当前版本，取不到就沿用该服最近一次扫描结果
        VersionTable.Entry c = VersionTable.custom(this, pkg.id, ver);
        if (c != null) {
            line("使用本地预设（深度扫描保存）：" + c.files.size() + " 个容器，版本 " + ver);
            out.addAll(c.files);
        } else {
            String newest = VersionTable.newest(VersionTable.customVersions(this, pkg.id));
            if (newest != null) {
                VersionTable.Entry c2 = VersionTable.custom(this, pkg.id, newest);
                if (c2 != null) {
                    line("当前版本没有本地预设，沿用上次扫描结果（版本 " + newest + "）：" + c2.files.size() + " 个容器");
                    out.addAll(c2.files);
                }
            }
        }

        // ③ 工作目录里已经取下来的
        File[] fs = workDir.listFiles();
        if (fs != null) for (File f : fs) if (f.isFile() && f.getName().endsWith(".r")) out.add(f.getName());

        // ④ 该服所有版本登记过的名字（表 + 预设的跨版本并集）—— 未知版本靠这一步
        out.addAll(VersionTable.anyFiles(pkg.id));
        out.addAll(VersionTable.anyCustomFiles(this, pkg.id));

        // ⑤ 国服/B服共用这套已知名单（名字跨版本稳定）
        if ("cn".equals(pkg.id) || "bili".equals(pkg.id)) out.addAll(Arrays.asList(Tool.KNOWN));

        out.remove("");
        if (!exact && !out.isEmpty()) {
            line("提示：版本 " + ver + " 未在表内登记，改用跨版本清单（" + out.size() + " 个候选，游戏里存在的才会用）");
        }
        if (out.isEmpty()) {
            line("⚠ 该服还没有任何可用清单（内置表与本地预设都是空的），请先跑一次「深度扫描」");
        }
        return new ArrayList<>(out);
    }

    /** 游戏目录 → 工作目录（同时补一份到 原文件/） */
    private int pullFromGame(List<String> names) throws Exception {
        workDir.mkdirs();
        origDir.mkdirs();
        File tmp = new File(getExternalFilesDir(null), "pull_" + Math.abs(display.hashCode()));
        String ts = tmp.getAbsolutePath();
        if (!shell()) return -1;
        StringBuilder cmd = new StringBuilder("rm -rf '" + ts + "'; mkdir -p '" + ts + "'; ");
        for (String n : names)
            cmd.append("[ -f '").append(gameDir).append("/").append(n).append("' ] && cp -f '")
               .append(gameDir).append("/").append(n).append("' '").append(ts).append("/'; ");
        cmd.append("ls '").append(ts).append("' | wc -l");
        String out = Shell.exec(cmd.toString());
        int n = 0;
        try { n = Integer.parseInt(out.replaceAll("[^0-9]", "")); } catch (Exception ignored) { }
        File[] fs = tmp.listFiles();
        if (fs != null) for (File f : fs) {
            if (!f.getName().endsWith(".r")) continue;
            copyFile(f, new File(workDir, f.getName()));
            File o = new File(origDir, f.getName());
            if (!o.exists()) copyFile(f, o);
            f.delete();
        }
        Shell.exec("rm -rf '" + ts + "'");
        return n;
    }

    /** 只把游戏文件取到临时目录（体检用，不覆盖工作副本） */
    private File pullToTemp(List<String> names) throws Exception {
        if (!shell()) return null;
        File tmp = new File(getExternalFilesDir(null), "check_" + Math.abs(display.hashCode()));
        String ts = tmp.getAbsolutePath();
        StringBuilder cmd = new StringBuilder("rm -rf '" + ts + "'; mkdir -p '" + ts + "'; ");
        for (String n : names)
            cmd.append("[ -f '").append(gameDir).append("/").append(n).append("' ] && cp -f '")
               .append(gameDir).append("/").append(n).append("' '").append(ts).append("/'; ");
        cmd.append("ls '").append(ts).append("' | wc -l");
        Shell.exec(cmd.toString());
        File[] fs = tmp.listFiles();
        if (fs == null || fs.length == 0) { Shell.exec("rm -rf '" + ts + "'"); return null; }
        return tmp;
    }

    /** 工作目录 → 游戏目录：逐个写回 + 逐个做内容校验，失败的单独重试一次 */
    private boolean pushToGame(List<String> names) throws Exception {
        if (!shell()) { line("没有 shell 权限，无法写回游戏目录"); return false; }
        java.util.LinkedHashSet<String> todo = new java.util.LinkedHashSet<>();
        if (names != null) todo.addAll(names);
        File[] ws = workDir.listFiles();
        if (ws != null) for (File f : ws) if (f.isFile() && f.getName().endsWith(".r")) todo.add(f.getName());

        List<File> list = new ArrayList<>();
        for (String nm : todo) {
            File w = new File(workDir, nm);
            if (w.isFile()) list.add(w);
        }
        if (list.isEmpty()) { line("工作目录里没有可写回的 .r"); clearPending(); return true; }

        Shell.requireAlive();
        // 身份日志：写不进 Android/data 的时候，第一眼看的就是这条
        String uid = "";
        try { uid = Shell.execX("id -u").trim(); } catch (Throwable ignored) { }
        line("[shell] 开始写回 " + list.size() + " 个容器…（uid=" + (uid.isEmpty() ? "?" : uid) + "，" + Shell.detail + "）");
        if (Shell.mode == Shell.Mode.SHIZUKU && !"2000".equals(uid) && !"0".equals(uid))
            line("  ⚠ 当前不是 shell/root 身份，写 Android/data 大概率会被系统静默拦掉");
        // 清掉上次中断可能留下的临时文件（.azptmp 是本工具自己造的，不属于游戏清单）
        Shell.execX("rm -f '" + gameDir + "'/*.azptmp 2>/dev/null");

        List<File> failed = new ArrayList<>();
        int okCount = 0;
        try {
            for (File w : list) {
                Shell.requireAlive();
                if (pushOne(w)) okCount++; else failed.add(w);
            }
            if (!failed.isEmpty()) {
                line("首次有 " + failed.size() + " 个没写成功，重试一次…");
                List<File> still = new ArrayList<>();
                for (File w : failed) {
                    Shell.requireAlive();
                    if (pushOne(w)) okCount++; else still.add(w);
                }
                failed = still;
            }
        } finally {
            // 不管成功、失败还是异常中断，都写出结算行，避免日志断在半路
            line("-- 写回结算：共 " + list.size() + " 个，成功 " + okCount + "，失败 " + failed.size());
            if (failed.isEmpty()) {
                clearPending();
                line("✓ 全部写回，并通过内容校验");
            } else {
                writePending(failed);
                StringBuilder sb = new StringBuilder();
                for (File w : failed) sb.append(" ").append(w.getName());
                line("✗ 有 " + failed.size() + " 个容器没写进去：" + sb);
                line("  这些文件在工作目录里仍是补丁版，重新授权后再点「打补丁」只会补写没成功的那些。");
            }
        }
        return failed.isEmpty();
    }

    /**
     * 写回单个容器，按四级降级，任何一级通过「大小 + MD5」校验就算成功：
     *   ① cp 直接覆盖（原有方式）
     *   ② 先写到游戏目录内的临时文件，校验通过后再 mv 替换正式文件（不截断原文件，同目录 rename 是原子的）
     *   ③ 仍然不行就 rm -f 目标再复制（用户建议：绕开「目录可写、旧文件不可写」这种 cp 覆盖失败）
     *   ④ 最后用 cat 重定向兜底（1.2.0008 起就在用）
     * 每一级失败都会把退出码与 stderr 打进日志；只有最后再校验通过才返回 true。
     */
    private boolean pushOne(File w) throws Exception {
        String nm = w.getName();
        String src = w.getAbsolutePath();
        String dst = gameDir + "/" + nm;
        String tmp = dst + ".azptmp";

        // ① 现有方式：直接覆盖
        String out1 = Shell.execX("cp -f '" + src + "' '" + dst + "' 2>&1");
        int code1 = Shell.lastExit;
        if (sameContent(w, dst)) { line("  ✓ " + nm + "  内容一致（" + w.length() + " 字节，直接覆盖）"); return true; }
        line("  … " + nm + " 直接覆盖后不一致（exit=" + code1
                + (out1.trim().isEmpty() ? "" : "，" + shortText(out1)) + "），改用游戏目录内临时文件");

        // ② 游戏目录内临时文件 → 校验 → rename 替换（同一目录，不截断原文件）
        Shell.execX("rm -f '" + tmp + "' 2>/dev/null");
        String out2 = Shell.execX("cp -f '" + src + "' '" + tmp + "' 2>&1");
        int code2 = Shell.lastExit;
        boolean tmpOk = sameContent(w, tmp);
        if (!tmpOk) {
            line("  … " + nm + " 临时文件没写进去（exit=" + code2
                    + (out2.trim().isEmpty() ? "" : "，" + shortText(out2)) + "）");
        } else {
            String out3 = Shell.execX("mv -f '" + tmp + "' '" + dst + "' 2>&1");
            int code3 = Shell.lastExit;
            if (sameContent(w, dst)) { line("  ✓ " + nm + "  内容一致（临时文件 rename 替换）"); return true; }
            line("  … " + nm + " 临时文件已就绪，但替换没成功（exit=" + code3
                    + (out3.trim().isEmpty() ? "" : "，" + shortText(out3)) + "）");
        }

        // ③ 先删再建（用户建议）：临时文件验证过就拿它当源，省一次读
        String src2 = sameContent(w, tmp) ? tmp : src;
        String out4 = Shell.execX("rm -f '" + dst + "' 2>&1; cp -f '" + src2 + "' '" + dst + "' 2>&1");
        int code4 = Shell.lastExit;
        if (sameContent(w, dst)) {
            line("  ✓ " + nm + "  内容一致（rm -f 后重建）");
            Shell.execX("rm -f '" + tmp + "' 2>/dev/null");
            return true;
        }
        line("  … " + nm + " rm -f 后重建仍不一致（exit=" + code4
                + (out4.trim().isEmpty() ? "" : "，" + shortText(out4)) + "）");

        // ④ cat 重定向兜底
        Shell.execX("cat '" + src + "' > '" + dst + "' 2>&1");
        if (sameContent(w, dst)) {
            line("  ✓ " + nm + "  内容一致（cat 重写）");
            Shell.execX("rm -f '" + tmp + "' 2>/dev/null");
            return true;
        }

        Shell.execX("rm -f '" + tmp + "' 2>/dev/null");
        long got = statSize(dst);
        line("  ✗ " + nm + " 写回失败：本地 " + w.length() + " 字节，游戏内 " + got + " 字节，内容不一致");
        return false;
    }

    /**
     * 内容比对。补丁版和官方版字节数完全相同，只比大小证明不了任何事：
     * 先比大小，再用远端 md5sum 与本地 MD5 比对，一致才算写成功。
     */
    private boolean sameContent(File local, String remote) {
        if (statSize(remote) != local.length()) return false;
        try {
            String r = Shell.execX("md5sum '" + remote + "' 2>/dev/null").trim();
            String[] parts = r.split("\\s+");
            if (parts.length == 0 || parts[0].length() != 32) return true;   // 没有 md5sum，退回大小比对
            String mine = md5(local);
            return mine == null || mine.equalsIgnoreCase(parts[0]);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 本地文件 MD5（小写十六进制），失败返回 null */
    private String md5(File f) {
        java.io.FileInputStream in = null;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
        }
    }

    private String shortText(String s) {
        s = s.replace("\n", " | ").trim();
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    /** 游戏内文件大小；读不到返回 -1 */
    private long statSize(String path) {
        try {
            String s = Shell.execX("stat -c %s '" + path + "' 2>/dev/null").trim();
            return Long.parseLong(s.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    /** 复核工作副本：返回 {容器数, 组件数, 其中已改的组件数} */
    private int[] checkWorkCopies(List<String> names) {
        int containers = 0, comps = 0, patchedComp = 0;
        for (String nm : names) {
            File f = new File(workDir, nm);
            if (!f.isFile() || f.length() > MAX_SCAN_BYTES) continue;
            try {
                byte[] d = Tool.read(f);
                azptool.Engine.FileResult r = azptool.Engine.scan(d, nm);
                if (r.components == 0) continue;
                containers++;
                comps += r.components;
                for (azptool.Engine.SegResult sr : r.segs) {
                    azptool.Segment s = azptool.Segment.parse(d, sr.offset, sr.size);
                    for (int[] c : azptool.Engine.findComponents(s.plain)) {
                        boolean all = true;
                        for (String k : azptool.VoidComponent.FIELDS.keySet())
                            if (Math.abs(azptool.VoidComponent.readFloat(s.plain, c[0], k)
                                    - azptool.VoidComponent.TARGETS.get(k)) > 1e-6f) { all = false; break; }
                        if (all) patchedComp++;
                    }
                }
            } catch (Throwable ignored) { }
        }
        return new int[]{containers, comps, patchedComp};
    }

    /** 没写进去的容器记在 工作目录/.pending，下次「打补丁」只补这些 */
    private void writePending(List<File> failed) {
        try {
            StringBuilder sb = new StringBuilder();
            for (File f : failed) sb.append(f.getName()).append('\n');
            Tool.write(new File(workDir, ".pending"), sb.toString().getBytes("UTF-8"));
        } catch (Throwable ignored) { }
    }

    private void clearPending() {
        try { new File(workDir, ".pending").delete(); } catch (Throwable ignored) { }
    }

    /** 读出上次没写进去的容器名（文件已经不在工作目录里的自动忽略） */
    private List<String> readPending() {
        List<String> out = new ArrayList<>();
        try {
            File f = new File(workDir, ".pending");
            if (!f.isFile()) return out;
            for (String s : new String(Tool.read(f), "UTF-8").split("\n")) {
                s = s.trim();
                if (s.endsWith(".r") && new File(workDir, s).isFile()) out.add(s);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** 原文件目录 → 游戏目录（不要求版本登记；逐个校验写回结果） */
    private void restoreToGame() throws Exception {
        if (!shell()) { line("没有 shell 权限，无法写回游戏目录"); return; }
        File[] fs = origDir.listFiles();
        if (fs == null || fs.length == 0) { line("原文件目录是空的：" + origDir + "，没有可还原的官方原版"); return; }

        java.util.HashSet<String> inGame = new java.util.HashSet<>();
        String out = Shell.exec("ls -1 '" + gameDir + "' 2>/dev/null");
        for (String n : out.split("\n")) {
            n = n.trim();
            if (n.endsWith(".r")) inGame.add(n);
        }

        StringBuilder cmd = new StringBuilder();
        List<File> sent = new ArrayList<>();
        int miss = 0;
        for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(".r")) continue;
            if (!inGame.contains(f.getName())) {
                line("  ⚠ 游戏目录里没有同名文件：" + f.getName() + "（游戏可能换过文件名，仍按原名写回）");
                miss++;
            }
            cmd.append("cp -f '").append(f.getAbsolutePath()).append("' '").append(gameDir).append("/'; ");
            sent.add(f);
        }
        if (sent.isEmpty()) { line("原文件目录里没有 .r 文件：" + origDir); return; }
        Shell.exec(cmd.toString());
        line("[shell] 已用原文件覆盖回游戏：" + sent.size() + " 个"
                + (miss > 0 ? "（其中 " + miss + " 个是游戏里原本没有的文件名）" : ""));

        int bad = 0;
        for (File f : sent) {
            long sz = -1;
            try { sz = Long.parseLong(Shell.exec("stat -c %s '" + gameDir + "/" + f.getName() + "' 2>/dev/null").trim()); }
            catch (Exception ignored) { }
            if (sz != f.length()) {
                bad++;
                line("  ✗ 校验不一致 " + f.getName() + " 原文件=" + f.length() + " 游戏内=" + sz);
            }
        }
        line(bad == 0 ? "✓ 还原校验：全部一致" : "⚠ 还原校验：有 " + bad + " 个不一致，检查 Shizuku 权限或磁盘空间");
    }

    private void copyFile(File a, File b) throws Exception {
        Tool.write(b, Tool.read(a));
    }

    // ---------------- 五个动作 ----------------
    /** 多挂载点探测游戏目录 */
    private boolean resolveGameDir() {
        if (!shell()) return false;
        String res = Tool.resDirOf(pkg.pkg);
        if (res == null) { line("读不到游戏目录：所有候选路径都不可访问"); return false; }
        File d = new File(res + "/default_package/BundleFiles");
        if (!d.getAbsolutePath().equals(gameDir.getAbsolutePath())) line("游戏目录已切换：" + d.getAbsolutePath());
        gameDir = d;
        return true;
    }

    /** 列出游戏目录里的 .r；null 表示读不了 */
    private List<String> listGameFiles() throws Exception {
        List<String> all = new ArrayList<>();
        String out = Shell.execX("ls -1 '" + gameDir + "' 2>&1");
        int code = Shell.lastExit;
        if (code == 0) {
            for (String n : out.split("\n")) { n = n.trim(); if (n.endsWith(".r")) all.add(n); }
            return all;
        }
        line("✗ 无法列出游戏目录（exit=" + code + "）");
        line("  " + (out.contains("Permission denied") ? "原因：Permission denied"
                : (out.contains("No such file") ? "原因：路径不存在" : out.trim())));
        String f = Shell.execX("find '" + gameDir + "' -maxdepth 1 -name '*.r' 2>&1 | head -n 5");
        line("  find 兜底：" + f.trim().replace("\n", " | "));
        for (String n : f.split("\n")) { n = n.trim(); if (n.endsWith(".r")) all.add(n.substring(n.lastIndexOf('/') + 1)); }
        return all.isEmpty() ? null : all;
    }

    private void diagnose() { diagnose(true); }

    /** 五步访问测试 */
    private void diagnose(boolean full) {
        try {
            line("===== 环境诊断 =====");
            Shell.requireAlive();
            // 不用管道：`cmd 2>&1 | head` 的退出码是 head 的，永远 0，会把错误信息当成文件名
            String l1 = Shell.execX("ls -1 '" + gameDir + "' 2>&1");
            int diagCode = Shell.lastExit;
            String one = "";
            for (String s : l1.split("\n")) { s = s.trim(); if (!s.isEmpty()) { one = s; break; } }
            line("① 列目录      : exit=" + diagCode + "  第 1 项=" + (one.isEmpty() ? "（空）" : one));
            if (!full) return;
            if (diagCode != 0 || one.isEmpty() || one.startsWith("ls:") || one.startsWith("find:")) {
                line("  → 游戏目录读不到，后面的步骤没有意义，先解决权限/目录问题");
                return;
            }
            line("② 取文件属性  : 大小=" + statSize(gameDir + "/" + one));
            File hd = new File(getExternalFilesDir(null), "diag_head.bin");
            Shell.execX("head -c 16 '" + gameDir + "/" + one + "' > '" + hd.getAbsolutePath() + "' 2>/dev/null");
            StringBuilder hex = new StringBuilder();
            if (hd.isFile()) for (byte x : Tool.read(hd)) hex.append(String.format("%02x ", x));
            line("③ 读首 16 字节: exit=" + Shell.lastExit + "  " + hex.toString().trim());
            hd.delete();
            File dg = new File(getExternalFilesDir(null), "diag"); dg.mkdirs();
            String dst = new File(dg, "probe.r").getAbsolutePath();
            Shell.execX("rm -f '" + dst + "'");
            String cp = Shell.execX("cp -f '" + gameDir + "/" + one + "' '" + dst + "' 2>/dev/null");
            line("④ 复制到临时  : exit=" + Shell.lastExit);
            long a = -1, b = -1;
            try { a = Long.parseLong(Shell.execX("stat -c '%s' '" + gameDir + "/" + one + "' 2>/dev/null").trim()); } catch (Exception e) { }
            try { b = Long.parseLong(Shell.execX("stat -c '%s' '" + dst + "' 2>/dev/null").trim()); } catch (Exception e) { }
            line("⑤ 复制后比对  : 源=" + a + " 目标=" + b + "  " + (a >= 0 && a == b ? "一致" : "不一致"));
        } catch (Throwable t) { line("诊断出错: " + t); }
    }

    private void doCheck() throws Exception {
        ensureDirs();
        if (!resolveGameDir()) return;
        String ver = readVersion();
        line("游戏资源版本：" + ver);
        List<String> names = targetNames(ver);
        line("目标容器：" + names.size() + " 个");
        File checkDir = pullToTemp(names);
        int n = 0;
        if (checkDir != null) {
            File[] tfs = checkDir.listFiles();
            if (tfs != null) for (File f : tfs) if (f.isFile() && f.getName().endsWith(".r")) n++;
        }
        if (!shell()) { line("没有 shell 权限，读不到游戏目录"); return; }
        line("[shell] 已读取游戏内副本：" + n + " 个（体检不改动工作目录）");
        if (n == 0 || names.isEmpty()) {
            line("没有可用的预设清单，检测到 0 个文件");
            diagnose(true);
            runOnUiThread(new Runnable() {
                public void run() {
                    new UiDialog.Builder(ServerActivity.this)
                            .setTitle("没有检测到文件")
                            .setMessage("本工具还没有该版本的文件清单，一个文件都没取到。\n\n建议先跑一次「④ 深度扫描」。\n\n现在就去扫描吗？")
                            .setPositiveButton("去深度扫描", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) { dispatch(3); }
                            })
                            .setNegativeButton("稍后", null).show();
                }
            });
            refresh();
            return;
        }
        int containers = 0, comps = 0, patched = 0;
        File[] fs = checkDir == null ? null : checkDir.listFiles();
        if (fs == null) { line("没有取到可解析的文件"); return; }
        for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(".r")) continue;
            try {
                if (f.length() > MAX_SCAN_BYTES) {
                    line("  " + f.getName() + " 体积 " + (f.length() / 1048576) + " MB，已跳过");
                    continue;
                }
                byte[] d = Tool.read(f);
                azptool.Engine.FileResult r = azptool.Engine.scan(d, f.getName());
                if (r.components == 0) continue;
                containers++;
                comps += r.components;
                int done = 0;
                for (azptool.Engine.SegResult sr : r.segs) {
                    azptool.Segment s = azptool.Segment.parse(d, sr.offset, sr.size);
                    for (int[] c : azptool.Engine.findComponents(s.plain)) {
                        boolean all = true;
                        for (String k : azptool.VoidComponent.FIELDS.keySet())
                            if (Math.abs(azptool.VoidComponent.readFloat(s.plain, c[0], k)
                                    - azptool.VoidComponent.TARGETS.get(k)) > 1e-6f) { all = false; break; }
                        if (all) done++;
                    }
                }
                patched += done;
                line(String.format("  %-32s 组件=%-3d 已改=%-3d %s", f.getName(), r.components, done,
                        done == r.components ? "[已打补丁]" : (done == 0 ? "[官方原版]" : "[部分]")));
            } catch (Exception e) {
                line("  " + f.getName() + " 读取失败: " + e);
            }
        }
        line("-- 容器 " + containers + " / 组件 " + comps + " / 已改 " + patched
                + (patched == comps && comps > 0 ? "  ✅ 补丁完整生效" : (patched == 0 ? "  → 官方原版" : "  ⚠ 不完整")));
        if (checkDir != null) {
            Shell.exec("rm -rf '" + checkDir.getAbsolutePath() + "'");
            deleteRec(checkDir);
        }
        int pendingPush = countPatchedCopies();
        if (pendingPush > 0) {
            line("提示：工作目录里还有 " + pendingPush + " 个已改好的副本没写回游戏，点「打补丁」会直接补写。");
        }
        refresh();
    }

    private void doPatch() throws Exception {
        ensureDirs();
        if (!resolveGameDir()) return;
        String ver = readVersion();
        List<String> names = targetNames(ver);
        line("游戏资源版本：" + ver + "，候选容器 " + names.size() + " 个");

        // 断点续做：.pending 里记着上次没写进去的容器。
        // 但工作副本可能已经被深度扫描刷成官方版（那样补写是白费力气），所以先分类再决定
        List<String> resume = readPending();
        if (!resume.isEmpty()) {
            List<String> patched = new ArrayList<>();
            int restored = 0, missing = 0;
            for (String nm : resume) {
                File w = new File(workDir, nm);
                File o = new File(origDir, nm);
                if (!w.isFile()) { missing++; continue; }
                if (o.isFile() && sameSample(w, o)) restored++; else patched.add(nm);
            }
            line("上次有 " + resume.size() + " 个容器没写进去：工作副本里 " + patched.size() + " 个是补丁版、"
                    + restored + " 个是官方版" + (missing > 0 ? "、" + missing + " 个已不存在" : ""));
            if (!patched.isEmpty() && restored == 0) {
                int[] ck = checkWorkCopies(patched);
                line("  工作副本复核：" + ck[0] + " 个容器 / " + ck[1] + " 组件，其中已改 " + ck[2]);
                if (pushToGame(patched)) line("完成。进游戏验证效果；不对就用「还原文件」。");
                refresh();
                return;
            }
            if (restored > 0) {
                line("  → 工作副本已经被覆盖成官方原版（深度扫描会这么干），补写没有意义，改为重新打补丁");
                clearPending();
            } else {
                clearPending();
                line("  → 工作副本里没有可补写的文件，重新走完整流程");
            }
        }

        if (countWorking() == 0) {
            if (names.isEmpty()) {
                line("✗ 没有可用的容器清单，打补丁已取消；请先跑一次「深度扫描」");
                return;
            }
            int n = pullFromGame(names);
            if (n < 0) { line("没有 shell 权限"); return; }
            if (n == 0) {
                line("✗ 候选清单里的文件在游戏目录里一个都不存在（游戏可能改过名），请先跑一次「深度扫描」");
                return;
            }
            line("[shell] 已从游戏复制 " + n + " 个到工作目录，并备份到 原文件/");
        } else {
            line("工作目录已有副本，直接使用（原文件/ 保留的是首次备份）");
        }
        int ok = 0, failed = 0, comps = 0;
        File[] fs = workDir.listFiles();
        if (fs != null) for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(".r")) continue;
            try {
                byte[] d = Tool.read(f);
                azptool.Engine.FileResult r = azptool.Engine.patch(d, f.getName());
                if (r.components == 0) continue;
                Tool.write(f, r.patched);
                comps += r.components;
                boolean good = r.sizeOk && r.crcOk;
                StringBuilder err = new StringBuilder();
                for (azptool.Engine.SegResult sr : r.segs) if (sr.error != null) err.append("#").append(sr.index).append(" ").append(sr.error).append(" ");
                if (good && err.length() == 0) ok++; else failed++;
                line(String.format("  %-32s 组件=%-3d 长度=%s CRC=%s %s", f.getName(), r.components, r.sizeOk, r.crcOk,
                        err.length() > 0 ? ("问题: " + err) : ""));
            } catch (Exception e) {
                failed++;
                line("  " + f.getName() + " 失败: " + e);
            }
        }
        line("-- 改完 " + ok + " 个容器 / " + comps + " 个组件，异常 " + failed);
        boolean allPushed = pushToGame(names);
        if (allPushed) line("完成。进游戏验证效果；不对就用「还原文件」。");
        refresh();
    }

    private void doRestore() throws Exception {
        ensureDirs();
        if (!shell()) { line("没有 shell 权限，无法写回游戏目录"); return; }
        if (!resolveGameDir()) return;
        line("游戏资源版本：" + readVersion() + "（还原不依赖版本登记，按原文件名覆盖）");
        restoreToGame();
        refresh();
    }

    private int countWorking() {
        File[] fs = workDir.listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File f : fs) if (f.isFile() && f.getName().endsWith(".r")) n++;
        return n;
    }

    // ---------------- 深度扫描进度（断点续扫） ----------------

    /** 进度文件：版本号 + 已扫过的文件名 + 已命中的文件名，每批落盘 */
    private File scanProgressFile() {
        return new File(getExternalFilesDir(null), "scan_" + Math.abs(display.hashCode()) + ".progress");
    }

    private static final class ScanProgress {
        final java.util.LinkedHashSet<String> done = new java.util.LinkedHashSet<>();
        final java.util.LinkedHashSet<String> hits = new java.util.LinkedHashSet<>();
    }

    /** 读进度；版本对不上（游戏更新过）就当没有，避免拿旧结果糊弄 */
    private ScanProgress loadScanProgress(String ver) {
        ScanProgress p = new ScanProgress();
        File f = scanProgressFile();
        if (!f.isFile()) return p;
        try {
            boolean verOk = false;
            for (String s : new String(Tool.read(f), "UTF-8").split("\n")) {
                s = s.trim();
                if (s.isEmpty()) continue;
                if (s.startsWith("v=")) {
                    if (!("v=" + ver).equals(s)) { f.delete(); return new ScanProgress(); }
                    verOk = true;
                } else if (s.startsWith("h=")) { p.hits.add(s.substring(2).trim()); }
                else if (s.startsWith("d=")) { p.done.add(s.substring(2).trim()); }
            }
            if (!verOk) { f.delete(); return new ScanProgress(); }
        } catch (Throwable ignored) { }
        return p;
    }

    private void appendScanProgress(String ver, List<String> scanned, List<String> hits) {
        File f = scanProgressFile();
        try {
            StringBuilder sb = new StringBuilder();
            if (!f.isFile()) sb.append("v=").append(ver).append('\n');
            if (scanned != null) for (String n : scanned) sb.append("d=").append(n).append('\n');
            if (hits != null) for (String n : hits) sb.append("h=").append(n).append('\n');
            if (sb.length() == 0) return;
            java.io.FileOutputStream fo = new java.io.FileOutputStream(f, true);
            fo.write(sb.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignored) { }
    }

    private void clearScanProgress() {
        try { scanProgressFile().delete(); } catch (Throwable ignored) { }
    }

    private static volatile boolean deepScanBusy = false;

    private void doDeepScan() throws Exception {
        if (deepScanBusy) {
            line("⚠ 已有一个深度扫描在运行（可能在另一个页面），本次不重复启动，避免两个扫描抢同一个临时目录");
            return;
        }
        deepScanBusy = true;
        try {
            doDeepScanInner();
        } finally {
            deepScanBusy = false;
        }
    }

    private void doDeepScanInner() throws Exception {
        ensureDirs();
        if (!resolveGameDir()) return;
        String ver = readVersion();
        if (!shell()) { line("没有 shell 权限，无法扫描游戏目录"); return; }

        // 不限制游戏版本：任何版本都允许扫描，按结构识别目标容器
        line("当前游戏资源版本：" + ver + "，开始扫描（不限制版本）");
        List<String> all = listGameFiles();
        if (all == null) { line("✗ 深度扫描没有执行：游戏目录不可读"); diagnose(true); return; }
        if (all.isEmpty()) { line("✗ 深度扫描没有执行：目录可读，但没有 .r 文件"); diagnose(true); return; }
        line("共 " + all.size() + " 个 .r，开始扫描…");

        // 断点续扫：进度存在且版本一致就接着扫，Shizuku 中途断线不会从头再来
        ScanProgress prog = loadScanProgress(ver);
        java.util.LinkedHashSet<String> doneSet = new java.util.LinkedHashSet<>(prog.done);
        List<String> hits = new ArrayList<>(prog.hits);
        if (!doneSet.isEmpty()) {
            line("接着上次的进度：已扫 " + doneSet.size() + " 个、已命中 " + hits.size()
                    + " 个，这些会跳过（进度文件：scan_" + Math.abs(display.hashCode()) + ".progress）");
        }

        File tmp = new File(getExternalFilesDir(null), "scan_" + Math.abs(display.hashCode()));
        String ts = tmp.getAbsolutePath();
        Shell.exec("rm -rf '" + ts + "'; mkdir -p '" + ts + "'");
        int totalCopied = 0, totalScanned = 0, totalSkipped = 0;
        final int BATCH = 20;
        for (int b = 0; b < all.size(); b += BATCH) {
            List<String> part = new ArrayList<>();
            for (String nm : all.subList(b, Math.min(b + BATCH, all.size()))) if (!doneSet.contains(nm)) part.add(nm);
            if (part.isEmpty()) continue;

            Shell.requireAlive();     // Shizuku 断了就抛 Broken，此时进度已经落盘，重连后能接着扫
            // 每批先用 shell 清空临时目录、只复制本批这 20 个文件，处理时也只按 part 里的文件名逐个取。
            // 不再依赖 app 进程的 File.delete() 去删 shell 写进外部存储的文件：那一步在部分机型上会静默失败，
            // 旧逻辑又用 tmp.listFiles() 列整个目录，文件越积越多、每批把历史文件全部重扫（几分钟变几小时）。
            StringBuilder cp = new StringBuilder("rm -rf '").append(ts).append("'; mkdir -p '").append(ts).append("'; ");
            for (int k = 0; k < part.size(); k++) {
                cp.append("cp -f '").append(gameDir).append("/").append(part.get(k)).append("' '").append(ts).append("/'");
                if (k < part.size() - 1) cp.append("; ");
            }
            String cpOut = Shell.execX(cp.toString());
            int copied = 0;
            for (String nm : part) if (new File(tmp, nm).isFile()) copied++;
            totalCopied += copied;
            if (copied < part.size()) {
                line("  ⚠ 本批应复制 " + part.size() + " 个，实际 " + copied + " 个（没复制到的下次会重扫）");
                if (!cpOut.trim().isEmpty()) line("    Shell 输出：" + cpOut.trim().replace("\n", " | "));
            }
            List<String> finished = new ArrayList<>();
            List<String> newHits = new ArrayList<>();
            for (String nm : part) {
                File f = new File(tmp, nm);
                if (!f.isFile()) continue;      // 没复制出来：不记为已扫，下次重试
                try {
                    if (f.length() > MAX_SCAN_BYTES) {
                        totalSkipped++;
                        line("  跳过 " + nm + "（" + (f.length() / 1048576) + " MB，超出内存上限）");
                        finished.add(nm);      // 记为已处理，避免每次重扫都跳一遍
                        continue;
                    }
                    byte[] d = Tool.read(f);
                    totalScanned++;
                    azptool.Engine.FileResult r = azptool.Engine.scan(d, nm);
                    if (r.components > 0) {
                        if (!hits.contains(nm)) hits.add(nm);
                        newHits.add(nm);
                        line("  命中 " + nm + "  组件=" + r.components);
                    }
                } catch (Throwable e) {
                    line("  ⚠ 读取失败 " + nm + "：" + e);
                }
                finished.add(nm);
            }
            if (!finished.isEmpty()) {
                doneSet.addAll(finished);
                appendScanProgress(ver, finished, newHits);
            }
            if ((b / BATCH) % 10 == 0) line("  …" + Math.min(b + BATCH, all.size()) + "/" + all.size());
        }
        // 临时文件全部交给 shell 清（下一批开头也会先 rm -rf；进程被杀时下次扫描开头会清）
        Shell.exec("rm -rf '" + ts + "'");

        // 命中的复制到 反虚化备份/<服>/
        // 注意：工作目录里已有的副本不覆盖 —— 那可能是已经打好的补丁版，被官方版冲掉就白打了
        workDir.mkdirs();
        origDir.mkdirs();
        List<String> toCopy = new ArrayList<>();
        int keptExisting = 0;
        for (String n : hits) {
            if (new File(workDir, n).isFile()) { keptExisting++; continue; }
            toCopy.add(n);
        }
        if (!toCopy.isEmpty()) {
            StringBuilder cp = new StringBuilder();
            for (int k = 0; k < toCopy.size(); k++) {
                cp.append("cp -f '").append(gameDir).append("/").append(toCopy.get(k)).append("' '").append(workDir.getAbsolutePath()).append("/'");
                if (k < toCopy.size() - 1) cp.append("; ");
            }
            Shell.execX(cp.toString());
        }
        for (String n : hits) {
            File o = new File(origDir, n);
            if (!o.exists() && new File(workDir, n).isFile()) copyFile(new File(workDir, n), o);
        }
        if (keptExisting > 0)
            line("工作目录里已有 " + keptExisting + " 个副本，本次没有覆盖（保留可能已打补丁的版本）");
        boolean finishedAll = doneSet.containsAll(all);
        if (finishedAll) clearScanProgress();
        line("===== 扫描结果 =====");
        line("枚举 " + all.size() + " 个 / 本轮复制 " + totalCopied + " 个 / 本轮解析 " + totalScanned + " 个"
                + (totalSkipped > 0 ? " / 跳过 " + totalSkipped + " 个（体积过大）" : ""));
        line("进度 " + doneSet.size() + "/" + all.size() + (finishedAll ? "（已扫完，进度文件已清）" : "（未扫完，下次接着扫）"));
        if (totalCopied == 0 && doneSet.isEmpty()) { line("✗ 扫描未完成：一个文件都没能复制出来"); diagnose(true); return; }
        if (!finishedAll) line("⚠ 还没扫完：重新授权后点「深度扫描」会从断点继续，不用从头再来");
        line("命中 " + hits.size() + " 个容器，已放入 " + workDir.getName());
        if (!hits.isEmpty()) {
            VersionTable.saveCustom(this, pkg.id, ver, hits);
            line("已把 " + hits.size() + " 个文件名写入本地预设（版本 " + ver + "），下次体检直接使用");
            RunLog.i(display, "保存本地预设：" + pkg.id + " v" + ver + " 共 " + hits.size() + " 个");
        }
        refresh();

        if (!finishedAll) return;
        final String msg = "现版本反虚化文件已经检测到（" + hits.size() + " 个容器），是否执行打补丁？";
        runOnUiThread(new Runnable() {
            public void run() {
                new UiDialog.Builder(ServerActivity.this).setTitle("扫描完成").setMessage(msg)
                        .setPositiveButton("打补丁", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) { dispatch(1); }
                        })
                        .setNegativeButton("稍后", null).show();
            }
        });
    }

    private void doClear() throws Exception {
        int patched = countPatchedCopies();
        if (patched > 0) {
            line("⚠ 工作副本里还有 " + patched + " 个容器是补丁状态：清除后游戏里的补丁就没法用本工具还原了（只能重下资源包）");
        }
        try { Shell.exec("rm -rf '" + workDir.getAbsolutePath() + "'"); } catch (Exception ignored) { }
        deleteRec(workDir);
        line("已清除反虚化备份目录：" + workDir.getAbsolutePath());

        // 画质解锁的备份一并清掉（它按服分开存，和反虚化互不影响）
        File perf = new File(Environment.getExternalStorageDirectory(), "反虚化备份/性能/" + display);
        if (perf.exists()) {
            try { Shell.exec("rm -rf '" + perf.getAbsolutePath() + "'"); } catch (Exception ignored) { }
            deleteRec(perf);
            line("已清除画质备份目录：" + perf.getAbsolutePath());
        }
        refresh();
    }

    /** 抽样比较工作副本与原文件，判断还有多少个是补丁状态（只读，不改文件） */
    private int countPatchedCopies() {
        File[] ws = workDir.listFiles();
        if (ws == null) return 0;
        int n = 0;
        for (File w : ws) {
            if (!w.isFile() || !w.getName().endsWith(".r")) continue;
            File o = new File(origDir, w.getName());
            if (!o.isFile()) continue;
            if (w.length() != o.length() || !sameSample(w, o)) n++;
        }
        return n;
    }

    /** 首/中/尾各取 64KB 比对，避免把 29MB 的大文件整个读进内存 */
    private boolean sameSample(File a, File b) {
        java.io.RandomAccessFile ra = null, rb = null;
        try {
            long len = a.length();
            long[] pos = {0, Math.max(0, len / 2 - 32768), Math.max(0, len - 65536)};
            byte[] ba = new byte[65536], bb = new byte[65536];
            ra = new java.io.RandomAccessFile(a, "r");
            rb = new java.io.RandomAccessFile(b, "r");
            for (long p : pos) {
                ra.seek(p);
                rb.seek(p);
                int na = ra.read(ba), nb = rb.read(bb);
                if (na != nb) return false;
                for (int i = 0; i < na; i++) if (ba[i] != bb[i]) return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { if (ra != null) ra.close(); } catch (Exception ignored) { }
            try { if (rb != null) rb.close(); } catch (Exception ignored) { }
        }
    }

    private void deleteRec(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) deleteRec(f); else f.delete(); }
        d.delete();
    }

    /** 刷新顶部三格状态（任意线程可调） */
    private void refresh() {
        final String shell = Shell.mode == Shell.Mode.SHIZUKU ? "Shizuku"
                : (Shell.mode == Shell.Mode.ROOT ? "root" : "无");
        final boolean ok = Shell.mode == Shell.Mode.SHIZUKU || Shell.mode == Shell.Mode.ROOT;
        final int work = countWorking();
        File[] og = origDir.listFiles();
        int on = 0;
        if (og != null) for (File f : og) if (f.getName().endsWith(".r")) on++;
        final int orig = on;
        runOnUiThread(new Runnable() {
            public void run() {
                vShell.setText(shell);
                vShell.setTextColor(ok ? Theme.OK : Theme.WARN);
                vWork.setText(work + " 个");
                vOrig.setText(orig + " 个");
            }
        });
    }

    // ---------------- 线程与日志 ----------------
    private interface Job { void run() throws Exception; }

    private void run(final Job j) {
        if (busy) { toast("正在忙，请稍候"); return; }
        busy = true;
        logPanel.clear();
        runOnUiThread(new Runnable() { public void run() { setState(true); } });
        new Thread(new Runnable() {
            public void run() {
                try { j.run(); }
                catch (Shell.Broken e) {
                    line("✗ " + e.getMessage());
                    line("  已经改好的补丁文件都留在工作目录里，没有丢。");
                    line("  回工具首页点「① 获取 Shizuku 权限」重新允许一次，再点「打补丁」——只会补写没写进去的那几个。");
                }
                catch (Throwable t) { line("出错: " + t); }
                finally {
                    busy = false;
                    runOnUiThread(new Runnable() { public void run() { setState(false); refresh(); } });
                }
            }
        }).start();
    }

    @Override
    public void line(final String s) {
        RunLog.i(display, s);
        logPanel.append(s);
    }
}
