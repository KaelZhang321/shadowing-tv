package com.fubao.shadow.core;

/**
 * 单词 / 整句 AI 解析的本地模板（未配置 LLM 时的降级输出），
 * 以及发给 LLM 的提示词原文（与原型 v0.7 逐字对齐）。
 */
public final class AiTemplates {
    private AiTemplates() { }

    public static final class Sec {
        public final String h, t;
        public Sec(String h, String t) { this.h = h; this.t = t; }
    }

    private static String safe(String s) { return s == null ? "" : s; }

    // ---------------------------------------------------------------- 单词 6 段

    public static java.util.List<Sec> wordSections(Deck deck, WordResolver.WordInfo info,
                                                   Model.Sentence ctxS, int ctxSi, int ctxWi) {
        java.util.List<Sec> out = new java.util.ArrayList<Sec>(6);
        Deck.Entry e = info == null ? null : info.e;
        if (e == null || e.na) {
            String raw = info == null ? "" : info.raw;
            String t = "内置词库未收录「" + raw + "」。" +
                    (info != null && info.note != null && !info.note.isEmpty() ? ("词形线索：" + info.note + "。") : "") +
                    "它可能是人名 / 地名、专业术语或新词形；结合原句语境理解，或让 LLM 给出构词拆解与例句。";
            out.add(new Sec("① 词义与词形", t));
            return out;
        }
        // ① 词义与读音
        StringBuilder t1 = new StringBuilder();
        if (!e.ps.isEmpty()) t1.append(e.ps).append(' ');
        t1.append(e.zh.isEmpty() ? "—" : e.zh);
        if (!e.p.isEmpty()) t1.append("　/").append(e.p).append('/');
        if (info.note != null && !info.note.isEmpty()) t1.append("\n词形：").append(info.note);
        if (!e.wk.isEmpty()) t1.append("\n弱读 / 语流：").append(e.wk);
        out.add(new Sec("① 词义与读音", t1.toString()));

        // ② 词根词缀
        if (e.r.length > 0) {
            StringBuilder t2 = new StringBuilder();
            for (int i = 0; i < e.r.length; i++) {
                if (i > 0) t2.append('\n');
                t2.append(e.r[i].part).append('：').append(e.r[i].gloss);
            }
            t2.append("\n拆解：");
            for (int i = 0; i < e.r.length; i++) { if (i > 0) t2.append(" + "); t2.append(e.r[i].part); }
            out.add(new Sec("② 词根词缀", t2.toString()));
        } else if (e.fx) {
            out.add(new Sec("② 词根词缀", "功能词不做词根拆解；它的难点不在词义，而在弱读与连读（见上条）。"));
        } else {
            out.add(new Sec("② 词根词缀", "规则词表里没有命中词根（基础词、借词、拟声词或专业术语常见）。可以整体当词块记，或让 LLM 补充词源。"));
        }

        // ③ 记忆（始终给出，保证单词解析固定 6 段）
        if (!e.m.isEmpty()) {
            out.add(new Sec("③ 记忆", e.m));
        } else {
            String head = info != null && info.key != null ? info.key : (info == null ? "" : info.raw);
            StringBuilder t3 = new StringBuilder();
            if (e.fx) t3.append("功能词：不靠词根记，记它的弱读 / 连读与在句中的位置（如 ").append(head).append("）。");
            else t3.append("联想 / 词块记忆：把「").append(head).append("」和词义「").append(e.zh.isEmpty() ? "—" : WordResolver.zhShort(e)).append("」、一个常用搭配绑在一起记。");
            if (!e.wk.isEmpty()) t3.append("\n弱读 / 语流：").append(e.wk);
            out.add(new Sec("③ 记忆", t3.toString()));
        }

        // ④ 同根 / 形近词
        if (e.s.length > 0) {
            StringBuilder t4 = new StringBuilder();
            for (int i = 0; i < e.s.length; i++) {
                if (i > 0) t4.append('\n');
                String sw = e.s[i];
                String k = deck.idx.get(sw);
                Deck.Entry se = deck.words.get(k != null ? k : sw);
                t4.append(sw);
                if (se != null && se.zh != null && !se.zh.isEmpty()) t4.append(" — ").append(WordResolver.zhShort(se));
            }
            out.add(new Sec("④ 同根 / 形近词", t4.toString()));
        } else {
            out.add(new Sec("④ 同根 / 形近词", "内置词库暂未给出同根 / 形近词扩展；可点「相似词」或交给 LLM 补充同族词。"));
        }

        // ⑤ 在本文原句中的用法
        if (ctxS != null && ctxS.words.length > 0) {
            int i = ctxWi >= 0 && ctxWi < ctxS.words.length ? ctxWi : 0;
            String prev = i > 0 ? ctxS.words[i - 1].w : "";
            String next = i < ctxS.words.length - 1 ? ctxS.words[i + 1].w : "";
            String cur = ctxS.words[i].w;
            String pn = WordResolver.posZh(e);
            StringBuilder t5 = new StringBuilder();
            t5.append("原句：").append(ctxS.text);
            t5.append("\n位置：第 ").append(ctxSi + 1).append(" 句 · ")
                    .append(Fmt.fmtMs(ctxS.startMs)).append("–").append(Fmt.fmtMs(ctxS.endMs));
            if (!prev.isEmpty() || !next.isEmpty()) {
                t5.append("\n搭配：… ").append(prev).append(" 【").append(cur).append("】 ").append(next).append(" …");
                if (!pn.isEmpty()) {
                    t5.append("　这里作").append(pn);
                    if (!prev.isEmpty()) t5.append("，紧跟「").append(prev).append("」之后。");
                    else t5.append("。");
                }
            }
            String tw = WordResolver.normWord(cur);
            java.util.List<String> chg = new java.util.ArrayList<String>();
            for (Model.Change c : ctxS.changes) {
                String f = safe(c.from).toLowerCase();
                if (f.isEmpty()) continue;
                String first = f.split(" ")[0];
                if (f.contains(tw) || (!first.isEmpty() && tw.contains(first))) {
                    chg.add(c.from + "（" + c.type + "：" + c.hint + "）");
                }
            }
            if (!chg.isEmpty()) {
                t5.append("\n此处音变：");
                for (int j = 0; j < chg.size(); j++) { if (j > 0) t5.append('；'); t5.append(chg.get(j)); }
                t5.append(" — 读到这个搭配时留意。");
            }
            out.add(new Sec("⑤ 在本文原句中的用法", t5.toString()));
        } else {
            out.add(new Sec("⑤ 在本文原句中的用法",
                    "当前没有关联的原句语境（从语音指令 / 词库直接查词）。进入跟读主屏后在句子里查词，可看到搭配、所在句时间轴与音变提示；配置 LLM 后此处会结合原句用法讲解。"));
        }

        // ⑥ 跟读提示
        if (e.fx) {
            out.add(new Sec("⑥ 跟读提示", "轻读、短促、一带而过（约半拍），重音落在相邻实词上。"));
        } else {
            StringBuilder t6 = new StringBuilder("实词要重读、元音拉满；先用 0.8x 把重音位置读准，再回到 1.0x。");
            String root = coreRootPart(e);
            if (root != null) t6.append("记住词根「").append(root).append("」的读音，派生词重音常落回词根。");
            out.add(new Sec("⑥ 跟读提示", t6.toString()));
        }
        return out;
    }

    /** 找出用于「记住词根」的提示词素：首个非后缀类且长度 ≥ 3 的词素。 */
    private static String coreRootPart(Deck.Entry e) {
        for (Deck.RootPart p : e.r) {
            if (p.part.length() >= 3 && !safe(p.gloss).contains("后缀")) return p.part;
        }
        return null;
    }

    // ---------------------------------------------------------------- 整句 5 段

    public static java.util.List<Sec> sentSections(Deck deck, Model.Sentence s, int secWpm) {
        java.util.List<Sec> out = new java.util.ArrayList<Sec>(5);
        if (s == null) return out;

        // ① 整句与逐词直译
        StringBuilder gloss = new StringBuilder();
        for (int i = 0; i < s.words.length; i++) {
            if (i > 0) gloss.append(' ');
            Model.Word w = s.words[i];
            WordResolver.WordInfo r = WordResolver.resolve(deck, w.w);
            String z = (r.e != null && r.e.zh != null && !r.e.zh.isEmpty()) ? WordResolver.zhShort(r.e) : "";
            gloss.append(w.w);
            if (!z.isEmpty()) gloss.append('(').append(z).append(')');
        }
        out.add(new Sec("① 整句与逐词直译",
                s.text + "\n逐词：" + gloss + "\n（逐词直译由内置词库拼接，只帮助抓大意，不是通顺译文）"));

        // ② 意群切分
        String[] chunks = s.chunks != null && s.chunks.length > 0 ? s.chunks : new String[]{s.text};
        StringBuilder t2 = new StringBuilder();
        for (int i = 0; i < chunks.length; i++) {
            if (i > 0) t2.append('\n');
            t2.append(i + 1).append(". ").append(chunks[i]);
            if (chunks[i].length() > 44) t2.append("（较长，可按逗号再拆）");
        }
        out.add(new Sec("② 意群切分（跟读时按块换气）", t2.toString()));

        // ③ 关键词
        java.util.List<WordResolver.WordInfo> keys = new java.util.ArrayList<WordResolver.WordInfo>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (Model.Word w : s.words) {
            WordResolver.WordInfo r = WordResolver.resolve(deck, w.w);
            if (r.e != null && !r.e.fx && r.key != null && !seen.contains(r.key)) {
                seen.add(r.key); keys.add(r);
            }
        }
        if (!keys.isEmpty()) {
            StringBuilder t3 = new StringBuilder();
            int n = Math.min(6, keys.size());
            for (int i = 0; i < n; i++) {
                if (i > 0) t3.append('\n');
                WordResolver.WordInfo r = keys.get(i);
                t3.append(r.raw);
                if (!r.e.p.isEmpty()) t3.append(" /").append(r.e.p).append('/');
                t3.append(" — ").append(r.e.zh);
                if (r.e.r.length > 0) {
                    t3.append("　[");
                    for (int j = 0; j < r.e.r.length; j++) { if (j > 0) t3.append(" + "); t3.append(r.e.r[j].part); }
                    t3.append(']');
                }
            }
            out.add(new Sec("③ 关键词（词根 / 记忆）", t3.toString()));
        } else {
            out.add(new Sec("③ 关键词（词根 / 记忆）", "本句以功能词 / 基础词为主，没有可拆词根的关键词；跟读时把重音放在实词上，功能词轻读带过。"));
        }

        // ④ 语流音变
        if (s.changes.length > 0) {
            StringBuilder t4 = new StringBuilder();
            for (int i = 0; i < s.changes.length; i++) {
                if (i > 0) t4.append('\n');
                Model.Change c = s.changes[i];
                t4.append(c.from).append(" → ").append(c.type).append('：').append(c.hint);
            }
            out.add(new Sec("④ 语流音变（真实字幕预标）", t4.toString()));
        } else {
            out.add(new Sec("④ 语流音变（真实字幕预标）", "本句没有预标音变；按意群平稳读出即可。"));
        }

        // ⑤ 跟读建议
        StringBuilder t5 = new StringBuilder();
        t5.append("语速 ").append(secWpm > 0 ? String.valueOf(secWpm) : "—").append(" wpm，句长 ")
                .append(s.words.length).append(" 词 / ")
                .append(String.format(java.util.Locale.US, "%.1f", s.durMs / 1000.0)).append(" 秒。");
        if (secWpm >= 165) t5.append(" 偏快：先用 0.8x 跟 2 遍，再回 1.0x。");
        else t5.append(" 中等语速：先按意群停顿读顺，再连起来。");
        t5.append(" 实词重读、功能词弱读；陈述句句尾降调收住。");
        out.add(new Sec("⑤ 跟读建议", t5.toString()));
        return out;
    }

    // ---------------------------------------------------------------- LLM 输出分段

    /** 来源标注：LLM 未配置 / 调用失败时回退本地模板的说明文字。 */
    public static final String TAG_LOCAL = "LLM 未配置 · 本地模板输出";
    /** 来源标注：由在线服务端代理调用 LLM 生成。 */
    public static String tagLlm(String model) {
        return "LLM 生成" + (model == null || model.isEmpty() ? "" : " · " + model);
    }

    /** 单词 6 段标题（LLM 按 6 点回答时）。 */
    public static final String[] WORD_LLM_H6 = {"① 词义与读音", "② 词根词缀", "③ 记忆", "④ 同根 / 形近词", "⑤ 在本文原句中的用法", "⑥ 跟读提示"};
    /** 单词 5 段标题（提示词要求 LLM 按 5 点回答时）。 */
    public static final String[] WORD_LLM_H5 = {"① 词义与读音", "② 词根词缀", "③ 记忆", "④ 在本文原句中的用法", "⑤ 跟读提示"};
    /** 整句 5 段标题（与提示词 5 点一一对应）。 */
    public static final String[] SENT_LLM_H5 = {"① 整句与逐词直译", "② 意群切分", "③ 关键词", "④ 语流音变", "⑤ 跟读建议"};

    private static final java.util.regex.Pattern LLM_MARKER = java.util.regex.Pattern.compile(
            "^\\s*(?:[①②③④⑤⑥⑦⑧⑨⑩]|[1-9]\\s*[.、．)）:：]|[（(]\\s*[1-9]\\s*[)）]|[一二三四五六七八九十]\\s*[、.．]|[-*•·]\\s+)\\s*");

    /**
     * 把 LLM 返回的一段中文解析文本拆成固定段数（单词 5/6 段、整句 5 段），标题统一为界面模板标题。
     * 识别行首编号（① / 1. / (1) / 一、 / - 等）；无编号时整体归入第 ① 段。不为空文本返回空列表。
     */
    public static java.util.List<Sec> splitLlm(boolean word, String text) {
        java.util.List<Sec> out = new java.util.ArrayList<Sec>();
        if (text == null) return out;
        String norm = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (norm.isEmpty()) return out;
        // 同一行里出现多个 ① ② 时也切开
        norm = norm.replaceAll("\\s*(?=[①②③④⑤⑥⑦⑧⑨⑩])", "\n");
        String[] lines = norm.split("\n");
        java.util.List<StringBuilder> bodies = new java.util.ArrayList<StringBuilder>();
        boolean sawMarker = false;
        for (String raw : lines) {
            String line = cleanMd(raw);
            if (line.isEmpty()) continue;
            java.util.regex.Matcher m = LLM_MARKER.matcher(line);
            if (m.find()) {
                sawMarker = true;
                String rest = stripTitle(cleanMd(line.substring(m.end())));
                bodies.add(new StringBuilder(rest));
            } else if (bodies.isEmpty()) {
                bodies.add(new StringBuilder(line));
            } else {
                StringBuilder b = bodies.get(bodies.size() - 1);
                if (b.length() > 0) b.append('\n');
                b.append(line);
            }
        }
        if (bodies.isEmpty()) {
            out.add(new Sec(WORD_LLM_H5[0], norm));
            return out;
        }
        if (!sawMarker && bodies.size() > 1) {
            // 没有任何编号：整段归入 ①
            StringBuilder all = new StringBuilder();
            for (StringBuilder b : bodies) { if (all.length() > 0) all.append('\n'); all.append(b); }
            out.add(new Sec(WORD_LLM_H5[0], all.toString().trim()));
            return out;
        }
        String[] hs = word ? (bodies.size() >= 6 ? WORD_LLM_H6 : WORD_LLM_H5) : SENT_LLM_H5;
        int n = bodies.size();
        int slots = Math.min(n, hs.length);
        for (int i = 0; i < slots; i++) {
            StringBuilder body = new StringBuilder(bodies.get(i).toString().trim());
            if (i == slots - 1 && n > hs.length) {
                // 超出模板段数的内容并入最后一段，不丢信息
                for (int k = hs.length; k < n; k++) {
                    String extra = bodies.get(k).toString().trim();
                    if (extra.isEmpty()) continue;
                    if (body.length() > 0) body.append('\n');
                    body.append(extra);
                }
            }
            out.add(new Sec(hs[i], body.toString()));
        }
        return out;
    }

    /** 去掉 Markdown 强调符（* _ ` #）与首尾空白。 */
    private static String cleanMd(String s) {
        if (s == null) return "";
        String t = s.trim();
        t = t.replaceAll("^[\\s*_`#>]+", "").replaceAll("[\\s*_`]+$", "").trim();
        return t;
    }

    /** 去掉行首短标题（如「词义与读音：」「词义与词性: 」），只保留正文；不像标题则原样返回。 */
    private static String stripTitle(String s) {
        if (s == null) return "";
        String t = s.trim();
        int p = -1;
        for (int i = 0; i < t.length() && i < 18; i++) {
            char c = t.charAt(i);
            if (c == '：' || c == ':') { p = i; break; }
        }
        if (p > 0) {
            String label = t.substring(0, p).replaceAll("[*_`\\s]+", "");
            // 标题不超过 12 个字且不含句读，视为小标题去掉
            if (label.length() <= 12 && !label.matches(".*[，。；,;].*")) {
                String rest = cleanMd(t.substring(p + 1));
                if (!rest.isEmpty()) return rest;
            }
        }
        return t;
    }

    // ---------------------------------------------------------------- 提示词原文

    public static String sentPrompt(Model.Sentence s) {
        if (s == null) return "";
        StringBuilder tl = new StringBuilder();
        for (int i = 0; i < s.words.length; i++) {
            if (i > 0) tl.append(' ');
            tl.append(s.words[i].w).append('@').append(s.words[i].t).append("ms");
        }
        StringBuilder chg = new StringBuilder();
        for (Model.Change c : s.changes) {
            if (chg.length() > 0) chg.append('；');
            chg.append(c.from).append('→').append(c.type);
        }
        return "你是鹦鹉跟读 TV 的英语讲解助手。请用简体中文、口语化、克制（不超过 220 字），按 5 点讲解这句话：" +
                "①逐词直译（只求抓大意）②意群切分 ③关键词（词根词缀 / 记忆点）④语流音变 ⑤跟读建议。不评分、不排名。\n" +
                "句子：" + s.text + "\n词级时间轴：" + tl + "\n显式音变：" + (chg.length() > 0 ? chg : "无") +
                "\n学习者水平：B1（TED 语料）";
    }

    public static String wordPrompt(WordResolver.WordInfo info, Model.Sentence ctxS) {
        Deck.Entry e = (info != null && info.e != null) ? info.e : new Deck.Entry();
        String raw = info == null ? "" : info.raw;
        String key = (info != null && info.key != null) ? info.key : raw;
        StringBuilder b = new StringBuilder();
        b.append("你是鹦鹉跟读 TV 的英语讲解助手。请用简体中文、口语化、克制（不超过 160 字），按 5 点讲解这个单词：")
                .append("①词义与词性 ②词根词缀 ③记忆方法 ④在句子中的用法 ⑤跟读提示（重读 / 弱读）。不评分、不排名。\n")
                .append("单词：").append(raw).append("（原形 ").append(key).append('）');
        if (!e.p.isEmpty()) b.append("　音标 /").append(e.p).append('/');
        if (!e.ps.isEmpty()) b.append("　词性 ").append(e.ps);
        b.append("\n词典释义：").append(e.zh.isEmpty() ? "（内置词库未收录）" : e.zh);
        b.append("\n内置拆解：");
        if (e.r.length > 0) {
            for (int i = 0; i < e.r.length; i++) {
                if (i > 0) b.append(" + ");
                b.append(e.r[i].part).append('(').append(e.r[i].gloss).append(')');
            }
        } else b.append("无");
        if (ctxS != null) b.append("\n所在原句：").append(ctxS.text);
        b.append("\n学习者水平：B1（TED 语料）");
        return b.toString();
    }
}
