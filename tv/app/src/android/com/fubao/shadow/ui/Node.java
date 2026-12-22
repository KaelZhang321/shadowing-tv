package com.fubao.shadow.ui;

/** 可聚焦节点（对应原型里一个 .f 元素）：动作、数据、标签与 1920×1080 设计坐标系中的外接矩形。 */
public final class Node {
    public static final int SCROLL_NONE = 0, SCROLL_PAGE = 1, SCROLL_WORD = 2, SCROLL_AI = 3;

    public String action = "";
    public String data = "";
    public String label = "";
    public String group = "";      // "pill" 表示跟读页底部胶囊；"sub" 表示字幕区
    public float x, y, w, h;
    public float radius = 14f;
    public int scroll = SCROLL_NONE;

    public float cx() { return x + w / 2f; }
    public float cy() { return y + h / 2f; }

    public Node set(float x, float y, float w, float h, float radius) {
        this.x = x; this.y = y; this.w = w; this.h = h; this.radius = radius;
        return this;
    }
}
