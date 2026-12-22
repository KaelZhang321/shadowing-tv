package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 明日复习队列（高频词块间隔复习，纯 Java，可单测）。
 *
 * 规则对齐原型 v0.7「明日复习队列 / Anki 简化节奏」：
 *  - 在小节小结里加入 → 次日到期（间隔 1 天，stage=0）
 *  - 次日以「原声带读」形式出现；「记住了」推进一档：1 → 3 → 7 → 15 天
 *  - 连续记住 4 轮（stage 达到 4）视为掌握，移出队列
 *  - 「忘了」回退一档并把到期日设为今天（今天可以再听一遍）
 */
public final class ReviewQueue {
    public ReviewQueue() { }

    /** 每次「记住了」后的间隔（天）：加入后先 1 天，之后 3 / 7 / 15 天。 */
    public static final int[] STEP_DAYS = {1, 3, 7, 15};
    /** 连续记住多少轮算掌握并移出队列。 */
    public static final int MASTER_STAGE = 4;

    public static final class Item {
        public String text = "", vid = "";
        public int sec, si, stage, dueDay, addedDay;

        public Item() { }

        public Item(String text, String vid, int sec, int si, int today) {
            this.text = text == null ? "" : text.trim();
            this.vid = vid == null ? "" : vid;
            this.sec = sec; this.si = si;
            this.stage = 0; this.addedDay = today; this.dueDay = today + STEP_DAYS[0];
        }
    }

    private final LinkedHashMap<String, Item> map = new LinkedHashMap<String, Item>();

    private static String key(String text) { return text == null ? "" : text.trim().toLowerCase(java.util.Locale.ROOT); }

    public int size() { return map.size(); }
    public boolean contains(String text) { return !key(text).isEmpty() && map.containsKey(key(text)); }
    public Item get(String text) { return map.get(key(text)); }
    public List<Item> all() { return new ArrayList<Item>(map.values()); }
    public List<String> texts() { return new ArrayList<String>(map.keySet()); }

    /** 加入队列（次日到期）。空文本或已存在返回 false。 */
    public boolean add(String text, String vid, int sec, int si, int today) {
        String k = key(text);
        if (k.isEmpty() || map.containsKey(k)) return false;
        map.put(k, new Item(text, vid, sec, si, today));
        return true;
    }

    public boolean remove(String text) { return map.remove(key(text)) != null; }

    public void clear() { map.clear(); }

    /** 已到期（到期日 ≤ today）的条目，保持加入顺序。 */
    public List<Item> due(int today) {
        List<Item> out = new ArrayList<Item>();
        for (Item it : map.values()) if (it.dueDay <= today) out.add(it);
        return out;
    }

    public int dueCount(int today) { return due(today).size(); }

    /** 距离到期还有几天：0 = 今天 / 已到期；1 = 明天；-1 = 不在队列。 */
    public int daysUntilDue(String text, int today) {
        Item it = get(text);
        if (it == null) return -1;
        return Math.max(0, it.dueDay - today);
    }

    /**
     * 记住了：推进一档（1 → 3 → 7 → 15 天）；达到 MASTER_STAGE 后移出队列。
     * 返回 true 表示已掌握并移出。
     */
    public boolean markDone(String text, int today) {
        Item it = get(text);
        if (it == null) return false;
        it.stage++;
        if (it.stage >= MASTER_STAGE) { map.remove(key(text)); return true; }
        it.dueDay = today + STEP_DAYS[Math.min(it.stage, STEP_DAYS.length - 1)];
        return false;
    }

    /** 忘了：回退一档并把到期日设为今天（今天再听一遍）。 */
    public void markAgain(String text, int today) {
        Item it = get(text);
        if (it == null) return;
        it.stage = Math.max(0, it.stage - 1);
        it.dueDay = today;
    }

    /** 状态标签：今天复习 / 明天复习 / N 天后复习。未入队返回空串。 */
    public String label(String text, int today) {
        Item it = get(text);
        if (it == null) return "";
        int d = it.dueDay - today;
        if (d == 0) return "今天复习";
        if (d < 0) return "待复习";
        if (d == 1) return "明天复习";
        return d + " 天后复习";
    }

    public String toJson() {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Item> e : map.entrySet()) {
            if (!first) b.append(',');
            first = false;
            Item it = e.getValue();
            b.append('"').append(VocabBook.esc(e.getKey())).append("\":{\"t\":\"").append(VocabBook.esc(it.text))
                    .append("\",\"vid\":\"").append(VocabBook.esc(it.vid)).append("\",\"sec\":").append(it.sec)
                    .append(",\"si\":").append(it.si).append(",\"st\":").append(it.stage)
                    .append(",\"due\":").append(it.dueDay).append(",\"add\":").append(it.addedDay).append('}');
        }
        return b.append('}').toString();
    }

    /** 从已解析的 JSON 值（对象）读取队列；传入 null / 非法值返回空队列。 */
    public static ReviewQueue fromObject(Object parsed) {
        ReviewQueue q = new ReviewQueue();
        Map<String, Object> m = Json.obj(parsed);
        if (m == null) return q;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            Map<String, Object> v = Json.obj(e.getValue());
            if (v == null) continue;
            Item it = new Item();
            it.text = Json.str(v, "t");
            it.vid = Json.str(v, "vid");
            it.sec = Json.integer(v, "sec", 0);
            it.si = Json.integer(v, "si", 0);
            it.stage = Json.integer(v, "st", 0);
            it.dueDay = Json.integer(v, "due", 0);
            it.addedDay = Json.integer(v, "add", 0);
            String k = key(it.text);
            if (!k.isEmpty()) q.map.put(k, it);
        }
        return q;
    }

    public static ReviewQueue fromJson(String json) {
        if (json == null || json.isEmpty()) return new ReviewQueue();
        try {
            return fromObject(Json.parse(json));
        } catch (RuntimeException ignored) {
            return new ReviewQueue();
        }
    }
}
