package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生词本（localStorage['shadow_vocab'] 的等价物）：词条 key -> {st 间隔档位, at 加入标签}。
 * 间隔档位沿用原型 / Anki 简化节奏：0 今天 / 1 1 天后 / 2 3 天后 / 3 7 天后 / 4 15 天后 / 5 已掌握。
 */
public final class VocabBook {
    public static final class Item {
        public int st;
        public String at;
        public Item(int st, String at) { this.st = st; this.at = at; }
    }

    private final LinkedHashMap<String, Item> map = new LinkedHashMap<String, Item>();
    public static final String[] DUE_LABELS = {"今天", "1 天后", "3 天后", "7 天后", "15 天后", "已掌握"};
    public static final int[] SRS_DAYS = {1, 3, 7, 15};

    public static String dueLabel(int st) {
        int i = Math.max(0, Math.min(5, st));
        return DUE_LABELS[i];
    }

    public static int dueLabelIndex(int st) { return Math.max(0, Math.min(5, st)); }

    public boolean contains(String key) { return map.containsKey(key); }

    public Item get(String key) { return map.get(key); }

    public int size() { return map.size(); }

    public List<String> keys() { return new ArrayList<String>(map.keySet()); }

    /** 切换：不存在则加入（st=0），存在则移出。返回 true 表示加入后存在。 */
    public boolean toggle(String key, String atLabel) {
        if (map.containsKey(key)) { map.remove(key); return false; }
        map.put(key, new Item(0, atLabel == null || atLabel.isEmpty() ? "今天" : atLabel));
        return true;
    }

    public void put(String key, int st, String at) { map.put(key, new Item(st, at)); }

    /** 今日新卡：st == 0 的张数。 */
    public int newCount() {
        int n = 0;
        for (Item it : map.values()) if (it.st <= 0) n++;
        return n;
    }

    /** 今日待复习：st ∈ [1,4] 的张数。 */
    public int dueCount() {
        int n = 0;
        for (Item it : map.values()) if (it.st >= 1 && it.st <= 4) n++;
        return n;
    }

    public String toJson() {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Item> e : map.entrySet()) {
            if (!first) b.append(',');
            first = false;
            b.append('"').append(esc(e.getKey())).append("\":{\"st\":").append(e.getValue().st)
                    .append(",\"at\":\"").append(esc(e.getValue().at == null ? "" : e.getValue().at)).append("\"}");
        }
        return b.append('}').toString();
    }

    public static VocabBook fromJson(String json) {
        VocabBook vb = new VocabBook();
        if (json == null || json.isEmpty()) return vb;
        try {
            Map<String, Object> m = Json.obj(Json.parse(json));
            if (m == null) return vb;
            for (Map.Entry<String, Object> e : m.entrySet()) {
                Map<String, Object> v = Json.obj(e.getValue());
                if (v == null) continue;
                vb.map.put(e.getKey(), new Item(Json.integer(v, "st", 0), Json.str(v, "at", "今天")));
            }
        } catch (RuntimeException ignored) { }
        return vb;
    }

    public static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.toString();
    }

    /** 与 Anki 同步的极小入口占位（v1.0 仅本机持久化）。 */
    public Iterator<Map.Entry<String, Item>> iterator() { return map.entrySet().iterator(); }
}
