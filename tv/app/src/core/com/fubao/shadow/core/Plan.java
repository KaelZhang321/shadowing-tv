package com.fubao.shadow.core;

/**
 * 排课策略（纯 Java）：易 / 难交替。
 * 循证设计准则：难度一易一难交替优于恒定难度（Hamada 2012 / 2014）；「下一节」优先选最近的未完成且难度相反的小节。
 */
public final class Plan {
    private Plan() { }

    /**
     * 在可练小节里选「下一节」：
     *  1) 距离当前小节最近的、未完成的、难度不同的小节（易 ↔ 难交替）
     *  2) 若没有相反难度的，退而选最近的未完成小节
     *  3) 全部完成返回 -1
     * done 可为 null（视为都没完成）；curIdx 越界时按 0 处理。
     */
    public static int nextSection(Model.Section[] secs, boolean[] done, int curIdx) {
        if (secs == null || secs.length == 0) return -1;
        int n = secs.length;
        if (curIdx < 0 || curIdx >= n) curIdx = 0;
        if (n == 1) return isDone(done, 0) ? -1 : 0;   // 只有一节：未完成就继续练这节
        String curDiff = secs[curIdx].difficulty;
        for (int d = 1; d < n; d++) {
            int right = curIdx + d, left = curIdx - d;
            if (right < n && !isDone(done, right) && curDiff != null && !curDiff.equals(secs[right].difficulty)) return right;
            if (left >= 0 && !isDone(done, left) && curDiff != null && !curDiff.equals(secs[left].difficulty)) return left;
        }
        for (int d = 1; d < n; d++) {
            int right = curIdx + d, left = curIdx - d;
            if (right < n && !isDone(done, right)) return right;
            if (left >= 0 && !isDone(done, left)) return left;
        }
        return -1;
    }

    private static boolean isDone(boolean[] done, int i) {
        return done != null && i >= 0 && i < done.length && done[i];
    }
}
