package com.azp.defog.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** 自动换行容器（标签 / 芯片用）。不支持子视图外边距，间距用 hGap / vGap。 */
public class FlowLayout extends ViewGroup {

    private final int hGap, vGap;

    public FlowLayout(Context c, float hGapDp, float vGapDp) {
        super(c);
        hGap = Theme.dp(hGapDp);
        vGap = Theme.dp(vGapDp);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int maxW = MeasureSpec.getSize(wSpec) - getPaddingLeft() - getPaddingRight();
        if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) maxW = Integer.MAX_VALUE / 4;
        int x = 0, y = 0, lineH = 0, widest = 0;
        int childW = MeasureSpec.makeMeasureSpec(Math.max(0, maxW), MeasureSpec.AT_MOST);
        int childH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v.getVisibility() == GONE) continue;
            measureChild(v, childW, childH);
            int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
            if (x > 0 && x + w > maxW) {
                y += lineH + vGap;
                x = 0;
                lineH = 0;
            }
            x += w + hGap;
            lineH = Math.max(lineH, h);
            widest = Math.max(widest, x - hGap);
        }
        int total = y + lineH + getPaddingTop() + getPaddingBottom();
        int width = MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY
                ? MeasureSpec.getSize(wSpec) : widest + getPaddingLeft() + getPaddingRight();
        setMeasuredDimension(width, resolveSize(total, hSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int maxW = r - l - getPaddingLeft() - getPaddingRight();
        int x = 0, y = 0, lineH = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v.getVisibility() == GONE) continue;
            int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
            if (x > 0 && x + w > maxW) {
                y += lineH + vGap;
                x = 0;
                lineH = 0;
            }
            int left = getPaddingLeft() + x, top = getPaddingTop() + y;
            v.layout(left, top, left + w, top + h);
            x += w + hGap;
            lineH = Math.max(lineH, h);
        }
    }
}
