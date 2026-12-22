package com.fubao.shadow.core;

/**
 * 跟读会话状态机（纯逻辑，不依赖 Android / 音频）。
 * 负责：遍数推进（自动步骤按 loopCfg 循环；确认步骤等 OK）、难点屏返回后的步骤衔接、句子切换。
 */
public final class PracticeState {
    public static final int ACT_RELOOP = 0;      // 同一句再来一遍
    public static final int ACT_NEXT_STEP = 1;   // 进入下一步
    public static final int ACT_FINISH = 2;      // 七步完成 → 小结

    public int s;            // 当前句下标
    public int step;         // 当前步骤 0..6
    public int repeat;       // 当前步骤已完成遍数
    public boolean cc;       // 是否显示字幕
    public boolean quick;    // 快练 3 步模式（盲听 → 同步朗读 → 录音对比）
    public boolean playing, paused, recording;
    public float speed = 1f;
    public double elapsedMs; // 当前遍已播放时长（毫秒，音频时间）

    public PracticeState() { cc = Steps.CC[step]; }

    /** 进入会话初始态：指定句与步骤，清空遍数与播放状态（完整七步法）。 */
    public void reset(int s, int step) {
        this.quick = false;
        this.s = s; this.step = Math.max(0, Math.min(6, step));
        this.repeat = 0; this.elapsedMs = 0; this.playing = false; this.paused = false;
        this.recording = false; this.speed = 1f; this.cc = Steps.CC[this.step];
    }

    /** 进入快练 3 步：盲听（字幕关）→ 同步朗读（字幕开）→ 录音对比。 */
    public void resetQuick(int s) {
        this.quick = true;
        this.s = s; this.step = Steps.QUICK_STEPS[0];
        this.repeat = 0; this.elapsedMs = 0; this.playing = false; this.paused = false;
        this.recording = false; this.speed = 1f; this.cc = Steps.CC[this.step];
    }

    /** 当前模式下第几步（1 起算）；UI 进度条用。 */
    public int stepNo() {
        if (quick) { int i = Steps.quickIndex(step); return (i < 0 ? 0 : i) + 1; }
        return step + 1;
    }

    /** 当前模式总步数：七步法 7，快练 3。 */
    public int stepTotal() { return quick ? Steps.QUICK_STEPS.length : Steps.COUNT; }

    /** 当前步骤在本模式下需要的遍数。 */
    public int needLoops(LoopConfig cfg) {
        if (quick) {
            int i = Steps.quickIndex(step);
            return i < 0 ? 1 : Steps.QUICK_LOOPS[i];
        }
        return Math.max(0, Steps.loops(step, cfg));
    }

    public void resetForStep() {
        repeat = 0; elapsedMs = 0; playing = false; paused = false; recording = false;
    }

    /** 一遍播完。返回 ACT_RELOOP / ACT_NEXT_STEP / ACT_FINISH，并已更新步骤与遍数。 */
    public int onLapComplete(LoopConfig cfg) {
        if (quick) {
            int need = needLoops(cfg);
            repeat++;
            if (need > 0 && repeat < need) return ACT_RELOOP;
            repeat = 0; playing = false; paused = false; elapsedMs = 0;
            if (step == Steps.QUICK_STEPS[0]) {
                step = Steps.QUICK_STEPS[1]; cc = Steps.CC[step];
                return ACT_NEXT_STEP;
            }
            if (step == Steps.QUICK_STEPS[1]) {
                step = Steps.QUICK_STEPS[2]; cc = Steps.CC[step];
                return ACT_NEXT_STEP;
            }
            return ACT_FINISH;
        }
        int need = Steps.loops(step, cfg);
        repeat++;
        if (need > 0 && repeat < need) return ACT_RELOOP;
        repeat = 0; playing = false; paused = false; elapsedMs = 0;
        if (step < 6) {
            step++;
            cc = Steps.CC[step];
            return ACT_NEXT_STEP;
        }
        return ACT_FINISH;
    }

    /** 难点屏确认返回：第 4 步（下标 3）→ 第 5 步；第 6 步（下标 5）→ 第 7 步；其余顺延。 */
    public void hardDone() {
        if (step == 3) step = 4;
        else if (step == 5) step = 6;
        else step = Math.min(6, step + 1);
        repeat = 0; elapsedMs = 0; playing = false; paused = false; recording = false;
        cc = Steps.CC[step];
    }

    public void nextSentence(int n) {
        s = (s + 1) % n; repeat = 0; recording = false; playing = false; paused = false; elapsedMs = 0;
        cc = Steps.CC[step];
    }

    public void prevSentence(int n) {
        s = (s + n - 1) % n; repeat = 0; recording = false; playing = false; paused = false; elapsedMs = 0;
        cc = Steps.CC[step];
    }

    /** 录音开始：如在其它步骤则切到第 7 步（下标 6）。 */
    public void beginRecording() {
        step = 6; cc = Steps.CC[6];
        recording = true; playing = false; paused = false; elapsedMs = 0; repeat = 0;
    }

    public void endRecording() {
        recording = false; playing = false; paused = false;
    }

    public boolean isPlayingNow() { return playing && !paused && !recording; }

    /** 当前步骤是否等待用户按 OK 确认。 */
    public boolean isUserStep() { return Steps.USER[step]; }

    /** 当前句的一遍时长（按倍速缩放）。 */
    public static double lapDurationMs(int durMs, float speed) {
        return Math.max(300, durMs / Math.max(0.1f, speed));
    }
}
