package com.fubao.shadow.core;

/** 在真实语料中为一个词找「原句」：当前小节 → 本视频其它小节 → 全部语料。 */
public final class QuoteFinder {
    private QuoteFinder() { }

    public static final class Quote {
        public Model.Sentence s;
        public Model.Video v;
        public int secIdx, si, wi;   // 小节下标（0 基）、小节内句下标、词下标
        public boolean same;         // 是否在当前小节
        public String src;           // 跨小节/跨视频时的来源说明
    }

    public static Quote find(Deck deck, Model.Video curV, int curSecIdx, String raw) {
        WordResolver.WordInfo info = WordResolver.resolve(deck, raw);
        if (info.raw.isEmpty()) return null;
        return findInfo(deck, curV, curSecIdx, info);
    }

    public static Quote findInfo(Deck deck, Model.Video curV, int curSecIdx, WordResolver.WordInfo info) {
        if (info == null || info.raw.isEmpty()) return null;
        // 1) 当前小节
        if (curV != null && curSecIdx >= 0 && curSecIdx < curV.sections.length) {
            Model.Section sec = curV.sections[curSecIdx];
            for (int si = 0; si < sec.sentences.length; si++) {
                int wi = hit(deck, sec.sentences[si], info);
                if (wi >= 0) {
                    Quote q = new Quote();
                    q.s = sec.sentences[si]; q.v = curV; q.secIdx = curSecIdx; q.si = si; q.wi = wi; q.same = true;
                    return q;
                }
            }
        }
        // 2) 本视频其它小节
        if (curV != null) for (int s2 = 0; s2 < curV.sections.length; s2++) {
            if (s2 == curSecIdx) continue;
            Model.Section sec = curV.sections[s2];
            for (int si = 0; si < sec.sentences.length; si++) {
                int wi = hit(deck, sec.sentences[si], info);
                if (wi >= 0) {
                    Quote q = new Quote();
                    q.s = sec.sentences[si]; q.v = curV; q.secIdx = s2; q.si = si; q.wi = wi; q.same = false;
                    q.src = srcOf(curV, s2);
                    return q;
                }
            }
        }
        // 3) 全部语料
        if (curV != null) {
            // 调用方通过 corpus 版本进入；此方法仅在无 corpus 时扫当前视频
        }
        return null;
    }

    /** 全语料查找（推荐入口）：当前小节 → 本视频其它小节 → 其它视频（按语料顺序）。 */
    public static Quote find(Deck deck, Model.Corpus corpus, Model.Video curV, int curSecIdx, String raw) {
        WordResolver.WordInfo info = WordResolver.resolve(deck, raw);
        if (info.raw.isEmpty()) return null;
        Quote local = findInfo(deck, curV, curSecIdx, info);
        if (local != null && local.same) return local;
        if (local != null) return local; // 本视频其它小节优先于其它视频（原型顺序：先本小节 → 本视频其它小节 → 全部）
        if (corpus != null) for (Model.Video v : corpus.videos) {
            for (int s2 = 0; s2 < v.sections.length; s2++) {
                Model.Section sec = v.sections[s2];
                for (int si = 0; si < sec.sentences.length; si++) {
                    int wi = hit(deck, sec.sentences[si], info);
                    if (wi >= 0) {
                        Quote q = new Quote();
                        q.s = sec.sentences[si]; q.v = v; q.secIdx = s2; q.si = si; q.wi = wi; q.same = false;
                        q.src = srcOf(v, s2);
                        return q;
                    }
                }
            }
        }
        return null;
    }

    private static int hit(Deck deck, Model.Sentence s, WordResolver.WordInfo info) {
        for (int i = 0; i < s.words.length; i++) {
            String nw = WordResolver.normWord(s.words[i].w);
            if (nw.equals(info.raw)) return i;
            if (info.key != null) {
                WordResolver.WordInfo rw = WordResolver.resolve(deck, s.words[i].w);
                if (rw.key != null && rw.key.equals(info.key)) return i;
            }
        }
        return -1;
    }

    public static String srcOf(Model.Video v, int secIdx) {
        String t = Fmt.capFirst(v.title);
        if (t.length() > 26) t = t.substring(0, 26);
        return v.channel + "《" + t + "》· 小节 " + (secIdx + 1);
    }
}
