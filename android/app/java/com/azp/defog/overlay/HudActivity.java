package com.azp.defog.overlay;

import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.BaseActivity;
import com.azp.defog.Shell;
import com.azp.defog.maplive.MapRuntime;
import com.azp.defog.maplive.MapStore;
import com.azp.defog.maplive.PackPicker;
import com.azp.defog.maplive.PerfSampler;
import com.azp.defog.mapnav.DayRoll;
import com.azp.defog.mapnav.MapPack;
import com.azp.defog.mapnav.PackScan;
import com.azp.defog.mapnav.PackSource;
import com.azp.defog.stamina.CaptureService;
import com.azp.defog.stamina.GameWatch;
import com.azp.defog.ui.Btn;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Segmented;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;
import com.azp.defog.vision.PerfGovernor;

import static com.azp.defog.ui.Theme.dp;

/**
 * 游戏内浮窗的设置页（主界面「游戏内浮窗」卡片的「设置」进来）：
 * 三项前提（权限 / 判断游戏在前台 / 屏幕识别）各自的状态和一键处理，再加大小、自动收起、预览、恢复位置。
 * 这些原来散在体力助手页里；浮窗以后不只服务体力助手，所以搬到这里。
 */
public final class HudActivity extends BaseActivity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Segmented segOn;
    private TextView vPerm, vGame, vMon, vDiag, vMap;
    private Btn btPerm, btGame, btMon;
    private boolean resumed;
    private Btn btPerf;
    private Segmented segFog, segRoll;
    private TextView vFog, vRollAsk;
    private LinearLayout rollAskBox;
    private static final int REQ_PACK_ZIP = 4101, REQ_PACK_DIR = 4102;
    private PackSource pendingSrc;
    private PackScan.Result pendingScan;
    private boolean pendingTree;
    private boolean importing;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            render();
            ui.postDelayed(this, 2000);
        }
    };

    @Override protected void onDestroy() {
        super.onDestroy();
        if (!importing) closePending();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        PerfSampler.loadUserMode(this);
        Page page = Page.create(this, "游戏内浮窗", "原初之流按钮 + 面板 · 只显示，不操作游戏");

        page.add(Ui.note(this, "info", Ui.Tone.PRIMARY,
                "游戏在前台时，在屏幕上沿显示一颗圆按钮，里面是原初之流的数字；点一下展开面板（当前值、下一点、回满时间、晶钥石、异辉晶钥石）。"
                        + "按钮只能沿上沿左右拖动，长按 0.6 秒钉住面板；战斗中面板自动收起、按钮变淡。"),
                Ui.row(0, 0, 0, 12));

        // ---------------- 开关与前提 ----------------
        page.add(Ui.section(this, "开关与状态", null));
        LinearLayout box = Ui.vbox(this);
        Ui.card(box, 20);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        segOn = new Segmented(this, new String[]{"关闭", "开启"}, null);
        segOn.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                HudControl.setEnabled(HudActivity.this, i == 1, true, new HudControl.Done() {
                    @Override public void done(boolean enabled) {
                        render();
                        if (enabled) HudControl.hintUsageAccessIfNeeded(HudActivity.this);
                    }
                });
            }
        });
        box.addView(segOn, Ui.row(0, 0, 0, 12));

        vPerm = Ui.text(this, "", 12, Theme.INK2);
        btPerm = new Btn(this, Btn.Kind.TONAL, "授权", null, true);
        btPerm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                HudControl.grantOverlay(HudActivity.this, new Runnable() {
                    @Override public void run() { render(); }
                });
            }
        });
        box.addView(req("显示在其他应用上层", vPerm, btPerm));

        vGame = Ui.text(this, "", 12, Theme.INK2);
        btGame = new Btn(this, Btn.Kind.TONAL, "开启使用情况访问", null, true);
        btGame.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { HudControl.openUsageAccess(HudActivity.this); }
        });
        box.addView(req("判断游戏在不在前台", vGame, btGame));

        vMon = Ui.text(this, "", 12, Theme.INK2);
        btMon = new Btn(this, Btn.Kind.PRIMARY, "开启屏幕识别", null, true);
        btMon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                HudControl.startMonitorFromOverlay(HudActivity.this);
                ui.postDelayed(new Runnable() { @Override public void run() { render(); } }, 1500);
            }
        });
        box.addView(req("屏幕识别（读数自动更新）", vMon, btMon));

        vDiag = Ui.text(this, "", 11.5f, Theme.INK3);
        vDiag.setLineSpacing(dp(2), 1f);
        box.addView(vDiag, Ui.row(0, 10, 0, 0));
        page.add(box, Ui.row(0, 0, 0, 14));

        // ---------------- 外观 ----------------
        page.add(Ui.section(this, "外观", "改动后立即生效"));
        LinearLayout look = Ui.vbox(this);
        Ui.card(look, 20);
        look.setPadding(dp(16), dp(14), dp(16), dp(14));

        look.addView(Ui.text(this, "大小（整体放大，位置范围会跟着重算）", 12, Theme.INK3), Ui.row(0, 0, 0, 6));
        Segmented scale = new Segmented(this, HudGeometry.SCALE_NAMES, new String[]{"×1.0", "×1.25", "×1.5"});
        scale.select(HudPrefs.scaleIdx(this));
        scale.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                HudPrefs.setScaleIdx(HudActivity.this, i);
                FloatHud.rebuild(HudActivity.this);
                FloatHud.preview(HudActivity.this, 6000);
            }
        });
        look.addView(scale, Ui.row(0, 0, 0, 12));

        look.addView(Ui.text(this, "面板自动收起", 12, Theme.INK3), Ui.row(0, 0, 0, 6));
        Segmented auto = new Segmented(this, HudPrefs.AUTO_NAMES, null);
        auto.select(HudPrefs.autoIdx(this));
        auto.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) { HudPrefs.setAutoIdx(HudActivity.this, i); }
        });
        look.addView(auto, Ui.row(0, 0, 0, 12));

        Btn preview = new Btn(this, Btn.Kind.TONAL, "预览 8 秒（盖在这个页面上，看大小和位置）", "tv", true);
        preview.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { preview(); }
        });
        look.addView(preview, Ui.row(0, 0, 0, 8));

        Btn reset = new Btn(this, Btn.Kind.GHOST, "恢复默认位置", "refresh", true);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                HudPrefs.resetPos(HudActivity.this);
                FloatHud.rebuild(HudActivity.this);
                toast("已恢复默认位置");
            }
        });
        look.addView(reset);
        page.add(look, Ui.row(0, 0, 0, 14));

        // ---------------- 地图包（小地图定位用） ----------------
        page.add(Ui.section(this, "地图包", "来自「普罗米利亚星图」项目"));
        LinearLayout mp = Ui.vbox(this);
        Ui.card(mp, 20);
        mp.setPadding(dp(16), dp(14), dp(16), dp(14));
        mp.addView(Ui.text(this, "小地图定位 / 迷雾 / 互动地图同步用的底图不随工具分发，要从你自己下载的「普罗米利亚星图」项目里导入。"
                + "点下面的按钮，在文件管理器里选它的压缩包（源码包或 PromiliaMap-Windows-x64-*.zip 构建包），或者解压后的文件夹；"
                + "工具会按数据集自动发现里面的全部底图和点位（正式服与先遣服各取最新一套），让你确认后再复制到工具的工作文件夹。"
                + "缺底图或坐标投影不支持时会明确提示。", 12, Theme.INK3), Ui.row(0, 0, 0, 8));
        mp.addView(Ui.text(this, "只读取各数据集的地图底图和点位（旧版 maps/cbt3-* 或新版 resources/app/maps/* 与 tc-*.js），exe 等无关文件不提取、不解压整包、不联网；"
                + "点位数据是 CC BY-NC 4.0（非商业），只存在这台手机上。", 11.5f, Theme.INK3), Ui.row(0, 0, 0, 10));
        vMap = Ui.text(this, "", 12, Theme.INK2);
        vMap.setLineSpacing(dp(2), 1f);
        mp.addView(vMap, Ui.row(0, 0, 0, 10));
        Btn mpZip = new Btn(this, Btn.Kind.TONAL, "从文件管理器选择星图压缩包", "folder", true);
        mpZip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickPack(false); }
        });
        mp.addView(mpZip, Ui.row(0, 0, 0, 8));
        Btn mpDir = new Btn(this, Btn.Kind.GHOST, "选择星图文件夹（已解压）", "folder", true);
        mpDir.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickPack(true); }
        });
        mp.addView(mpDir, Ui.row(0, 0, 0, 8));
        mp.addView(Ui.text(this, "也可以把压缩包放进这个目录，再点「扫描收件目录」（旧方式，检查和导入过程相同）：", 11.5f, Theme.INK3), Ui.row(0, 4, 0, 4));
        mp.addView(Ui.text(this, MapStore.inbox().getAbsolutePath(), 11.5f, Theme.INK2), Ui.row(0, 0, 0, 8));
        Btn mpScan = new Btn(this, Btn.Kind.GHOST, "扫描收件目录并导入", "folder", true);
        mpScan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { importMaps(); }
        });
        mp.addView(mpScan, Ui.row(0, 0, 0, 8));
        Btn mpSwitch = new Btn(this, Btn.Kind.GHOST, "切换当前地图", "map", true);
        mpSwitch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchMap(); }
        });
        mp.addView(mpSwitch, Ui.row(0, 0, 0, 8));
        btPerf = new Btn(this, Btn.Kind.GHOST, "", "refresh", true);
        btPerf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                PerfSampler.cycleUserMode(HudActivity.this);
                render();
                toast("识别频率：" + PerfGovernor.shared().modeName() + (PerfGovernor.shared().userMode() == PerfGovernor.SAVE ? "（间隔约放慢 60%）" : PerfGovernor.shared().userMode() == PerfGovernor.SMOOTH ? "（间隔约缩短 20%）" : ""));
            }
        });
        mp.addView(btPerf, Ui.row(0, 0, 0, 8));
        Btn mpDel = new Btn(this, Btn.Kind.GHOST, "删除已导入的地图", "trash", true);
        mpDel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                MapRuntime.get(HudActivity.this).deleteAll();
                toast("已删除导入的地图和迷雾存档");
                render();
            }
        });
        mp.addView(mpDel);
        page.add(mp, Ui.row(0, 0, 0, 14));

        buildFogSection(page);

        // ---------------- 游戏关闭时 ----------------
        page.add(Ui.section(this, "游戏关闭时", "屏幕监测还开着的话"));
        LinearLayout rem = Ui.vbox(this);
        Ui.card(rem, 20);
        rem.setPadding(dp(16), dp(14), dp(16), dp(14));
        rem.addView(Ui.text(this, "检测到游戏关闭后，浮窗立刻收起，并弹出提醒：是否关闭屏幕监测。"
                + "有 Shizuku / root 时直接查游戏进程，退出后十几秒内提醒；没有时只能按「游戏离开前台超过 5 分钟」判断。"
                + "游戏只是退到后台（切去别的应用）不会提醒。", 12, Theme.INK3), Ui.row(0, 0, 0, 10));
        Segmented remSeg = new Segmented(this, new String[]{"提醒", "不提醒"}, null);
        remSeg.select(ClosePrompt.enabled(this) ? 0 : 1);
        remSeg.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) { ClosePrompt.setEnabled(HudActivity.this, i == 0); }
        });
        rem.addView(remSeg, Ui.row(0, 0, 0, 10));
        Btn remTest = new Btn(this, Btn.Kind.TONAL, "预览提醒（按钮不会真的关闭监测）", "tv", true);
        remTest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!ClosePrompt.preview(HudActivity.this, true)) {
                    toast("先授权「显示在其他应用上层」");
                    HudControl.grantOverlay(HudActivity.this, null);
                }
            }
        });
        rem.addView(remTest);
        page.add(rem, Ui.row(0, 0, 0, 14));

        setContentView(page.root);
        render();
    }

    // ------------------------------------------------------------ 迷雾层（设置）

    private void buildFogSection(Page page) {
        final MapRuntime rt = MapRuntime.get(this);
        page.add(Ui.section(this, "迷雾层", "开不开、换日怎么办、要不要重置，都由你定"));
        LinearLayout fg = Ui.vbox(this);
        Ui.card(fg, 20);
        fg.setPadding(dp(16), dp(14), dp(16), dp(14));
        fg.addView(Ui.text(this, "迷雾是一层深色半透明的罩子，你在游戏里走过 / 飞过的地方（以角色为中心 100 米）会被擦开，"
                + "剩下的深色就是还没去过的地方。点浮窗里的小地图展开全屏，切到「本地底图」可以看整张图的迷雾进度。", 12, Theme.INK3), Ui.row(0, 0, 0, 10));

        fg.addView(Ui.text(this, "迷雾层", 12, Theme.INK3), Ui.row(0, 0, 0, 6));
        segFog = new Segmented(this, new String[]{"关闭", "开启"}, new String[]{"暂停记录并隐藏", "记录并显示"});
        segFog.select(rt.fogOn() ? 1 : 0);
        segFog.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                rt.setFogOn(i == 1);
                render();
            }
        });
        fg.addView(segFog, Ui.row(0, 0, 0, 4));
        fg.addView(Ui.text(this, "关闭只是不记录、不显示，已经擦开的部分还在存档里，再打开接着用。", 11.5f, Theme.INK3), Ui.row(0, 0, 0, 12));

        fg.addView(Ui.text(this, "换日时（每天凌晨 4 点算新的一天）", 12, Theme.INK3), Ui.row(0, 0, 0, 6));
        segRoll = new Segmented(this, DayRoll.NAMES, DayRoll.HINTS);
        segRoll.select(rt.rollPolicy());
        segRoll.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                rt.setRollPolicy(i);
                render();
            }
        });
        fg.addView(segRoll, Ui.row(0, 0, 0, 10));

        // 「问我」时新的一天到了：在这里也能回答
        rollAskBox = Ui.vbox(this);
        rollAskBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        rollAskBox.setBackground(Ui.round(Theme.SURFACE2, 14));
        vRollAsk = Ui.text(this, "新的一天了：迷雾先保留着。换成全新的一层，还是接着用现在这层？", 12.5f, Theme.WARN);
        rollAskBox.addView(vRollAsk, Ui.row(0, 0, 0, 8));
        LinearLayout ask = Ui.hbox(this);
        Btn askFresh = new Btn(this, Btn.Kind.PRIMARY, "换新", "refresh", true);
        askFresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rt.resolveRoll(true); toast("已换成全新的迷雾"); render(); }
        });
        Btn askKeep = new Btn(this, Btn.Kind.TONAL, "保留", "check", true);
        askKeep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rt.resolveRoll(false); toast("保留现在的迷雾"); render(); }
        });
        ask.addView(askFresh, Ui.weight(1));
        ask.addView(Ui.space(this, 8, 1));
        ask.addView(askKeep, Ui.weight(1));
        rollAskBox.addView(ask);
        fg.addView(rollAskBox, Ui.row(0, 0, 0, 10));

        vFog = Ui.text(this, "", 12, Theme.INK2);
        fg.addView(vFog, Ui.row(0, 0, 0, 10));

        Btn reset = new Btn(this, Btn.Kind.GHOST, "立即重置迷雾（换新）", "refresh", true);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!rt.hasMap()) { toast("还没有导入地图"); return; }
                new UiDialog.Builder(HudActivity.this).setTitle("换成全新的迷雾？")
                        .setMessage("当前地图（" + rt.mapTitle() + "）已经擦开的部分会全部盖回去，从现在起重新记。别的地图的迷雾不受影响。")
                        .setPositiveButton("换新", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) { rt.resetFog(); toast("已换成全新的迷雾"); render(); }
                        })
                        .setNegativeButton("取消", null).show();
            }
        });
        fg.addView(reset);
        page.add(fg, Ui.row(0, 0, 0, 14));
    }

    private void renderFog() {
        if (vFog == null) return;
        MapRuntime rt = MapRuntime.get(this);
        segFog.select(rt.fogOn() ? 1 : 0);
        segRoll.select(rt.rollPolicy());
        rollAskBox.setVisibility(rt.rollPending() ? View.VISIBLE : View.GONE);
        String ft = rt.fogText();
        vFog.setText(ft.isEmpty() ? "还没有导入地图，迷雾层要等地图导入后才有" : ft);
    }

    /** 一行前提：左边标题 + 状态文字，右边处理按钮（满足时按钮隐藏） */
    private View req(String title, TextView state, Btn action) {
        LinearLayout r = Ui.hbox(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(8), 0, dp(8));
        LinearLayout m = Ui.vbox(this);
        m.addView(Ui.bold(this, title, 14, Theme.INK));
        state.setTextSize(12);
        state.setLineSpacing(dp(2), 1f);
        m.addView(state, Ui.row(0, 2, 0, 0));
        r.addView(m, Ui.weight(1));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        bp.leftMargin = dp(8);
        r.addView(action, bp);
        return r;
    }

    private void ok(TextView t, String s) { t.setText(s); t.setTextColor(Theme.OK); }

    private void warn(TextView t, String s) { t.setText(s); t.setTextColor(Theme.WARN); }

    private void render() {
        segOn.select(HudPrefs.enabled(this) ? 1 : 0);

        boolean granted = OverlayPermission.granted(this);
        if (granted) ok(vPerm, "已授权"); else warn(vPerm, "未授权（有 Shizuku / root 时可一键授权，否则跳系统设置页）");
        btPerm.setVisibility(granted ? View.GONE : View.VISIBLE);

        boolean shell = GameWatch.shellReady();
        boolean usage = GameWatch.hasUsageAccess(this);
        if (shell) ok(vGame, "Shizuku / root 可用");
        else if (usage) ok(vGame, "「使用情况访问」已开启");
        else warn(vGame, "没有 Shizuku / root，也没开「使用情况访问」，浮窗不知道游戏什么时候在前台");
        btGame.setVisibility(shell || usage ? View.GONE : View.VISIBLE);

        boolean run = CaptureService.running(this);
        if (run) ok(vMon, "运行中 · 读数会自动更新");
        else warn(vMon, "未开启 · 读数只按恢复速度推算，可能和游戏里不一致");
        btMon.setVisibility(run ? View.GONE : View.VISIBLE);

        StringBuilder sb = new StringBuilder();
        sb.append("状态：").append(FloatHud.status());
        sb.append("\n浮窗服务：").append(HudService.running() ? "运行中" : "未运行");
        String err = FloatHud.lastError();
        if (err.length() > 0) sb.append("\n最近一次问题：").append(err);
        vDiag.setText(sb.toString());
        renderMap();
        renderFog();
    }

    private void renderMap() {
        if (vMap == null) return;
        if (importing) return;                      // 导入过程中这里显示进度，别被刷新盖掉
        if (btPerf != null) {
            PerfGovernor g = PerfGovernor.shared();
            String why = g.reason();
            btPerf.setLabel("识别频率：" + g.modeName() + "（点一下切换）" + (why.isEmpty() ? "" : " · 现在因" + why + "已放慢"));
        }
        MapRuntime rt = MapRuntime.get(this);
        java.util.List<MapPack.Meta> ms = rt.metas();
        if (ms.isEmpty()) {
            vMap.setText("还没有导入：把桌面工具 zip 放进收件目录后点「扫描并导入地图包」");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前地图：").append(rt.mapTitle()).append("（").append(rt.currentId()).append("）\n");
        sb.append("已导入 ").append(ms.size()).append(" 张：");
        for (int i = 0; i < ms.size(); i++) {
            MapPack.Meta m = ms.get(i);
            if (i > 0) sb.append("、");
            sb.append(m.id).append("(").append(m.side).append("²)");
        }
        int pts = 0;
        for (MapStore.Item it : MapStore.list(this)) if (new java.io.File(new java.io.File(it.plane.getParentFile(), "points"), it.meta.id + ".pts").isFile()) pts++;
        sb.append("\n点位文件：").append(pts).append(" / ").append(ms.size()).append(" 张地图（点位筛选在联网星图里）");
        sb.append("\n").append(rt.statusText());
        String bn = rt.bigNote();
        if (bn.length() > 0) sb.append("\n大地图校准：").append(bn);
        vMap.setText(sb.toString());
    }

    private void importMaps() {
        toast("开始扫描地图包……");
        new Thread(new Runnable() {
            @Override public void run() {
                final java.util.List<String> log = new java.util.ArrayList<>();
                int n;
                try { n = MapStore.importInbox(HudActivity.this, log); } catch (Throwable t) { n = 0; log.add(String.valueOf(t)); }
                com.azp.defog.RunLog.i("地图", "手动导入地图包：导入 " + n + " 张" + (log.isEmpty() ? "" : " ｜ " + log.get(0)));
                final int nn = n;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        MapRuntime.get(HudActivity.this).reload();
                        render();
                        StringBuilder sb = new StringBuilder();
                        if (nn > 0) {
                            sb.append("导入 ").append(nn).append(" 张地图");
                            for (String s : log) if (s.contains("²")) sb.append("\n").append(s);
                        } else {
                            sb.append("没有导入（看运行日志）");
                            for (String s : log) { if (sb.length() < 200) sb.append("\n").append(s); }
                        }
                        toast(sb.toString());
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------ 从文件管理器导入星图

    /** 打开系统文件管理器：选压缩包（tree=false）或文件夹（tree=true） */
    private void pickPack(boolean tree) {
        if (importing) { toast("正在导入，请稍等"); return; }
        try {
            Intent it;
            if (tree) {
                it = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            } else {
                it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                it.addCategory(Intent.CATEGORY_OPENABLE);
                it.setType("*/*");
                it.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
            }
            startActivityForResult(it, tree ? REQ_PACK_DIR : REQ_PACK_ZIP);
        } catch (Throwable t) {
            toast("打不开文件管理器：" + t.getMessage());
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PACK_ZIP && req != REQ_PACK_DIR) return;
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        scanPack(data.getData(), req == REQ_PACK_DIR);
    }

    private void closePending() {
        PackSource s = pendingSrc;
        pendingSrc = null; pendingScan = null;
        if (s != null) { try { s.close(); } catch (Throwable ignored) { } }
    }

    /** 后台：打开所选压缩包 / 文件夹 → 检查里面有没有需要的底图和点位 → 回到界面线程弹确认 / 报错 */
    private void scanPack(final Uri uri, final boolean tree) {
        closePending();
        importing = true;
        vMap.setText("正在识别所选的" + (tree ? "文件夹" : "压缩包") + "……");
        new Thread(new Runnable() {
            @Override public void run() {
                final java.util.List<String> notes = new java.util.ArrayList<>();
                PackSource src = null;
                PackScan.Result sc = null;
                String err = null;
                try {
                    src = PackPicker.open(HudActivity.this, uri, tree, notes);
                    sc = PackScan.scan(src);
                } catch (Throwable t) {
                    err = t.getMessage() != null ? t.getMessage() : t.toString();
                }
                final PackSource fs = src;
                final PackScan.Result fsc = sc;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        importing = false;
                        if (isFinishing()) { if (fs != null) { try { fs.close(); } catch (Throwable ignored) { } } return; }
                        showScan(fs, fsc, ferr, notes, tree);
                    }
                });
            }
        }).start();
    }

    private void showScan(final PackSource src, final PackScan.Result sc, String err, java.util.List<String> notes, final boolean tree) {
        renderMap();
        final DialogInterface.OnClickListener again = new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int w) { pickPack(tree); }
        };
        if (err != null || sc == null) {
            if (src != null) { try { src.close(); } catch (Throwable ignored) { } }
            com.azp.defog.RunLog.i("地图", "选择星图失败：" + err);
            new UiDialog.Builder(this).setTitle("读不了所选内容").setMessage(err == null ? "没有结果" : err)
                    .setPositiveButton("重新选择", again).setNegativeButton("取消", null).show();
            return;
        }
        if (!sc.ok()) {
            try { src.close(); } catch (Throwable ignored) { }
            com.azp.defog.RunLog.i("地图", "星图检查没通过：" + sc.summary().replace('\n', ' '));
            new UiDialog.Builder(this).setTitle("没有找到需要的底图")
                    .setMessage(sc.summary() + "\n\n请重新选择完整的「普罗米利亚星图」项目压缩包或文件夹。")
                    .setPositiveButton("重新选择", again).setNegativeButton("取消", null).show();
            return;
        }
        pendingSrc = src; pendingScan = sc; pendingTree = tree;
        StringBuilder sb = new StringBuilder(sc.summary());
        for (String n : notes) sb.append("\n· ").append(n);
        sb.append("\n\n确认后只把需要的部分转换复制到工具的工作文件夹（几十 MB，不复制整个压缩包），会替换已导入的旧地图；迷雾存档保留。");
        new UiDialog.Builder(this).setTitle("确认导入这份星图？").setMessage(sb.toString())
                .setCancelable(false)
                .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { doImport(); }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { closePending(); }
                }).show();
    }

    private void doImport() {
        final PackSource src = pendingSrc;
        final PackScan.Result sc = pendingScan;
        final boolean tree = pendingTree;
        pendingSrc = null; pendingScan = null;
        if (src == null || sc == null) return;
        importing = true;
        vMap.setText("开始导入……");
        new Thread(new Runnable() {
            @Override public void run() {
                MapStore.Outcome o;
                try {
                    o = MapStore.importPack(HudActivity.this, src, sc, new MapStore.Progress() {
                        @Override public void on(final String text) {
                            runOnUiThread(new Runnable() { @Override public void run() { if (importing && vMap != null) vMap.setText(text); } });
                        }
                    });
                } catch (Throwable t) {
                    o = new MapStore.Outcome();
                    o.error = "导入出错：" + t;
                }
                try { src.close(); } catch (Throwable ignored) { }
                final MapStore.Outcome fo = o;
                com.azp.defog.RunLog.i("地图", "从文件管理器导入星图：" + (fo.ok() ? fo.maps + " 张地图、" + fo.points + " 个点位" : "失败 " + fo.error));
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        importing = false;
                        if (fo.ok()) MapRuntime.get(HudActivity.this).reload();
                        if (isFinishing()) return;
                        render();
                        if (fo.ok()) {
                            StringBuilder sb = new StringBuilder("已导入 ").append(fo.maps).append(" 张地图");
                            if (fo.pointFiles > 0) sb.append("、").append(fo.points).append(" 个点位");
                            for (String l : fo.lines) sb.append("\n").append(l);
                            sb.append("\n\n底图和点位保存在工具的工作文件夹里（来源与许可见同目录的「来源与许可.txt」）。");
                            new UiDialog.Builder(HudActivity.this).setTitle("导入完成").setMessage(sb.toString())
                                    .setPositiveButton("好", null).show();
                        } else {
                            new UiDialog.Builder(HudActivity.this).setTitle("导入失败").setMessage(fo.error + "\n\n原来导入的地图没有被改动。")
                                    .setPositiveButton("重新选择", new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface d, int w) { pickPack(tree); }
                                    }).setNegativeButton("取消", null).show();
                        }
                    }
                });
            }
        }).start();
    }

    private void switchMap() {
        MapRuntime rt = MapRuntime.get(this);
        java.util.List<MapPack.Meta> ms = rt.metas();
        if (ms.size() < 2) { toast("只有一张地图可用"); return; }
        String cur = rt.currentId();
        int idx = 0;
        for (int i = 0; i < ms.size(); i++) if (ms.get(i).id.equals(cur)) idx = i;
        String next = ms.get((idx + 1) % ms.size()).id;
        boolean ok = rt.switchMap(next);
        toast(ok ? ("当前地图：" + next) : "切换失败");
        render();
    }

    private void preview() {
        if (!OverlayPermission.granted(this)) {
            toast("先授权「显示在其他应用上层」");
            HudControl.grantOverlay(this, null);
            return;
        }
        FloatHud.preview(this, 8000);
        toast("预览 8 秒：浮窗会盖在这个页面上");
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        HudService.sync(this);
        render();
        // Shizuku / root 的状态要在后台线程查（root 检测会执行 su），查完再刷新
        new Thread(new Runnable() {
            @Override public void run() {
                Shell.detect();
                runOnUiThread(new Runnable() {
                    @Override public void run() { if (!isFinishing()) render(); }
                });
            }
        }).start();
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 2000);
    }

    @Override protected void onPause() {
        resumed = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }
}
