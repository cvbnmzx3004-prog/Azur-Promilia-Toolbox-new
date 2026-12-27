package com.azp.defog.overlay;

/**
 * 游戏内浮窗的几何：按钮、面板放在哪、多大、能拖到哪。纯 Java，没有 android 依赖，可以在电脑上自检。
 *
 * 单位 u = 屏幕高度 ÷ 720（游戏 HUD 是按屏幕高度缩放的，所以用高度折算；
 * 在 1612×720 的截图上 1u 就是 1 个像素，在 360dp 高的屏幕上 1u ≈ 0.5dp）。
 * 所有常量都来自两张真实游戏截图的实测，见 docs/浮窗设计.md「画面实测」。
 *
 * 版面（横屏，屏幕左上为原点）：
 *   - 左边（x ≤ 402u）是小地图和任务栏，以后地图识别要读它，浮窗左缘至少离开到 435u；
 *   - 右上是菜单排和体力识别条 ROI（右 30%、上 15%），浮窗不会靠近；
 *   - 正中是主角，浮窗右缘留在屏幕中线左侧 60u 以内；
 *   - 按钮在最上沿，面板挂在按钮正下方，所以只需要管一个横向位置。
 */
public final class HudGeometry {

    /** 1u = 屏幕高度 / 720 */
    public static final float REF_H = 720f;

    // ---- 标准档（×1.0）尺寸，单位 u
    public static final float TOP_MARGIN = 16f;     // 按钮窗口离屏幕上缘
    public static final float BTN_VIS = 52f;        // 按钮可见直径
    public static final float BTN_TOUCH = 72f;      // 按钮窗口（触摸区）
    public static final float PANEL_W = 176f;
    public static final float PANEL_H = 184f;
    public static final float GAP = 4f;             // 按钮窗口和面板之间
    public static final float LEFT_FREE = 435f;     // 面板左缘不能小于它（任务栏文字最右约 390u）
    public static final float CENTER_CLEAR = 60f;   // 面板右缘离屏幕中线的距离

    /** 默认位置：按钮中心离左缘 560u（1612×720 上约 34% 宽） */
    public static final float DEFAULT_CENTER = 560f;

    /** 三档整体倍率：标准 / 大 / 特大 */
    public static final float[] SCALES = {1.0f, 1.25f, 1.5f};
    public static final String[] SCALE_NAMES = {"标准", "大", "特大"};

    /** 屏幕宽 / 高 / 倍率档（像素）：下面的字段都是像素 */
    public final int screenW, screenH, scaleIdx;
    public final float u, k;
    public final float btnVis, btnTouch, panelW, panelH, gap, topMargin;
    /** 按钮（也是面板）中心 x 的可拖动范围，像素；窄屏上会缩成一个点（min == max） */
    public final float centerMin, centerMax;

    public HudGeometry(int screenW, int screenH, int scaleIdx) {
        this.screenW = screenW;
        this.screenH = screenH;
        this.scaleIdx = Math.max(0, Math.min(SCALES.length - 1, scaleIdx));
        this.u = screenH / REF_H;
        this.k = SCALES[this.scaleIdx];
        this.btnVis = BTN_VIS * k * u;
        this.btnTouch = BTN_TOUCH * k * u;
        this.panelW = PANEL_W * k * u;
        this.panelH = PANEL_H * k * u;
        this.gap = GAP * u;
        this.topMargin = TOP_MARGIN * u;
        float lo = LEFT_FREE * u + panelW / 2f;
        float hi = screenW / 2f - CENTER_CLEAR * u - panelW / 2f;
        this.centerMin = lo;
        this.centerMax = Math.max(lo, hi);
    }

    /** 屏幕是不是够宽、够横（竖屏或接近方形的屏幕不显示浮窗） */
    public static boolean usable(int w, int h) {
        return h > 0 && w >= h * 1.6f;
    }

    /** 位置比例 t（0 = 最左，1 = 最右）→ 中心 x */
    public float centerX(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return centerMin + t * (centerMax - centerMin);
    }

    /** 中心 x → 位置比例（范围缩成一个点时返回 0） */
    public float tOf(float centerX) {
        float span = centerMax - centerMin;
        if (span <= 0.5f) return 0f;
        return Math.max(0f, Math.min(1f, (centerX - centerMin) / span));
    }

    /** 默认位置对应的比例 */
    public float defaultT() {
        return tOf(DEFAULT_CENTER * u);
    }

    /** 把任意中心 x 夹到可拖动范围内 */
    public float clampCenter(float cx) {
        return Math.max(centerMin, Math.min(centerMax, cx));
    }

    /** 按钮窗口 {左, 上, 右, 下}（像素） */
    public float[] buttonRect(float centerX) {
        float l = centerX - btnTouch / 2f;
        return new float[]{l, topMargin, l + btnTouch, topMargin + btnTouch};
    }

    /** 面板窗口 {左, 上, 右, 下}（像素） */
    public float[] panelRect(float centerX) {
        float l = centerX - panelW / 2f;
        float t = topMargin + btnTouch + gap;
        return new float[]{l, t, l + panelW, t + panelH};
    }

    /** 按钮可见圆的外接矩形（比窗口小一圈） */
    public float[] buttonVisible(float centerX) {
        float cy = topMargin + btnTouch / 2f;
        float r = btnVis / 2f;
        return new float[]{centerX - r, cy - r, centerX + r, cy + r};
    }

    // ------------------------------------------------------------ 画面上不能碰的区域（实测）

    /** 区域的锚点：从哪条边量起 */
    public static final int FROM_LEFT = 0, FROM_RIGHT = 1, FROM_CENTER = 2, FRACTION = 3;

    /**
     * 一块不能碰的区域。x、y、w、h 单位 u（FRACTION 锚点时是占屏幕宽 / 高的比例）。
     * FROM_LEFT：x 是区域左缘离屏幕左缘；FROM_RIGHT：x 是区域右缘离屏幕右缘；FROM_CENTER：x 是区域左缘相对屏幕中线（可为负）。
     */
    public static final class Zone {
        public final String name;
        public final int anchor;
        public final float x, y, w, h;
        public final boolean hard;       // false = 软约束（主角：只在常态站姿下保证不遮）
        Zone(String name, int anchor, float x, float y, float w, float h, boolean hard) {
            this.name = name; this.anchor = anchor; this.x = x; this.y = y; this.w = w; this.h = h; this.hard = hard;
        }
        /** 换算成像素 {左, 上, 右, 下} */
        public float[] rect(int screenW, int screenH) {
            float uu = screenH / REF_H;
            switch (anchor) {
                case FROM_RIGHT: {
                    float r = screenW - x * uu;
                    return new float[]{r - w * uu, y * uu, r, (y + h) * uu};
                }
                case FROM_CENTER: {
                    float l = screenW / 2f + x * uu;
                    return new float[]{l, y * uu, l + w * uu, (y + h) * uu};
                }
                case FRACTION:
                    return new float[]{x * screenW, y * screenH, (x + w) * screenW, (y + h) * screenH};
                default:
                    return new float[]{x * uu, y * uu, (x + w) * uu, (y + h) * uu};
            }
        }
    }

    /**
     * 两张截图（行走 / 滑翔，1612×720）里量出的 HUD。左 / 右 / 中分别从各自的边量，
     * 因为游戏 HUD 贴着边缘，屏幕变宽时它们不会跟着拉开。
     */
    public static final Zone[] ZONES = {
            new Zone("小地图 + 任务栏", FROM_LEFT, 0, 0, 402, 372, true),
            new Zone("右上菜单排", FROM_RIGHT, 100, 28, 557, 50, true),
            new Zone("体力识别条 ROI", FRACTION, 0.70f, 0f, 0.30f, 0.15f, true),
            new Zone("编队 / 队员 / 卡牌", FROM_RIGHT, 0, 112, 272, 300, true),
            new Zone("技能 / 操作", FROM_RIGHT, 0, 340, 552, 380, true),
            new Zone("移动 / 聊天 / 网速", FROM_LEFT, 95, 500, 205, 220, true),
            new Zone("血条 / 快捷栏", FROM_CENTER, -216, 630, 430, 90, true),
            // 主角：头部在上面很窄（耳朵 / 头发），身体在下面才宽；只在常态站姿下保证不遮（滑翔 / 骑乘时头顶会有大型模型）
            new Zone("主角头部（常态）", FROM_CENTER, -45, 296, 90, 130, false),
            new Zone("主角身体（常态）", FROM_CENTER, -100, 420, 210, 232, false),
    };

    /** 两个矩形（像素）是否相交（只挨着不算） */
    public static boolean intersects(float[] a, float[] b) {
        return a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3];
    }

    /** 这个位置（按钮窗口 / 面板）压到了哪些区域；hardOnly = 只看硬约束。返回名字列表，空 = 没压到 */
    public String[] hits(float centerX, boolean withPanel, boolean hardOnly) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        float[] b = buttonRect(centerX);
        float[] p = withPanel ? panelRect(centerX) : null;
        for (Zone z : ZONES) {
            if (hardOnly && !z.hard) continue;
            float[] zr = z.rect(screenW, screenH);
            if (intersects(b, zr) || (p != null && intersects(p, zr))) out.add(z.name);
        }
        return out.toArray(new String[0]);
    }

    // ------------------------------------------------------------ 给界面识别用的屏蔽区

    /**
     * 浮窗占着的区域，按占屏幕宽 / 高的比例给出 {左, 上, 右, 下}。
     * 取帧时浮窗会一起被截进画面，界面识别据此跳过这些格子（见 SceneBank.match 的 mask）。
     */
    public float[][] occupiedFractions(float centerX, boolean panelShown) {
        float[][] out = new float[panelShown ? 2 : 1][];
        out[0] = frac(buttonRect(centerX));
        if (panelShown) out[1] = frac(panelRect(centerX));
        return out;
    }

    private float[] frac(float[] r) {
        return new float[]{r[0] / screenW, r[1] / screenH, r[2] / screenW, r[3] / screenH};
    }
}
