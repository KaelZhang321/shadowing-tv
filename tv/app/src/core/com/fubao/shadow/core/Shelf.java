package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 在线语料册的筛选逻辑（v1.0 只包含内置真实语料）。 */
public final class Shelf {
    private Shelf() { }

    public static final String ALL = "全部";

    /** 「来源」筛选最多列出的频道数：全量语料下频道可达数百，侧栏只保留课程最多的前 N 个（其余经 全部/主题/分级 可达）。 */
    public static final int CHANNEL_FILTER_TOP = 40;

    /** 来源（频道）：按课程数从多到少取前 14 个；数量相同按首次出现顺序（精选课程频道在前）。 */
    public static List<String> channels(Model.Corpus c) {
        LinkedHashMap<String, Integer> m = new LinkedHashMap<String, Integer>();
        for (Model.Video v : c.videos) {
            Integer n = m.get(v.channel);
            m.put(v.channel, n == null ? 1 : n + 1);
        }
        List<Map.Entry<String, Integer>> es = new ArrayList<Map.Entry<String, Integer>>(m.entrySet());
        Collections.sort(es, new Comparator<Map.Entry<String, Integer>>() {
            @Override public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                return b.getValue().compareTo(a.getValue());
            }
        });
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < es.size() && i < CHANNEL_FILTER_TOP; i++) out.add(es.get(i).getKey());
        return out;
    }

    public static List<String> levels(Model.Corpus c) {
        TreeMap<String, Integer> m = new TreeMap<String, Integer>();
        for (Model.Video v : c.videos) {
            Integer n = m.get(v.level);
            m.put(v.level, n == null ? 1 : n + 1);
        }
        return new ArrayList<String>(m.keySet());
    }

    public static int levelCount(Model.Corpus c, String level) {
        int n = 0;
        for (Model.Video v : c.videos) if (v.level.equals(level)) n++;
        return n;
    }

    public static List<String> topics(Model.Corpus c) {
        LinkedHashSet<String> s = new LinkedHashSet<String>();
        for (Model.Video v : c.videos) { s.add(v.topic); if (v.topics != null) for (String t : v.topics) s.add(t); }
        return new ArrayList<String>(s);
    }

    public static final String[] DURATIONS = {ALL, "≤3′", "3–5′", "5–10′", "10–20′", "20′+"};

    /** 筛选：src = ALL 或频道名；level / dur / topic = ALL 或具体值。 */
    public static List<Model.Video> list(Model.Corpus c, String src, String level, String dur, String topic) {
        List<Model.Video> out = new ArrayList<Model.Video>();
        for (Model.Video v : c.videos) {
            if (src != null && !ALL.equals(src) && !v.channel.equals(src)) continue;
            if (level != null && !ALL.equals(level) && !v.level.equals(level)) continue;
            if (dur != null && !ALL.equals(dur) && !Fmt.durBucket(v.durationSec).equals(dur)) continue;
            if (topic != null && !ALL.equals(topic)) {
                boolean ok = topic.equals(v.topic);
                if (!ok && v.topics != null) for (String t : v.topics) if (topic.equals(t)) { ok = true; break; }
                if (!ok) continue;
            }
            out.add(v);
        }
        return out;
    }
}
