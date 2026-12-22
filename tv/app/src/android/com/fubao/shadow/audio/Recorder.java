package com.fubao.shadow.audio;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;

/**
 * 麦克风录音（AudioRecord PCM 16k / 单声道 / 16bit）→ WAV（运行时写入 app 私有目录，仅本机用户数据）。
 * 同时按 50ms 帧计算能量包络（0..100）、整段 RMS、起音延迟与停顿占比，供第 7 步录音对比做中性反馈。
 */
public final class Recorder {
    public static final int SR = 16000;
    private static final int BLOCK = 800;       // 50ms
    private static final int MAX_MS = 30000;    // 单次录音上限 30s

    public static final class Result {
        public boolean ok;
        public String error = "";
        public String path = "";
        public int durMs;
        public float avgDb = -90f, peakDb = -90f;
        public int[] env = new int[0];
        public int onsetMs = -1;
        public float pauseRatio = 0f;
    }

    private AudioRecord ar;
    private Thread thread;
    private volatile boolean running;
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream(16000 * 2 * 8);
    private final ArrayList<Integer> envList = new ArrayList<Integer>();
    private volatile int maxMs = MAX_MS;
    private volatile int lastMs;
    private volatile int lastLevel;
    private int sourceUsed = -1;
    private String error = "";
    private long t0;

    public boolean isRunning() { return running; }
    public int level() { return lastLevel; }
    public int elapsedMs() { return running ? (int) (SystemClock.uptimeMillis() - t0) : lastMs; }
    public String sourceName() {
        switch (sourceUsed) {
            case MediaRecorder.AudioSource.VOICE_RECOGNITION: return "VOICE_RECOGNITION";
            case MediaRecorder.AudioSource.MIC: return "MIC";
            case MediaRecorder.AudioSource.DEFAULT: return "DEFAULT";
            default: return "-";
        }
    }

    /** 开始录音；失败时 running=false 且 error 有值（不抛异常）。 */
    public boolean start(Context ctx) {
        if (running) return true;
        error = "";
        pcm.reset();
        envList.clear();
        lastMs = 0;
        lastLevel = 0;
        int minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) minBuf = SR * 2 / 5;
        int bufBytes = Math.max(minBuf * 2, SR * 2 / 5);
        int[] sources = {MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.DEFAULT};
        ar = null;
        for (int src : sources) {
            try {
                AudioRecord r = new AudioRecord(src, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
                if (r.getState() == AudioRecord.STATE_INITIALIZED) {
                    try {
                        r.startRecording();
                        if (r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) { ar = r; sourceUsed = src; break; }
                    } catch (Exception ignored) { }
                }
                try { r.release(); } catch (Exception ignored) { }
            } catch (Exception ignored) { }
        }
        if (ar == null) {
            error = "AudioRecord 初始化失败（设备无麦克风或权限未授予）";
            return false;
        }
        final AudioRecord rec = ar;
        running = true;
        t0 = SystemClock.uptimeMillis();
        thread = new Thread(new Runnable() {
            @Override public void run() {
                short[] buf = new short[1600];
                short[] block = new short[BLOCK];
                int bi = 0;
                long sumSq = 0;
                int nSamples = 0;
                try {
                    while (running) {
                        int n = rec.read(buf, 0, buf.length);
                        if (n <= 0) {
                            if (n == AudioRecord.ERROR_INVALID_OPERATION || n == AudioRecord.ERROR_BAD_VALUE) break;
                            continue;
                        }
                        for (int i = 0; i < n && running; i++) {
                            short s = buf[i];
                            block[bi++] = s;
                            sumSq += (long) s * s;
                            if (bi == BLOCK) {
                                double rms = Math.sqrt(sumSq / (double) BLOCK);
                                int lv = rmsToLevel(rms);
                                lastLevel = lv;
                                synchronized (pcm) {
                                    envList.add(lv);
                                    byte[] blk = new byte[BLOCK * 2];
                                    for (int k = 0; k < BLOCK; k++) { blk[k * 2] = (byte) (block[k] & 0xFF); blk[k * 2 + 1] = (byte) ((block[k] >> 8) & 0xFF); }
                                    pcm.write(blk, 0, blk.length);
                                    nSamples += BLOCK;
                                }
                                bi = 0; sumSq = 0; nSamples = 0;
                                lastMs = (int) ((SystemClock.uptimeMillis() - t0));
                                if (lastMs >= maxMs) { running = false; break; }
                            }
                        }
                    }
                    if (bi > 0) {
                        synchronized (pcm) {
                            byte[] tail = new byte[bi * 2];
                            for (int i = 0; i < bi; i++) { tail[i * 2] = (byte) (block[i] & 0xFF); tail[i * 2 + 1] = (byte) ((block[i] >> 8) & 0xFF); }
                            pcm.write(tail, 0, tail.length);
                            envList.add(rmsToLevel(Math.sqrt(sumSq / Math.max(1, bi))));
                        }
                    }
                } catch (Exception e) {
                    error = e.getClass().getSimpleName() + " " + e.getMessage();
                }
            }
        }, "shadow-recorder");
        thread.start();
        return true;
    }

    public int maxMs() { return maxMs; }
    public void setMaxMs(int ms) { maxMs = Math.max(2000, ms); }
    public boolean reachedMax() { return !running || lastMs >= maxMs; }

    /** 结束并落盘为 WAV；返回统计结果。 */
    public Result stop(Context ctx) {
        Result r = new Result();
        if (ar == null) { r.error = error.isEmpty() ? "未在录音" : error; return r; }
        running = false;
        try { if (thread != null) thread.join(1800); } catch (InterruptedException ignored) { }
        try { ar.stop(); } catch (Exception ignored) { }
        try { ar.release(); } catch (Exception ignored) { }
        ar = null;
        thread = null;
        byte[] data;
        int[] env;
        synchronized (pcm) {
            data = pcm.toByteArray();
            env = new int[envList.size()];
            for (int i = 0; i < env.length; i++) env[i] = envList.get(i);
        }
        int samples = data.length / 2;
        if (samples < SR / 8) { r.error = error.isEmpty() ? "录音太短" : error; return r; }
        r.durMs = (int) (samples * 1000L / SR);
        r.env = env;
        // RMS / peak
        double sumSq = 0; int peak = 0;
        for (int i = 0; i + 1 < data.length; i += 2) {
            int v = (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
            sumSq += (double) v * v;
            if (Math.abs(v) > peak) peak = Math.abs(v);
        }
        double rms = Math.sqrt(sumSq / Math.max(1, samples));
        r.avgDb = (float) (20 * Math.log10(Math.max(rms, 1.0) / 32768.0));
        r.peakDb = (float) (20 * Math.log10(Math.max(peak, 1) / 32768.0));
        // 起音延迟 & 停顿占比（阈值为包络 >= 14，约 -36dB 以上）
        int onset = -1, lastLoud = -1;
        for (int i = 0; i < env.length; i++) {
            if (env[i] >= 14) {
                if (onset < 0) {
                    boolean near = (i + 1 < env.length && env[i + 1] >= 14) || (i > 0 && env[i - 1] >= 14);
                    if (near || i == 0) onset = i;
                }
                lastLoud = i;
            }
        }
        r.onsetMs = onset >= 0 ? onset * 50 : -1;
        if (onset >= 0 && lastLoud > onset) {
            int quiet = 0, total = 0;
            for (int i = onset; i <= lastLoud; i++) { total++; if (env[i] < 14) quiet++; }
            r.pauseRatio = total > 0 ? quiet / (float) total : 0f;
        }
        // 落盘
        try {
            File dir = new File(ctx.getFilesDir(), "recordings");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs failed");
            File f = new File(dir, "rec_" + System.currentTimeMillis() + ".wav");
            FileOutputStream fo = new FileOutputStream(f);
            try {
                writeWav(fo, data, SR);
            } finally {
                fo.close();
            }
            r.path = f.getAbsolutePath();
            r.ok = true;
        } catch (Exception e) {
            r.error = "写入录音失败：" + e.getMessage();
        }
        return r;
    }

    public void abort() {
        running = false;
        try { if (thread != null) thread.join(800); } catch (InterruptedException ignored) { }
        if (ar != null) {
            try { ar.stop(); } catch (Exception ignored) { }
            try { ar.release(); } catch (Exception ignored) { }
            ar = null;
        }
        thread = null;
    }

    private static void writeWav(FileOutputStream fo, byte[] pcm, int sr) throws IOException {
        int len = pcm.length;
        byte[] h = new byte[44];
        h[0] = 'R'; h[1] = 'I'; h[2] = 'F'; h[3] = 'F';
        putInt(h, 4, 36 + len);
        h[8] = 'W'; h[9] = 'A'; h[10] = 'V'; h[11] = 'E';
        h[12] = 'f'; h[13] = 'm'; h[14] = 't'; h[15] = ' ';
        putInt(h, 16, 16);
        h[20] = 1; h[21] = 0;                 // PCM
        h[22] = 1; h[23] = 0;                 // mono
        putInt(h, 24, sr);
        putInt(h, 28, sr * 2);
        h[32] = 2; h[33] = 0;                 // block align
        h[34] = 16; h[35] = 0;                // bits
        h[36] = 'd'; h[37] = 'a'; h[38] = 't'; h[39] = 'a';
        putInt(h, 40, len);
        fo.write(h);
        fo.write(pcm);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF); b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF); b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    public static int rmsToLevel(double rms) {
        double db = 20 * Math.log10(Math.max(rms, 1e-5) / 32768.0);
        int v = (int) Math.round((db + 42.0) / 38.0 * 100.0);
        return Math.max(0, Math.min(100, v));
    }

    public static int dbToLevel(float db) {
        int v = Math.round((db + 42f) / 38f * 100f);
        return Math.max(0, Math.min(100, v));
    }
}
