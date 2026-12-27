package com.azp.defog.stamina;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.azp.defog.BaseActivity;
import com.azp.defog.Shell;
import com.azp.defog.overlay.FloatHud;
import com.azp.defog.overlay.HudActivity;
import com.azp.defog.overlay.HudControl;
import com.azp.defog.ui.Btn;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Segmented;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.SceneBank;
import com.azp.defog.vision.SceneGrid;
import com.azp.defog.vision.SceneTask;

import java.io.File;

import static com.azp.defog.ui.Theme.dp;

/** 体力助手：读数 + 恢复倒计时 + 自动监测（Shizuku 截图为默认，系统投屏备选）。 */
public class StaminaActivity extends BaseActivity {

    private static final int REQ_MP = 4101;

    /** 从游戏里的浮窗按钮来：直接走「开始监测」的授权流程，成功后自己关掉，用户回到游戏 */
    public static final String EXTRA_START_MONITOR = "start_monitor";

    /** 当前状态的副本（每秒从 StaminaTracker 取一次）。读写都走 tracker，页面不自己存一份 */
    private StaminaState[] st;

    private final TextView[] vValue = new TextView[Stamina.COUNT];
    private final TextView[] vSub = new TextView[Stamina.COUNT];
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable tick;
    private Page page;
    private TextView vMonitorState, vLastOcr, vHudLine, vLastStrip, vLog, vScene;
    private Btn btnToggle;
    private LinearLayout adv;                  // 「高级与诊断」折叠区
    private ImageView vPreview, vFull;
    private Segmented segRoute;
    private int tickN = 0;
    private boolean fromHud;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        st = tracker().snapshot();

        page = Page.create(this, "体力助手", "本地读数 · 本地计算 · 不联网");

        page.add(Ui.note(this, "info", Ui.Tone.PRIMARY,
                "读数只存在本机；恢复按每 6 分钟 1 点计算，超上限时暂停恢复。"),
                Ui.row(0, 0, 0, 12));

        page.add(Ui.section(this, "当前状态", null));

        LinearLayout box = Ui.vbox(this);
        Ui.card(box, 20);
        box.setPadding(dp(4), dp(6), dp(4), dp(6));
        for (int i = 0; i < Stamina.COUNT; i++) {
            box.addView(row(i, i));
            if (i < Stamina.COUNT - 1) {
                View line = new View(this);
                line.setBackgroundColor(Theme.STROKE);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
                lp.leftMargin = dp(16); lp.rightMargin = dp(16);
                box.addView(line, lp);
            }
        }
        page.add(box, Ui.row(0, 0, 0, 14));

        // ---------------- 自动监测 ----------------
        page.add(Ui.section(this, "自动监测", "在游戏里读数"));

        LinearLayout mon = Ui.vbox(this);
        Ui.card(mon, 20);
        mon.setPadding(dp(16), dp(14), dp(16), dp(14));

        vMonitorState = Ui.bold(this, "", 14, Theme.INK);
        mon.addView(vMonitorState, Ui.row(0, 0, 0, 4));

        vLastOcr = Ui.text(this, "", 12, Theme.INK3);
        mon.addView(vLastOcr, Ui.row(0, 0, 0, 12));

        btnToggle = new Btn(this, Btn.Kind.PRIMARY, "开始监测", "power", true);
        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { fromHud = false; toggleMonitor(); }
        });
        mon.addView(btnToggle, Ui.row(0, 0, 0, 10));

        // 浮窗的开关在主界面；这里只留一行状态，点一下进浮窗设置
        vHudLine = Ui.text(this, "", 12, Theme.PRIMARY_D);
        vHudLine.setLineSpacing(dp(2), 1f);
        vHudLine.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(StaminaActivity.this, HudActivity.class)); }
        });
        mon.addView(vHudLine);

        page.add(mon, Ui.row(0, 0, 0, 14));

        // ---------------- 操作 ----------------
        page.add(Ui.section(this, "操作", null));

        Btn edit = new Btn(this, Btn.Kind.TONAL, "手动录入读数", "edit", true);
        edit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickKind(); }
        });
        page.add(edit, Ui.row(0, 0, 0, 10));

        Btn clear = new Btn(this, Btn.Kind.GHOST, "清空本地读数", "trash", false);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClear(); }
        });
        page.add(clear);

        // ---------------- 高级与诊断（默认折叠：平时用不到，排查问题时再点开）----------------
        final LinearLayout advHead = Ui.section(this, "高级与诊断", null);
        final TextView advArrow = Ui.text(this, "展开", 12, Theme.INK3);
        advHead.addView(advArrow);
        Ui.ripple(advHead, 10);
        page.add(advHead);

        adv = Ui.vbox(this);
        adv.setVisibility(View.GONE);
        advHead.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean open = adv.getVisibility() != View.VISIBLE;
                adv.setVisibility(open ? View.VISIBLE : View.GONE);
                advArrow.setText(open ? "收起" : "展开");
                if (open) renderMonitor();
            }
        });

        // 取帧路线
        LinearLayout route = Ui.vbox(this);
        Ui.card(route, 20);
        route.setPadding(dp(16), dp(14), dp(16), dp(14));
        route.addView(Ui.bold(this, "取帧路线", 14, Theme.INK), Ui.row(0, 0, 0, 6));
        TextView routeHint = Ui.text(this,
                "自动（推荐）：有 Shizuku / root 就用 Shizuku 截图，否则用系统投屏\n" +
                "Shizuku 截图：没有授权弹窗，不受「单个应用 / 整个屏幕」影响，横竖屏都对\n" +
                "系统投屏：没有 Shizuku 时用，每次启动要确认一次；弹窗里请选「整个屏幕」",
                12, Theme.INK3);
        routeHint.setLineSpacing(dp(3), 1f);
        route.addView(routeHint, Ui.row(0, 0, 0, 12));
        segRoute = new Segmented(this, new String[]{"自动", "Shizuku 截图", "系统投屏"}, null);
        segRoute.select(routeIndex());
        segRoute.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) { setRoute(i == 1 ? "sc" : i == 2 ? "mp" : "auto"); }
        });
        route.addView(segRoute);
        adv.addView(route, Ui.row(0, 0, 0, 12));

        // 取帧诊断
        LinearLayout diag = Ui.vbox(this);
        Ui.card(diag, 20);
        diag.setPadding(dp(16), dp(14), dp(16), dp(14));
        diag.addView(Ui.bold(this, "取帧诊断", 14, Theme.INK), Ui.row(0, 0, 0, 10));

        Btn test = new Btn(this, Btn.Kind.TONAL, "试截一张（6 秒后，请切到游戏）", "tv", true);
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { testShot(); }
        });
        diag.addView(test, Ui.row(0, 0, 0, 8));

        Btn copyLog = new Btn(this, Btn.Kind.GHOST, "复制取帧记录", "copy", true);
        copyLog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { copyLog(); }
        });
        diag.addView(copyLog, Ui.row(0, 0, 0, 10));

        vLastStrip = Ui.text(this, "", 12, Theme.INK3);
        vLastStrip.setLineSpacing(dp(3), 1f);
        diag.addView(vLastStrip);

        vPreview = new ImageView(this);
        vPreview.setScaleType(ImageView.ScaleType.FIT_START);
        vPreview.setAdjustViewBounds(true);
        diag.addView(vPreview, Ui.row(0, 8, 0, 0));

        vFull = new ImageView(this);
        vFull.setScaleType(ImageView.ScaleType.FIT_START);
        vFull.setAdjustViewBounds(true);
        diag.addView(vFull, Ui.row(0, 8, 0, 0));

        vLog = Ui.text(this, "", 11.5f, Theme.INK3);
        vLog.setLineSpacing(dp(2), 1f);
        diag.addView(vLog, Ui.row(0, 10, 0, 0));
        adv.addView(diag, Ui.row(0, 0, 0, 12));

        // 界面识别
        LinearLayout sc = Ui.vbox(this);
        Ui.card(sc, 20);
        sc.setPadding(dp(16), dp(14), dp(16), dp(14));
        sc.addView(Ui.bold(this, "界面识别", 14, Theme.INK), Ui.row(0, 0, 0, 6));

        TextView sceneHint = Ui.text(this,
                "认出「委托主界面 / 编队 / 结算」等界面，自动切换识别频率：委托、编队、结算时高频（约 1 秒一次），" +
                "战斗中和读数稳定后低频（8～10 秒一次）。\n" +
                "已内置一套样本（按 1612×720 的屏幕录的）。屏幕比例不同、或者认不准时：在游戏里切到对应界面，点下面的按钮，" +
                "6 秒后自动录一张，每个界面录 2～3 张最好（编队界面换队伍后各录一张）。\n" +
                "战斗界面没有内置样本：不录也行，编队之后原初之流条消失会自动当作战斗。",
                12, Theme.INK3);
        sceneHint.setLineSpacing(dp(3), 1f);
        sc.addView(sceneHint, Ui.row(0, 0, 0, 10));

        vScene = Ui.text(this, "", 12, Theme.INK2);
        vScene.setLineSpacing(dp(3), 1f);
        sc.addView(vScene, Ui.row(0, 0, 0, 10));

        Btn rec = new Btn(this, Btn.Kind.TONAL, "录制界面（6 秒后，请切到游戏）", "tv", true);
        rec.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickScene(); }
        });
        sc.addView(rec, Ui.row(0, 0, 0, 8));

        Btn recClear = new Btn(this, Btn.Kind.GHOST, "清除我录的界面（退回内置）", "trash", true);
        recClear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClearScenes(); }
        });
        sc.addView(recClear);
        adv.addView(sc);

        page.add(adv, Ui.row(0, 0, 0, 14));

        setContentView(page.root);     // 缺这一行 = 黑屏
        render();
        renderMonitor();

        if (getIntent() != null) {
            // 从通知点进来：可能要求先切换路线（Shizuku 截图失败时），再请求投屏授权
            String sr = getIntent().getStringExtra(CaptureService.EXTRA_SET_ROUTE);
            if (sr != null) setRoute(sr);
            if (getIntent().getBooleanExtra(CaptureService.EXTRA_AUTO_MP, false)) {
                ui.post(new Runnable() {
                    @Override public void run() { requestMp(); }
                });
            }
            // 从游戏里的浮窗按钮来：直接开始监测的流程（浮窗能显示 = 浮窗已开，不用再问）
            if (getIntent().getBooleanExtra(EXTRA_START_MONITOR, false)) {
                fromHud = true;
                ui.post(new Runnable() {
                    @Override public void run() { beginStart(); }
                });
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        renderMonitor();
        // Shizuku / root 的状态要在后台线程查（root 检测会执行 su），查完再刷新界面
        new Thread(new Runnable() {
            @Override public void run() {
                Shell.detect();
                runOnUiThread(new Runnable() {
                    @Override public void run() { if (!isFinishing()) renderMonitor(); }
                });
            }
        }).start();
    }

    private View row(final int idx, final int kind) {
        LinearLayout r = Ui.hbox(this);
        r.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout left = Ui.vbox(this);
        left.addView(Ui.bold(this, Stamina.NAMES[kind], 15, Theme.INK), Ui.weight(1));
        TextView sub = Ui.text(this, "", 12, Theme.INK3);
        sub.setLineSpacing(dp(2), 1f);
        left.addView(sub);
        vSub[idx] = sub;
        r.addView(left, Ui.weight(1));

        TextView value = Ui.bold(this, "--", 20, Theme.INK);
        vValue[idx] = value;
        r.addView(value);
        return r;
    }

    private void render() {
        long now = System.currentTimeMillis();
        for (int i = 0; i < Stamina.COUNT; i++) {
            StaminaState s = st[i];
            int cap = s.cap();
            if (!s.hasValue()) {
                vValue[i].setText("--/" + cap);
                vSub[i].setText("还没有读数，点下面的「手动录入读数」");
                continue;
            }
            int cur = StaminaMath.estimate(s, now);
            vValue[i].setText(cur + "/" + cap);
            vSub[i].setText(subText(s, now, cur, cap));
        }
        schedule();
    }

    private String subText(StaminaState s, long now, int cur, int cap) {
        StringBuilder sb = new StringBuilder();
        if (cur > cap) {
            sb.append("超出上限，使用后才会恢复");
        } else if (cur == cap) {
            sb.append("已满");
        } else if (!Stamina.hasRecovery(s.kind)) {
            sb.append(s.kind == Stamina.KEY ? "周一 04:00 恢复 5 个" : "周一 04:00 回满");
        } else {
            // 没亲眼看到过 +1，只知道读数的时刻：恢复点最晚在 6 分钟之内，显示成「最晚」，别装精确
            String lt = s.phase ? "" : "最晚 ";
            sb.append("下一点 ").append(lt).append(StaminaMath.mmss(StaminaMath.nextPointIn(s, now)))
              .append("　回满 ").append(lt).append(StaminaMath.hhmm(StaminaMath.fullIn(s, now)));
            if (!s.phase) sb.append("\n监测中看到下一次 +1 后会自动校准");
        }
        if (!s.trusted) sb.append("　（读数待确认）");
        return sb.toString();
    }

    private void schedule() {
        if (tick != null) ui.removeCallbacks(tick);
        tick = new Runnable() {
            @Override public void run() {
                st = tracker().snapshot();                          // 服务识别到的读数直接反映到页面上
                if (++tickN % 3 == 0) renderMonitor();
                render();
            }
        };
        ui.postDelayed(tick, 1000);
    }

    @Override protected void onDestroy() {
        if (tick != null) ui.removeCallbacks(tick);
        super.onDestroy();
    }

    // ---------------- 监测 ----------------

    private StaminaTracker tracker() {
        return StaminaStore.tracker(this);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(CaptureService.PREF, Context.MODE_PRIVATE);
    }

    /** 用户的选择：auto / sc / mp（没选过 = auto） */
    private String routeChoice() {
        String r = prefs().getString(CaptureService.KEY_ROUTE_USER, "auto");
        return "sc".equals(r) || "mp".equals(r) ? r : "auto";
    }

    private int routeIndex() {
        String r = routeChoice();
        return "sc".equals(r) ? 1 : "mp".equals(r) ? 2 : 0;
    }

    /** 实际使用的路线：自动 = 有 Shizuku / root 用 sc，否则用 mp */
    private String effectiveRoute() {
        String r = routeChoice();
        if (!"auto".equals(r)) return r;
        return ShellFrameSource.ready() ? "sc" : "mp";
    }

    private static String routeName(String r) {
        return "mp".equals(r) ? "系统投屏" : "Shizuku 截图";
    }

    private void setRoute(String r) {
        prefs().edit().putString(CaptureService.KEY_ROUTE_USER, r).apply();
        if (segRoute != null) segRoute.select(routeIndex());
        toast("auto".equals(r) ? "已切换：自动选择" : "已切换：" + routeName(r));
        if (vMonitorState != null) renderMonitor();
    }

    private void toggleMonitor() {
        boolean run = CaptureService.running(this);
        FrameDebug.info(this, "操作", (run ? "停止" : "开始") + " 点击，选择=" + routeChoice());
        if (run) {
            CaptureService.stop(this);
            toast("已停止监测");
            renderMonitor();
            return;
        }
        // 浮窗还没开、也没问过：先问一次要不要同时开（选了就只打开开关，权限等监测启动之后再要，别让两个系统页面抢）
        HudControl.askOnMonitorStart(this, new Runnable() {
            @Override public void run() { beginStart(); }
        });
    }

    private void beginStart() {
        CaptureService.stop(this);       // 清掉可能残留的会话，保证能重新授权
        // 先在后台确认 Shizuku / root 的状态，再决定走哪条路线（root 检测会执行 su，不能在主线程做）
        new Thread(new Runnable() {
            @Override public void run() {
                Shell.detect();
                runOnUiThread(new Runnable() {
                    @Override public void run() { if (!isFinishing()) startMonitor(); }
                });
            }
        }).start();
    }

    /**
     * 监测已经启动：刷新界面；浮窗开着却没有权限就趁现在要（有 Shizuku / root 时静默授权，不弹任何东西）。
     * 从游戏里的浮窗按钮来的，没有别的事要做了就关掉自己，用户回到游戏。
     */
    private void onMonitorStarted() {
        renderMonitor();
        boolean waiting = HudControl.afterMonitorStarted(this);
        if (fromHud && !waiting) finish();
    }

    private void startMonitor() {
        String r = effectiveRoute();
        FrameDebug.info(this, "操作", "启动路线=" + routeName(r)
                + "（Shell=" + Shell.mode + "：" + Shell.detail + "）");
        if ("sc".equals(r)) {
            if (!ShellFrameSource.ready()) {
                askShizuku();
                return;
            }
            CaptureService.startSc(this);
            toast("已开始监测（Shizuku 截图）");
            onMonitorStarted();
            return;
        }
        // 系统投屏：判断游戏在不在前台，要靠 Shizuku / root，或者「使用情况访问」
        if (!ShellFrameSource.ready() && !GameWatch.hasUsageAccess(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("需要「使用情况访问」")
                    .setMessage("用来判断游戏是否在前台，只在本机读取，不上传。\n（有 Shizuku 时不需要这一项。）")
                    .setPositiveButton("去开启", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            try {
                                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                            } catch (Throwable t) { toast("打不开设置页，请手动到系统设置里开启"); }
                        }
                    })
                    .setNegativeButton("取消", null).show();
            return;
        }
        requestMp();
    }

    private void askShizuku() {
        new AlertDialog.Builder(this)
                .setTitle("Shizuku 暂时不可用")
                .setMessage(Shell.detail
                        + "\n\n点「去授权」：Shizuku 在运行就会弹出授权框，没运行请先启动它。"
                        + "\n也可以改用系统投屏。")
                .setPositiveButton("去授权", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { requestShizuku(); }
                })
                .setNeutralButton("改用系统投屏", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        setRoute("mp");
                        startMonitor();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestMp() {
        try {
            FrameDebug.info(this, "mp", "弹出屏幕捕获授权框");

            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            Intent it;
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                // Android 14+ 默认会问"单个应用 / 整个屏幕"，强制成整个屏幕
                try {
                    Class<?> cfg = Class.forName("android.media.projection.MediaProjectionConfig");
                    Object conf = cfg.getMethod("createConfigForDefaultDisplay").invoke(null);
                    it = (Intent) MediaProjectionManager.class
                            .getMethod("createScreenCaptureIntent", cfg)
                            .invoke(mpm, conf);
                    FrameDebug.info(this, "mp", "已请求「整个屏幕」共享（Android 14+）");
                } catch (Throwable t) {
                    // 1.3G 这里是静默退回；现在记下原因，授权时用户就知道要自己选「整个屏幕」
                    FrameDebug.fail(this, "mp", "强制「整个屏幕」失败，退回普通授权框（请自己选整个屏幕）：" + t);
                    it = mpm.createScreenCaptureIntent();
                }
            } else {
                it = mpm.createScreenCaptureIntent();
            }
            startActivityForResult(it, REQ_MP);
        } catch (Throwable t) {
            toast("打不开投屏授权：" + t);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_MP) {
            if (res == RESULT_OK && data != null) {
                CaptureService.stop(this);      // 从通知进来时可能还有 Shizuku 路线的旧服务在跑
                CaptureService.startMp(this, res, data);
                toast("已开始监测（系统投屏）");
                onMonitorStarted();
            } else {
                fromHud = false;               // 用户取消了：别再自动关页面
                toast("已取消屏幕捕获授权");
                renderMonitor();
            }
        }
    }

    private void renderMonitor() {
        if (vMonitorState == null) return;
        boolean run = CaptureService.running(this);
        String eff = effectiveRoute();
        String started = CaptureService.lastRoute(this);
        vMonitorState.setText(run
                ? ("监测中 · " + routeName(started != null ? started : eff))
                : ("未启动 · 将使用 " + routeName(eff) + ("auto".equals(routeChoice()) ? "（自动）" : "")));
        vMonitorState.setTextColor(run ? Theme.OK : Theme.INK);
        btnToggle.setLabel(run ? "停止监测" : "开始监测");

        String ocr = CaptureService.lastOcr(this);
        vLastOcr.setText(run
                ? ("最近识别：" + (ocr == null ? "还没有（游戏在前台时会自动读取）" : ocr))
                : "开始后，游戏在前台时自动读取右上角的数字；读数只存在本机");
        vHudLine.setText("游戏内浮窗：" + HudControl.summary(this) + "　（点这里设置）");

        // 下面是诊断信息，折叠时不用算（也不解码图片）
        if (adv == null || adv.getVisibility() != View.VISIBLE) return;

        boolean shell = ShellFrameSource.ready();
        String last = CaptureService.lastStrip(this);
        String full = CaptureService.lastFull(this);
        StringBuilder sb = new StringBuilder();
        sb.append("Shizuku / root：").append(shell ? "可用（" + Shell.mode + "）" : "不可用（" + Shell.detail + "）");
        sb.append("\n使用情况访问：").append(GameWatch.hasUsageAccess(this)
                ? "已开启" : (shell ? "未开启（有 Shizuku 时不需要）" : "未开启（系统投屏需要）"));
        if (last != null) {
            File f = new File(last);
            sb.append("\n最近条带：").append(f.getName())
              .append("（").append(f.isFile() ? (f.length() / 1024) + " KB" : "已删除").append("）");
        } else {
            sb.append("\n最近条带：暂无（游戏在前台时会自动抓取）");
        }
        sb.append("\n最近识别：").append(ocr == null ? "还没有（抓到条带就会自动认）" : ocr);
        sb.append("\n识别开销：").append(VisionRuntime.hub(this).stats());
        String pub = CaptureService.lastPublic(this);
        sb.append("\n可见副本：").append(pub != null ? "反虚化备份/帧/" + new File(pub).getName() : "暂无");
        if (last != null || full != null) {
            sb.append("\n下面的图：上 = 右上角条带，下 = 整屏缩略图（用来确认抓到的是不是游戏画面）");
        }
        vLastStrip.setText(sb.toString());

        renderScene();

        setPreview(vPreview, last);
        setPreview(vFull, full);
        vLog.setText("最近取帧记录（完整版请点「复制取帧记录」）：\n" + FrameDebug.read(this));
    }

    /** 只在文件变了才重新解码，界面每 3 秒刷新也不费劲 */
    private void setPreview(ImageView v, String path) {
        if (path != null) {
            File f = new File(path);
            if (f.isFile() && f.length() > 0) {
                String key = path + "|" + f.lastModified() + "|" + f.length();
                if (key.equals(v.getTag())) { v.setVisibility(View.VISIBLE); return; }
                try {
                    android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(path);
                    if (bm != null) {
                        v.setImageBitmap(bm);
                        v.setTag(key);
                        v.setVisibility(View.VISIBLE);
                        return;
                    }
                } catch (Throwable ignored) { }
            }
        }
        v.setTag(null);
        v.setVisibility(View.GONE);
    }

    private void copyLog() {
        String all = FrameDebug.readAll(this);
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("取帧记录", all.length() > 0 ? all : "（空）"));
        toast("已复制取帧记录（" + (all.length() == 0 ? 0 : all.split("\n").length) + " 行）");
    }

    /**
     * 6 秒后用 Shizuku 截一张，不依赖监测服务：先点它，再切到游戏。
     * 结果（整屏尺寸、耗时、前台应用、是否全黑）写进取帧记录，并生成整屏缩略图。
     */
    private void testShot() {
        final Context app = getApplicationContext();
        FrameDebug.info(app, "试截", "6 秒后试截一张，请切到游戏界面");
        toast("6 秒后截图，请现在切到游戏");
        new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(6000); } catch (InterruptedException ignored) { }
                try {
                    Shell.detect();
                    if (!ShellFrameSource.ready()) {
                        FrameDebug.fail(app, "试截", "Shizuku / root 不可用：" + Shell.detail);
                    } else {
                        String fg = GameWatch.refresh(app, true);
                        ShellFrameSource.Shot s = ShellFrameSource.capture();
                        if (s.bmp == null) {
                            FrameDebug.fail(app, "试截", s.error + "；前台=" + (fg == null ? "未知" : fg));
                        } else {
                            boolean black = FrameStore.looksBlack(s.bmp);
                            FrameStore.saveThumb(app, s.bmp, true);
                            android.graphics.Bitmap strip = FrameStore.cropStrip(s.bmp);
                            FrameStore.saveStrip(app, strip, "试截");
                            strip.recycle();
                            // 试截也走识别：认出的读数和自动监测一样进入状态、显示在「最近识别」里
                            if (!black) {
                                try {
                                    Frame fr = VisionRuntime.fromBitmap(s.bmp, new Roi[]{StaminaTask.STRIP});
                                    Outcome o = new StaminaTask(StaminaStore.tracker(app)).run(fr, System.currentTimeMillis());
                                    CaptureService.rememberOcr(app, o.text);
                                    FrameDebug.info(app, "试截", o.text);
                                } catch (Throwable t) {
                                    FrameDebug.fail(app, "试截", "识别异常：" + t);
                                }
                            }
                            s.bmp.recycle();
                            FrameDebug.info(app, "试截", "成功 " + s.w + "x" + s.h + " " + s.ms + "ms；前台="
                                    + (fg == null ? "未知" : fg) + "（来源 " + GameWatch.cachedSource() + "）"
                                    + (GameWatch.isGame(fg) ? " ← 游戏" : " ← 不是游戏")
                                    + (black ? "；整屏接近全黑" : ""));
                        }
                    }
                } catch (Throwable t) {
                    FrameDebug.fail(app, "试截", t.toString());
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() { if (!isFinishing()) renderMonitor(); }
                });
            }
        }).start();
    }

    // ---------------- 界面识别：状态 / 录制 ----------------

    /** 当前屏幕（横屏方向）的宽高比 × 1000：界面特征按屏幕比例分开存，比例不同的样本不会混用 */
    private int screenAspect() {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        return SceneGrid.aspect(Math.max(dm.widthPixels, dm.heightPixels), Math.min(dm.widthPixels, dm.heightPixels));
    }

    private void renderScene() {
        if (vScene == null) return;
        SceneBank bank = SceneStore.bank(this);
        StringBuilder sb = new StringBuilder();
        sb.append(VisionRuntime.flow().describe(System.currentTimeMillis()));
        String last = CaptureService.lastTask(this, SceneTask.ID);
        sb.append("\n最近一次认界面：").append(last == null ? "还没有（开始监测、游戏在前台后会自动认）" : last);
        sb.append("\n界面库（屏幕比例 ").append(String.format("%.2f", screenAspect() / 1000.0)).append("）：")
          .append(bank.summary(screenAspect()));
        vScene.setText(sb.toString());
    }

    private void pickScene() {
        final String[][] sc = SceneStore.SCENES;
        final SceneBank bank = SceneStore.bank(this);
        String[] items = new String[sc.length];
        for (int i = 0; i < sc.length; i++) {
            String tip = "-".equals(sc[i][2]) ? "（容易认错的画面）" : "";
            items[i] = sc[i][1] + tip + "  · 我录的 " + bank.mineCount(sc[i][0]) + " 张";
        }
        new AlertDialog.Builder(this)
                .setTitle("现在游戏里是哪个界面？")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { recordScene(sc[which][0]); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 6 秒后截一张，缩成整屏缩略图录进界面库（和试截一样，要先切到游戏） */
    private void recordScene(final String id) {
        final Context app = getApplicationContext();
        final String name = SceneStore.bank(app).nameOf(id);
        FrameDebug.info(app, "录制", "6 秒后录制「" + name + "」，请切到游戏里对应的界面");
        toast("6 秒后录制「" + name + "」，请现在切到游戏");
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    Thread.sleep(6000);
                } catch (InterruptedException ignored) { }
                try {
                    Shell.detect();
                    if (!ShellFrameSource.ready()) {
                        msg = "Shizuku / root 不可用，没有录成";
                        FrameDebug.fail(app, "录制", msg + "：" + Shell.detail);
                    } else {
                        String fg = GameWatch.refresh(app, true);
                        if (fg != null && !GameWatch.isGame(fg)) {
                            msg = "录制时前台不是游戏（" + fg + "），没有录入";
                            FrameDebug.fail(app, "录制", msg);
                        } else {
                            // 浮窗会被截进样本：先让它让开一会儿
                            FloatHud.suspend(app, 3000);
                            try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                            ShellFrameSource.Shot s = ShellFrameSource.capture();
                            if (s.bmp == null) {
                                msg = "截图失败，没有录成";
                                FrameDebug.fail(app, "录制", msg + "：" + s.error);
                            } else {
                                try {
                                    Frame fr = VisionRuntime.fromBitmap(s.bmp, new Roi[0], SceneGrid.SAMPLE_W);
                                    if (fr.fullBlack) {
                                        msg = "整屏接近全黑，没有录入";
                                        FrameDebug.fail(app, "录制", msg);
                                    } else {
                                        msg = SceneStore.record(app, id, fr.small);
                                        FrameDebug.info(app, "录制", msg + "（" + s.w + "x" + s.h + "，比例 "
                                                + String.format("%.2f", SceneGrid.aspect(s.w, s.h) / 1000.0) + "）");
                                    }
                                } finally {
                                    s.bmp.recycle();
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    msg = "录制失败：" + t;
                    FrameDebug.fail(app, "录制", msg);
                }
                final String shown = msg;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        toast(shown);
                        renderMonitor();
                    }
                });
            }
        }).start();
    }

    private void confirmClearScenes() {
        new AlertDialog.Builder(this)
                .setTitle("清除我录的界面")
                .setMessage("会删除你在手机上录的所有界面样本，退回内置样本。继续？")
                .setPositiveButton("清除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        SceneStore.clearAll(StaminaActivity.this);
                        renderMonitor();
                        toast("已清除");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 手动录入 ----------------

    private void pickKind() {
        final String[] items = Stamina.NAMES;
        new AlertDialog.Builder(this)
                .setTitle("选择资源")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { inputValue(which); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void inputValue(final int kind) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setHint("0 ~ " + Stamina.HARD_MAX[kind]);
        new AlertDialog.Builder(this)
                .setTitle("录入 " + Stamina.NAMES[kind] + " 当前读数")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String s = et.getText().toString().trim();
                        if (s.isEmpty()) return;
                        int v;
                        try { v = Integer.parseInt(s); } catch (Exception e) { toast("请输入数字"); return; }
                        submit(kind, v);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void submit(int kind, int value) {
        StaminaValidator.Result r = tracker().enter(kind, value, System.currentTimeMillis());
        st = tracker().snapshot();
        if (!r.ok()) { toast(r.text()); render(); return; }
        toast(Stamina.NAMES[kind] + "：" + r.text());
        render();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空本地读数")
                .setMessage("会删除本机保存的原初之流、晶钥石、异辉晶钥石读数，不影响游戏。继续？")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        tracker().clear();
                        st = tracker().snapshot();
                        render();
                        toast("已清空");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}