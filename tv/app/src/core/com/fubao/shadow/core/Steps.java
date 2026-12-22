package com.fubao.shadow.core;

/** 七步法步骤表（与原型 STEPS 对齐）。下标 0..6。 */
public final class Steps {
    private Steps() { }

    public static final int COUNT = 7;
    /** 自动步骤的基础名；确认类步骤（4/6/7）为 null。 */
    public static final String[] BASE = {"盲听", "小声跟读", "同步朗读", null, "不看原文跟读", null, null};
    /** 确认类步骤的名称。 */
    public static final String[] USER_NAME = {null, null, null, "弄懂原文", null, "单练难点", "录音对比"};
    /** 自动步骤关联的 loopCfg 键；确认类步骤为 null。 */
    public static final String[] LOOP_KEY = {"listen", "mumble", "sync", null, "free", null, null};
    /** 各步骤默认是否显示字幕。 */
    public static final boolean[] CC = {false, false, true, true, false, true, true};
    /** 是否需要按 OK 确认（第 4 / 6 / 7 步）。 */
    public static final boolean[] USER = {false, false, false, true, false, true, true};
    public static final String[] HINT = {
            "了解大意（字幕关闭）",
            "只抓节奏语调，不求清楚",
            "看原文与音频同时读",
            "按 OK 进入难点屏，标出难读的地方",
            "比音频晚 0.5–1 秒，紧紧跟上",
            "只重播被标记的句子",
            "边理解边跟读，按 OK 或语音键开始录音"
    };

    /** loopCfg 四个键的展示信息（浮层行）。 */
    public static final String[] LOOP_KEYS = {"listen", "mumble", "sync", "free"};
    public static final String[] LOOP_NAMES = {"① 盲听", "② 小声跟读", "③ 同步朗读", "⑤ 不看原文跟读"};
    public static final String[] LOOP_DESC = {
            "字幕关闭，只听节奏语调", "mumbling：只跟节奏，不求清楚",
            "看原文与音频同时读", "延迟 0.5–1 秒紧跟（第 4 步「弄懂原文」在中间）"
    };
    public static final String[][] PRESETS = {
            {"原配方 1/2/1/3（7 遍）", "1,2,1,3"},
            {"轻量 1/1/1/2（5 遍）", "1,1,1,2"},
            {"加量 2/2/2/4（10 遍）", "2,2,2,4"},
            {"每步 3 遍（12 遍）", "3,3,3,3"}
    };
    public static final String[] STAR_TYPES = {"连读", "弱读", "缩略", "闪音", "同化", "省音", "失去爆破", "h 脱落"};
    public static final String[] STAR_VALS = {"★★★", "★★★", "★★★", "★★", "★★", "★★", "★★", "★"};

    // ------------------------------------------------------------ 快练 3 步（时间紧时用；默认仍走完整七步）
    /** 快练 3 步对应的七步法步骤下标：盲听(0) → 同步朗读(2) → 录音对比(6)。 */
    public static final int[] QUICK_STEPS = {0, 2, 6};
    public static final String[] QUICK_NAMES = {"盲听", "同步朗读", "录音对比"};
    /** 快练各步每句遍数：盲听 1、同步朗读 1、录音对比（由跟读评分流程接管）。 */
    public static final int[] QUICK_LOOPS = {1, 1, 0};

    /** 给定七步法步骤下标，返回它在快练 3 步里的序号（0..2）；不在快练流程返回 -1。 */
    public static int quickIndex(int step) {
        for (int i = 0; i < QUICK_STEPS.length; i++) if (QUICK_STEPS[i] == step) return i;
        return -1;
    }

    public static String quickName(int step) {
        int i = quickIndex(step);
        return i < 0 ? "" : QUICK_NAMES[i];
    }

    public static String name(int step, LoopConfig cfg) {
        if (step < 0 || step >= COUNT) return "";
        String b = BASE[step];
        return b != null ? b + " " + cfg.get(LOOP_KEY[step]) + " 遍" : USER_NAME[step];
    }

    public static int loops(int step, LoopConfig cfg) {
        if (step < 0 || step >= COUNT) return 0;
        String k = LOOP_KEY[step];
        return k == null ? 0 : cfg.get(k);
    }

    public static String stars(String type) {
        for (int i = 0; i < STAR_TYPES.length; i++) if (STAR_TYPES[i].equals(type)) return STAR_VALS[i];
        return "★★";
    }
}
