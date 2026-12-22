package com.fubao.shadow.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 排课策略（易 / 难交替）单元测试。 */
public class PlanTest {
    private static Model.Section sec(String diff) {
        return new Model.Section("s", 0, 0, 1000, "0:00", "0:01", 1.0, 0, 130, "B1", "", diff, new String[0], new Model.Sentence[0]);
    }

    private static Model.Section[] secs(String... diffs) {
        Model.Section[] out = new Model.Section[diffs.length];
        for (int i = 0; i < diffs.length; i++) out[i] = sec(diffs[i]);
        return out;
    }

    @Test public void alternatesDifficulty() {
        // 真实语料的典型结构：易 难 易
        Model.Section[] s = secs("易", "难", "易");
        assertEquals(1, Plan.nextSection(s, null, 0));           // 易 → 难
        assertEquals(2, Plan.nextSection(s, null, 1));           // 难 → 最近的易（向两侧找，右侧 2 优先）
        assertEquals(0, Plan.nextSection(s, new boolean[]{false, true, true}, 1)); // 右侧都完成 → 左侧 0
        assertEquals(1, Plan.nextSection(s, new boolean[]{false, false, true}, 2)); // 易 → 最近的难（1）
        assertEquals(2, Plan.nextSection(s, new boolean[]{true, false, false}, 1)); // 0 已完成 → 右侧 2（与 1 难相反）
    }

    @Test public void skipsDoneAndFallsBackToSameDifficulty() {
        Model.Section[] s = secs("易", "易", "易");
        // 全都同难度：没有相反难度 → 退化为最近的未完成
        assertEquals(1, Plan.nextSection(s, new boolean[]{false, false, false}, 0));
        assertEquals(2, Plan.nextSection(s, new boolean[]{true, true, false}, 0));
        assertEquals(-1, Plan.nextSection(s, new boolean[]{true, true, true}, 1));
    }

    @Test public void nearestOppositePrefersRight() {
        Model.Section[] s = secs("易", "易", "难", "难", "易");
        // 当前 1（易）：右边最近的相反难度是 2（难）
        assertEquals(2, Plan.nextSection(s, null, 1));
        // 若 2 已完成 → 右边 3（难）
        assertEquals(3, Plan.nextSection(s, new boolean[]{false, false, true, false, false}, 1));
        // 若 2、3 都完成 → 左边 0
        assertEquals(0, Plan.nextSection(s, new boolean[]{false, false, true, true, false}, 1));
        // 越界 curIdx / 空数组
        assertEquals(1, Plan.nextSection(secs("易", "难"), null, 9));
        assertEquals(-1, Plan.nextSection(new Model.Section[0], null, 0));
        assertEquals(-1, Plan.nextSection(null, null, 0));
        assertEquals(0, Plan.nextSection(secs("易"), null, 0));
    }

    @Test public void realCorpusSectionsAlternate() {
        // 用真实语料抽检：每个视频的 sections 难度均为 易/难 交替
        try {
            String p = "../data/youtube_corpus.json";
            Model.Corpus c = CorpusParser.parse(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(p)), java.nio.charset.StandardCharsets.UTF_8));
            int checked = 0, multi = 0;
            for (Model.Video v : c.videos) {
                if (v.sections.length < 2) continue;
                multi++;
                int nxt = Plan.nextSection(v.sections, null, 0);
                if (nxt >= 0 && nxt < v.sections.length
                        && !v.sections[nxt].difficulty.equals(v.sections[0].difficulty)) checked++;
                boolean[] done = new boolean[v.sections.length];
                done[0] = true;
                for (int i = 1; i < done.length; i++) done[i] = !v.sections[i].difficulty.equals(v.sections[0].difficulty);
                // 只有一个同难度的小节时，全部异难度完成 → 回退选择同难度未完成
                int fallback = Plan.nextSection(v.sections, done, 0);
                if (fallback >= 0) assertEquals(v.sections[0].difficulty, v.sections[fallback].difficulty);
            }
            org.junit.Assert.assertTrue("至少应有 1 个多小节视频", multi > 0);
            assertEquals("每个多小节视频的首选下一节都应是相反难度", multi, checked);
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }
}
