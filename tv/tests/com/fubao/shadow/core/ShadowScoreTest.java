package com.fubao.shadow.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 跟读评分核心（本地信号评分）单元测试。 */
public class ShadowScoreTest {
    private static Model.Sentence sent(int n, int stepMs) {
        Model.Word[] ws = new Model.Word[n];
        for (int i = 0; i < n; i++) ws[i] = new Model.Word("w" + i, i * stepMs);
        int dur = n * stepMs;
        return new Model.Sentence("w0 w1 w2 w3 w4", 0, dur, dur, ws, new Model.Change[0], new String[0]);
    }

    /** 按参考节奏合成一段「理想」包络（前导 400ms 静音）。 */
    private static int[] idealEnv(Model.Sentence s, int leadFrames, int tailFrames, float silence) {
        int frames = Math.max(1, Math.round(s.durMs / (float) ShadowScore.FRAME_MS));
        float[] mask = ShadowScore.referenceRhythm(s, frames);
        int[] env = new int[leadFrames + frames + tailFrames];
        for (int i = 0; i < env.length; i++) env[i] = Math.round(silence);
        for (int i = 0; i < frames; i++) env[leadFrames + i] = mask[i] > 0.5f ? 78 : Math.round(silence);
        return env;
    }

    @Test public void idealShadowScoresHigh() {
        Model.Sentence s = sent(5, 400); // 2000ms
        int[] env = idealEnv(s, 8, 2, 3);
        ShadowScore.Result r = ShadowScore.score(s, 2500, 400, -24f, -6f, 0f, env);
        assertTrue(r.valid);
        assertTrue("total=" + r.total + " rhythm=" + r.rhythm + " complete=" + r.complete + " fluency=" + r.fluency, r.total >= 88);
        assertTrue(r.rhythm >= 26);
        assertTrue(r.complete >= 17);
        assertTrue(r.fluency >= 15);
        assertTrue(r.volume >= 13);
        assertTrue(r.onset >= 13);
        assertEquals("优秀", r.grade);
        assertTrue(r.tips.length >= 1 && r.tips.length <= 3);
        assertEquals(2000, r.refDurMs);
        assertEquals(2500, r.recDurMs);
    }

    @Test public void silentMicIsInvalid() {
        Model.Sentence s = sent(5, 400);
        int[] env = new int[50]; // 全 0：麦克风静音
        ShadowScore.Result r = ShadowScore.score(s, 2500, -1, -64f, -50f, 0f, env);
        assertFalse(r.valid);
        assertEquals(0, r.total);
        assertTrue(r.grade.contains("未检测到人声"));
        assertTrue(r.tips.length >= 1);
    }

    @Test public void tooShortLosesCompleteness() {
        Model.Sentence s = sent(5, 400);
        int[] env = idealEnv(s, 6, 0, 2);
        ShadowScore.Result full = ShadowScore.score(s, 2300, 300, -24f, -6f, 0f, env);
        ShadowScore.Result half = ShadowScore.score(s, 1000, 300, -24f, -6f, 0f, env);
        assertTrue(full.complete > half.complete);
        assertTrue(half.complete <= 14);
    }

    @Test public void manyPausesLoseFluency() {
        Model.Sentence s = sent(5, 400);
        int frames = Math.max(1, Math.round(s.durMs / (float) ShadowScore.FRAME_MS));
        // 每 2 帧响 5 帧静 → 停顿占比 ~70%
        int[] env = new int[frames + 8];
        for (int i = 0; i < env.length; i++) env[i] = (i >= 8 && ((i - 8) % 7) < 2) ? 70 : 2;
        ShadowScore.Result r = ShadowScore.score(s, s.durMs, 400, -24f, -6f, 0.7f, env);
        assertTrue(r.valid);
        assertTrue(r.fluency <= 8);
        assertTrue(r.total < 85);
    }

    @Test public void lateOnsetLowersOnsetScore() {
        Model.Sentence s = sent(5, 400);
        int[] env = idealEnv(s, 30, 0, 2);
        ShadowScore.Result early = ShadowScore.score(s, 4000, 300, -24f, -6f, 0f, env);
        ShadowScore.Result late = ShadowScore.score(s, 4000, 2200, -24f, -6f, 0f, env);
        assertTrue(early.onset > late.onset);
        assertTrue(late.onset <= 1);
    }

    @Test public void quietVolumeLowersVolumeScore() {
        Model.Sentence s = sent(5, 400);
        int[] env = idealEnv(s, 8, 0, 2);
        ShadowScore.Result loud = ShadowScore.score(s, 2300, 400, -22f, -6f, 0f, env);
        ShadowScore.Result quiet = ShadowScore.score(s, 2300, 400, -47f, -30f, 0f, env);
        assertTrue(loud.volume > quiet.volume);
        assertTrue(quiet.volume <= 4);
    }

    @Test public void emptyEnvHandled() {
        ShadowScore.Result r = ShadowScore.score(sent(3, 300), 1000, 0, -20f, -5f, 0f, new int[0]);
        assertFalse(r.valid);
    }
}
