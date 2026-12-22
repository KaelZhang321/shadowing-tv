package com.fubao.shadow.core;

/**
 * 跟读评分（本地信号模型，纯 Java）。
 *
 * 不是音素级发音评测：只根据录音的能量包络 / 时长 / 停顿 / 音量 / 起音，与原句的词级时间轴
 * 做节奏对照，给出 0–100 的总分与 5 个分项。全部计算在本机完成、不联网、不排名。
 *
 * 评分维度（总分 100）：
 *   节奏同步 30 —— 用户的发声/停顿曲线与原句词级节奏的相关系数
 *   时长完整 20 —— 录音时长与原句时长的贴近度 + 有效发声占比
 *   流利停顿 20 —— 有效发声段内的停顿占比（越低越好）
 *   音量清晰 15 —— 平均音量 + 峰值音量（静音麦克风会被判为无效）
 *   起音响应 15 —— 开口延迟（越接近 0.3–0.6 秒越好）
 */
public final class ShadowScore {
    private ShadowScore() { }

    public static final int MAX_RHYTHM = 30, MAX_COMPLETE = 20, MAX_FLUENCY = 20, MAX_VOLUME = 15, MAX_ONSET = 15;
    public static final int FRAME_MS = 50;
    public static final int VOICE_LEVEL = 14;          // 与 Recorder 包络阈值一致（约 -36.7 dB）
    public static final float MIN_AVG_DB = -56f;

    public static final class Result {
        public boolean valid;
        public int total;
        public String grade = "未检测到人声";
        public int rhythm, complete, fluency, volume, onset;
        public int refDurMs, recDurMs, refWpm, recWpm;
        public float corr;          // 节奏相关系数 0..1
        public float speechRatio;   // 有效发声帧占比
        public float pauseRatio;    // 发声段内停顿占比
        public int pauseCount;      // 句中停顿次数（首尾之间 ≥ 200ms 的静音段）
        public String[] tips = new String[0];
    }

    public static Result score(Model.Sentence s, int recDurMs, int onsetMs, float avgDb, float peakDb,
                               float pauseRatioIn, int[] env) {
        Result r = new Result();
        if (s == null || recDurMs <= 0 || env == null || env.length == 0) {
            r.tips = new String[]{"没有可用的录音数据：请按「开始跟读」重新录一遍。"};
            return r;
        }
        r.refDurMs = Math.max(1, s.durMs);
        r.recDurMs = recDurMs;
        r.refWpm = s.words != null && s.words.length > 0 ? Math.round(s.words.length / (r.refDurMs / 60000f)) : 0;

        int active = 0, first = -1, last = -1;
        for (int i = 0; i < env.length; i++) {
            if (env[i] >= VOICE_LEVEL) {
                active++;
                if (first < 0) first = i;
                last = i;
            }
        }
        r.speechRatio = active / (float) env.length;

        // ---------- 无效录音（静音 / 麦克风不可用）
        if (active < 3 || avgDb <= MIN_AVG_DB || first < 0) {
            r.valid = false;
            r.total = 0;
            r.grade = "未检测到人声";
            r.tips = new String[]{
                    "未检测到清晰人声：请确认电视 / 遥控器麦克风已启用，并靠近麦克风朗读。",
                    "若这台电视没有可用麦克风，可先用「重听原声 → 同步朗读」练节奏，评分页会如实提示。"
            };
            return r;
        }

        int span = last - first + 1;
        int activeInSpan = 0;
        for (int i = first; i <= last; i++) if (env[i] >= VOICE_LEVEL) activeInSpan++;
        float pause = span > 0 ? (span - activeInSpan) / (float) span : Math.max(0f, pauseRatioIn);
        if (pauseRatioIn > 0f && env.length > 0) pause = Math.max(pause, Math.min(1f, pauseRatioIn * 0.5f + pause * 0.5f));
        r.pauseRatio = pause;

        // 句中停顿次数：first..last 之间连续静音 ≥ 4 帧（200ms）记 1 次
        int pc = 0, gap = 0;
        for (int i = first + 1; i < last; i++) {
            if (env[i] < VOICE_LEVEL) { gap++; if (gap == 4) pc++; }
            else gap = 0;
        }
        r.pauseCount = pc;

        // ---------- 原句参考节奏（50ms 帧；每个词占 [t_i, t_{i+1}) 的 72%，留出词间缝）
        int refFrames = Math.max(1, Math.round(r.refDurMs / (float) FRAME_MS));
        float[] refMask = referenceRhythm(s, refFrames);

        // 把用户的包络从 first..last 重采样到 refFrames，再做相关系数
        float[] user = new float[refFrames];
        for (int k = 0; k < refFrames; k++) {
            float pos = refFrames == 1 ? first : first + (last - first) * (k / (float) (refFrames - 1));
            int idx = Math.max(0, Math.min(env.length - 1, Math.round(pos)));
            float v = Math.max(0f, Math.min(1f, (env[idx] - VOICE_LEVEL) / 50f));
            user[k] = v;
        }
        r.corr = Math.max(0f, Math.min(1f, pearson(refMask, user)));
        r.rhythm = Math.round(MAX_RHYTHM * r.corr);

        // ---------- 时长完整
        float ratio = recDurMs / (float) r.refDurMs;
        float durScore;
        if (ratio >= 0.80f && ratio <= 1.35f) durScore = 1f;
        else if (ratio < 0.80f) durScore = clamp(1f - (0.80f - ratio) / 0.55f);
        else durScore = clamp(1f - (ratio - 1.35f) / 0.90f);
        float covScore = clamp((r.speechRatio - 0.12f) / 0.50f);
        r.complete = Math.round(MAX_COMPLETE * (0.60f * durScore + 0.40f * covScore));
        r.recWpm = s.words != null && s.words.length > 0 && recDurMs > 0 ? Math.round(s.words.length / (recDurMs / 60000f)) : 0;

        // ---------- 流利停顿
        float fl = clamp(1f - (pause - 0.22f) / 0.60f);
        r.fluency = Math.round(MAX_FLUENCY * fl);

        // ---------- 音量清晰
        float vAvg = clamp((avgDb + 52f) / 24f);
        float vPeak = clamp((peakDb + 40f) / 26f);
        r.volume = Math.round(MAX_VOLUME * (0.65f * vAvg + 0.35f * vPeak));

        // ---------- 起音响应
        float on = onsetMs < 0 ? 0f : clamp(1f - Math.max(0, onsetMs - 350) / 1800f);
        r.onset = Math.round(MAX_ONSET * on);

        r.valid = true;
        r.total = clampInt(r.rhythm + r.complete + r.fluency + r.volume + r.onset, 0, 100);
        r.grade = r.total >= 90 ? "优秀" : r.total >= 80 ? "良好" : r.total >= 65 ? "合格" : "需加强";

        // ---------- 反馈建议（最多 3 条）
        java.util.ArrayList<String> tips = new java.util.ArrayList<String>();
        if (r.rhythm < MAX_RHYTHM * 0.62f) tips.add("节奏：发声 / 停顿位置和原句错开较多，先「重听原声」跟着拍子打节奏，再开口跟读。");
        if (r.complete < MAX_COMPLETE * 0.65f) {
            tips.add(ratio < 0.80f ? "完整度：录音比原句短不少，可能没读完就停了，试着把整句读完。"
                    : "完整度：录音比原句长（或拖音），尽量贴近原句时长与速度。");
        }
        if (r.fluency < MAX_FLUENCY * 0.62f) tips.add("流利度：句中停顿偏多，把词块连起来读，减少词与词之间的停顿。");
        if (r.volume < MAX_VOLUME * 0.60f) tips.add("音量：声音偏小或离麦克风远，靠近麦克风并提高一点音量。");
        if (r.onset < MAX_ONSET * 0.60f) tips.add("起音：开口偏慢，听完原声后尽快跟上；可先听 2 遍再录。");
        if (tips.isEmpty()) tips.add(r.total >= 90 ? "节奏、完整度与流利度都很稳，保持这个状态再跟 2 遍。" : "整体不错，继续注意重读词和句末语调，再跟一遍会更稳。");
        while (tips.size() > 3) tips.remove(tips.size() - 1);
        r.tips = tips.toArray(new String[tips.size()]);
        return r;
    }

    /** 原句参考节奏掩码：词起点到下一个词起点之间的 72% 视为发声帧（0/1）。 */
    public static float[] referenceRhythm(Model.Sentence s, int frames) {
        float[] m = new float[Math.max(1, frames)];
        if (s.words == null || s.words.length == 0) {
            if (s.durMs > 0) for (int i = 0; i < m.length; i++) m[i] = 1f;
            return m;
        }
        int dur = Math.max(1, s.durMs);
        for (int i = 0; i < s.words.length; i++) {
            int start = Math.max(0, Math.min(dur, s.words[i].t));
            int next = i + 1 < s.words.length ? s.words[i + 1].t : dur;
            int end = Math.max(start + 1, Math.min(dur, next));
            float occ = i + 1 < s.words.length ? 0.72f : 1.0f; // 末词读到句尾
            int from = (int) Math.floor(start * frames / (float) dur);
            int to = (int) Math.ceil((start + (end - start) * occ) * frames / (float) dur);
            if (to <= from) to = from + 1;
            for (int k = from; k < to && k < m.length; k++) m[k] = 1f;
        }
        return m;
    }

    private static float pearson(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        if (n <= 1) return 0f;
        double ma = 0, mb = 0;
        for (int i = 0; i < n; i++) { ma += a[i]; mb += b[i]; }
        ma /= n; mb /= n;
        double num = 0, da = 0, db = 0;
        for (int i = 0; i < n; i++) {
            double x = a[i] - ma, y = b[i] - mb;
            num += x * y; da += x * x; db += y * y;
        }
        if (da < 1e-9 || db < 1e-9) return 0f;
        return (float) (num / Math.sqrt(da * db));
    }

    private static float clamp(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }
    private static int clampInt(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }
}
