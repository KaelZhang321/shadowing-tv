package com.fubao.shadow.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.fubao.shadow.core.CorpusParser;
import com.fubao.shadow.core.Json;
import com.fubao.shadow.core.Model;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 在线数据服务客户端：语料目录 / 单视频全文 / 音频流地址全部在运行时向在线服务请求，
 * 客户端不保存任何视频、字幕或音频文件（仅内存缓存）。
 */
public final class OnlineApi {
    public static final String DEFAULT_BASE = "http://192.168.31.107:8765";
    public static final String PREF = "shadow_prefs";
    public static final String KEY_BASE = "base_url";

    public interface Cb<T> { void ok(T v); void fail(String err); }

    public static final class StreamInfo {
        public String url = "";
        public String format = "";
        public int resolveMs;
        public int expiresInSec;
        public boolean cached;
        public String proxy = "";
    }

    /** GET /api/health：服务端状态与 LLM 配置（是否已配置 / 模型 / 上游主机，不含 Key）。 */
    public static final class Health {
        public boolean ok;
        public String version = "", service = "";
        public boolean llmConfigured = false;
        public String llmModel = "", llmHost = "", llmNote = "";
    }

    /** POST /api/ai 的返回：LLM 生成的解析文本与来源模型。 */
    public static final class AiResp {
        public String text = "", model = "", source = "llm";
        public int ms;
        public int chars;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Context ctx;

    public OnlineApi(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public String base() {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String b = sp.getString(KEY_BASE, DEFAULT_BASE);
        if (b == null || b.trim().isEmpty()) b = DEFAULT_BASE;
        b = b.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    public void setBase(String b) {
        if (b == null || b.trim().isEmpty()) return;
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_BASE, b.trim()).apply();
    }

    public void shutdown() { pool.shutdownNow(); }

    // ---------------------------------------------------------------- 业务接口

    public void fetchCatalog(final Cb<Model.Corpus> cb) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String body = get(base() + "/api/catalog", 8000, 95000);
                    final Model.Corpus c = CorpusParser.parse(body);
                    postOk(cb, c);
                } catch (Exception e) { postFail(cb, msg(e)); }
            }
        });
    }

    public void fetchVideo(final String vid, final Cb<Model.Video> cb) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String body = get(base() + "/api/video/" + vid, 8000, 95000);
                    Model.Corpus c = CorpusParser.parse("{\"meta\":{},\"videos\":[" + body + "]}");
                    if (c.videos.isEmpty()) throw new IOException("empty video payload");
                    final Model.Video v = c.videos.get(0);
                    if (v.sections == null || v.sections.length == 0) throw new IOException("no sections");
                    postOk(cb, v);
                } catch (Exception e) { postFail(cb, msg(e)); }
            }
        });
    }

    public void fetchStream(final String vid, final Cb<StreamInfo> cb) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String body = get(base() + "/api/stream/" + vid, 5000, 40000);
                    Map<String, Object> m = Json.obj(Json.parse(body));
                    StreamInfo s = new StreamInfo();
                    s.url = Json.str(m, "url");
                    s.format = Json.str(m, "format");
                    s.resolveMs = Json.integer(m, "requestMs", Json.integer(m, "resolveMs", 0));
                    s.expiresInSec = Json.integer(m, "expiresInSec", 0);
                    s.cached = Json.bool(m, "cached");
                    s.proxy = Json.str(m, "proxy");
                    if (!s.proxy.isEmpty()) s.url = base() + s.proxy; // 经在线服务中继拉流：同一局域网，Range 透传，不落地文件
                    if (s.url.isEmpty()) throw new IOException("no stream url");
                    postOk(cb, s);
                } catch (Exception e) { postFail(cb, msg(e)); }
            }
        });
    }

    /** 服务与 LLM 配置状态（不携带任何 Key，Key 只保存在服务端环境变量）。 */
    public void fetchHealth(final Cb<Health> cb) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String body = get(base() + "/api/health", 4000, 8000);
                    Map<String, Object> m = Json.obj(Json.parse(body));
                    Health h = new Health();
                    h.ok = Json.bool(m, "ok");
                    h.version = Json.str(m, "version");
                    h.service = Json.str(m, "service");
                    Map<String, Object> llm = Json.obj(m == null ? null : m.get("llm"));
                    if (llm != null) {
                        h.llmConfigured = Json.bool(llm, "configured");
                        h.llmModel = Json.str(llm, "model");
                        h.llmHost = Json.str(llm, "endpointHost");
                        h.llmNote = Json.str(llm, "note");
                    }
                    postOk(cb, h);
                } catch (Exception e) { postFail(cb, msg(e)); }
            }
        });
    }

    /**
     * LLM 解析代理：POST /api/ai {kind:"word"|"sent", prompt}。
     * 失败（503 llm_not_configured / 502 llm_upstream_error 等）走 cb.fail(err)，由界面回退本地模板。
     */
    public void fetchAi(final String kind, final String prompt, final Cb<AiResp> cb) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String req = "{\"kind\":\"" + jesc(kind == null ? "sent" : kind) + "\",\"prompt\":\"" + jesc(prompt == null ? "" : prompt) + "\"}";
                    String body = request(base() + "/api/ai", "POST", req, 4000, 32000);
                    Map<String, Object> m = Json.obj(Json.parse(body));
                    if (m == null || !Json.bool(m, "ok")) throw new IOException("ai: " + Json.str(m, "error"));
                    AiResp r = new AiResp();
                    r.text = Json.str(m, "text");
                    r.model = Json.str(m, "model");
                    r.source = Json.str(m, "source", "llm");
                    r.ms = Json.integer(m, "ms", 0);
                    r.chars = Json.integer(m, "llmChars", r.text.length());
                    if (r.text == null || r.text.trim().isEmpty()) throw new IOException("ai: empty text");
                    postOk(cb, r);
                } catch (Exception e) { postFail(cb, msg(e)); }
            }
        });
    }

    // ---------------------------------------------------------------- HTTP

    private static String jesc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.toString();
    }

    private static String msg(Exception e) {
        String s = e.getMessage();
        if (s == null) s = e.getClass().getSimpleName();
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    private <T> void postOk(final Cb<T> cb, final T v) {
        main.post(new Runnable() { @Override public void run() { cb.ok(v); } });
    }

    private <T> void postFail(final Cb<T> cb, final String err) {
        main.post(new Runnable() { @Override public void run() { cb.fail(err); } });
    }

    private static String get(String url, int connectMs, int readMs) throws IOException {
        return request(url, "GET", null, connectMs, readMs);
    }

    private static String request(String url, String method, String jsonBody, int connectMs, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setUseCaches(false);
        c.setRequestProperty("Accept", "application/json");
        if (jsonBody != null) {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] out = jsonBody.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(out.length);
            java.io.OutputStream os = c.getOutputStream();
            try {
                os.write(out);
                os.flush();
            } finally {
                os.close();
            }
        }
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = in == null ? "" : readAll(in);
            if (code >= 400) {
                String detail = "";
                try {
                    Map<String, Object> m = Json.obj(Json.parse(body));
                    detail = Json.str(m, "error") + " " + Json.str(m, "detail");
                } catch (RuntimeException ignored) { }
                throw new IOException("HTTP " + code + " " + detail.trim());
            }
            return body;
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }
}
