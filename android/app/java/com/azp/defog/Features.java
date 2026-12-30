package com.azp.defog;

import com.azp.defog.performance.PerformanceActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 功能注册表 —— 首页的功能卡片都从这里生成。
 *
 * ★ 新增一个功能只要三步：
 *   1. 写一个 Activity（继承 BaseActivity，用 Page.create 搭页面，见 NoticeActivity 最简示例）；
 *   2. 在 AndroidManifest.xml 里声明它；
 *   3. 在下面 static 块里加一条 register(...)。
 * 想要专属卡片背景，把图片命名为 card_<id>.jpg 放进 android/app/assets/art/ 即可（可选）。
 */
public final class Features {

    private Features() { }

    /** 首页末尾是否显示「更多功能筹备中」的虚线占位卡 */
    public static final boolean SHOW_PLACEHOLDER = true;

    private static final List<Feature> ALL = new ArrayList<>();

    static {
        register(Feature.of("defog", "反虚化")
                .icon("eye")
                .desc("关闭贴脸 / 拍照虚化，大世界·家园·对话通用")
                .tags("离线", "国 · B · 台 · 日")
                .needsShell()
                .to(ServerListActivity.class).build());

        register(Feature.of("loc", "简中化 · 汉化")
                .icon("chat")
                .desc("台服繁体转简体 · 日服汉化，可一键还原")
                .tags("离线", "台 · 日")
                .badge("新")
                .needsShell()
                .to(com.azp.defog.localize.LocalizeActivity.class).build());

        register(Feature.of("perf", "改帧率、画质解锁")
                .icon("bolt")
                .desc("解锁被隐藏的画质选项 · 向系统请求帧率")
                .tags("离线", "国 · B · 台")
                .needsShell()
                .to(PerformanceActivity.class).build());

        register(Feature.of("map", "互动地图")
                .icon("map")
                .desc("星原档案室点位地图 · 第三方数据")
                .tags("需联网", "CC BY-NC")
                .needsNet()
                .to(MapActivity.class).build());

        register(Feature.of("stamina", "体力助手")
                .icon("heart")
                .desc("原初之流、晶钥石、异辉晶钥石的当前值与回满时间")
                .tags("离线", "国 · B · 台 · 日")
                .needsShell()
                .to(com.azp.defog.stamina.StaminaActivity.class).build());

        // 新功能示例（取消注释即可在首页出现）：
        // register(Feature.of("demo", "新功能").icon("star").desc("一句话说明")
        //         .tags("新").badge("新").to(DemoActivity.class).build());
    }

    public static void register(Feature f) {
        ALL.add(f);
    }

    public static List<Feature> all() {
        return Collections.unmodifiableList(ALL);
    }
}
