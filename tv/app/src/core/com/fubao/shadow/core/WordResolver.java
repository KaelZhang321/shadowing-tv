package com.fubao.shadow.core;

/** 词形规范化 / 词条解析 / 词性中文（与产品原型 v0.7 的 resolveWord 等逻辑逐条对齐）。 */
public final class WordResolver {
    private WordResolver() { }

    public static final class WordInfo {
        public final String raw;       // 规范化后的词形
        public final String key;       // 命中的词条 key（原形）；未命中为 null
        public final Deck.Entry e;
        public final String note;      // 词形说明（不规则形式 / 词形变化）
        public WordInfo(String raw, String key, Deck.Entry e, String note) {
            this.raw = raw; this.key = key; this.e = e; this.note = note;
        }
    }

    /** 小写、统一撇号、去掉两端非字母（保留词内撇号）。 */
    public static String normWord(String raw) {
        if (raw == null) return "";
        String t = raw.toLowerCase().replace('\u2019', '\'').replace('`', '\'');
        int a = 0, b = t.length();
        while (a < b && !isWordChar(t.charAt(a))) a++;
        while (b > a && !isWordChar(t.charAt(b - 1))) b--;
        return t.substring(a, b);
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || c == '\'';
    }

    private static String lookupKey(Deck deck, String form) {
        if (form == null || form.isEmpty()) return null;
        String k = deck.idx.get(form);
        if (k != null && deck.words.get(k) != null) return k;
        if (deck.words.get(form) != null) return form;
        return null;
    }

    public static WordInfo resolve(Deck deck, String raw) {
        String t = normWord(raw);
        if (t.isEmpty()) return new WordInfo("", null, null, "");
        String direct = lookupKey(deck, t);
        if (direct != null) {
            // 与原型一致：命中 idx[t] 时带 note（不规则形式等）；只命中 words[t] 时无 note
            String note = deck.idx.get(t) != null ? nz(deck.note.get(t)) : "";
            return new WordInfo(t, direct, deck.words.get(direct), note);
        }
        // 词形还原：与原型 resolveWord 的候选顺序一致
        java.util.List<String> cands = new java.util.ArrayList<String>(6);
        if (t.endsWith("'s")) cands.add(t.substring(0, t.length() - 2));
        if (t.endsWith("ies")) cands.add(t.substring(0, t.length() - 3) + "y");
        if (t.endsWith("es")) cands.add(t.substring(0, t.length() - 2));
        if (t.endsWith("s")) cands.add(t.substring(0, t.length() - 1));
        if (t.endsWith("ing")) {
            String b = t.substring(0, t.length() - 3);
            cands.add(b); cands.add(b + "e");
            if (b.length() > 2 && b.charAt(b.length() - 1) == b.charAt(b.length() - 2)) cands.add(b.substring(0, b.length() - 1));
        }
        if (t.endsWith("ed")) {
            String b = t.substring(0, t.length() - 2);
            cands.add(b); cands.add(t.substring(0, t.length() - 1));
            if (b.length() > 2 && b.charAt(b.length() - 1) == b.charAt(b.length() - 2)) cands.add(b.substring(0, b.length() - 1));
        }
        if (t.endsWith("ly")) { String b = t.substring(0, t.length() - 2); cands.add(b); cands.add(b + "e"); }
        if (t.endsWith("er")) { cands.add(t.substring(0, t.length() - 2)); cands.add(t.substring(0, t.length() - 1)); }
        for (String c : cands) {
            if (c == null || c.isEmpty()) continue;
            String k = lookupKey(deck, c);
            if (k != null) return new WordInfo(t, k, deck.words.get(k), "词形变化 → " + k);
        }
        return new WordInfo(t, null, null, "");
    }

    private static String nz(String s) { return s == null ? "" : s; }

    public static boolean isFuncKey(Deck deck, String raw) {
        WordInfo r = resolve(deck, raw);
        return r.e != null && r.e.fx;
    }

    public static String zhShort(Deck.Entry e) {
        if (e == null || e.zh == null || e.zh.isEmpty()) return "";
        String z = e.zh.split("；")[0].split("，")[0];
        return z.length() > 16 ? z.substring(0, 16) : z;
    }

    public static String posZh(Deck.Entry e) {
        if (e == null) return "";
        String ps = e.ps == null ? "" : e.ps;
        if (ps.startsWith("n.")) return "名词";
        if (ps.startsWith("v.")) return "动词";
        if (ps.startsWith("adj.")) return "形容词";
        if (ps.startsWith("adv.")) return "副词";
        if (e.r != null) for (Deck.RootPart p : e.r) {
            String g = p.gloss == null ? "" : p.gloss;
            if (g.contains("名词后缀")) return "名词";
            if (g.contains("形容词后缀")) return "形容词";
            if (g.contains("副词后缀")) return "副词";
            if (g.contains("动词后缀")) return "动词";
        }
        return "";
    }
}
