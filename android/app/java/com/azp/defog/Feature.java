package com.azp.defog;

import android.app.Activity;

/**
 * 一个「功能入口」的描述。首页的功能卡片完全由 {@link Features} 里登记的 Feature 生成，
 * 新增功能不需要改首页代码。
 *
 * 图片槽位约定：卡片背景 = assets/art/card_<id>.jpg，没有就用程序化星空。
 */
public final class Feature {

    public final String id;          // 唯一标识，同时决定图片槽位 card_<id>
    public final String title;       // 卡片标题
    public final String desc;        // 一句话说明
    public final String icon;        // Icons 里的图标名
    public final String group;       // 分组标题（首页按分组分节）
    public final String badge;       // 角标，如「新」；没有则为 null
    public final String[] tags;      // 卡片下方的小标签，如「离线」
    public final boolean needsShell; // 需要 Shizuku / root
    public final boolean needsNet;   // 需要联网
    public final Class<? extends Activity> target;

    private Feature(Builder b) {
        id = b.id; title = b.title; desc = b.desc; icon = b.icon; group = b.group; badge = b.badge;
        tags = b.tags; needsShell = b.needsShell; needsNet = b.needsNet; target = b.target;
    }

    public String artSlot() {
        return "card_" + id;
    }

    public static Builder of(String id, String title) {
        return new Builder(id, title);
    }

    public static final class Builder {
        private final String id, title;
        private String desc = "", icon = "sparkle", group = "功能", badge;
        private String[] tags = new String[0];
        private boolean needsShell, needsNet;
        private Class<? extends Activity> target;

        private Builder(String id, String title) { this.id = id; this.title = title; }

        public Builder desc(String s) { desc = s; return this; }
        public Builder icon(String s) { icon = s; return this; }
        public Builder group(String s) { group = s; return this; }
        public Builder badge(String s) { badge = s; return this; }
        public Builder tags(String... t) { tags = t; return this; }
        public Builder needsShell() { needsShell = true; return this; }
        public Builder needsNet() { needsNet = true; return this; }
        public Builder to(Class<? extends Activity> a) { target = a; return this; }

        public Feature build() { return new Feature(this); }
    }
}
