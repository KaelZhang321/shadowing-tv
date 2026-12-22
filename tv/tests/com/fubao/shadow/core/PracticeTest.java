package com.fubao.shadow.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import org.junit.BeforeClass;
import org.junit.Test;

/** 七步法状态机、复读次数、AI 模板、生词本与进度模型的单元测试。 */
public class PracticeTest {
    static Model.Corpus corpus;
    static Deck deck;

    @BeforeClass
    public static void load() throws Exception {
        corpus = CorpusParser.parse(read("../data/youtube_corpus.json"));
        deck = Deck.parse(read("app/assets/anki_deck.json"));
    }

    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), StandardCharsets.UTF_8);
    }

    // ---------------- 复读次数

    @Test public void loopDefaultsAndPresets() {
        LoopConfig c = new LoopConfig();
        assertEquals(7, c.total());
        assertEquals("1,2,1,3", c.csv());
        assertEquals("1 / 2 / 1 / 3", c.slash());
        int[] totals = new int[Steps.PRESETS.length];
        for (int i = 0; i < Steps.PRESETS.length; i++) {
            LoopConfig p = new LoopConfig();
            assertTrue(p.applyPreset(Steps.PRESETS[i][1]));
            totals[i] = p.total();
        }
        assertArrayEqualsInt(new int[]{7, 5, 10, 12}, totals);
        assertFalse(c.applyPreset("1,2,3"));
        assertFalse(c.applyPreset("a,b,c,d"));
        assertEquals(7, c.total()); // 失败不改配置
    }

    private static void assertArrayEqualsInt(int[] e, int[] a) {
        assertEquals(e.length, a.length);
        for (int i = 0; i < e.length; i++) assertEquals(e[i], a[i]);
    }

    @Test public void loopClampAndJson() {
        LoopConfig c = new LoopConfig();
        c.set("listen", 0);
        assertEquals(1, c.get("listen"));
        c.set("sync", 99);
        assertEquals(8, c.get("sync"));
        c.inc("mumble", 1);
        assertEquals(3, c.get("mumble"));
        c.inc("free", -10);
        assertEquals(1, c.get("free"));
        LoopConfig d = LoopConfig.fromJson(c.toJson());
        assertEquals(c.csv(), d.csv());
        assertEquals(7, LoopConfig.fromJson(null).total());
        assertEquals(7, LoopConfig.fromJson("not json").total());
        LoopConfig e = LoopConfig.fromJson("{\"listen\":5,\"mumble\":0,\"sync\":9}");
        assertEquals(5, e.get("listen"));
        assertEquals(1, e.get("mumble"));
        assertEquals(8, e.get("sync"));
        assertEquals(3, e.get("free"));
    }

    @Test public void stepNamesAndLoops() {
        LoopConfig cfg = new LoopConfig();
        assertEquals("盲听 1 遍", Steps.name(0, cfg));
        assertEquals("小声跟读 2 遍", Steps.name(1, cfg));
        assertEquals("同步朗读 1 遍", Steps.name(2, cfg));
        assertEquals("弄懂原文", Steps.name(3, cfg));
        assertEquals("不看原文跟读 3 遍", Steps.name(4, cfg));
        assertEquals("单练难点", Steps.name(5, cfg));
        assertEquals("录音对比", Steps.name(6, cfg));
        assertEquals(1, Steps.loops(0, cfg));
        assertEquals(2, Steps.loops(1, cfg));
        assertEquals(0, Steps.loops(3, cfg));
        assertEquals(3, Steps.loops(4, cfg));
        assertEquals(0, Steps.loops(5, cfg));
        assertEquals(0, Steps.loops(6, cfg));
        cfg.set("sync", 4);
        assertEquals("同步朗读 4 遍", Steps.name(2, cfg));
        assertEquals(10, cfg.total()); // 1 + 2 + 4 + 3
    }

    // ---------------- 状态机

    @Test public void defaultSevenLapsAutoAdvance() {
        PracticeState p = new PracticeState();
        LoopConfig cfg = new LoopConfig();
        p.reset(0, 0);
        assertFalse(p.cc);
        assertFalse(p.isUserStep());
        // 步骤 1 盲听 1 遍
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(1, p.step);
        assertFalse(p.cc);
        // 步骤 2 小声跟读 2 遍
        assertEquals(PracticeState.ACT_RELOOP, p.onLapComplete(cfg));
        assertEquals(1, p.repeat);
        assertEquals(1, p.step);
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(2, p.step);
        assertEquals(0, p.repeat);
        assertTrue(p.cc);
        // 步骤 3 同步朗读 1 遍
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        // 步骤 4 弄懂原文（确认步）
        assertEquals(3, p.step);
        assertTrue(p.isUserStep());
        assertTrue(p.cc);
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        // 步骤 5 不看原文 3 遍
        assertEquals(4, p.step);
        assertFalse(p.cc);
        assertEquals(PracticeState.ACT_RELOOP, p.onLapComplete(cfg));
        assertEquals(1, p.repeat);
        assertEquals(PracticeState.ACT_RELOOP, p.onLapComplete(cfg));
        assertEquals(2, p.repeat);
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        // 步骤 6 单练难点
        assertEquals(5, p.step);
        assertTrue(p.isUserStep());
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        // 步骤 7 录音对比
        assertEquals(6, p.step);
        assertTrue(p.isUserStep());
        assertEquals(PracticeState.ACT_FINISH, p.onLapComplete(cfg));
        assertEquals(6, p.step);
    }

    @Test public void customLoopCounts() {
        LoopConfig cfg = new LoopConfig();
        assertTrue(cfg.applyPreset("3,1,2,1"));
        PracticeState p = new PracticeState();
        p.reset(2, 0);
        assertEquals(PracticeState.ACT_RELOOP, p.onLapComplete(cfg));
        assertEquals(PracticeState.ACT_RELOOP, p.onLapComplete(cfg));
        assertEquals(2, p.repeat);
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(1, p.step);
        // 小声跟读 1 遍 → 直接进入同步朗读
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(2, p.step);
        // 同步朗读 2 遍
        assertEquals(PracticeState.ACT_RELOOP, p.onLapComplete(cfg));
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(3, p.step);
        // 弄懂原文 1 遍即可 → 脱稿 1 遍
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(4, p.step);
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(5, p.step);
    }

    @Test public void hardDoneTransitions() {
        PracticeState p = new PracticeState();
        p.reset(0, 3);
        p.hardDone();
        assertEquals(4, p.step);
        assertFalse(p.cc);
        assertEquals(0, p.repeat);
        p.reset(0, 5);
        p.hardDone();
        assertEquals(6, p.step);
        assertTrue(p.cc);
        p.reset(0, 2);
        p.hardDone();
        assertEquals(3, p.step);
        p.reset(0, 6);
        p.hardDone();
        assertEquals(6, p.step);
    }

    @Test public void sentenceSwitchAndRecording() {
        PracticeState p = new PracticeState();
        p.reset(17, 2);
        p.nextSentence(18);
        assertEquals(0, p.s);
        assertTrue(p.cc);
        p.prevSentence(18);
        assertEquals(17, p.s);
        p.beginRecording();
        assertEquals(6, p.step);
        assertTrue(p.recording);
        assertFalse(p.isPlayingNow());
        p.endRecording();
        assertFalse(p.recording);
        assertEquals(7, Steps.COUNT);
        assertEquals(450.0, PracticeState.lapDurationMs(360, 0.8f), 1e-6);
        assertEquals(300.0, PracticeState.lapDurationMs(100, 1f), 1e-6);
    }

    // ---------------- AI 模板

    @Test public void aiWordSectionsFull() {
        Model.Video v0 = corpus.videos.get(0);
        QuoteFinder.Quote q = QuoteFinder.find(deck, corpus, v0, 0, "creativity");
        assertNotNull(q);
        WordResolver.WordInfo info = WordResolver.resolve(deck, "creativity");
        List<AiTemplates.Sec> secs = AiTemplates.wordSections(deck, info, q.s, q.si, q.wi);
        assertEquals(6, secs.size());
        assertEquals("① 词义与读音", secs.get(0).h);
        assertEquals("② 词根词缀", secs.get(1).h);
        assertEquals("③ 记忆", secs.get(2).h);
        assertEquals("④ 同根 / 形近词", secs.get(3).h);
        assertEquals("⑤ 在本文原句中的用法", secs.get(4).h);
        assertEquals("⑥ 跟读提示", secs.get(5).h);
        assertTrue(secs.get(0).t.contains("n. 创造性"));
        assertTrue(secs.get(0).t.contains("/ˌkriːeɪˈtɪvəti/"));
        assertTrue(secs.get(1).t.contains("creat：创造"));
        assertTrue(secs.get(1).t.contains("拆解：creat + ive + ity"));
        assertTrue(secs.get(2).t.contains("拆词记忆"));
        assertTrue(secs.get(3).t.contains("creative — "));
        assertTrue(secs.get(4).t.contains("原句：" + q.s.text));
        assertTrue(secs.get(4).t.contains("位置：第 " + (q.si + 1) + " 句"));
        assertTrue(secs.get(5).t.contains("0.8x"));
        assertTrue(secs.get(5).t.contains("记住词根「creat」"));
    }

    @Test public void aiWordSectionsUnknownAndFunc() {
        WordResolver.WordInfo unk = WordResolver.resolve(deck, "zzzzq");
        List<AiTemplates.Sec> us = AiTemplates.wordSections(deck, unk, null, 0, -1);
        assertEquals(1, us.size());
        assertEquals("① 词义与词形", us.get(0).h);
        assertTrue(us.get(0).t.contains("内置词库未收录「zzzzq」"));

        WordResolver.WordInfo the = WordResolver.resolve(deck, "the");
        List<AiTemplates.Sec> ts = AiTemplates.wordSections(deck, the, corpus.videos.get(0).sections[0].sentences[0], 0, 0);
        assertTrue(ts.get(1).t.contains("功能词不做词根拆解"));
        assertTrue(ts.get(3).t.contains("she — ")); // the.s 含 she
        assertTrue(ts.get(5).t.contains("轻读、短促"));
    }

    @Test public void aiSentenceSectionsAndPrompt() {
        // 找一句带预标音变的真实句子
        Model.Section sec = null; Model.Sentence sent = null;
        for (Model.Video v : corpus.videos) { for (Model.Section s : v.sections) { for (Model.Sentence x : s.sentences) {
            if (x.changes.length > 0 && x.chunks.length > 1) { sec = s; sent = x; break; }
        } if (sent != null) break; } if (sent != null) break; }
        assertNotNull(sent);
        List<AiTemplates.Sec> out = AiTemplates.sentSections(deck, sent, sec.wpm);
        assertEquals(5, out.size());
        assertEquals("① 整句与逐词直译", out.get(0).h);
        assertTrue(out.get(0).t.startsWith(sent.text + "\n逐词："));
        assertTrue(out.get(0).t.contains("不是通顺译文"));
        assertEquals("② 意群切分（跟读时按块换气）", out.get(1).h);
        assertTrue(out.get(1).t.startsWith("1. " + sent.chunks[0]));
        assertEquals("③ 关键词（词根 / 记忆）", out.get(2).h);
        assertEquals("④ 语流音变（真实字幕预标）", out.get(3).h);
        assertTrue(out.get(3).t.contains(sent.changes[0].from + " → " + sent.changes[0].type));
        assertEquals("⑤ 跟读建议", out.get(4).h);
        assertTrue(out.get(4).t.contains(sec.wpm + " wpm"));
        assertTrue(out.get(4).t.contains(sent.words.length + " 词"));

        String sentPrompt = AiTemplates.sentPrompt(sent);
        assertTrue(sentPrompt.contains("句子：" + sent.text));
        assertTrue(sentPrompt.contains("词级时间轴：" + sent.words[0].w + "@" + sent.words[0].t + "ms"));
        assertTrue(sentPrompt.contains("显式音变："));
        assertTrue(sentPrompt.contains("学习者水平：B1（TED 语料）"));
        assertTrue(sentPrompt.contains("不评分、不排名"));
        assertTrue(sentPrompt.contains("不超过 220 字"));

        // 无音变 / 无语块的句子
        Model.Sentence simple = corpus.videos.get(0).sections[0].sentences[0];
        List<AiTemplates.Sec> so = AiTemplates.sentSections(deck, simple, -1);
        assertTrue(so.get(so.size() - 2).t.contains("本句没有预标音变") || so.get(so.size() - 2).h.startsWith("④"));
        assertTrue(so.get(so.size() - 1).t.contains("语速 — wpm"));

        WordResolver.WordInfo info = WordResolver.resolve(deck, "creativity");
        String wp = AiTemplates.wordPrompt(info, sent);
        assertTrue(wp.contains("单词：creativity（原形 creativity）"));
        assertTrue(wp.contains("音标 /ˌkriːeɪˈtɪvəti/"));
        assertTrue(wp.contains("词性 n."));
        assertTrue(wp.contains("词典释义：创造性，创造力；创作能力"));
        assertTrue(wp.contains("内置拆解：creat(创造) + ive(… · 形容词后缀)".substring(0, 20)) || wp.contains("内置拆解：creat(创造) + ive("));
        assertTrue(wp.contains("所在原句：" + sent.text));
        assertTrue(wp.contains("不评分、不排名"));
        String up = AiTemplates.wordPrompt(WordResolver.resolve(deck, "zzzzq"), null);
        assertTrue(up.contains("词典释义：（内置词库未收录）"));
        assertTrue(up.contains("内置拆解：无"));
        assertFalse(up.contains("所在原句："));
    }

    // ---------------- 生词本

    @Test public void vocabBookModel() {
        VocabBook vb = new VocabBook();
        assertEquals(0, vb.size());
        assertTrue(vb.toggle("creativity", "今天"));
        assertTrue(vb.contains("creativity"));
        assertEquals(0, vb.get("creativity").st);
        assertEquals(1, vb.newCount());
        assertEquals(0, vb.dueCount());
        vb.put("variety", 2, "昨天");
        assertEquals(1, vb.newCount());   // creativity 仍是新卡
        assertEquals(1, vb.dueCount());   // variety 待复习
        assertFalse(vb.toggle("creativity", "今天"));
        assertEquals(0, vb.newCount());
        vb.put("old", 5, "上周");
        assertEquals(1, vb.dueCount()); // st=5 已掌握，不算待复习
        assertEquals("今天", VocabBook.dueLabel(0));
        assertEquals("1 天后", VocabBook.dueLabel(1));
        assertEquals("3 天后", VocabBook.dueLabel(2));
        assertEquals("7 天后", VocabBook.dueLabel(3));
        assertEquals("15 天后", VocabBook.dueLabel(4));
        assertEquals("已掌握", VocabBook.dueLabel(5));
        assertEquals("已掌握", VocabBook.dueLabel(99));

        VocabBook round = VocabBook.fromJson(vb.toJson());
        assertEquals(2, round.size()); // variety + old
        assertTrue(round.contains("variety"));
        assertFalse(round.toggle("variety", "今天"));
        assertEquals(1, round.size());
        assertEquals(0, VocabBook.fromJson("bad").size());
        assertEquals(0, VocabBook.fromJson(null).size());
    }

    // ---------------- 进度 / 日期 / 统计

    @Test public void progressModelAndWeeks() {
        int today = Dates.daysFromCivil(2026, 12, 21); // 周一
        assertEquals(3, Dates.weekdayMon0(Dates.daysFromCivil(1970, 1, 1)));
        assertEquals(today, Dates.mondayOf(today));
        assertEquals("2026-12-21", Dates.ymd(today));
        assertEquals(today, Dates.parseYmd("2026-12-21"));
        int[] back = Dates.civilFromDays(today);
        assertEquals(2026, back[0]); assertEquals(12, back[1]); assertEquals(21, back[2]);

        Progress p = new Progress();
        assertFalse(p.hasLast());
        p.last.vid = "iG9CE55wbtY"; p.last.sec = 1; p.last.s = 2; p.last.step = 2;
        p.markDone("iG9CE55wbtY", 0);
        p.markDone("iG9CE55wbtY", 0);
        p.markDone("iG9CE55wbtY", 1);
        assertTrue(p.isDone("iG9CE55wbtY", 1));
        assertEquals(2, p.doneCount("iG9CE55wbtY"));
        assertEquals(2, p.totalDoneSections());

        p.addFocus("2026-12-21", 600);
        p.addFocus("2026-12-20", 300); // 周日 → 属于 12-14 那一周
        p.addFocus("2026-12-14", 120);
        p.addFocus("2026-11-01", 60);  // 8 周之外
        assertTrue(p.activeDays() >= 4);
        assertEquals(2, p.streak(today));
        int[] wm = p.weekMinutes(today);
        assertEquals(10, wm[7]); // 本周：600s
        assertEquals(7, wm[6]);  // 上周：300+120=420s → 7min
        assertEquals(0, wm[0]);
        assertTrue(p.toggleReview("How are you"));
        assertTrue(p.inReview("How are you"));
        assertFalse(p.toggleReview("How are you"));
        assertEquals(0, p.reviewCount());

        Progress r = Progress.fromJson(p.toJson());
        assertEquals("iG9CE55wbtY", r.last.vid);
        assertEquals(2, r.last.step);
        assertEquals(2, r.doneCount("iG9CE55wbtY"));
        assertEquals(600, r.focusOn("2026-12-21"));
        assertEquals(1080, r.totalFocusSec());
    }

    // ---------------- 快练 3 步 / 8 周计划 / 基线 / LLM 分段

    @Test public void quickThreeSteps() {
        PracticeState p = new PracticeState();
        LoopConfig cfg = new LoopConfig();
        p.resetQuick(4);
        assertTrue(p.quick);
        assertEquals(4, p.s);
        assertEquals(0, p.step);
        assertEquals("盲听", Steps.quickName(p.step));
        assertFalse(p.cc);
        assertEquals(1, p.stepNo());
        assertEquals(3, p.stepTotal());
        assertEquals(1, p.needLoops(cfg));
        // 盲听 1 遍 → 同步朗读
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(2, p.step);
        assertEquals("同步朗读", Steps.quickName(p.step));
        assertTrue(p.cc);
        assertEquals(2, p.stepNo());
        assertEquals(1, p.needLoops(cfg));
        // 同步朗读 1 遍 → 录音对比（等待录音 / OK）
        assertEquals(PracticeState.ACT_NEXT_STEP, p.onLapComplete(cfg));
        assertEquals(6, p.step);
        assertEquals("录音对比", Steps.quickName(p.step));
        assertTrue(p.cc);
        assertTrue(p.isUserStep());
        assertEquals(3, p.stepNo());
        assertEquals(0, p.needLoops(cfg));
        p.beginRecording();
        assertEquals(6, p.step);
        assertTrue(p.recording);
        p.endRecording();
        assertFalse(p.recording);
        // 快练切句保持快练模式
        p.nextSentence(5);
        assertEquals(0, p.s);
        assertTrue(p.quick);
        // 完整七步不受影响
        assertEquals(2, Steps.quickIndex(6));
        assertEquals(-1, Steps.quickIndex(3));
        assertEquals(0, Steps.quickIndex(0));
        p.reset(0, 0);
        assertFalse(p.quick);
        assertEquals(7, p.stepTotal());
        assertEquals(1, p.stepNo());
    }

    @Test public void progressReviewQueuePlanAndBaseline() {
        int today = Dates.daysFromCivil(2026, 12, 24); // 周四（本周一为 12-21）
        Progress p = new Progress();
        assertEquals(1, p.planWeek(today));
        assertTrue(p.toggleReview("How are you", today));
        assertTrue(p.inReview("How are you"));
        assertEquals(1, p.reviewCount());
        assertEquals(0, p.review.dueCount(today));      // 明天才到期
        assertEquals(1, p.review.dueCount(today + 1));
        assertEquals(1, p.review.get("How are you").dueDay - today);
        assertFalse(p.toggleReview("How are you", today)); // 再点一次移出
        assertEquals(0, p.reviewCount());
        assertTrue(p.toggleReview("How are you", today));
        assertEquals(1, p.reviewCount());

        // 打卡与周目标
        p.addFocus(Dates.ymd(today), 600);
        p.addFocus(Dates.ymd(today - 1), 600);
        p.addFocus(Dates.ymd(today - 2), 300);
        p.addFocus(Dates.ymd(today - 3), 300);
        p.addFocus(Dates.ymd(today - 8), 60);
        p.addFocus(Dates.ymd(today - 9), 60);
        assertEquals(10, p.todayMinutes(today));
        assertEquals(Progress.DAY_TARGET_MIN, 10);
        assertEquals(4, Progress.WEEK_TARGET);
        assertEquals(8, Progress.PLAN_WEEKS);
        assertEquals(4, p.thisWeekDays(today));
        int[] wd = p.weekActiveDays(today);
        assertEquals(8, wd.length);
        assertEquals(4, wd[7]);
        assertEquals(2, wd[6]);
        assertEquals(0, wd[0]);
        assertEquals(2, p.planWeek(today));
        assertEquals(1, p.planWeek(today - 9));

        // 基线采样：每 4 周（28 天）一次
        assertFalse(p.recordBaseline(today, 0, 2, "v")); // 无效语速
        assertTrue(p.recordBaseline(today, 120, 3, "v0"));
        assertNotNull(p.latestBaseline());
        assertNull(p.previousBaseline());
        assertTrue(p.recordBaseline(today, 124, 2, "v0")); // 当天刷新
        assertEquals(1, p.baselines().size());
        assertEquals(124, p.latestBaseline().wpm);
        assertEquals(2, p.latestBaseline().pauses);
        assertFalse(p.recordBaseline(today + 10, 130, 2, "v0")); // 28 天内不追加
        assertEquals(1, p.baselines().size());
        assertTrue(p.recordBaseline(today + 28, 132, 1, "v1"));
        assertEquals(2, p.baselines().size());
        assertEquals(124, p.previousBaseline().wpm);
        assertEquals(132, p.latestBaseline().wpm);
        assertEquals(1, p.latestBaseline().pauses);

        // JSON 往返
        Progress r = Progress.fromJson(p.toJson());
        assertEquals(4, r.thisWeekDays(today));
        assertEquals(2, r.planWeek(today));
        assertEquals(1, r.reviewCount());
        assertEquals(0, r.review.get("How are you").stage);
        assertEquals(today + 1, r.review.get("How are you").dueDay);
        assertEquals(2, r.baselines().size());
        assertEquals(132, r.latestBaseline().wpm);
        assertEquals(124, r.previousBaseline().wpm);
        assertEquals(1, r.latestBaseline().pauses);
        assertEquals(p.review.toJson(), r.review.toJson());

        // 旧版 JSON（review 为字符串数组）迁移：今天加入、明天到期
        Progress legacy = Progress.fromJson("{\"last\":{\"vid\":\"v\",\"sec\":0,\"s\":0,\"step\":0},\"review\":[\"a chunk\",\"another\"]}");
        assertEquals(2, legacy.reviewCount());
        assertTrue(legacy.review.contains("a chunk"));
        assertEquals(0, legacy.review.dueCount(Dates.today()));
        assertEquals(2, legacy.review.dueCount(Dates.today() + 1));
        assertNull(legacy.latestBaseline());
    }

    @Test public void llmSplitSections() {
        List<AiTemplates.Sec> s5 = AiTemplates.splitLlm(false,
                "① 逐词直译：这是逐词翻译。\n② 意群切分：按意群读。\n③ 关键词：creativity 创造力\n④ 语流音变：连读\n⑤ 跟读建议：慢一点");
        assertEquals(5, s5.size());
        assertEquals("① 整句与逐词直译", s5.get(0).h);
        assertEquals("这是逐词翻译。", s5.get(0).t);
        assertEquals("⑤ 跟读建议", s5.get(4).h);
        assertEquals("慢一点", s5.get(4).t);

        List<AiTemplates.Sec> w6 = AiTemplates.splitLlm(true,
                "1. **词义与读音**：n. 创造力\n2. 词根词缀：creat + ive\n3. 记忆：拆词记忆\n4. 同根词：create\n5. 原句用法：作主语\n6. 跟读提示：重读");
        assertEquals(6, w6.size());
        assertEquals("① 词义与读音", w6.get(0).h);
        assertEquals("n. 创造力", w6.get(0).t);
        assertEquals("④ 同根 / 形近词", w6.get(3).h);
        assertEquals("create", w6.get(3).t);
        assertEquals("⑥ 跟读提示", w6.get(5).h);
        assertEquals("重读", w6.get(5).t);

        List<AiTemplates.Sec> w5 = AiTemplates.splitLlm(true,
                "① 词义与词性：n. 创造力\n② 词根词缀：creat\n③ 记忆方法：联想\n④ 在句子中的用法：作宾语\n⑤ 跟读提示：重读");
        assertEquals(5, w5.size());
        assertEquals("④ 在本文原句中的用法", w5.get(3).h);
        assertEquals("作宾语", w5.get(3).t);
        assertEquals("⑤ 跟读提示", w5.get(4).h);

        // 同一行多个编号
        List<AiTemplates.Sec> inl = AiTemplates.splitLlm(false, "① 直译A ② 意群B ③ 关键词C ④ 音变D ⑤ 建议E");
        assertEquals(5, inl.size());
        assertEquals("直译A", inl.get(0).t);
        assertEquals("建议E", inl.get(4).t);

        // 无编号 → 单段
        List<AiTemplates.Sec> plain = AiTemplates.splitLlm(true, "这是一段没有编号的讲解。");
        assertEquals(1, plain.size());
        assertEquals("① 词义与读音", plain.get(0).h);
        assertTrue(plain.get(0).t.contains("没有编号"));

        // 超出模板段数：并入最后一段
        List<AiTemplates.Sec> extra = AiTemplates.splitLlm(false, "① A\n② B\n③ C\n④ D\n⑤ E\n⑥ F");
        assertEquals(5, extra.size());
        assertTrue(extra.get(4).t.contains("E"));
        assertTrue(extra.get(4).t.contains("F"));

        assertEquals(0, AiTemplates.splitLlm(true, "   ").size());
        assertEquals(0, AiTemplates.splitLlm(false, null).size());
        assertEquals("LLM 未配置 · 本地模板输出", AiTemplates.TAG_LOCAL);
        assertEquals("LLM 生成 · gpt-4o-mini", AiTemplates.tagLlm("gpt-4o-mini"));
        assertEquals("LLM 生成", AiTemplates.tagLlm(""));
    }

    @Test public void fmtHelpers() {
        assertEquals("0:00", Fmt.fmtSec(0));
        assertEquals("1:05", Fmt.fmtSec(65));
        assertEquals("0:28", Fmt.fmtMs(28442));
        assertEquals("20:03", Fmt.fmtMs(1203 * 1000));
        assertEquals("Do schools", Fmt.capFirst("do schools"));
        assertEquals("", Fmt.capFirst(""));
        assertEquals("2007-01-07", Fmt.fmtDate("20070107"));
        assertEquals("≤3′", Fmt.durBucket(180));
        assertEquals("3–5′", Fmt.durBucket(181));
        assertEquals("5–10′", Fmt.durBucket(600));
        assertEquals("10–20′", Fmt.durBucket(1200));
        assertEquals("20′+", Fmt.durBucket(1201));
        assertEquals("1h 45m", Fmt.minutesLabel(6300));
        assertEquals("连读 / 弱读", Fmt.join(new String[]{"连读", "弱读"}, " / "));
    }
}
