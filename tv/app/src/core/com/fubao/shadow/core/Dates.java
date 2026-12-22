package com.fubao.shadow.core;

/** 纯 Java 日期工具（避免 java.time 在 minSdk 21 的兼容问题），供周计划 / 统计分桶使用。 */
public final class Dates {
    private Dates() { }

    /** 公历 y-m-d → 自 1970-01-01 起的天数（Howard Hinnant 算法）。 */
    public static int daysFromCivil(int y, int m, int d) {
        y -= m <= 2 ? 1 : 0;
        int era = (y >= 0 ? y : y - 399) / 400;
        int yoe = y - era * 400;
        int doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    public static int[] civilFromDays(int z) {
        int zz = z + 719468;
        int era = (zz >= 0 ? zz : zz - 146096) / 146097;
        int doe = zz - era * 146097;
        int yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        int y = yoe + era * 400;
        int doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        int mp = (5 * doy + 2) / 153;
        int d = doy - (153 * mp + 2) / 5 + 1;
        int m = mp + (mp < 10 ? 3 : -9);
        y += m <= 2 ? 1 : 0;
        return new int[]{y, m, d};
    }

    /** 0 = 周一 … 6 = 周日（1970-01-01 是周四，即 3）。 */
    public static int weekdayMon0(int days) {
        int w = (days + 3) % 7; // 1970-01-01: (0+3)%7=3 → 周四
        return w < 0 ? w + 7 : w;
    }

    /** 传入日期的周一（同周第一天）。 */
    public static int mondayOf(int days) { return days - weekdayMon0(days); }

    public static String ymd(int days) {
        int[] c = civilFromDays(days);
        return c[0] + "-" + Fmt.pad2(c[1]) + "-" + Fmt.pad2(c[2]);
    }

    public static int parseYmd(String s) {
        if (s == null || s.length() < 10) return Integer.MIN_VALUE;
        try {
            int y = Integer.parseInt(s.substring(0, 4));
            int m = Integer.parseInt(s.substring(5, 7));
            int d = Integer.parseInt(s.substring(8, 10));
            return daysFromCivil(y, m, d);
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE;
        }
    }

    /** 以 2026-12-21（周一）为基准的演示校验用不到；运行时由调用方传入今天。 */
    public static int today() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return daysFromCivil(c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1,
                c.get(java.util.Calendar.DAY_OF_MONTH));
    }
}
