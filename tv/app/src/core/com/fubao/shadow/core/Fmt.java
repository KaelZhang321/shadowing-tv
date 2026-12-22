package com.fubao.shadow.core;

/** 文本 / 时间格式化工具（与原型 fmtSec / fmtMs / capFirst / durBucket 对齐）。 */
public final class Fmt {
    private Fmt() { }

    public static String fmtSec(int sec) {
        if (sec < 0) sec = 0;
        int m = sec / 60, s = sec % 60;
        return m + ":" + (s < 10 ? "0" + s : String.valueOf(s));
    }

    public static String fmtMs(int ms) { return fmtSec(ms / 1000); }

    public static String capFirst(String s) {
        if (s == null || s.isEmpty()) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    public static String durBucket(int sec) {
        if (sec <= 180) return "≤3′";
        if (sec <= 300) return "3–5′";
        if (sec <= 600) return "5–10′";
        if (sec <= 1200) return "10–20′";
        return "20′+";
    }

    /** "20070107" -> "2007-01-07" */
    public static String fmtDate(String d) {
        if (d != null && d.length() == 8) return d.substring(0, 4) + "-" + d.substring(4, 6) + "-" + d.substring(6);
        return d == null ? "" : d;
    }

    public static String pad2(int v) { return v < 10 ? "0" + v : String.valueOf(v); }

    /** 一条斜杠拼接的列表，如 "连读 `弱读"；空列表返回 ""。 */
    public static String join(String[] a, String sep) {
        if (a == null || a.length == 0) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) b.append(sep); b.append(a[i]); }
        return b.toString();
    }

    /** 把秒数规格化到分钟字符串，如 6300 → "1h 45m"（与原型学习记录一致）。 */
    public static String minutesLabel(int totalSec) {
        int mins = Math.round(totalSec / 60f);
        return (mins / 60) + "h " + pad2(mins % 60) + "m";
    }
}
