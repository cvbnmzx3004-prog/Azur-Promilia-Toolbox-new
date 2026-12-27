package com.azp.defog.overlay;

import android.graphics.Canvas;
import android.widget.FrameLayout;

/**
 * 浮窗面板里的一页。现在有「原初之流」和「地图」两页，大小共用同一块画布。
 *
 * 一页要做的事：说明自己叫什么、把自己画在给定的矩形里（画布式）；想嵌网页的把 View 放进 box 的最底层，再用 hole() 在画布上让出那一块。
 * 面板只有一页时不画页签；有多页时画页签，点页签切页。
 */
public abstract class HudPage {

    /** 页签上的名字 */
    public abstract String title();

    /**
     * 把这一页画在 (0,0)-(w,h) 里。画布已经平移到内容区左上角，并且已经缩放到「u 单位」：
     * 1 个单位 = 屏幕高度 / 720 个像素（再乘上尺寸档的倍率），所以这里直接用设计书里的数字（字号 20、行高 24……），
     * 保证和游戏 HUD 同比例。标准档下内容区是 176×150。
     */
    public abstract void draw(Canvas c, float w, float h, long now);

    /** 面板展开期间每秒一次：刷新这一页的数据 */
    public abstract void tick(long now);

    /** 这一页现在的状态点：HudData.DOT_* */
    public int dot() { return HudData.DOT_NONE; }

    /**
     * 在这一页上点了一下（坐标和 draw 用的一样：内容区左上角为原点、单位 u）。
     * 点中了页面上的按钮之类就处理并返回 true（面板会重画一次）；没点中任何东西返回 false。
     */
    public boolean tap(float x, float y) { return false; }

    /** 这一页被显示出来 / 收起 */
    public void onShow() { }

    public void onHide() { }

    /** 面板窗口的容器（画布盖在最上层）和 1u 的像素数；只有要嵌 View 的页面用得到 */
    protected FrameLayout box;
    protected float boxScale = 1;

    final void setBox(FrameLayout b, float scale) { box = b; boxScale = scale; }

    /** 画布在这一块（内容区坐标 {左, 上, 右, 下}）不铺底色，露出下面的 View；null = 不需要 */
    public float[] hole() { return null; }
}
