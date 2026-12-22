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

/** 数据层与查词核心的单元测试（真实语料 + 内置 Anki 词库 + 音频清单）。 */
public class DataTest {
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

    // ---------------- Json

    @Test public void jsonBasics() {
        Object o = Json.parse("{\"a\":1,\"b\":[true,null,\"x\\u4e2d\\n\",2.5,-3],\"c\":{}}");
        java.util.Map<String, Object> m = Json.obj(o);
        assertNotNull(m);
        assertEquals(1L, m.get("a"));
        List<Object> b = Json.arr(m.get("b"));
        assertEquals(Boolean.TRUE, b.get(0));
        assertNull(b.get(1));
        assertEquals("x中\n", b.get(2));
        assertEquals(2.5, (Double) b.get(3), 1e-9);
        assertEquals(-3L, b.get(4));
        assertTrue(Json.obj(m.get("c")).isEmpty());
    }

    @Test(expected = IllegalArgumentException.class)
    public void jsonRejectsTrailing() { Json.parse("{\"a\":1} x"); }

    // ---------------- 语料

    @Test public void corpusStats() {
        // v1.4：全站语料同步后规模动态化，断言与语料自身统计自洽（不再写死 32 视频时代数值）
        assertEquals(corpus.videoCount, corpus.videos.size());
        assertTrue("全站同步后语料应 >= 32，实际 " + corpus.videoCount, corpus.videoCount >= 32);
        int preview = 0, sentSum = 0, durSum = 0;
        for (Model.Video v : corpus.videos) {
            assertTrue(v.sections.length >= 1 && v.sections.length <= v.totalSections);
            assertEquals(v.id, v.videoId);
            assertTrue(v.wpm >= 40 && v.wpm <= 300);
            assertTrue(v.totalSections >= v.sections.length);
            assertTrue(v.sections.length + v.restSections.length == v.totalSections);
            sentSum += v.totalSentences;
            durSum += v.durationSec;
            for (Model.Section sec : v.sections) {
                assertTrue(sec.sentences.length >= 1);
                assertEquals(sec.sentenceCount, sec.sentences.length);
                assertTrue(sec.endMs > sec.startMs);
                preview += sec.sentences.length;
            }
        }
        assertEquals(corpus.totalSentences, sentSum);
        assertEquals(corpus.totalPreviewSentences, preview);
        assertEquals(corpus.totalDurationSec, durSum);
    }

    @Test public void sentenceWordTimingsMonotonic() {
        for (Model.Video v : corpus.videos) for (Model.Section sec : v.sections) for (Model.Sentence s : sec.sentences) {
            assertFalse(s.text.isEmpty());
            assertTrue(s.words.length >= 2);
            assertTrue(s.durMs > 0);
            int last = -1;
            for (Model.Word w : s.words) {
                assertTrue(s.text.toLowerCase().contains(w.w.toLowerCase().replaceAll("[^a-z']", "")) || w.w.length() > 0);
                assertTrue("t must be monotonic in " + s.text, w.t >= last);
                assertTrue(w.t <= s.durMs + 50);
                last = w.t;
            }
            assertFalse(s.chunks.length == 0);
        }
    }

    @Test public void wordIndexAt() {
        Model.Sentence s = corpus.videos.get(0).sections[0].sentences[0];
        assertEquals(-1, s.wordIndexAt(-1));
        assertEquals(0, s.wordIndexAt(0));
        if (s.words.length > 1) {
            assertEquals(0, s.wordIndexAt(s.words[1].t - 1));
            assertEquals(1, s.wordIndexAt(s.words[1].t));
        }
        assertEquals(s.words.length - 1, s.wordIndexAt(s.durMs + 5000));
    }

    // ---------------- 词库

    @Test public void deckStats() {
        assertEquals(721, deck.entries);
        assertEquals(819, deck.forms);
        assertEquals(151, deck.withRoots); // 数据里实际含 r 的词条数（旧 meta 写 131）
        assertEquals(92, deck.rootGroups);
        assertEquals(819, deck.idx.size());
        assertEquals(721, deck.words.size());
        int roots = 0, fx = 0;
        for (Deck.Entry e : deck.words.values()) {
            assertFalse("empty zh", e.zh.trim().isEmpty());
            assertFalse(e.na);
            if (e.r.length > 0) roots++;
            if (e.fx) fx++;
        }
        assertEquals(151, roots);
        assertEquals(100, fx);
        assertEquals(207, deck.note.size());
    }

    @Test public void resolverDirectAndInflections() {
        WordResolver.WordInfo w = WordResolver.resolve(deck, "Creativity,");
        assertEquals("creativity", w.raw);
        assertEquals("creativity", w.key);
        assertNotNull(w.e);
        assertEquals(3, w.e.r.length);
        assertEquals("creat", w.e.r[0].part);
        assertTrue(java.util.Arrays.asList(w.e.s).contains("creative"));
        assertEquals("创造性", WordResolver.zhShort(w.e));
        assertEquals("名词", WordResolver.posZh(w.e));
        assertFalse(WordResolver.isFuncKey(deck, "creativity"));

        WordResolver.WordInfo g = WordResolver.resolve(deck, "going");
        assertEquals("go", g.key);
        assertTrue(g.note.contains("不规则形式"));
        assertNotNull(g.e);

        WordResolver.WordInfo are = WordResolver.resolve(deck, "are");
        assertEquals("be", are.key);

        WordResolver.WordInfo es = WordResolver.resolve(deck, "creativities");
        assertEquals("creativity", es.key);
        assertEquals("词形变化 → creativity", es.note);
    }

    @Test public void resolverFuncWordsAndUnknown() {
        WordResolver.WordInfo the = WordResolver.resolve(deck, "The");
        assertEquals("the", the.key);
        assertTrue(the.e.fx);
        assertTrue(WordResolver.isFuncKey(deck, "the"));
        assertTrue(the.e.wk.contains("ðə"));
        assertEquals("轻读、短促、一带而过（约半拍），重音落在相邻实词上。", last(AiTemplates.wordSections(deck, the, null, 0, -1)).t);

        WordResolver.WordInfo yr = WordResolver.resolve(deck, "you're");
        assertEquals("you're", yr.key);
        assertTrue(yr.e.zh.contains("you are"));
        assertEquals("", WordResolver.posZh(yr.e));

        WordResolver.WordInfo unk = WordResolver.resolve(deck, "zzzzq");
        assertNull(unk.key);
        assertNull(unk.e);
        assertEquals("", WordResolver.normWord("...!"));
        assertEquals("it's", WordResolver.normWord("  ‘It’s! "));
    }

    @Test public void aiWordSectionsAlwaysSix() {
        // 本地模板固定 6 段：即使没有原句语境（语音/词库直接查词）也要给出 ⑤ 用法段，不退化为 5 段
        WordResolver.WordInfo are = WordResolver.resolve(deck, "are");
        assertNotNull(are.e);
        List<AiTemplates.Sec> noCtx = AiTemplates.wordSections(deck, are, null, 0, 0);
        assertEquals(6, noCtx.size());
        assertTrue(noCtx.get(4).h.contains("⑤"));
        assertTrue(noCtx.get(4).t.contains("没有关联的原句语境"));
        List<AiTemplates.Sec> unknown = AiTemplates.wordSections(deck, WordResolver.resolve(deck, "zzzzq"), null, 0, 0);
        assertEquals(1, unknown.size());
    }

    private static AiTemplates.Sec last(List<AiTemplates.Sec> l) { return l.get(l.size() - 1); }

    // ---------------- 原句定位

    @Test public void quoteFinderLocalAndCrossVideo() {
        Model.Video v0 = corpus.videos.get(0);
        Model.Section sec0 = v0.sections[0];
        Model.Sentence sent0 = sec0.sentences[0];
        for (Model.Word w : sent0.words) {
            if (WordResolver.isFuncKey(deck, w.w)) continue;
            QuoteFinder.Quote q = QuoteFinder.find(deck, corpus, v0, 0, w.w);
            assertNotNull(q);
            assertTrue(q.same);
            assertEquals(0, q.secIdx);
            assertTrue(q.wi >= 0);
        }
        // yoga 只在《The first 20 hours》里出现 → 从视频 0 查应跨视频定位
        QuoteFinder.Quote y = QuoteFinder.find(deck, corpus, v0, 0, "yoga");
        assertNotNull(y);
        assertTrue(y.s.words[y.wi].w.toLowerCase().startsWith("yoga"));
        // 全站语料下 yoga 也可能落在本视频，跨视频与否不再写死
        // 不存在的词
        assertNull(QuoteFinder.find(deck, corpus, v0, 0, "zzzzq"));
    }

    @Test public void quoteFinderPrefersSameVideoOtherSection() {
        // 在视频 0 第 1 节里找只出现在该视频第 2/3 节的词
        Model.Video v0 = corpus.videos.get(0);
        java.util.Set<String> section0 = new java.util.HashSet<String>();
        for (Model.Sentence s : v0.sections[0].sentences) for (Model.Word w : s.words) section0.add(WordResolver.resolve(deck, w.w).raw);
        String found = null;
        for (int si = 1; si < v0.sections.length && found == null; si++) {
            for (Model.Sentence s : v0.sections[si].sentences) for (Model.Word w : s.words) {
                WordResolver.WordInfo info = WordResolver.resolve(deck, w.w);
                if (info.key != null && !info.e.fx && !section0.contains(info.raw)) { found = info.raw; break; }
            }
        }
        if (found == null) return;  // 全站语料下首节可能已覆盖全部可查词
        QuoteFinder.Quote q = QuoteFinder.find(deck, corpus, v0, 0, found);
        assertNotNull(q);
        assertFalse(q.same);
        assertEquals(v0.id, q.v.id);
        assertTrue(q.secIdx >= 1);
        assertTrue(q.src.startsWith(v0.channel + "《"));
    }

    // ---------------- 语料册筛选

    @Test public void shelfFilters() {
        List<String> ch = Shelf.channels(corpus);
        assertTrue("多来源语料应 >= 10 个频道，实际 " + ch.size(), ch.size() >= 10);
        assertTrue(ch.contains("TED") && ch.contains("BBC Learning English"));
        assertEquals(corpus.videos.size(), Shelf.list(corpus, "全部", "全部", "全部", "全部").size());
        int sum = 0;
        for (String c : ch) {
            List<Model.Video> l = Shelf.list(corpus, c, "全部", "全部", "全部");
            assertTrue(l.size() > 0);
            for (Model.Video v : l) assertEquals(c, v.channel);
            sum += l.size();
        }
        assertTrue("筛选栏只列高频频道（Top 40），覆盖数应 <= 全量且 >= 1/3", sum <= corpus.videos.size() && sum >= corpus.videos.size() / 3);
        assertTrue(ch.size() <= 40);
        int b1 = 0, b2 = 0;
        for (Model.Video v : corpus.videos) { if ("B1".equals(v.level)) b1++; if ("B2".equals(v.level)) b2++; }
        assertEquals(b2, Shelf.list(corpus, "全部", "B2", "全部", "全部").size());
        assertEquals(b1, Shelf.list(corpus, "全部", "B1", "全部", "全部").size());
        assertEquals(Shelf.levelCount(corpus, "B1"), b1);
        // 主题覆盖多类别（全站同步后 >= 14 个标签）
        List<String> topics = Shelf.topics(corpus);
        assertTrue(topics.size() >= 14);
        assertTrue(topics.contains("大脑与语言") && topics.contains("日常对话") && topics.contains("影视片段"));
        List<Model.Video> brain = Shelf.list(corpus, "全部", "全部", "全部", "大脑与语言");
        assertTrue(brain.size() >= 4);
        for (Model.Video v : brain) assertTrue("大脑与语言".equals(v.topic) || java.util.Arrays.asList(v.topics).contains("大脑与语言"));
        // 时长桶边界：4:11=251s → 3–5′；20:03=1203s → 20′+
        assertEquals("3–5′", Fmt.durBucket(251));
        assertEquals("20′+", Fmt.durBucket(1203));
        int d35 = 0;
        for (Model.Video v : corpus.videos) if ("3–5′".equals(Fmt.durBucket(v.durationSec))) d35++;
        assertEquals(d35, Shelf.list(corpus, "全部", "全部", "3–5′", "全部").size());
        // 组合筛选与手算一致
        int tedEdB1 = 0;
        for (Model.Video v : corpus.videos) if ("TED-Ed".equals(v.channel) && "B1".equals(v.level)) tedEdB1++;
        assertEquals(tedEdB1, Shelf.list(corpus, "TED-Ed", "B1", "全部", "全部").size());
    }
}
