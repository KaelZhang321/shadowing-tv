package com.fubao.shadow.ui;

/**
 * 深色沉浸色板（10-foot TV 观看优化）：
 * 墨蓝底 + 暖橙主强调 + 薄荷青辅助，正文/次要文字提高对比度，避免远处发灰。
 */
public final class Theme {
    private Theme() { }

    // 背景层
    public static final int BG = 0xFF0A1017, BG2 = 0xFF0E1822;
    // 表面层
    public static final int CARD = 0xFF15212D, CARD2 = 0xFF1D2C3B, RAISED = 0xFF25374A;
    // 文本层
    public static final int INK = 0xFFF6F2EA, INK2 = 0xFFCFDAE4, MUTED = 0xFF9AABBA;
    // 描边层
    public static final int LINE = 0xFF2A3C4E, LINE2 = 0xFF3B5166;
    // 强调色
    public static final int ORANGE = 0xFFFF8B4B, ORANGE_D = 0xFFE2682A, ORANGE_L = 0xFF3D2717;
    public static final int ORANGE_HI = 0xFFFFB37D;
    public static final int TEAL = 0xFF45D6C3, VIOLET = 0xFFB39DFF, AMBER = 0xFFFFC65C, RED = 0xFFFF6E6A;
    // 主按钮上的深色文字 / 图标
    public static final int DARK_INK = 0xFF101B25;
    // 投影
    public static final int SHADOW = 0x6605090D;

    /** 按等级取强调色（A1/A2 青 · B1 琥珀 · B2 橙 · C1 紫），用于语料卡标签与图例。 */
    public static int levelColor(String level) {
        if (level == null) return ORANGE;
        if (level.startsWith("A")) return TEAL;
        if (level.startsWith("B1")) return AMBER;
        if (level.startsWith("B2")) return ORANGE;
        return VIOLET;
    }

    public static int alpha(int color, int a) { return (color & 0x00FFFFFF) | ((a & 0xFF) << 24); }
}
