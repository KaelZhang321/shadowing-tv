package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 内置 Anki 词库（data/anki_deck.json 的轻量模型）。 */
public final class Deck {
    public static final class RootPart {
        public final String part, gloss, kind;
        public RootPart(String part, String gloss, String kind) { this.part = part; this.gloss = gloss; this.kind = kind; }
    }

    public static final class Entry {
        public String zh = "", p = "", d = "", ps = "", m = "", wk = "";
        public boolean fx, na;
        public RootPart[] r = new RootPart[0];
        public String[] s = new String[0];
    }

    public int entries, forms, withRoots, rootGroups;
    public final Map<String, Entry> words = new HashMap<String, Entry>();
    public final Map<String, String> idx = new HashMap<String, String>();
    public final Map<String, String> note = new HashMap<String, String>();

    public Entry entryByKey(String key) { return key == null ? null : words.get(key); }

    /** 某个词形在 idx 里对应的词条（无则 null）。 */
    public Entry entryByForm(String form) {
        String k = idx.get(form);
        if (k != null) { Entry e = words.get(k); if (e != null) return e; }
        return words.get(form);
    }

    public static Deck parse(String json) {
        Map<String, Object> root = Json.obj(Json.parse(json));
        Map<String, Object> meta = Json.obj(root.get("meta"));
        Deck d = new Deck();
        d.entries = Json.integer(meta, "entries", 0);
        d.forms = Json.integer(meta, "forms", 0);
        d.withRoots = Json.integer(meta, "withRoots", 0);
        d.rootGroups = Json.integer(meta, "rootGroups", 0);

        Map<String, Object> idx = Json.obj(root.get("idx"));
        if (idx != null) for (Map.Entry<String, Object> en : idx.entrySet()) {
            if (en.getValue() != null) d.idx.put(en.getKey(), String.valueOf(en.getValue()));
        }
        Map<String, Object> notes = Json.obj(root.get("note"));
        if (notes != null) for (Map.Entry<String, Object> en : notes.entrySet()) {
            if (en.getValue() != null) d.note.put(en.getKey(), String.valueOf(en.getValue()));
        }
        Map<String, Object> words = Json.obj(root.get("words"));
        int actualRoots = 0;
        if (words != null) for (Map.Entry<String, Object> en : words.entrySet()) {
            Map<String, Object> w = Json.obj(en.getValue());
            Entry e = new Entry();
            e.zh = Json.str(w, "zh");
            e.p = Json.str(w, "p");
            e.d = Json.str(w, "d");
            e.ps = Json.str(w, "ps");
            e.m = Json.str(w, "m");
            e.wk = Json.str(w, "wk");
            e.fx = Json.bool(w, "fx");
            e.na = Json.bool(w, "na");
            List<Object> rs = Json.arr(w.get("r"));
            if (rs != null && !rs.isEmpty()) {
                List<RootPart> parts = new ArrayList<RootPart>(rs.size());
                for (Object ro : rs) {
                    List<Object> ra = Json.arr(ro);
                    if (ra == null || ra.isEmpty()) continue;
                    String p0 = ra.size() > 0 && ra.get(0) != null ? String.valueOf(ra.get(0)) : "";
                    String g0 = ra.size() > 1 && ra.get(1) != null ? String.valueOf(ra.get(1)) : "";
                    String k0 = ra.size() > 2 && ra.get(2) != null ? String.valueOf(ra.get(2)) : "";
                    parts.add(new RootPart(p0, g0, k0));
                }
                e.r = parts.toArray(new RootPart[parts.size()]);
            }
            e.s = Json.strArray(w, "s");
            d.words.put(en.getKey(), e);
            if (e.r.length > 0) actualRoots++;
        }
        if (d.entries == 0) d.entries = d.words.size();
        // 以数据实际条目为准（meta.withRoots 曾按旧口径统计）
        d.withRoots = actualRoots;
        return d;
    }
}
