package com.fubao.shadow.core;

/**
 * 复读次数配置：四个自动步骤（盲听 / 小声跟读 / 同步朗读 / 不看原文跟读）各自 1–8 遍。
 * 默认 1/2/1/3 = 每句 7 遍（七步法原配方）。
 */
public final class LoopConfig {
    public static final int MIN = 1, MAX = 8;
    private final int[] v = {1, 2, 1, 3}; // listen, mumble, sync, free
    public static final String[] KEYS = {"listen", "mumble", "sync", "free"};

    public static int indexOf(String k) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(k)) return i;
        return -1;
    }

    public int get(String k) { int i = indexOf(k); return i < 0 ? 0 : v[i]; }
    public int get(int i) { return v[i]; }
    public void set(String k, int val) { int i = indexOf(k); if (i >= 0) v[i] = clamp(val); }
    public void set(int i, int val) { v[i] = clamp(val); }
    public void inc(String k, int d) { set(k, get(k) + d); }
    public static int clamp(int x) { return x < MIN ? MIN : (x > MAX ? MAX : x); }
    public int total() { return v[0] + v[1] + v[2] + v[3]; }

    /** 应用预设字符串（如 "1,2,1,3"）；解析失败返回 false。 */
    public boolean applyPreset(String csv) {
        String[] p = csv.split(",");
        if (p.length != 4) return false;
        int[] n = new int[4];
        try { for (int i = 0; i < 4; i++) n[i] = clamp(Integer.parseInt(p[i].trim())); }
        catch (NumberFormatException e) { return false; }
        System.arraycopy(n, 0, v, 0, 4);
        return true;
    }

    public String csv() { return v[0] + "," + v[1] + "," + v[2] + "," + v[3]; }

    public String slash() { return v[0] + " / " + v[1] + " / " + v[2] + " / " + v[3]; }

    public String toJson() {
        return "{\"listen\":" + v[0] + ",\"mumble\":" + v[1] + ",\"sync\":" + v[2] + ",\"free\":" + v[3] + "}";
    }

    public static LoopConfig fromJson(String json) {
        LoopConfig c = new LoopConfig();
        if (json == null || json.isEmpty()) return c;
        try {
            java.util.Map<String, Object> m = Json.obj(Json.parse(json));
            if (m == null) return c;
            for (int i = 0; i < 4; i++) {
                Object o = m.get(KEYS[i]);
                if (o instanceof Number) c.v[i] = clamp(((Number) o).intValue());
            }
        } catch (RuntimeException ignored) { }
        return c;
    }

    public LoopConfig copy() { LoopConfig c = new LoopConfig(); System.arraycopy(v, 0, c.v, 0, 4); return c; }
}
