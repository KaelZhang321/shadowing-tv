package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 学习进度持久化模型：上次位置、已完成小节、每日专注秒数、复习队列（ReviewQueue）、
 * 8 周计划 / 每周目标与基线采样（语速 wpm、句中停顿次数）。
 */
public final class Progress {
    /** 每周至少跟读 4 次（循证设计准则：每周 ≥ 4 次、每次 ≥ 10 分钟、持续 8 周）。 */
    public static final int WEEK_TARGET = 4;
    /** 每次至少 10 分钟。 */
    public static final int DAY_TARGET_MIN = 10;
    /** 8 周计划。 */
    public static final int PLAN_WEEKS = 8;
    /** 每 4 周重做一次基线任务。 */
    public static final int BASELINE_EVERY_DAYS = 28;

    public static final class Last {
        public String vid = "";
        public int sec, s, step;
    }

    /** 一次基线采样：最近一次跟读的语速（wpm）与句中停顿次数。 */
    public static final class Baseline {
        public int day, wpm, pauses;
        public String vid = "";
    }

    public Last last = new Last();
    private final Map<String, TreeSet<Integer>> done = new LinkedHashMap<String, TreeSet<Integer>>();
    private final Map<String, Integer> focus = new LinkedHashMap<String, Integer>();
    public final ReviewQueue review = new ReviewQueue();
    private final List<Baseline> baselines = new ArrayList<Baseline>();

    public boolean hasLast() { return last.vid != null && !last.vid.isEmpty(); }

    public void markDone(String vid, int sec) {
        TreeSet<Integer> set = done.get(vid);
        if (set == null) { set = new TreeSet<Integer>(); done.put(vid, set); }
        set.add(sec);
    }

    public boolean isDone(String vid, int sec) {
        TreeSet<Integer> set = done.get(vid);
        return set != null && set.contains(sec);
    }

    public int doneCount(String vid) {
        TreeSet<Integer> set = done.get(vid);
        return set == null ? 0 : set.size();
    }

    public int totalDoneSections() {
        int n = 0;
        for (TreeSet<Integer> s : done.values()) n += s.size();
        return n;
    }

    public List<Integer> doneList(String vid) {
        TreeSet<Integer> set = done.get(vid);
        return set == null ? new ArrayList<Integer>() : new ArrayList<Integer>(set);
    }

    /** 累加某天（yyyy-MM-dd）的专注秒数。 */
    public void addFocus(String ymd, int sec) {
        if (sec <= 0) return;
        Integer old = focus.get(ymd);
        focus.put(ymd, (old == null ? 0 : old) + sec);
    }

    public int focusOn(String ymd) {
        Integer v = focus.get(ymd);
        return v == null ? 0 : v;
    }

    public int totalFocusSec() {
        int n = 0;
        for (int v : focus.values()) n += v;
        return n;
    }

    public int activeDays() { return focus.size(); }

    /** 截止 today 的连续打卡天数（今天没练则从昨天起算）。 */
    public int streak(int todayDays) {
        int d = todayDays;
        if (focusOn(Dates.ymd(d)) <= 0) d--;
        int n = 0;
        while (focusOn(Dates.ymd(d)) > 0) { n++; d--; }
        return n;
    }

    /** 最近 8 周（周一为一周起点，索引 0 最旧，7 为本周）的专注分钟数。 */
    public int[] weekMinutes(int todayDays) {
        int mon = Dates.mondayOf(todayDays);
        int[] out = new int[8];
        for (int w = 0; w < 8; w++) {
            int start = mon - (7 - w) * 7;
            int sum = 0;
            for (int i = 0; i < 7; i++) sum += focusOn(Dates.ymd(start + i));
            out[w] = Math.round(sum / 60f);
        }
        return out;
    }

    /** 最近 8 周（索引 0 最旧，7 为本週）每周有专注记录的天数（周目标 ≥ WEEK_TARGET 次）。 */
    public int[] weekActiveDays(int todayDays) {
        int mon = Dates.mondayOf(todayDays);
        int[] out = new int[8];
        for (int w = 0; w < 8; w++) {
            int start = mon - (7 - w) * 7;
            int n = 0;
            for (int i = 0; i < 7; i++) if (focusOn(Dates.ymd(start + i)) > 0) n++;
            out[w] = n;
        }
        return out;
    }

    /** 本周（周一至今）已练习天数；达到 WEEK_TARGET 即完成本周目标。 */
    public int thisWeekDays(int todayDays) { return weekActiveDays(todayDays)[7]; }

    public int todayMinutes(int todayDays) { return Math.round(focusOn(Dates.ymd(todayDays)) / 60f); }

    /** 8 周计划进行到第几周（1..8）：从第一次有专注记录的那天所在周算第 1 周。 */
    public int planWeek(int todayDays) {
        int first = Integer.MAX_VALUE;
        for (String k : focus.keySet()) {
            int d = Dates.parseYmd(k);
            if (d > 0 && d <= todayDays && d < first) first = d;
        }
        if (first == Integer.MAX_VALUE) return 1;
        int w = (todayDays - first) / 7 + 1;
        return Math.max(1, Math.min(PLAN_WEEKS, w));
    }

    // ------------------------------------------------------------ 基线采样

    public List<Baseline> baselines() { return new ArrayList<Baseline>(baselines); }

    public Baseline latestBaseline() { return baselines.isEmpty() ? null : baselines.get(baselines.size() - 1); }

    /** 上一次基线（用于「第 4 周基线对比」的旧值）；只有一次采样时返回 null。 */
    public Baseline previousBaseline() { return baselines.size() < 2 ? null : baselines.get(baselines.size() - 2); }

    /**
     * 记录一次基线采样：只接受有效语速（wpm > 0），且距上次采样 ≥ 28 天（首次立即记录）。
     * 返回 true 表示已记录（或刷新了当天已有的采样）。
     */
    public boolean recordBaseline(int todayDays, int wpm, int pauses, String vid) {
        if (wpm <= 0) return false;
        Baseline lb = latestBaseline();
        if (lb != null) {
            if (lb.day == todayDays) { lb.wpm = wpm; lb.pauses = pauses; lb.vid = vid == null ? "" : vid; return true; }
            if (todayDays - lb.day < BASELINE_EVERY_DAYS) return false;
        }
        Baseline b = new Baseline();
        b.day = todayDays; b.wpm = wpm; b.pauses = Math.max(0, pauses); b.vid = vid == null ? "" : vid;
        baselines.add(b);
        if (baselines.size() > 16) baselines.remove(0);
        return true;
    }

    // ------------------------------------------------------------ 复习队列（兼容旧接口）

    /** 旧接口：按今天加入/移出复习队列（加入后次日到期）。 */
    public boolean toggleReview(String chunk) { return toggleReview(chunk, Dates.today()); }

    public boolean toggleReview(String chunk, int todayDays) {
        if (chunk == null) return false;
        if (review.contains(chunk)) { review.remove(chunk); return false; }
        return review.add(chunk, last.vid, last.sec, 0, todayDays);
    }

    public boolean inReview(String chunk) { return review.contains(chunk); }

    public int reviewCount() { return review.size(); }

    public List<String> reviewList() { return review.texts(); }

    // ------------------------------------------------------------ JSON

    public String toJson() {
        StringBuilder b = new StringBuilder(320);
        b.append("{\"last\":{\"vid\":\"").append(VocabBook.esc(last.vid)).append("\",\"sec\":").append(last.sec)
                .append(",\"s\":").append(last.s).append(",\"step\":").append(last.step).append("},\"done\":{");
        boolean f1 = true;
        for (Map.Entry<String, TreeSet<Integer>> e : done.entrySet()) {
            if (!f1) b.append(',');
            f1 = false;
            b.append('"').append(VocabBook.esc(e.getKey())).append("\":[");
            boolean f2 = true;
            for (Integer i : e.getValue()) { if (!f2) b.append(','); f2 = false; b.append(i); }
            b.append(']');
        }
        b.append("},\"focus\":{");
        boolean f3 = true;
        for (Map.Entry<String, Integer> e : focus.entrySet()) {
            if (!f3) b.append(',');
            f3 = false;
            b.append('"').append(VocabBook.esc(e.getKey())).append("\":").append(e.getValue());
        }
        b.append("},\"review\":").append(review.toJson());
        b.append(",\"baselines\":[");
        for (int i = 0; i < baselines.size(); i++) {
            if (i > 0) b.append(',');
            Baseline x = baselines.get(i);
            b.append("{\"d\":").append(x.day).append(",\"wpm\":").append(x.wpm).append(",\"p\":").append(x.pauses)
                    .append(",\"vid\":\"").append(VocabBook.esc(x.vid)).append("\"}");
        }
        return b.append("]}").toString();
    }

    public static Progress fromJson(String json) {
        Progress p = new Progress();
        if (json == null || json.isEmpty()) return p;
        try {
            Map<String, Object> m = Json.obj(Json.parse(json));
            if (m == null) return p;
            Map<String, Object> l = Json.obj(m.get("last"));
            if (l != null) {
                p.last.vid = Json.str(l, "vid");
                p.last.sec = Json.integer(l, "sec", 0);
                p.last.s = Json.integer(l, "s", 0);
                p.last.step = Json.integer(l, "step", 0);
            }
            Map<String, Object> d = Json.obj(m.get("done"));
            if (d != null) for (Map.Entry<String, Object> e : d.entrySet()) {
                TreeSet<Integer> set = new TreeSet<Integer>();
                List<Object> a = Json.arr(e.getValue());
                if (a != null) for (Object o : a) if (o instanceof Number) set.add(((Number) o).intValue());
                p.done.put(e.getKey(), set);
            }
            Map<String, Object> f = Json.obj(m.get("focus"));
            if (f != null) for (Map.Entry<String, Object> e : f.entrySet()) {
                if (e.getValue() instanceof Number) p.focus.put(e.getKey(), ((Number) e.getValue()).intValue());
            }
            Object rv = m.get("review");
            if (rv instanceof Map) {
                // 新版：{"text": {t,vid,sec,si,st,due,add}}
                ReviewQueue q = ReviewQueue.fromObject(rv);
                p.review.clear();
                copyInto(q, p.review);
            } else if (rv instanceof List) {
                // 旧版（v1.1.0 及以前）：["chunk", ...] 字符串集合 → 迁移为「今天加入、明天到期」
                int today = Dates.today();
                for (Object o : (List<?>) rv) if (o != null) p.review.add(String.valueOf(o), "", 0, 0, today);
            }
            List<Object> bl = Json.arr(m.get("baselines"));
            if (bl != null) for (Object o : bl) {
                Map<String, Object> bm = Json.obj(o);
                if (bm == null) continue;
                Baseline x = new Baseline();
                x.day = Json.integer(bm, "d", 0);
                x.wpm = Json.integer(bm, "wpm", 0);
                x.pauses = Json.integer(bm, "p", 0);
                x.vid = Json.str(bm, "vid");
                if (x.wpm > 0) p.baselines.add(x);
            }
        } catch (RuntimeException ignored) { }
        return p;
    }

    private static void copyInto(ReviewQueue from, ReviewQueue to) {
        for (ReviewQueue.Item it : from.all()) {
            // 以「添加日」作为基准日还原到期日（ReviewQueue.add 固定 due = today + 1）
            to.add(it.text, it.vid, it.sec, it.si, it.addedDay);
            ReviewQueue.Item n = to.get(it.text);
            if (n != null) { n.stage = it.stage; n.dueDay = it.dueDay; }
        }
    }
}
