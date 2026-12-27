package com.azp.defog.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import static com.azp.defog.ui.Theme.dp;

/**
 * 终端风日志面板：按内容给行上色（成功绿 / 警告橙 / 错误红 / 次要灰），自动滚到底，
 * 一键复制。append 可在任意线程调用。
 */
public class LogPanel extends LinearLayout {

    private static final int MAX_CHARS = 60000;

    private final TextView tv;
    private final ScrollView sv;
    private boolean following = true;

    /**
     * @param heightDp 日志区高度（dp）；传 0 表示由父布局用权重撑满
     * @param header   是否显示「实时输出 / 复制」头部
     */
    public LogPanel(final Context c, float heightDp, boolean header) {
        super(c);
        setOrientation(VERTICAL);
        setBackground(Ui.round(Theme.LOGBG, 18, Theme.STROKE, 1));
        Ui.clipRound(this, 18);

        if (header) {
            LinearLayout hd = Ui.hbox(c);
            hd.setPadding(dp(14), dp(8), dp(10), dp(8));
            hd.addView(Ui.bold(c, "实时输出", 13, Theme.INK), Ui.weight(1));
            Btn copy = new Btn(c, Btn.Kind.TONAL, "复制", "copy", true);
            copy.setLayoutParams(new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)));
            copy.setPadding(dp(11), 0, dp(11), 0);
            copy.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { copyAll(); }
            });
            hd.addView(copy);
            addView(hd);
            View line = new View(c);
            line.setBackgroundColor(Theme.STROKE);
            addView(line, new LayoutParams(LayoutParams.MATCH_PARENT, 1));
        }

        tv = new TextView(c);
        tv.setTypeface(Theme.MONO);
        tv.setTextSize(11);
        tv.setTextColor(Theme.INK2);
        tv.setLineSpacing(dp(3), 1f);
        tv.setPadding(dp(14), dp(10), dp(14), dp(12));

        sv = new LogScroll(c);
        sv.setVerticalScrollBarEnabled(true);
        sv.addView(tv, new android.widget.FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override public void onScrollChange(View v, int x, int y, int ox, int oy) {
                // 用户往上翻时停止自动跟随到底
                following = !sv.canScrollVertically(1);
            }
        });
        if (heightDp > 0) addView(sv, new LayoutParams(LayoutParams.MATCH_PARENT, dp(heightDp)));
        else addView(sv, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
    }


    // ---------------- 内容 ----------------

    public void append(final String line) {
        post(new Runnable() {
            @Override public void run() {
                tv.append(style(line + "\n"));
                trim();
                if (following) sv.post(new Runnable() {
                    @Override public void run() { sv.fullScroll(View.FOCUS_DOWN); }
                });
            }
        });
    }

    public void clear() {
        post(new Runnable() {
            @Override public void run() {
                tv.setText("");
                following = true;
            }
        });
    }

    /** 整块替换（运行日志页用），会按行上色 */
    public void setAll(final String text) {
        post(new Runnable() {
            @Override public void run() {
                tv.setText("");
                String[] ls = text.split("\n");
                // 太长只上色最后 600 行，前面的按普通文字，避免卡顿
                int colorFrom = Math.max(0, ls.length - 600);
                StringBuilder plain = new StringBuilder();
                for (int i = 0; i < colorFrom; i++) plain.append(ls[i]).append('\n');
                if (plain.length() > 0) tv.append(plain.toString());
                for (int i = colorFrom; i < ls.length; i++) tv.append(style(ls[i] + "\n"));
                trim();
                sv.post(new Runnable() {
                    @Override public void run() { sv.fullScroll(View.FOCUS_DOWN); }
                });
            }
        });
    }

    public String text() {
        return tv.getText().toString();
    }

    public void copyAll() {
        ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("log", text()));
        Toast.makeText(getContext(), "日志已复制，可直接粘贴到 QQ / 私信", Toast.LENGTH_SHORT).show();
    }

    private void trim() {
        CharSequence cs = tv.getText();
        if (cs.length() > MAX_CHARS && cs instanceof Editable) {
            ((Editable) cs).delete(0, cs.length() - MAX_CHARS);
        }
    }

    // ---------------- 着色 ----------------

    private enum Kind { NORMAL, OK, WARN, BAD, MUTED, HI }

    private static Kind classify(String s) {
        String t = s.trim();
        if (t.isEmpty()) return Kind.NORMAL;
        if (t.startsWith("出错") || t.contains("失败") || t.contains("放弃") || t.contains("不一致")
                || t.contains("没找到") || t.contains("读取失败")) return Kind.BAD;
        if (t.contains("⚠") || t.contains("没有 shell") || t.contains("没有 Shizuku") || t.contains("未连接")
                || t.contains("不完整") || t.contains("尚未适配") || t.contains("不匹配") || t.contains("→ 官方原版")
                || t.contains("可能是 ROM")) return Kind.WARN;
        if (t.contains("✅") || t.contains("已写回") || t.contains("已确认") || t.contains("已备份")
                || t.contains("已还原") || t.contains("已覆盖") || t.contains("已清除") || t.contains("命中")
                || t.startsWith("完成") || t.contains("已适配") || t.contains("[已打补丁]")
                || t.startsWith("[shell] 已") || t.contains("扫描完成")) return Kind.OK;
        if (t.startsWith("游戏资源版本")) return Kind.HI;
        if (t.startsWith("目标游戏目录") || t.startsWith("工作目录") || t.startsWith("原文件目录")
                || t.startsWith("提示") || t.startsWith("…") || t.startsWith("=====") || t.contains("[官方原版]")
                || t.startsWith("目标：") || t.startsWith("原始大小")) return Kind.MUTED;
        return Kind.NORMAL;
    }

    private static CharSequence style(String line) {
        Kind k = classify(line);
        if (k == Kind.NORMAL) return line;
        SpannableString sp = new SpannableString(line);
        int color;
        switch (k) {
            case OK: color = Theme.OK; break;
            case WARN: color = Theme.WARN; break;
            case BAD: color = Theme.BAD; break;
            case HI: color = Theme.INK; break;
            default: color = Theme.INK3;
        }
        sp.setSpan(new ForegroundColorSpan(color), 0, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (k == Kind.HI || k == Kind.BAD) sp.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    /** 内层滚动视图：收到任何触摸都先禁止外层页面拦截，保证自己能滚 */
    static final class LogScroll extends ScrollView {
        LogScroll(Context c) { super(c); }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            android.view.ViewParent p = getParent();
            if (p != null) p.requestDisallowInterceptTouchEvent(true);
            return super.dispatchTouchEvent(e);
        }
    }
}
