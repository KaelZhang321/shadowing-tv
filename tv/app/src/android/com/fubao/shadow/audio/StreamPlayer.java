package com.fubao.shadow.audio;

import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.SystemClock;

/**
 * 在线音频流播放器（MediaPlayer 流式播放 HTTP 直链；不落地任何媒体文件）。
 * 每次 open() 新建 MediaPlayer，回调携带 token 以便上层丢弃过期事件。
 */
public final class StreamPlayer {
    public interface Listener {
        void onPrepared(int token, int prepareMs);
        void onCompletion(int token);
        void onError(int token, String msg);
    }

    private MediaPlayer mp;
    private Listener listener;
    private int token;
    private boolean prepared;
    private long prepareStart;
    private float pendingSpeed = 1f;

    public boolean isPrepared() { return prepared && mp != null; }
    public int token() { return token; }

    public void open(String url, Listener l) {
        release();
        token++;
        listener = l;
        prepared = false;
        pendingSpeed = 1f;
        prepareStart = SystemClock.uptimeMillis();
        final int tk = token;
        try {
            mp = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= 21) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            } else {
                //noinspection deprecation
                mp.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
            }
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer m) {
                    if (tk != token) return;
                    prepared = true;
                    int ms = (int) (SystemClock.uptimeMillis() - prepareStart);
                    if (listener != null) listener.onPrepared(tk, ms);
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer m) {
                    if (tk != token) return;
                    if (listener != null) listener.onCompletion(tk);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer m, int what, int extra) {
                    if (tk != token) return true;
                    prepared = false;
                    if (listener != null) listener.onError(tk, "what=" + what + " extra=" + extra);
                    return true;
                }
            });
            mp.setDataSource(url);
            mp.prepareAsync();
        } catch (Exception e) {
            prepared = false;
            if (tk == token && listener != null) listener.onError(tk, e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    /** 跳到指定毫秒并开始播放（speed 在开始后应用，避免暂停态 setPlaybackParams 自动起播的兼容问题）。 */
    public void startAt(int ms, float speed) {
        if (!isPrepared()) return;
        pendingSpeed = speed;
        long t0 = SystemClock.uptimeMillis();
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                // API 26+：异步 seek（不阻塞主线程），随后 start；MediaPlayer 会在 seek 完成后从目标位置起播
                mp.seekTo(Math.max(0, ms), MediaPlayer.SEEK_CLOSEST_SYNC);
                mp.start();
            } else {
                mp.seekTo(Math.max(0, ms));
                mp.start();
            }
            if (Math.abs(speed - 1f) > 0.01f) applySpeed(speed);
            lastStartCallMs = (int) (SystemClock.uptimeMillis() - t0);
        } catch (Exception e) {
            lastStartError = e.getClass().getSimpleName() + " " + e.getMessage();
        }
    }

    public int lastStartCallMs = -1;
    public String lastStartError = "";

    public void start() {
        if (!isPrepared()) return;
        try {
            mp.start();
            if (Math.abs(pendingSpeed - 1f) > 0.01f) applySpeed(pendingSpeed);
        } catch (Exception ignored) { }
    }

    public void pause() {
        if (!isPrepared()) return;
        try { if (mp.isPlaying()) mp.pause(); } catch (Exception ignored) { }
    }

    public void seekTo(int ms) {
        if (!isPrepared()) return;
        try { mp.seekTo(ms); } catch (Exception ignored) { }
    }

    public void setSpeed(float speed) {
        pendingSpeed = speed;
        if (!isPrepared()) return;
        applySpeed(speed);
    }

    private void applySpeed(float speed) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            PlaybackParams cur = mp.getPlaybackParams();
            cur.setSpeed(speed);
            cur.setPitch(1f);
            mp.setPlaybackParams(cur);
        } catch (Exception ignored) { }
    }

    public int position() {
        if (!isPrepared()) return 0;
        try { return mp.getCurrentPosition(); } catch (Exception e) { return 0; }
    }

    public void release() {
        token++;
        prepared = false;
        if (mp != null) {
            try { mp.reset(); } catch (Exception ignored) { }
            try { mp.release(); } catch (Exception ignored) { }
            mp = null;
        }
        listener = null;
    }
}
