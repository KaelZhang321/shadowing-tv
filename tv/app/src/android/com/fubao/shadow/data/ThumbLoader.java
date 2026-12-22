package com.fubao.shadow.data;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 在线封面加载器（YouTube 缩略图）：只做内存缓存，不写本地文件；失败则调用方回退到渐变占位。 */
public final class ThumbLoader {
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };
    private final Set<String> pending = new HashSet<String>();
    private final Set<String> failed = new HashSet<String>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());

    public Bitmap get(final String vid, final String url, final Runnable onLoaded) {
        Bitmap b = cache.get(vid);
        if (b != null) return b;
        if (url == null || url.isEmpty() || failed.contains(vid) || pending.contains(vid)) return null;
        pending.add(vid);
        pool.execute(new Runnable() {
            @Override public void run() {
                Bitmap bm = null;
                try {
                    bm = fetch(url);
                } catch (Exception ignored) { }
                pending.remove(vid);
                if (bm != null) {
                    cache.put(vid, bm);
                    if (onLoaded != null) main.post(onLoaded);
                } else {
                    failed.add(vid);
                }
            }
        });
        return null;
    }

    public boolean failed(String vid) { return failed.contains(vid); }

    public void shutdown() { pool.shutdownNow(); }

    private static Bitmap fetch(String url) throws Exception {
        // 依次尝试：maxresdefault（1280×720，16:9）→ hq720 → 传入地址 → mqdefault（320×180，16:9 必存在）
        // 优先高清 16:9，避免旧的 hqdefault 4:3 黑边图把封面裁不完整；加载器只缓存内存，不写本地文件。
        java.util.List<String> candidates = new java.util.ArrayList<String>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/vi/([A-Za-z0-9_-]+)/").matcher(url == null ? "" : url);
        if (m.find()) {
            String vid = m.group(1);
            candidates.add("https://i.ytimg.com/vi/" + vid + "/maxresdefault.jpg");
            candidates.add("https://i.ytimg.com/vi/" + vid + "/hq720.jpg");
            if (url != null && !url.isEmpty()) candidates.add(url);
            candidates.add("https://i.ytimg.com/vi/" + vid + "/mqdefault.jpg");
        } else if (url != null && !url.isEmpty()) {
            candidates.add(url);
        }
        Exception last = null;
        for (String u : candidates) {
            try {
                Bitmap bm = fetchOne(u);
                if (bm != null) return bm;
            } catch (Exception e) { last = e; }
        }
        if (last != null) throw last;
        throw new IllegalStateException("thumbnail unavailable");
    }

    private static Bitmap fetchOne(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3500);
        c.setReadTimeout(7000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36");
        try {
            if (c.getResponseCode() != 200) throw new IllegalStateException("HTTP " + c.getResponseCode());
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream(32768);
            byte[] buf = new byte[16384];
            int n;
            try {
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            } finally { in.close(); }
            byte[] data = bo.toByteArray();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            // 目标宽度约 640px（卡片 528px 显示足够清晰），RGB_565 让 32 张封面总占用 < 16MB，避免 LRU 抖动
            int sample = 1;
            while (o.outWidth / (sample * 2) >= 640) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } finally {
            c.disconnect();
        }
    }
}
