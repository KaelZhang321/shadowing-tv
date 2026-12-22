package com.fubao.shadow.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.StaticLayout;

import com.fubao.shadow.core.AiTemplates;
import com.fubao.shadow.core.Deck;
import com.fubao.shadow.core.Fmt;
import com.fubao.shadow.core.Model;
import com.fubao.shadow.core.Progress;
import com.fubao.shadow.core.ReviewQueue;
import com.fubao.shadow.core.Shelf;
import com.fubao.shadow.core.ShadowScore;
import com.fubao.shadow.core.Steps;
import com.fubao.shadow.core.VoiceCommands;
import com.fubao.shadow.core.WordResolver;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 原生绘制层：14 个页面（含 今日复习 / 泛听模式 / 听力自测定级）+ 单词卡 / AI 解析 / 复读次数 / 更多 / 语音 5 个浮层 + toast / 遮罩。
 * v1.3.0：整体 UI/UX 改造（墨蓝底 + 橙/青强调色、矢量图标集、10-foot 焦点环、键帽提示条、卡片层次），只改绘制层。
 * 坐标一律为 1920×1080 设计稿；每帧重建 {@link Ui#nodes} 可聚焦节点，并维护滚动视口。
 */
public final class Pages {
    private final Ui ui;
    private final Kit k;

    private static final int L = 144, R = 1776;
    private static final float CT = 192, CB = 930;
    private static final int T_BG = 0x2E45D6C3, T_ORG = 0x2EFF8B4B, T_VIO = 0x2EB39DFF,
            T_AMB = 0x2EFFC65C, T_RED = 0x2EFF6E6A, T_MUT = 0xFF223242;

    private boolean regEnabled = true;

    // 录音波形滚动缓冲（50ms 采样）
    private final int[] recBars = new int[64];
    private long recLastSample = 0;
    private boolean recWas = false;

    public Pages(Ui ui) {
        this.ui = ui;
        this.k = ui.kit;
    }

    // ================================================================ 入口

    public void draw(Canvas c) {
        k.use(c);
        boolean modal = ui.wordOpen || ui.aiOpen || ui.loopOpen || ui.menuOpen || ui.voiceOpen;
        regEnabled = !modal && ui.busyMsg == null && !ui.isLoading();
        // 记住上一帧焦点节点的 action / data：单行滑动筛选条据此把焦点胶囊滑入可视区（节点索引保持稳定）
        if (ui.foc >= 0 && ui.foc < ui.nodes.size()) {
            Node pf = ui.nodes.get(ui.foc);
            prevFocAction = pf.action == null ? "" : pf.action;
            prevFocData = pf.data == null ? "" : pf.data;
        } else {
            prevFocAction = "";
            prevFocData = "";
        }
        ui.nodes.clear();
        sampleRec();
        bg();
        if (ui.isLoading() || ui.corpus == null) {
            pageLoading();
            drawToast();
            return;
        }
        switch (ui.cur) {
            case "home": pageHome(); break;
            case "shelf": pageShelf(); break;
            case "video": pageVideo(); break;
            case "section": pageSection(); break;
            case "practice": pagePractice(); break;
            case "hard": pageHard(); break;
            case "compare": pageCompare(); break;
            case "summary": pageSummary(); break;
            case "stats": pageStats(); break;
            case "settings": pageSettings(); break;
            case "words": pageWords(); break;
            case "review": pageReview(); break;
            case "listen": pageListen(); break;
            case "level": pageLevel(); break;
            default: pageHome(); break;
        }
        if (ui.busyMsg != null) drawBusy();
        if (modal) {
            regEnabled = ui.busyMsg == null && !ui.isLoading();
            if (ui.voiceOpen) modVoice();
            else if (ui.menuOpen) modMenu();
            else if (ui.aiOpen) modAi();
            else if (ui.wordOpen) modWord();
            else modLoop();
            regEnabled = false;
        }
        drawToast();
        if (ui.foc >= ui.nodes.size()) ui.foc = Math.max(0, ui.nodes.size() - 1);
        // 节点在本帧重建后再输出一次 STATE，保证日志里的 fl / fa / na 与屏幕一致（实机自动化断言用）
        int modalId = ui.voiceOpen ? 5 : ui.menuOpen ? 4 : ui.aiOpen ? 2 : ui.wordOpen ? 1 : ui.loopOpen ? 3 : 0;
        Node fn = ui.foc >= 0 && ui.foc < ui.nodes.size() ? ui.nodes.get(ui.foc) : null;
        String flab = fn == null ? "" : fn.label;
        if (ui.cur != lastTracePage || ui.foc != lastTraceFoc || modalId != lastTraceModal
                || ui.nodes.size() != lastTraceN || ui.wordMode != lastTraceWordMode || !flab.equals(lastTraceLabel)
                || ui.aiRevealed != lastTraceAiRevealed) {
            lastTracePage = ui.cur; lastTraceFoc = ui.foc; lastTraceModal = modalId;
            lastTraceN = ui.nodes.size(); lastTraceWordMode = ui.wordMode; lastTraceLabel = flab;
            lastTraceAiRevealed = ui.aiRevealed;
            if (!ui.isLoading() && ui.corpus != null) ui.traceState();
        }
    }

    private String lastTracePage = "";
    private int lastTraceFoc = -2, lastTraceModal = -1, lastTraceN = -1;
    private boolean lastTraceWordMode = false;
    private String lastTraceLabel = "\u0000";
    private boolean lastTraceAiRevealed = false;

    private void sampleRec() {
        boolean running = ui.P.recording && ui.recorder.isRunning();
        if (running) {
            long t = Ui.now();
            if (t - recLastSample >= 50) {
                recLastSample = t;
                System.arraycopy(recBars, 1, recBars, 0, recBars.length - 1);
                recBars[recBars.length - 1] = ui.recorder.level();
            }
            recWas = true;
        } else if (recWas) {
            Arrays.fill(recBars, 0);
            recWas = false;
        }
    }

    private void bg() {
        // 墨蓝纵向渐变 + 左上薄荷 / 右下暖橙氛围光 + 底部轻暗角（重心落在内容区，边缘不抢焦点）
        k.gradRound(0, 0, 1920, 1080, 0, Theme.BG, Theme.BG2, false);
        k.gradRound(0, 0, 1920, 780, 0, 0x1A45D6C3, 0x0045D6C3, false);
        k.gradRound(0, 320, 1920, 760, 0, 0x00FF8B4B, 0x14FF8B4B, false);
        k.gradRound(0, 900, 1920, 180, 0, 0x0005090D, 0x6605090D, false);
    }

    // ================================================================ 通用部件

    private int reg(String action, String data, String label, String group, float x, float y, float w, float h, float rad, int scroll) {
        if (!regEnabled) return -1;
        Node n = new Node();
        n.action = action; n.data = data == null ? "" : data; n.label = label == null ? "" : label;
        n.group = group == null ? "" : group;
        n.set(x, y, w, h, rad);
        n.scroll = scroll;
        ui.nodes.add(n);
        return ui.nodes.size() - 1;
    }

    private boolean on(int i) { return i >= 0 && i == ui.foc && i < ui.nodes.size(); }

    private void focusIf(int i, float x, float y, float w, float h, float rad) {
        if (on(i)) k.focusRing(x, y, w, h, rad);
    }

    private int btn(String action, String data, String label, String text, float x, float y, float w, float h,
                    boolean primary, boolean active, String group, int scroll, float rad, float fs) {
        return btnI(null, action, data, label, text, x, y, w, h, primary, active, group, scroll, rad, fs);
    }

    /** 带图标按钮：图标在文字左侧、整体水平居中；主按钮用深色图标，其余用浅色。 */
    private int btnI(String icon, String action, String data, String label, String text, float x, float y, float w, float h,
                     boolean primary, boolean active, String group, int scroll, float rad, float fs) {
        int i = reg(action, data, label, group, x, y, w, h, rad, scroll);
        k.buttonBg(x, y, w, h, primary, active, rad);
        int fg = primary ? Theme.DARK_INK : Theme.INK;
        float isz = fs * 1.12f;
        float iconW = icon == null ? 0 : isz;
        float gap = icon == null ? 0 : Math.max(6f, fs * 0.36f);
        float maxT = w - 22 - iconW - gap;
        String tt = text;
        if (k.textW(tt, fs, true) > maxT) tt = k.ellipsize(tt, fs, true, maxT);
        float tw = k.textW(tt, fs, true);
        float total = iconW + gap + tw;
        float tx = x + (w - total) / 2f;
        if (icon != null) {
            k.icon(icon, tx + iconW / 2f, y + h / 2f - 0.5f, isz, fg);
            tx += iconW + gap;
        }
        k.textL(tt, tx, y + h / 2f - 0.5f, fs, fg, true);
        if (on(i)) k.focusRing(x, y, w, h, rad);
        return i;
    }

    private float chip(String text, float x, float y, float h, int bg, int fg, float fs) {
        return k.tag(text, x, y, h, fs, bg, fg, true);
    }

    private float chipW(String text, float h, float fs) {
        return k.textW(text, fs, true) + h * 0.9f;
    }

    private void card(float x, float y, float w, float h, float rad) {
        k.shadowDown(x, y, w, h, rad);
        k.gradRound(x, y, w, h, rad, 0xFF172430, 0xFF131E29, false);
        k.strokeRound(x, y, w, h, rad, Theme.LINE, 1.2f);
        k.strokeRound(x + 1.2f, y + 1.2f, w - 2.4f, h - 2.4f, rad - 1.2f, 0x14FFFFFF, 1f);
    }

    /** 浮层面板底：外投影 + 纵向渐变 + 亮边，统一单词卡 / AI / 复读 / 更多 / 语音 五个浮层。 */
    private void panel(float x, float y, float w, float h, float rad) {
        k.fillRound(x - 10, y + 16, w + 20, h, rad + 10, 0x6605090D);
        k.fillRound(x - 4, y + 7, w + 8, h, rad + 4, 0x9905090D);
        k.gradRound(x, y, w, h, rad, 0xFF1B2A39, 0xFF131F2B, false);
        k.strokeRound(x, y, w, h, rad, 0xFF3E556B, 1.6f);
        k.strokeRound(x + 1.5f, y + 1.5f, w - 3, h - 3, rad - 1.5f, 0x1EFFFFFF, 1f);
    }

    private int cardNode(String action, String data, String label, float x, float y, float w, float h, float rad, int scroll) {
        int i = reg(action, data, label, "", x, y, w, h, rad, scroll);
        card(x, y, w, h, rad);
        if (on(i)) k.focusRing(x, y, w, h, rad);
        return i;
    }

    private void header(String eyebrow, String title, String sub, String right) {
        // 电视 10-foot 页眉：左侧橙色竖条 + 16px 眉题 + 38px 大标题 + 18px 副标题 + 右侧状态
        k.fillRound(L, 86, 6, 66, 3, Theme.ORANGE);
        k.textEll(eyebrow, L + 20, 97, 16, Theme.TEAL, true, 1360);
        k.textEll(title, L + 20, 132, 38, Theme.INK, true, 1150);
        if (sub != null && !sub.isEmpty()) k.textEll(sub, L + 20, 172, 18, Theme.INK2, false, 1210);
        if (right != null && !right.isEmpty()) {
            String rs = k.ellipsize(right, 18, true, 480);
            k.textR(rs, R, 140, 18, Theme.INK2, true);
        }
        k.line(L, 187, R, 187, Theme.LINE, 1.2f);
    }

    /**
     * 底部操作提示条：‹…› 内是遥控器按键，画成键帽；其余为说明文字。
     * 例：hint("‹←→↑↓› 移动焦点 · ‹OK› 进入 · ‹返回› 回退")。整条居中并带半透明底，不压内容。
     */
    private void hint(String t) {
        if (t == null || t.isEmpty()) return;
        final float fsT = 18f, fsK = 14.5f, kh = 27f, cy = 978f;
        java.util.List<String> runs = new java.util.ArrayList<String>();
        java.util.List<Boolean> isKey = new java.util.ArrayList<Boolean>();
        String[] seg = t.split("‹", -1);
        for (int i = 0; i < seg.length; i++) {
            String s = seg[i];
            if (i == 0) {
                if (!s.trim().isEmpty()) { runs.add(s.trim()); isKey.add(false); }
                continue;
            }
            int e = s.indexOf('›');
            if (e < 0) {
                if (!s.trim().isEmpty()) { runs.add(s.trim()); isKey.add(false); }
                continue;
            }
            String key = s.substring(0, e).trim();
            if (!key.isEmpty()) { runs.add(key); isKey.add(true); }
            String rest = s.substring(e + 1).trim();
            if (!rest.isEmpty()) { runs.add(rest); isKey.add(false); }
        }
        if (runs.isEmpty()) return;
        int n = runs.size();
        float[] ws = new float[n], gaps = new float[n];
        float total = 0;
        for (int i = 0; i < n; i++) {
            boolean key = isKey.get(i);
            ws[i] = key ? k.keycapWidth(runs.get(i), kh, fsK) : k.textW(runs.get(i), fsT, false);
            gaps[i] = i == 0 ? 0 : ((key || isKey.get(i - 1)) ? 8f : 0f);
            total += gaps[i] + ws[i];
        }
        float maxW = 1740f;
        float scale = total > maxW ? maxW / total : 1f;
        float barW = total * scale + 64f;
        k.fillRound(960 - barW / 2f, cy - 23, barW, 46, 23, 0xC20A1119);
        k.strokeRound(960 - barW / 2f, cy - 23, barW, 46, 23, 0x3A3E556B, 1f);
        k.c.save();
        if (scale < 1f) {
            k.c.translate(960, cy);
            k.c.scale(scale, scale);
            k.c.translate(-960, -cy);
        }
        float x = 960 - total / 2f;
        for (int i = 0; i < n; i++) {
            x += gaps[i];
            if (isKey.get(i)) k.keycap(runs.get(i), x, cy, kh, fsK, 0xFF2A3E52, 0xFFF2F6FA);
            else k.textL(runs.get(i), x, cy, fsT, 0xFFC2CFDB, false);
            x += ws[i];
        }
        k.c.restore();
    }

    private void spinner(float cx, float cy, float rad, int color) {
        k.p.setStyle(Paint.Style.STROKE);
        k.p.setColor(color);
        k.p.setStrokeWidth(5f);
        k.p.setShader(null);
        k.p.setStrokeCap(Paint.Cap.ROUND);
        float start = (Ui.now() % 1000) * 0.36f;
        k.c.drawArc(new RectF(cx - rad, cy - rad, cx + rad, cy + rad), start, 260, false, k.p);
        k.p.setStrokeCap(Paint.Cap.BUTT);
        k.p.setStyle(Paint.Style.FILL);
    }

    private void vscroll(float x, float top, float bot, int scroll, int max) {
        if (max <= 0) return;
        float h = bot - top;
        k.fillRound(x, top, 5, h, 2.5f, 0x442C3D4C);
        float th = Math.max(40f, h * h / (h + max));
        float ty = top + (h - th) * Math.max(0f, Math.min(1f, scroll / (float) max));
        k.fillRound(x, ty, 5, th, 2.5f, 0xCCFF8247);
    }

    private void drawToast() {
        if (ui.toastMsg == null) return;
        String msg = ui.toastMsg;
        float w = Math.min(1520f, k.textW(msg, 22, true) + 68);
        float x = (1920 - w) / 2f, y = 898, h = 54;
        k.fillRound(x, y, w, h, 18, 0xEE0B1118);
        k.strokeRound(x, y, w, h, 18, 0xFF3A4A57, 1.5f);
        k.textEll(msg, x + 34, y + 27, 22, 0xFFF2F6FA, true, w - 68);
    }

    private void drawBusy() {
        k.fillRound(0, 0, 1920, 1080, 0, 0xCC0B1118);
        float w = 920, h = 226, x = (1920 - w) / 2f, y = 406;
        k.fillRound(x, y, w, h, 24, Theme.CARD);
        k.strokeRound(x, y, w, h, 24, 0xFF3A4C5E, 1.5f);
        spinner(x + 74, y + 74, 24, Theme.ORANGE);
        k.textEll(ui.busyMsg, x + 118, y + 74, 28, Theme.INK, true, w - 150);
        k.textEll(ui.busySub, x + 48, y + 138, 18, Theme.MUTED, false, w - 96);
        int dots = (int) ((Ui.now() / 260) % 4);
        StringBuilder b = new StringBuilder("请稍候 ");
        for (int i = 0; i < dots; i++) b.append('.');
        k.textL(b.toString(), x + 48, y + 180, 18, Theme.MUTED, false);
    }

    /** 完整展示封面（contain 不裁切）：16:9 缩略图在 16:9 区域正好铺满，比例不同的仅在边缘留底色。 */
    private void thumb(Model.Video v, float x, float y, float w, float h) {
        Bitmap bm = ui.thumbs.get(v.id, v.thumbnail, new Runnable() {
            @Override public void run() { ui.host.invalidate(); }
        });
        if (bm != null && bm.getWidth() > 0 && bm.getHeight() > 0) {
            float sa = bm.getWidth() / (float) bm.getHeight(), da = w / h;
            float dw, dh;
            if (sa > da) { dw = w; dh = w / sa; } else { dh = h; dw = h * sa; }
            float dx = x + (w - dw) / 2f, dy = y + (h - dh) / 2f;
            k.p.setStyle(Paint.Style.FILL); k.p.setShader(null); k.p.setColor(0xFF16222E);
            k.c.drawRect(x, y, x + w, y + h, k.p);
            k.p.setColor(0xFFFFFFFF);
            android.graphics.Rect srcI = new android.graphics.Rect(0, 0, bm.getWidth(), bm.getHeight());
            android.graphics.Rect dstI = new android.graphics.Rect();
            new RectF(dx, dy, dx + dw, dy + dh).roundOut(dstI);
            k.c.drawBitmap(bm, srcI, dstI, k.p);
        } else {
            k.gradRound(x, y, w, h, 0, 0xFF2B3E52, 0xFF1B2A3A, true);
            k.textC("▶ " + ui.kit.ellipsize(v.channel, Math.min(26f, h * 0.2f), true, w - 40), x + w / 2f, y + h / 2f, Math.min(26f, h * 0.2f), 0xCCFFFFFF, true);
        }
    }

    // ================================================================ 加载 / 失败页

    private void pageLoading() {
        if (ui.loadFailed) {
            float cx = 960;
            k.textC("无法连接在线数据服务", cx, 360, 42, Theme.INK, true);
            k.textC("GET " + ui.api.base() + "/api/catalog", cx, 422, 22, Theme.MUTED, false);
            k.textEll("错误：" + ui.loadErr, cx - 700, 466, 21, Theme.RED, false, 1400);
            boolean prev = regEnabled;
            regEnabled = true;
            float bx = cx - 140, by = 520;
            int i = reg("retry", "", "重试连接", "", bx, by, 280, 60, 16, Node.SCROLL_NONE);
            k.buttonBg(bx, by, 280, 60, true, false, 16);
            k.textC("重试连接", cx, by + 30, 22, Theme.DARK_INK, true);
            focusIf(i, bx, by, 280, 60, 16);
            regEnabled = prev;
            k.textC("请确认电视与运行在线服务的电脑在同一局域网，且服务已启动（默认端口 8765）", cx, 640, 19, Theme.MUTED, false);
            k.textC("按 9 可切到「学习记录」；按 0 可查看「设置与诊断」中的服务地址", cx, 680, 18, Theme.MUTED, false);
        } else {
            float cx = 960;
            spinner(cx, 420, 34, Theme.ORANGE);
            k.textC("正在连接在线数据服务…", cx, 512, 30, Theme.INK, true);
            k.textEll("GET " + ui.api.base() + "/api/catalog · 首次抓取字幕需要一些时间", cx - 760, 560, 20, Theme.MUTED, false, 1520);
            k.textC("客户端不保存任何视频 / 音频 / 字幕文件，全部运行期在线获取", cx, 600, 18, Theme.MUTED, false);
        }
    }

    // ================================================================ 首页

    private void pageHome() {
        Model.Corpus c = ui.corpus;
        Model.Video v = ui.curVideo;
        if (v == null && !c.videos.isEmpty()) v = c.videos.get(0);
        header("PARROT SHADOWING TV · C 在线形态 · V" + Ui.VERSION + " 原生客户端", "鹦鹉跟读 TV",
                "真实 YouTube 语料在线获取 · " + c.videos.size() + " 个视频 · 人工 CC / 自动字幕 · 七步法", null);

        float hx = 144, hy = 192, hw = 984, hh = 376;
        k.shadowDown(hx, hy, hw, hh, 26);
        k.gradRound(hx, hy, hw, hh, 26, 0xFF1E3042, 0xFF15232F, true);
        k.strokeRound(hx, hy, hw, hh, 26, Theme.LINE, 1.2f);
        k.strokeRound(hx + 1.5f, hy + 1.5f, hw - 3, hh - 3, 24.5f, 0x14FFFFFF, 1f);
        if (v != null) {
            Model.Section sec = ui.curSec;
            String src = "真实语料 · " + v.channel;
            chip(src, hx + 32, hy + 26, 30, T_BG, Theme.TEAL, 15);
            String hmeta = v.wpm + " wpm · " + Fmt.durBucket(v.durationSec);
            float hmw = k.textR(hmeta, hx + hw - 32, hy + 41, 17, Theme.AMBER, true);
            float lvw = chipW(v.level, 26, 14);
            chip(v.level, hx + hw - 32 - hmw - 14 - lvw, hy + 26, 26, 0xCC0A1119, Theme.levelColor(v.level), 14);
            float ty0 = hy + 72;
            float th = k.wrap(Fmt.capFirst(v.title), hx + 32, ty0, hw - 64, 42, Theme.INK, true, 1.16f, 2);
            float my = Math.max(ty0 + th + 26, hy + 196);
            k.textEll(spk(v) + " · 小节 " + (ui.secIdx + 1) + " / " + v.totalSections + " · 句 " + (ui.P.s + 1) + " / " + Math.max(1, ui.curSents.length),
                    hx + 32, my, 21, Theme.INK2, false, hw - 64);
            String stepLine = "上次练到：第 " + ui.P.stepNo() + " / " + ui.P.stepTotal() + " 步「" + ui.stepLabel(ui.P.step) + "」"
                    + (ui.P.quick ? " · 快练 3 步" : "");
            if (sec != null) stepLine += " · 小节 " + sec.startLabel + "–" + sec.endLabel + " · " + sec.difficulty;
            k.textEll(stepLine, hx + 32, my + 34, 18, Theme.MUTED, false, hw - 64);
            int pct = sec != null ? Math.round(((ui.secIdx + (ui.P.s + ui.P.stepNo() / (float) Math.max(1, ui.P.stepTotal())) / Math.max(1, ui.curSents.length)) / Math.max(1, v.totalSections)) * 100f) : 0;
            pct = Math.max(0, Math.min(100, pct));
            k.bar(hx + 32, my + 62, 520, 10, pct / 100f, Theme.ORANGE, Theme.CARD2);
            k.textL("本节进度 " + pct + "%", hx + 32 + 534, my + 67, 16, Theme.MUTED, false);
            float by = hy + hh - 78;
            btnI("play", "resume", "", "继续上次", "继续练这一节", hx + 32, by, 248, 54, true, false, "", Node.SCROLL_NONE, 16, 20);
            btnI("next", "today", "", "开练下一节", "开练下一节", hx + 296, by, 212, 54, false, false, "", Node.SCROLL_NONE, 16, 20);
            btnI("library", "shelf", "", "在线语料册", "在线语料册", hx + 524, by, 196, 54, false, false, "", Node.SCROLL_NONE, 16, 20);
        }

        // 右列：学习进度
        float rx = 1152, rw = 624;
        card(rx, 192, rw, 184, 22);
        k.textL("学习进度", rx + 28, 218, 16, Theme.MUTED, true);
        String[][] st = {
                {String.valueOf(Math.max(0, ui.progress.focusOn(ui.today()) / 60)), "今日专注(分)"},
                {String.valueOf(ui.progress.streak(ui.todayDays())), "连续打卡(天)"},
                {String.valueOf(ui.progress.totalDoneSections()), "完成小节(节)"},
                {String.valueOf(ui.vocab.size()), "生词本(词)"}
        };
        for (int i = 0; i < st.length; i++) {
            float cx = rx + 20 + i * 148 + 70;
            if (i > 0) k.line(rx + 20 + i * 148, 252, rx + 20 + i * 148, 314, Theme.LINE, 1f);
            k.textC(st[i][0], cx, 276, 38, Theme.INK, true);
            k.textC(st[i][1], cx, 324, 15.5f, Theme.MUTED, false);
        }
        int wk = ui.progress.thisWeekDays(ui.todayDays());
        String plan = "8 周计划 · 第 " + ui.progress.planWeek(ui.todayDays()) + " / " + Progress.PLAN_WEEKS + " 周 · 本周打卡 "
                + wk + " / " + Progress.WEEK_TARGET + " 次 · 每日目标 " + Progress.DAY_TARGET_MIN + " 分钟";
        k.textEll(plan, rx + 28, 352, 14, wk >= Progress.WEEK_TARGET ? Theme.TEAL : Theme.ORANGE, true, rw - 56);
        // 右列：在线数据服务
        card(rx, 394, rw, 174, 22);
        k.textL("在线数据服务", rx + 28, 420, 16, Theme.MUTED, true);
        k.textEll(ui.api.base(), rx + 28, 452, 19, Theme.INK2, false, rw - 56);
        k.fillCircle(rx + 34, 486, 5, Theme.TEAL);
        k.textEll("已连接 · " + c.videos.size() + " 个视频 · " + c.totalSentences + " 句 · " + Fmt.minutesLabel(c.totalDurationSec)
                + " · 目录 " + (ui.corpusMs >= 0 ? ui.corpusMs + " ms" : "—"), rx + 48, 486, 17, Theme.TEAL, false, rw - 82);
        k.textEll("字幕 / 词库 / 音频流全部运行期在线请求，不保存本地文件", rx + 28, 518, 15, Theme.MUTED, false, rw - 56);
        String llmLine = "档位「" + ui.levelName() + "」· AI 解析 " + (ui.llmConfigured ? "LLM 已配置 · " + Ui.shortTxt(ui.llmModel, 20) : "本地模板（LLM 未配置）");
        k.textEll(llmLine, rx + 28, 546, 15, Theme.MUTED, false, rw - 56);

        // 底部快捷卡片：语料册 · 泛听 · 今日复习 · 听力自测定级
        float qy = 592, qh = 232, qw = 393;
        quickCard(0, qy, qw, qh, "shelf", "library", "在线语料册", c.videos.size() + " 视频",
                "按来源 / CEFR 分级 / 时长 / 主题筛选；档位自动隐藏太难内容，OK 直接开练第 1 节。", T_BG, Theme.TEAL);
        quickCard(1, qy, qw, qh, "listen", "headphones", "泛听模式", "连续播放",
                "连续播放整节 / 整个视频：只听不跟，只累计专注时间，不计遍数、不评分。", T_VIO, Theme.VIOLET);
        int revN = ui.progress.reviewCount(), revDue = ui.reviewDueCount();
        quickCard(2, qy, qw, qh, "reviewOpen", "clock", "今日复习", revN == 0 ? "空" : (revDue > 0 ? "到期 " + revDue : "待明 " + revN),
                "次日以原声带读出现；「记住了 / 忘了」按 1→3→7→15 天推进，第 4 轮掌握移出。", T_ORG, Theme.ORANGE);
        quickCard(3, qy, qw, qh, "levelTest", "signal", "听力自测定级", ui.levelName(),
                "盲听 3 句自测：泛听档 90%+ / 精练档 70–90% / 暂缓档 <70%，自动调整语料册难度。", T_AMB, Theme.AMBER);

        btnI("book", "words", "", "生词本 · 词库", "生词本 · 词库 " + ui.vocab.size() + " 词", 144, 842, 360, 52, false, false, "", Node.SCROLL_NONE, 18, 19);
        btnI("chart", "stats", "", "学习记录", "学习记录 · 8 周计划 / 基线", 520, 842, 380, 52, false, false, "", Node.SCROLL_NONE, 18, 19);
        btnI("gear", "settings", "", "设置与诊断", "设置与诊断 · LLM " + (ui.llmConfigured ? "已配置" : "未配置"), 916, 842, 400, 52, false, false, "", Node.SCROLL_NONE, 18, 19);
        k.textR("按 1–9 / 0 快捷切页 · V 语音指令", R, 868, 15, Theme.MUTED, false);

        hint("‹←→↑↓› 移动焦点 · ‹OK› 进入 · ‹1–9/0› 快捷切页 · 跟读主屏 ‹V› 语音指令 · ‹T› 复读次数 · ‹M› 录音 · ‹返回› 回退");
    }

    private void quickCard(int i, float qy, float qw, float qh, String action, String icon, String title, String tagText, String desc, int tagBg, int tagFg) {
        float qx = 144 + i * (qw + 20);
        int idx = reg(action, "", title, "", qx, qy, qw, qh, 22, Node.SCROLL_NONE);
        k.shadowDown(qx, qy, qw, qh, 22);
        k.gradRound(qx, qy, qw, qh, 22, 0xFF1C2C3C, 0xFF15222F, false);
        k.strokeRound(qx, qy, qw, qh, 22, Theme.LINE, 1.2f);
        k.strokeRound(qx + 1.2f, qy + 1.2f, qw - 2.4f, qh - 2.4f, 20.8f, 0x12FFFFFF, 1f);
        // 图标徽章
        k.fillRound(qx + 24, qy + 22, 46, 46, 14, tagBg);
        k.strokeRound(qx + 24, qy + 22, 46, 46, 14, 0x30FFFFFF, 1f);
        k.icon(icon, qx + 47, qy + 45, 24, tagFg);
        k.textEll(title, qx + 84, qy + 46, 25, Theme.INK, true, qw - 176);
        float tw = chipW(tagText, 28, 14);
        chip(tagText, qx + qw - 22 - tw, qy + 31, 28, tagBg, tagFg, 14);
        k.wrap(desc, qx + 26, qy + 92, qw - 52, 17.5f, Theme.INK2, false, 1.42f, 3);
        k.line(qx + 26, qy + qh - 54, qx + qw - 26, qy + qh - 54, Theme.LINE, 1f);
        k.textL("OK 打开", qx + 26, qy + qh - 27, 17, Theme.ORANGE, true);
        k.icon("arrowRight", qx + qw - 38, qy + qh - 27, 18, Theme.ORANGE);
        focusIf(idx, qx, qy, qw, qh, 22);
    }

    // ================================================================ 在线语料册

    // ================================================================ 在线语料册（v1.4 布局：左侧筛选栏 + 右侧 3 列封面网格）

    /** 左侧筛选各组的横向滑动偏移（来源 / 分级 / 时长 / 主题）：焦点移动时把焦点胶囊滑入可视区。 */
    private final float[] shelfOff = new float[4];
    /** 上一帧焦点节点的 action / data（draw 开头记录），供滑动筛选条定位焦点胶囊。 */
    private String prevFocAction = "", prevFocData = "";
    private static final String[] LV6 = {"A1", "A2", "B1", "B2", "C1", "C2"};

    private static int levelIdx(String lv) {
        for (int i = 0; i < LV6.length; i++) if (LV6[i].equals(lv)) return i;
        return -1;
    }

    /** 字幕类型文案：人工 CC → 「人工 CC 字幕」；自动字幕课程 → 「自动字幕」。 */
    private String capLabel(Model.Video v) {
        String ck = v.captionsKind == null || v.captionsKind.isEmpty() ? "人工 CC" : v.captionsKind;
        return ck.endsWith("字幕") ? ck : ck + " 字幕";
    }

    /** 主讲 / 主题行：精选课程显示讲者；同步课程讲者即频道，改显示主题，避免与频道标签重复。 */
    private static String spk(Model.Video v) {
        if (v.speaker == null || v.speaker.isEmpty() || v.speaker.equals(v.channel)) return v.topic == null ? "" : v.topic;
        return v.speaker;
    }

    private String stripLabel(String val, Model.Corpus c, boolean sel) {
        String label = val;
        if (c != null) {
            if (Shelf.ALL.equals(val)) label = val + " " + c.videos.size();
            else label = val + " " + Shelf.levelCount(c, val);
        }
        return label;
    }

    /**
     * 单行横向滑动的筛选胶囊条：组名在上方，胶囊在下方，只占一行高度——选项再多也不挤压卡片区。
     * 焦点胶囊自动滑入可视区；左右边缘用 ‹ › 提示还有更多选项。屏外胶囊仍注册占位，保证焦点索引稳定。
     */
    private float filterStrip(int fi, String name, String action, String curVal, List<String> values, Model.Corpus c,
                              float x, float y, float w) {
        final float h = 36, gap = 8, fs = 15f;
        int n = values.size();
        float[] ws = new float[n];
        float total = 0;
        for (int i = 0; i < n; i++) {
            ws[i] = k.textW(stripLabel(values.get(i), c, false), fs, false) + 28;
            total += ws[i] + (i > 0 ? gap : 0);
        }
        float minOff = Math.min(0f, w - total);
        float off = Math.max(minOff, Math.min(0f, shelfOff[fi]));
        if (action.equals(prevFocAction)) {
            for (int i = 0; i < n; i++) {
                if (!values.get(i).equals(prevFocData)) continue;
                float cx0 = 0;
                for (int j = 0; j < i; j++) cx0 += ws[j] + gap;
                if (cx0 + off < 0) off = -cx0;
                else if (cx0 + ws[i] + off > w) off = w - cx0 - ws[i];
                off = Math.max(minOff, Math.min(0f, off));
                break;
            }
        }
        shelfOff[fi] = off;
        k.textL(name, x, y + 8, 14, Theme.TEAL, true);
        float sy = y + 20;
        k.c.save();
        k.c.clipRect(x - 6, sy - 8, w + 12, h + 16);
        float cx = x + off;
        for (int i = 0; i < n; i++) {
            String val = values.get(i);
            boolean sel = curVal != null && curVal.equals(val);
            boolean vis = cx + ws[i] > x - 4 && cx < x + w + 4;
            int idx = reg(action, val, name + " " + val, "", cx, sy, ws[i], h, 18, Node.SCROLL_NONE);
            if (vis) {
                k.fillRound(cx, sy, ws[i], h, 18, sel ? 0xFF27435A : Theme.CARD2);
                k.strokeRound(cx, sy, ws[i], h, 18, sel ? Theme.ORANGE : Theme.LINE, sel ? 1.8f : 1f);
                k.textC(stripLabel(val, c, sel), cx + ws[i] / 2f, sy + h / 2f, fs, sel ? Theme.ORANGE : Theme.INK2, sel);
                focusIf(idx, cx, sy, ws[i], h, 18);
            }
            cx += ws[i] + gap;
        }
        k.c.restore();
        if (off < -0.5f) {
            k.fillRound(x - 8, sy + 4, 26, h - 8, 13, 0xE60E1822);
            k.textC("‹", x + 5, sy + h / 2f, 20, Theme.MUTED, true);
        }
        if (off > minOff + 0.5f) {
            k.fillRound(x + w - 18, sy + 4, 26, h - 8, 13, 0xE60E1822);
            k.textC("›", x + w - 5, sy + h / 2f, 20, Theme.MUTED, true);
        }
        return sy + h;
    }

    /**
     * v1.4 在线语料册：左侧筛选栏（档位 + 四组单行滑动胶囊 + 结果摘要）+ 右侧 3 列 16:9 封面网格。
     * 设计依据：Android TV 10-foot 指南（侧边导航省纵向空间、一屏信息克制、焦点清晰）；
     * 胶囊条只占一行高度，课程/频道/主题再多也不挤压卡片区；屏外卡片只注册焦点节点、跳过绘制与封面加载。
     */
    private void pageShelf() {
        Model.Corpus c = ui.corpus;
        int hidden = ui.shelfHiddenCount();
        List<Model.Video> list = ui.shelfVideos();
        header("在线语料册", "在线语料册",
                "真实 YouTube 视频 · 目录 / 字幕 / 音频流均向在线服务请求 · 档位「" + ui.levelName() + "」",
                "显示 " + list.size() + " 个" + (hidden > 0 ? " · 按档位隐藏 " + hidden + " 个" : ""));

        // ---------------- 左侧筛选栏（x 144–496）：档位卡 + 来源 / 分级 / 时长 / 主题 + 结果摘要
        float sx = L, sy = 200, sw = 352, sh = 736;
        card(sx, sy, sw, sh, 24);
        float ix = sx + 22, iw = sw - 44;

        k.textL("使用者档位", ix, sy + 30, 13.5f, Theme.TEAL, true);
        k.textEll(ui.levelName(), ix, sy + 56, 19, ui.userLevel >= 2 && !ui.shelfShowAll ? Theme.AMBER : Theme.TEAL, true, iw);
        String lvNote;
        if (ui.userLevel == 0) lvNote = "未测 · 不隐藏内容，可做 3 句自测定级";
        else if (ui.shelfShowAll) lvNote = "已显示全部难度（忽略档位隐藏）";
        else if (ui.userLevel == 1) lvNote = "全部难度可见";
        else if (ui.userLevel == 2) lvNote = "自动隐藏 B2" + (hidden > 0 ? "（" + hidden + " 个）" : "");
        else lvNote = "只显示 A2 · 隐藏 B1 / B2" + (hidden > 0 ? "（" + hidden + " 个）" : "");
        k.textEll(lvNote, ix, sy + 80, 13.5f, Theme.MUTED, false, iw);
        btn("shelfAll", "", ui.shelfShowAll ? "按档位隐藏太难内容" : "显示全部难度（忽略档位）",
                ui.shelfShowAll ? "按档位隐藏" : "显示全部难度", ix, sy + 92, 190, 38, false, ui.shelfShowAll, "", Node.SCROLL_NONE, 19, 15);
        btn("levelTest", "", "听力自测定级", "自测定级", ix + 200, sy + 92, 108, 38, false, false, "", Node.SCROLL_NONE, 19, 15);
        k.line(ix, sy + 144, ix + iw, sy + 144, Theme.LINE, 1f);

        // 四组筛选：每组一行高（组名 + 单行滑动胶囊条），选项再多也不换行挤压卡片区
        List<String> chs = new ArrayList<String>();
        chs.add(Shelf.ALL); chs.addAll(Shelf.channels(c));
        String[] lvs = {"全部", "A1", "A2", "B1", "B2", "C1"};
        List<String> tps = new ArrayList<String>();
        tps.add(Shelf.ALL); tps.addAll(Shelf.topics(c));
        float fy = sy + 160;
        fy = filterStrip(0, "来源", "filterSrc", ui.shelfSrc, chs, null, ix, fy, iw) + 8;
        fy = filterStrip(1, "分级", "filterLevel", ui.shelfLevel, Arrays.asList(lvs), c, ix, fy, iw) + 8;
        fy = filterStrip(2, "时长", "filterDur", ui.shelfDur, Arrays.asList(Shelf.DURATIONS), null, ix, fy, iw) + 8;
        fy = filterStrip(3, "主题", "filterTopic", ui.shelfTopic, tps, null, ix, fy, iw) + 4;

        // 结果摘要：当前筛选下的数量 / 隐藏数 / 总时长 / 句数 / 难度分布
        float ry = fy;
        k.line(ix, ry, ix + iw, ry, Theme.LINE, 1f);
        k.textL("当前结果", ix, ry + 24, 13.5f, Theme.TEAL, true);
        String cntTxt = String.valueOf(list.size());
        k.textL(cntTxt, ix, ry + 72, 40, Theme.INK, true);
        k.textL("个视频", ix + k.textW(cntTxt, 40, true) + 10, ry + 70, 15, Theme.MUTED, false);
        if (hidden > 0) {
            String ht = "隐藏 " + hidden;
            float hw2 = k.textW(ht, 13, true) + 20;
            k.fillRound(ix + iw - hw2, ry + 46, hw2, 26, 13, T_AMB);
            k.textC(ht, ix + iw - hw2 / 2f, ry + 59, 13, Theme.AMBER, true);
        }
        int durSum = 0, sentSum = 0;
        int[] lc = new int[6];
        for (Model.Video v : list) {
            durSum += Math.max(0, v.durationSec);
            sentSum += Math.max(0, v.totalSentences);
            int li = levelIdx(v.level);
            if (li >= 0) lc[li]++;
        }
        k.textL("总时长", ix, ry + 112, 13.5f, Theme.MUTED, false);
        k.textR(Fmt.minutesLabel(durSum), ix + iw, ry + 112, 15, Theme.INK2, true);
        k.textL("句子总数", ix, ry + 138, 13.5f, Theme.MUTED, false);
        k.textR(sentSum + " 句", ix + iw, ry + 138, 15, Theme.INK2, true);
        k.line(ix, ry + 154, ix + iw, ry + 154, Theme.LINE, 1f);
        k.textL("难度分布（CEFR 估算）", ix, ry + 178, 13.5f, Theme.MUTED, false);
        float by2 = ry + 190;
        k.fillRound(ix, by2, iw, 12, 6, Theme.CARD2);
        float bx = ix;
        int tot = Math.max(1, list.size());
        for (int li = 0; li < 6; li++) {
            if (lc[li] <= 0) continue;
            float segW = iw * lc[li] / tot;
            k.fillRound(bx, by2, Math.max(4, segW - 2), 12, 6, Theme.levelColor(LV6[li]));
            bx += segW;
        }
        for (int li = 0; li < 6; li++) {
            float lx = ix + (li % 3) * 104, ly = ry + 232 + (li / 3) * 24;
            k.fillCircle(lx + 5, ly - 4, 4.5f, Theme.levelColor(LV6[li]));
            k.textL(LV6[li] + "  " + lc[li], lx + 15, ly, 13, Theme.INK2, lc[li] > 0);
        }
        k.line(ix, sy + sh - 52, ix + iw, sy + sh - 52, Theme.LINE, 1f);
        k.textL("‹←→› 换选项 · ‹OK› 应用筛选", ix, sy + sh - 30, 13.5f, Theme.MUTED, false);
        k.textL("‹↑↓› 换筛选组 / 进卡片 · ‹返回› 首页", ix, sy + sh - 10, 13.5f, Theme.MUTED, false);

        // ---------------- 右侧 3 列 16:9 封面网格（x 516–1776）：一屏 2 整行共 6 张，屏外卡片只注册节点不绘制
        float gx0 = 516, cw = 407, th = cw * 9f / 16f, chh = 333, gy = 20;
        float top = 200, vTop = 198, vBot = 938;
        ui.vpPage[0] = (int) vTop; ui.vpPage[1] = (int) vBot;
        if (list.isEmpty()) {
            card(gx0, top, R - gx0, 170, 22);
            String empty = hidden > 0
                    ? "当前「" + ui.levelName() + "」+ 筛选下没有可显示的课程（按档位隐藏 " + hidden + " 个）· 可点左侧「显示全部难度」或自测定级"
                    : "该筛选下暂无课程，按方向键换 来源 / 分级 / 时长 / 主题";
            k.textC(k.ellipsize(empty, 24, false, (int) (R - gx0 - 72)), (gx0 + R) / 2f, top + 85, 24, Theme.MUTED, false);
            ui.pageMaxScroll = 0; ui.pageScroll = 0;
            hint("‹←→↑↓› 切回筛选项 / 档位按钮 · ‹返回› 首页");
            return;
        }
        int cols = 3;
        int rows = (list.size() + cols - 1) / cols;
        float contentBottom = top + rows * chh + Math.max(0, rows - 1) * gy;
        int maxSc = Math.max(0, (int) Math.ceil(contentBottom - vBot + 8));
        ui.pageScroll = Math.max(0, Math.min(ui.pageScroll, maxSc));
        ui.pageMaxScroll = maxSc;
        int dy = -ui.pageScroll;
        k.c.save();
        k.c.clipRect(gx0 - 8, vTop, R + 4, vBot + 2);
        for (int i = 0; i < list.size(); i++) {
            Model.Video v = list.get(i);
            float x = gx0 + (i % cols) * (cw + gy), yy = top + (i / cols) * (chh + gy) + dy;
            String label = k.ellipsize(Fmt.capFirst(v.title), 18, true, 300);
            int idx = reg("openReal", v.id, label, "", x, yy, cw, chh, 20, Node.SCROLL_PAGE);
            if (yy + chh < vTop - 24 || yy > vBot + 24) continue;   // 屏外卡片：保留焦点节点（索引稳定），跳过绘制与封面加载
            Path p = new Path();
            p.addRoundRect(new RectF(x, yy, x + cw, yy + chh), 20, 20, Path.Direction.CW);
            k.fillRound(x - 2, yy + 5, cw + 4, chh, 22, 0x40050A0F);
            k.c.save();
            k.c.clipPath(p);
            k.fillRound(x, yy, cw, chh, 20, Theme.CARD);
            thumb(v, x, yy, cw, th);              // 16:9 完整封面（不裁切）
            k.line(x, yy + th, x + cw, yy + th, Theme.LINE, 1f);
            // 等级标签按 CEFR 着色：A 青 / B1 琥珀 / B2 橙 / C1 紫
            chip(v.level, x + 12, yy + 10, 26, Theme.levelColor(v.level), Theme.DARK_INK, 14);
            String chsTxt = "真实 · " + k.ellipsize(v.channel, 13, true, cw - 200);
            float cwTxt = k.textW(chsTxt, 13, true) + 20;
            k.fillRound(x + cw - 12 - cwTxt, yy + 10, cwTxt, 26, 13, 0xCC0A1119);
            k.textC(chsTxt, x + cw - 12 - cwTxt / 2f, yy + 23, 13, Theme.INK, true);
            String dur = v.duration;
            float dw = k.textW(dur, 14, true) + 32;
            k.fillRound(x + cw - 12 - dw, yy + th - 38, dw, 26, 8, 0xCC0A1119);
            k.icon("clock", x + cw - 12 - dw + 14, yy + th - 25, 13, Theme.INK);
            k.textL(dur, x + cw - 12 - dw + 24, yy + th - 25, 14, Theme.INK, true);
            k.textEll(Fmt.capFirst(v.title), x + 18, yy + th + 32, 20, Theme.INK, true, cw - 36);
            String sub2 = (spk(v).isEmpty() ? "" : spk(v) + " · ")
                    + v.totalSections + " 节 · " + v.totalSentences + " 句";
            k.textEll(sub2, x + 18, yy + th + 58, 15, Theme.INK2, false, cw - 36);
            int vDone = ui.progress.doneCount(v.id);
            String meta3 = v.wpm + " wpm · " + v.topic + " · " + capLabel(v) + (vDone > 0 ? " · 已练 " + vDone + "/" + v.totalSections : "");
            k.textEll(meta3, x + 18, yy + th + 83, 14.5f, Theme.MUTED, false, cw - 36);
            k.c.restore();
            k.strokeRound(x, yy, cw, chh, 20, Theme.LINE, 1.2f);
            focusIf(idx, x, yy, cw, chh, 20);
        }
        k.c.restore();
        vscroll(1788, vTop, vBot, ui.pageScroll, ui.pageMaxScroll);
        hint("‹↑↓←→› 移动焦点 · 筛选行 ‹←→› 换项 / ‹OK› 应用 · 卡片 ‹OK› 开练第 1 节 · ‹返回› 首页 · 共 " + list.size() + " / " + c.videos.size() + " 个视频");
    }

    // ================================================================ 视频分段 / 小节地图

    private void pageVideo() {
        Model.Video v = ui.curVideo;
        if (v == null) { pageLoading(); return; }
        header("视频分段 · 小节地图", Fmt.capFirst(v.title),
                spk(v) + " · " + v.channel + " · " + v.duration + " · " + v.totalSections + " 节 / " + v.totalSentences + " 句",
                "当前 小节 " + (ui.secIdx + 1) + " / " + v.sections.length);

        float lx = 144, lw = 980, top = 190, chh = 104, gap = 12;
        float vTop = 186, vBot = 930;
        int n = v.sections.length;
        ui.vpPage[0] = (int) vTop; ui.vpPage[1] = (int) vBot;
        float contentBottom = top + n * chh + Math.max(0, n - 1) * gap;
        int maxSc = Math.max(0, (int) Math.ceil(contentBottom - vBot + 8));
        ui.pageScroll = Math.max(0, Math.min(ui.pageScroll, maxSc));
        ui.pageMaxScroll = maxSc;
        int dy = -ui.pageScroll;
        k.c.save();
        k.c.clipRect(144, vTop, 1136, vBot);
        for (int i = 0; i < n; i++) {
            Model.Section s = v.sections[i];
            float y = top + i * (chh + gap) + dy;
            int idx = reg("pickSeg", String.valueOf(i), "小节 " + (i + 1) + " " + s.startLabel + "–" + s.endLabel, "", lx, y, lw, chh, 18, Node.SCROLL_PAGE);
            boolean cur = i == ui.secIdx;
            k.fillRound(lx, y, lw, chh, 18, cur ? 0xFF1E3346 : Theme.CARD);
            k.strokeRound(lx, y, lw, chh, 18, cur ? 0x99FF8247 : Theme.LINE, cur ? 2f : 1.2f);
            k.fillRound(lx + 18, y + 24, 56, 56, 14, cur ? 0x33FF8247 : Theme.CARD2);
            k.textC(Fmt.pad2(s.n), lx + 46, y + 52, 24, cur ? Theme.ORANGE : Theme.INK2, true);
            k.textEll(s.startLabel + "–" + s.endLabel + " · " + s.sentenceCount + " 句", lx + 92, y + 32, 25, Theme.INK, true, 560);
            String sub = s.wpm + " wpm · " + s.level + " · " + s.difficulty + " · " + Math.round(s.durationSec) + " 秒"
                    + (s.changes != null && s.changes.length > 0 ? " · 音变 " + s.changes.length + " 类" : "");
            k.textEll(sub, lx + 92, y + 62, 17, Theme.MUTED, false, 620);
            k.textL("OK 开练本节 · 从第 1 句开始", lx + 92, y + 86, 15, Theme.ORANGE, true);
            float rgx = lx + lw - 22;
            if (ui.progress.isDone(v.id, i)) {
                String t = "已完成"; float w = chipW(t, 28, 14);
                chip(t, rgx - w, y + 16, 28, T_BG, Theme.TEAL, 14);
            }
            if (cur) {
                String t = "当前"; float w = chipW(t, 28, 14);
                chip(t, rgx - w, y + 52, 28, T_ORG, Theme.ORANGE, 14);
            }
            focusIf(idx, lx, y, lw, chh, 18);
        }
        k.c.restore();
        vscroll(1134, vTop, vBot, ui.pageScroll, ui.pageMaxScroll);

        // 右侧当前小节面板
        float rx = 1156, rw = 620;
        card(rx, 190, rw, 740, 22);
        float ix = rx + 28, iw = rw - 56;
        chip("当前小节 · 第 " + (ui.secIdx + 1) + " 节", ix, 212, 28, T_ORG, Theme.ORANGE, 14);
        float th = k.wrap(Fmt.capFirst(v.title), ix, 252, iw, 25, Theme.INK, true, 1.22f, 2);
        k.textEll(spk(v) + " · " + v.channel, ix, Math.max(252 + th + 20, 340), 18, Theme.INK2, false, iw);
        k.line(ix, 370, ix + iw, 370, Theme.LINE, 1f);
        Model.Section s = ui.curSec;
        if (s != null) {
            float ry = 392;
            String[][] rows = {
                    {"小节时间", s.startLabel + "–" + s.endLabel + " · " + s.sentenceCount + " 句"},
                    {"本节时长", Math.round(s.durationSec) + " 秒"},
                    {"语速 / 分级", s.wpm + " wpm · " + s.level + " · " + s.difficulty},
                    {"全片", v.duration + " · " + v.totalSections + " 节 · " + v.totalSentences + " 句"},
                    {"主题", v.topic + (v.topics != null && v.topics.length > 0 ? " · " + Fmt.join(v.topics, " / ") : "")},
                    {"字幕 / 时间轴", v.captionsKind != null && v.captionsKind.contains("自动") ? "自动字幕（ASR）切句 + 词级时间戳" : "人工 CC 英文 + 自动字幕词级时间戳"}
            };
            for (String[] r : rows) {
                k.textL(r[0], ix, ry, 15, Theme.MUTED, false);
                k.textEll(r[1], ix + 128, ry, 17, Theme.INK2, false, iw - 128);
                ry += 36;
            }
            if (v.restSections != null && v.restSections.length > 0) {
                k.textEll("其余 " + v.restSections.length + " 节为纯音乐 / 无字幕（不在小节地图内）", ix, ry + 6, 15, Theme.MUTED, false, iw);
            }
        }
        btnI("play", "startCurrentSeg", "", "开练这一节 · 第 1 句", "开练这一节 · 第 1 句", ix, 704, iw, 58, true, false, "", Node.SCROLL_NONE, 16, 21);
        btnI("prompt", "openSection", "", "看本节句子清单", "看本节句子清单", ix, 774, iw, 54, false, false, "", Node.SCROLL_NONE, 16, 20);
        k.textL("OK 开练本节，或先看句子清单再挑句", ix, 858, 15.5f, Theme.MUTED, false);
        hint("‹←→↑↓› 选小节 / 面板按钮 · ‹OK› 开练本节（自动步从第 1 步开播） · ‹返回› 语料册");
    }

    // ================================================================ 小节句子清单

    private void pageSection() {
        Model.Video v = ui.curVideo;
        if (v == null || ui.curSec == null) { pageLoading(); return; }
        header("小节句子清单",
                "小节 " + (ui.secIdx + 1) + " / " + v.sections.length + " · " + ui.curSec.startLabel + "–" + ui.curSec.endLabel,
                ui.curSents.length + " 句 · " + ui.curSec.wpm + " wpm · " + ui.curSec.level + " · " + ui.curSec.difficulty + " · " + Math.round(ui.curSec.durationSec) + " 秒",
                Fmt.capFirst(v.title));

        int n = ui.curSents.length;
        float lx = 144, lw = 1632, top = 192, chh = 82, gap = 10;
        float vTop = 186, vBot = 930;
        ui.vpPage[0] = (int) vTop; ui.vpPage[1] = (int) vBot;
        float contentBottom = top + n * chh + Math.max(0, n - 1) * gap;
        int maxSc = Math.max(0, (int) Math.ceil(contentBottom - vBot + 8));
        ui.pageScroll = Math.max(0, Math.min(ui.pageScroll, maxSc));
        ui.pageMaxScroll = maxSc;
        int dy = -ui.pageScroll;
        k.c.save();
        k.c.clipRect(144, vTop, 1776, vBot);
        for (int i = 0; i < n; i++) {
            Model.Sentence s = ui.curSents[i];
            float y = top + i * (chh + gap) + dy;
            int idx = reg("pickSentence", String.valueOf(i), "第 " + (i + 1) + " 句", "", lx, y, lw, chh, 16, Node.SCROLL_PAGE);
            boolean cur = i == ui.P.s;
            k.fillRound(lx, y, lw, chh, 16, cur ? 0xFF1E3346 : Theme.CARD);
            k.strokeRound(lx, y, lw, chh, 16, cur ? 0x99FF8247 : Theme.LINE, cur ? 2f : 1.2f);
            k.fillRound(lx + 16, y + 21, 40, 40, 12, cur ? Theme.ORANGE : Theme.CARD2);
            k.textC(String.valueOf(i + 1), lx + 36, y + 41, 18, cur ? Theme.DARK_INK : Theme.INK2, true);
            k.textEll(s.text, lx + 76, y + chh / 2f, 22, cur ? Theme.INK : Theme.INK2, cur, lw - 76 - 330);
            String meta = Fmt.fmtSec(s.startMs / 1000) + "–" + Fmt.fmtSec(s.endMs / 1000) + " · "
                    + String.format(Locale.US, "%.1f", s.durMs / 1000.0) + "s · " + s.words.length + " 词"
                    + (s.changes != null && s.changes.length > 0 ? " · 音变 " + s.changes.length : "")
                    + (s.chunks != null && s.chunks.length > 0 ? " · 词块 " + s.chunks.length : "");
            k.textR(meta, lx + lw - 24, y + chh / 2f, 15, Theme.MUTED, false);
            focusIf(idx, lx, y, lw, chh, 16);
        }
        k.c.restore();
        vscroll(1784, vTop, vBot, ui.pageScroll, ui.pageMaxScroll);
        hint("‹↑↓› 移动焦点（列表自动滚动） · ‹OK› 从该句开练（第 1 步） · ‹返回› 小节地图");
    }

    // ================================================================ 跟读主屏

    private float countWordLines(Model.Sentence s, float size, float areaW) {
        float space = k.textW(" ", size, false) * 0.9f;
        int lines = 1; float cw = 0;
        for (Model.Word w : s.words) {
            float ww = k.textW(w.w, size, false);
            if (cw > 0 && cw + space + ww > areaW) { lines++; cw = 0; }
            if (cw > 0) cw += space;
            cw += ww;
        }
        return lines;
    }

    private float fitWordSize(Model.Sentence s, float areaW, float areaH) {
        if (s.words == null || s.words.length == 0) return 30f;
        float[] cand = {56, 50, 45, 40, 36, 32, 28};
        for (float sz : cand) {
            if (countWordLines(s, sz, areaW) * sz * 1.38f <= areaH) return sz;
        }
        return 28f;
    }

    private void drawSentenceWords(Model.Sentence s, float areaX, float areaY, float areaW, float areaH, float size,
                                   boolean wordCursor, boolean highlight, double elapsed) {
        if (s.words == null || s.words.length == 0) {
            k.textC(k.ellipsize(s.text, 30, false, areaW), 960, areaY + areaH / 2f, 30, Theme.INK, false);
            return;
        }
        float space = k.textW(" ", size, false) * 0.9f;
        List<List<Integer>> lines = new ArrayList<List<Integer>>();
        List<Float> widths = new ArrayList<Float>();
        List<Integer> cur = new ArrayList<Integer>();
        float cw = 0;
        for (int i = 0; i < s.words.length; i++) {
            float ww = k.textW(s.words[i].w, size, false);
            if (!cur.isEmpty() && cw + space + ww > areaW) {
                lines.add(cur); widths.add(cw); cur = new ArrayList<Integer>(); cw = 0;
            }
            if (!cur.isEmpty()) cw += space;
            cw += ww; cur.add(i);
        }
        if (!cur.isEmpty()) { lines.add(cur); widths.add(cw); }
        int spoken = highlight ? s.wordIndexAt(elapsed) : -1;
        float lineH = size * 1.38f;
        float totalH = lines.size() * lineH;
        float startY = areaY + (areaH - totalH) / 2f;
        for (int li = 0; li < lines.size(); li++) {
            List<Integer> ln = lines.get(li);
            float x = areaX + (areaW - widths.get(li)) / 2f;
            float cy = startY + li * lineH + lineH / 2f;
            for (int j = 0; j < ln.size(); j++) {
                int wi = ln.get(j);
                String w = s.words[wi].w;
                float ww = k.textW(w, size, false);
                boolean c = wordCursor && wi == ui.wIdx;
                if (c) {
                    k.fillRound(x - 9, cy - lineH * 0.44f, ww + 18, lineH * 0.88f, 10, Theme.ORANGE);
                    k.textL(w, x, cy, size, Theme.DARK_INK, true);
                } else {
                    int col = wi == spoken ? Theme.ORANGE : (wordCursor ? Theme.INK2 : Theme.INK);
                    k.textL(w, x, cy, size, col, false);
                }
                x += ww + space;
            }
        }
    }

    private void drawRecWave(float cx, float baseY, float totalW, float maxH) {
        int bars = recBars.length;
        float gap = 3f;
        float bw = (totalW - gap * (bars - 1)) / bars;
        float x0 = cx - totalW / 2f;
        for (int i = 0; i < bars; i++) {
            int v = recBars[i];
            float h = Math.max(4f, Math.min(1f, v / 100f) * maxH);
            float x = x0 + i * (bw + gap);
            k.fillRound(x, baseY - h, bw, h, Math.min(bw / 2f, 4f), i >= bars - 14 ? Theme.ORANGE : Theme.TEAL);
        }
    }

    private void pagePractice() {
        Model.Video v = ui.curVideo;
        if (v == null || ui.curSec == null) { pageLoading(); return; }
        Model.Sentence s = ui.curSentence();
        if (s == null) {
            header("跟读主屏", "暂无句子", "本节没有可练习的句子", null);
            hint("‹返回› 上一页");
            return;
        }
        final int step = ui.P.step, n = ui.curSents.length;
        final int need = Math.max(1, ui.P.needLoops(ui.loopCfg));
        final boolean userStep = Steps.USER[step];
        final boolean rec = ui.P.recording;

        // 顶部（与其它页一致的橙色竖条 + 眉题 + 大标题）
        k.fillRound(L, 86, 6, 66, 3, Theme.ORANGE);
        k.textEll("跟读主屏 · 第 " + ui.P.stepNo() + " / " + ui.P.stepTotal() + " 步" + (ui.P.quick ? " · 快练 3 步" : " · 七步法")
                + " · 小节 " + (ui.secIdx + 1) + "/" + v.sections.length
                + " · " + ui.curSec.startLabel + "–" + ui.curSec.endLabel, L + 20, 97, 16, Theme.TEAL, true, 1000);
        String stepTitle = ui.stepLabel(step);
        String stT = k.ellipsize(stepTitle, 38, true, 620);
        k.textL(stT, L + 20, 132, 38, Theme.INK, true);
        float sw = k.textW(stT, 38, true);
        k.textEll(Steps.HINT[step], L + 20 + sw + 18, 137, 18, Theme.INK2, false, 860);
        k.textR("第 " + (ui.P.s + 1) + " / " + n + " 句 · " + Math.max(1, Math.round(ui.curSec.wpm)) + " wpm · " + ui.curSec.difficulty, R, 136, 18, Theme.INK2, true);
        k.line(L, 172, R, 172, Theme.LINE, 1.2f);

        // 进度条：七步法 7 段 / 快练 3 段（已完成为青绿、当前橙底深字、未到为深色描边）
        float sx = L, sy = 190, stripW = 1262, sh = 32;
        final int totalSteps = ui.P.stepTotal();
        final int curStepIdx = ui.P.stepNo() - 1;
        float segW = stripW / (float) totalSteps;
        for (int i = 0; i < totalSteps; i++) {
            float x = sx + i * segW;
            boolean curS = i == curStepIdx, doneS = i < curStepIdx;
            int bgC = curS ? Theme.ORANGE : doneS ? 0xFF1B4340 : 0xFF16222E;
            int fgC = curS ? Theme.DARK_INK : doneS ? Theme.TEAL : Theme.MUTED;
            if (curS) k.fillRound(x - 2, sy - 2, segW + 2, sh + 4, 12, 0x33FF8B4B);
            k.fillRound(x, sy, segW - 6, sh, 10, bgC);
            if (!curS && !doneS) k.strokeRound(x, sy, segW - 6, sh, 10, Theme.LINE, 1f);
            String nm = ui.P.quick ? ((i + 1) + " " + Steps.QUICK_NAMES[i])
                    : ((i + 1) + " " + (Steps.BASE[i] != null ? Steps.BASE[i] : Steps.USER_NAME[i]));
            k.textC(k.ellipsize(nm, 15, curS, segW - 16), x + (segW - 6) / 2f, sy + sh / 2f, 15, fgC, curS);
        }
        // 顶部右侧提示：普通模式显示每句遍数；快练模式显示 3 步流程
        k.textR(ui.P.quick ? "快练：盲听 → 同步朗读 → 录音对比 · 更多里切回七步法"
                : "每句 " + ui.loopCfg.total() + " 遍 · 复读次数在「更多」或按 T", R, 212, 15.5f, Theme.MUTED, false);

        // 舞台卡
        float cx0 = 144, cy0 = 236, cw0 = 1632, ch0 = 330;
        k.shadowDown(cx0, cy0, cw0, ch0, 24);
        k.gradRound(cx0, cy0, cw0, ch0, 24, 0xFF1A2B3B, 0xFF121D28, true);
        k.strokeRound(cx0, cy0, cw0, ch0, 24, Theme.LINE, 1.2f);
        k.strokeRound(cx0 + 1.5f, cy0 + 1.5f, cw0 - 3, ch0 - 3, 22.5f, 0x12FFFFFF, 1f);
        float ix = cx0 + 32, iw = cw0 - 64;
        float chx = ix;
        chx += chip("第 " + (ui.P.s + 1) + " / " + n + " 句", chx, cy0 + 22, 30, T_ORG, Theme.ORANGE, 15) + 10;
        chx += chip(Fmt.fmtSec(s.startMs / 1000) + "–" + Fmt.fmtSec(s.endMs / 1000) + " · "
                + String.format(Locale.US, "%.1f", s.durMs / 1000.0) + " 秒 · " + s.words.length + " 词", chx, cy0 + 22, 30, T_MUT, Theme.INK2, 15) + 10;
        if (s.changes != null && s.changes.length > 0) chip("音变 " + s.changes.length, chx, cy0 + 22, 30, T_AMB, Theme.AMBER, 15);

        String status = null; int statusCol = Theme.MUTED, statusBg = T_MUT;
        if (rec) {
            boolean isShadow = "shadow".equals(ui.recPurpose);
            status = (isShadow ? "● 跟读中 " : "● 录音中 ") + String.format(Locale.US, "%.1f", ui.recorder.elapsedMs() / 1000.0) + " / 30 秒 · OK 结束并评分";
            statusCol = Theme.RED; statusBg = T_RED;
        } else if (ui.shadowPending) {
            status = "♪ 正在听原声 · 播完自动开始跟读录音";
            statusCol = Theme.AMBER; statusBg = T_AMB;
        } else if (ui.wordMode) {
            status = "选词模式 · ←→ 移动 · OK 查词 · ↑ 退出";
            statusCol = Theme.ORANGE; statusBg = T_ORG;
        } else if (ui.streamFailed) {
            status = "在线流失败 · 按 OK 重试";
            statusCol = Theme.RED; statusBg = T_RED;
        } else if (ui.streamPreparing) {
            status = "正在在线取流…";
            statusCol = Theme.AMBER; statusBg = T_AMB;
        } else if (ui.P.paused) {
            status = "已暂停";
            statusCol = Theme.AMBER; statusBg = T_AMB;
        }
        if (status != null) {
            float sw3 = k.textW(status, 15, true) + 27;
            float ssx = cx0 + cw0 - 32 - sw3;
            k.fillRound(ssx, cy0 + 22, sw3, 30, 15, statusBg);
            k.textC(status, ssx + sw3 / 2f, cy0 + 37, 15, statusCol, true);
        }

        if (rec) {
            float fs = fitWordSize(s, iw, 92);
            drawSentenceWords(s, ix, cy0 + 62, iw, 92, fs, false, false, 0);
            drawRecWave(960, cy0 + 248, 720, 42);
        } else if (ui.wordMode || ui.P.cc) {
            float size = fitWordSize(s, iw - 44, 178);
            boolean highlight = ui.P.playing && !ui.P.paused && ui.streamReady;
            drawSentenceWords(s, ix, cy0 + 66, iw, 182, size, ui.wordMode, highlight, ui.P.elapsedMs);
        } else {
            k.textC("字幕已关闭 · 只听节奏与语调", 960, cy0 + 140, 32, Theme.MUTED, false);
            k.textC("第 " + ui.P.stepNo() + " 步「" + stepTitle + "」· " + (ui.P.quick ? "每句 1 遍" : "每句 " + need + " 遍"), 960, cy0 + 190, 21, Theme.INK2, false);
        }

        double durMs = Math.max(1, s.durMs);
        double el = Math.max(0, Math.min(durMs, ui.P.elapsedMs));
        float barW = iw - 220;
        k.bar(ix, cy0 + ch0 - 32, barW, 8, (float) (el / durMs), rec ? Theme.TEAL : Theme.ORANGE, Theme.CARD2);
        String passTxt = userStep ? "确认步" : ("第 " + Math.min(need, ui.P.repeat + 1) + " / " + need + " 遍");
        k.textR(Fmt.fmtSec((int) (el / 1000)) + " / " + Fmt.fmtSec((int) (durMs / 1000)) + " · " + passTxt,
                cx0 + cw0 - 24, cy0 + ch0 - 28, 17, Theme.MUTED, false);

        // 常用胶囊只保留 4 个：重听 · 主操作 · 跟读评分 · 更多（字幕 / 语速 / 选词 / AI 讲整句 / 复读次数 / 语音助手进二级菜单）
        final float gap = 14, rad = 29, bh = 58;
        final float wReplay = 176, wPrimary = 228, wShadow = 216, wMore = 176;
        final float totalW = wReplay + wPrimary + wShadow + wMore + gap * 3;
        float bx = (1920 - totalW) / 2f, by = 582;
        String primText, primLabel;
        if (userStep) {
            primLabel = step == 3 ? "进入难点屏" : step == 5 ? "进入单练" : (rec ? "结束录音" : "开始录音");
            primText = step == 3 ? "进入难点屏" : step == 5 ? "进入单练" : (rec ? "结束录音" : "开始录音");
        } else {
            primText = ui.P.playing && !ui.P.paused ? "暂停" : (ui.P.paused ? "继续" : "播放");
            primLabel = primText;
        }
        btnI("replay", "replay", "", "重听当前句", "重听", bx, by, wReplay, bh, false, false, "pill", Node.SCROLL_NONE, rad, 20); bx += wReplay + gap;
        String primIcon;
        if (userStep) primIcon = (step == 3 || step == 5) ? "arrowRight" : (rec ? "stop" : "mic");
        else primIcon = (ui.P.playing && !ui.P.paused) ? "pause" : "play";
        btnI(primIcon, "primary", "", primLabel, primText, bx, by, wPrimary, bh, true, false, "pill", Node.SCROLL_NONE, rad, 21); bx += wPrimary + gap;
        String shTxt = rec ? "结束并评分" : (ui.shadowPending ? "准备跟读" : "跟读评分");
        String shIcon = rec ? "stop" : (ui.shadowPending ? "headphones" : "mic");
        btnI(shIcon, "shadow", "", rec ? "结束跟读并评分" : "跟读评分", shTxt, bx, by, wShadow, bh, false, rec || ui.shadowPending, "pill", Node.SCROLL_NONE, rad, 20); bx += wShadow + gap;
        btnI("menudots", "menuOpen", "", "更多功能", "更多", bx, by, wMore, bh, false, false, "pill", Node.SCROLL_NONE, rad, 20);

        // 句子队列卡
        float qx = 144, qy = 660, qw = 1112, qh = 256;
        card(qx, qy, qw, qh, 22);
        k.textL("句子队列", qx + 28, qy + 30, 16, Theme.MUTED, true);
        btnI("chevronLeft", "prev", "", "上一句", "上一句", qx + qw - 262, qy + 14, 112, 34, false, false, "", Node.SCROLL_NONE, 17, 15);
        btnI("chevronRight", "next", "", "下一句", "下一句", qx + qw - 140, qy + 14, 112, 34, false, false, "", Node.SCROLL_NONE, 17, 15);
        String prevT = ui.P.s > 0 ? "‹ " + ui.curSents[ui.P.s - 1].text : "‹ （已是本节第 1 句）";
        k.textEll(prevT, qx + 28, qy + 80, 19, ui.P.s > 0 ? Theme.MUTED : Theme.LINE, false, qw - 56);
        k.fillRound(qx + 28, qy + 98, 5, 64, 2.5f, Theme.ORANGE);
        k.wrap(s.text, qx + 46, qy + 94, qw - 76, 24, Theme.INK, true, 1.35f, 2);
        String nextT = ui.P.s < n - 1 ? "› " + ui.curSents[ui.P.s + 1].text : "› （已是本节最后一句）";
        k.textEll(nextT, qx + 28, qy + 190, 19, ui.P.s < n - 1 ? Theme.MUTED : Theme.LINE, false, qw - 56);
        k.bar(qx + 28, qy + 226, qw - 56, 6, (ui.P.s + 1) / (float) Math.max(1, n), Theme.TEAL, Theme.CARD2);

        // 本步要点卡
        float rx = 1272, ry = 660, rw = 504, rh = 256;
        card(rx, ry, rw, rh, 22);
        k.textL("本步要点", rx + 26, ry + 30, 16, Theme.MUTED, true);
        k.textR("不评分 · 不排名", rx + rw - 26, ry + 30, 14, Theme.MUTED, false);
        k.wrap(Steps.HINT[step], rx + 26, ry + 50, rw - 52, 18, Theme.INK, false, 1.35f, 3);
        k.line(rx + 26, ry + 126, rx + rw - 26, ry + 126, Theme.LINE, 1f);
        if (userStep) {
            k.textL("确认步骤 · 不自动播放", rx + 26, ry + 150, 19, Theme.TEAL, true);
            String ul = step == 3 ? "按 OK → 难点屏（挑出难读的音变点）" : step == 5 ? "按 OK → 难点屏单练标记句" : "按 OK /「跟读评分」→ 听原声后录音，读完按 OK 出分";
            k.textEll(ul, rx + 26, ry + 180, 16, Theme.INK2, false, rw - 52);
            k.bar(rx + 26, ry + 200, rw - 52, 6, rec ? Math.min(1f, ui.recorder.elapsedMs() / 30000f) : 0f, Theme.TEAL, Theme.CARD2);
            String rl = rec ? "跟读中 · " + String.format(Locale.US, "%.1f", ui.recorder.elapsedMs() / 1000.0) + " 秒 / 30 秒（上限自动结束）"
                    : "录音只在本机算分与对比，不上传、不保存到服务端";
            k.textEll(rl, rx + 26, ry + 228, 15, Theme.MUTED, false, rw - 52);
        } else {
            k.textL("第 " + Math.min(need, ui.P.repeat + 1) + " / " + need + " 遍 · 自动连播", rx + 26, ry + 150, 19, Theme.TEAL, true);
            k.bar(rx + 26, ry + 170, rw - 52, 6, ui.P.repeat / (float) need, Theme.ORANGE, Theme.CARD2);
            String chg;
            if (s.changes != null && s.changes.length > 0) {
                Model.Change c0 = s.changes[0];
                chg = "音变：" + c0.type + " " + c0.from + " → " + c0.to + (s.changes.length > 1 ? " 等 " + s.changes.length + " 处" : "");
            } else chg = "本句无预标音变 · 按意群平稳读出";
            k.textEll(chg, rx + 26, ry + 202, 16, Theme.AMBER, false, rw - 52);
            k.textL("语速 " + String.format(Locale.US, "%.1f", ui.P.speed) + "x · " + Math.max(1, Math.round(ui.curSec.wpm)) + " wpm", rx + 26, ry + 230, 15, Theme.MUTED, false);
        }
        hint("‹←→› 切句 / 选胶囊 · ‹↑› 选词 · ‹OK› 确认 · 「跟读评分」听原声后自动录音并出分 · 「更多」字幕/语速/选词/AI/复读/语音 · ‹V› 语音指令 · ‹返回›");
    }

    // ================================================================ 难点屏

    private void pageHard() {
        List<Ui.HardItem> items = ui.hardItems();
        Model.Sentence cur = ui.curSentence();
        header("难点屏", "单练难点 · " + ui.curSents.length + " 句",
                "勾选要单练的音变点，其余句子自动跳过 · 不评分、不排名", "已选 " + ui.hardCheckedCount() + " / " + Math.max(ui.hardCount, items.size()));

        float top = 194, hgt = 66, gap = 10, lx = 144, lw = 1632;
        if (items.isEmpty()) {
            card(lx, top, lw, 130, 20);
            k.textC("本小节没有预标音变点，直接按 OK 进入下一步", 960, top + 65, 24, Theme.MUTED, false);
        } else {
            float vTop = 188, vBot = 812;
            ui.vpPage[0] = (int) vTop; ui.vpPage[1] = (int) vBot;
            int shown = ui.hardChecked.length;
            float contentBottom = top + shown * hgt + Math.max(0, shown - 1) * gap;
            int maxSc = Math.max(0, (int) Math.ceil(contentBottom - vBot + 8));
            ui.pageScroll = Math.max(0, Math.min(ui.pageScroll, maxSc));
            ui.pageMaxScroll = maxSc;
            int dy = -ui.pageScroll;
            k.c.save();
            k.c.clipRect(144, vTop, 1776, vBot);
            for (int i = 0; i < shown && i < items.size(); i++) {
                Ui.HardItem h = items.get(i);
                float y = top + i * (hgt + gap) + dy;
                boolean ck = ui.hardChecked[i];
                int idx = reg("mark", String.valueOf(i), "难点 " + (i + 1) + " " + h.type + " " + h.from, "", lx, y, lw, hgt, 16, Node.SCROLL_PAGE);
                k.fillRound(lx, y, lw, hgt, 16, ck ? 0xFF1E3346 : Theme.CARD);
                k.strokeRound(lx, y, lw, hgt, 16, ck ? 0x88FF8247 : Theme.LINE, ck ? 1.8f : 1.2f);
                float bx = lx + 22, bcy = y + hgt / 2f;
                k.fillRound(bx, bcy - 14, 28, 28, 8, ck ? Theme.ORANGE : Theme.CARD2);
                if (!ck) k.strokeRound(bx, bcy - 14, 28, 28, 8, Theme.LINE, 1.6f);
                if (ck) {
                    k.line(bx + 7, bcy, bx + 12, bcy + 6, Theme.DARK_INK, 3.5f);
                    k.line(bx + 12, bcy + 6, bx + 21, bcy - 6, Theme.DARK_INK, 3.5f);
                }
                float tx = lx + 68;
                tx += chip("第 " + (h.si + 1) + " 句", tx, y + 18, 30, T_MUT, Theme.INK2, 14) + 10;
                tx += chip(h.type, tx, y + 18, 30, T_AMB, Theme.AMBER, 14) + 8;
                k.textL(Steps.stars(h.type), tx, y + 33, 15, Theme.AMBER, true);
                k.textEll(h.from + " → " + h.to, lx + 420, y + hgt / 2f, 22, Theme.INK, true, 620);
                k.textEll(h.hint, lx + 1060, y + hgt / 2f, 17, Theme.MUTED, false, lw - 1080);
                focusIf(idx, lx, y, lw, hgt, 16);
            }
            k.c.restore();
            vscroll(1784, vTop, vBot, ui.pageScroll, ui.pageMaxScroll);
        }
        // 当前句提示条
        if (cur != null) {
            k.fillRound(lx, 824, lw, 54, 14, Theme.CARD2);
            k.textL("当前句 · 第 " + (ui.P.s + 1) + " 句", lx + 22, 851, 15, Theme.TEAL, true);
            k.textEll(cur.text, lx + 190, 851, 19, Theme.INK2, false, lw - 220);
        }
        btnI("arrowRight", "hardDone", "", "进入下一步", "进入下一步 · 第 " + (ui.P.step + 2) + " 步", lx, 892, 360, 44, true, false, "", Node.SCROLL_NONE, 22, 19);
        hint("‹↑↓› 移动 · ‹OK› 勾选 / 取消 · 再次 ‹OK› 进入下一步（若焦点在按钮） · ‹返回› 跟读主屏");
    }

    // ================================================================ 录音对比

    private void pageCompare() {
        Model.Sentence s = ui.curSentence();
        if (s == null) { pageLoading(); return; }
        final ShadowScore.Result sr = ui.lastScore;
        boolean ok = ui.lastRec != null && ui.lastRec.ok;
        header("跟读评分 · 录音对比", "跟读评分 · 录音对比",
                "第 " + (ui.P.s + 1) + " 句 · 本地信号评分（节奏 / 时长 / 停顿 / 音量 / 起音）：不联网、不排名，不是音素级发音评测",
                "录音 " + ui.recCount + " 次");
        // 按钮先注册：foc=2 →「再读一次」（听原声 → 自动开始跟读录音 → 出分）
        float by = 848, bh = 54;
        btnI("replay", "cmpListen", "", "重听原句", "重听原句", 144, by, 250, bh, false, false, "", Node.SCROLL_NONE, 22, 20);
        btnI("play", "cmpPlayRec", "", "播放我的录音", "播放我的录音", 408, by, 260, bh, false, false, "", Node.SCROLL_NONE, 22, 20);
        btnI("mic", "cmpRerecord", "", "再读一次（听原声→自动录音→评分）", "再读一次", 682, by, 300, bh, false, false, "", Node.SCROLL_NONE, 22, 20);
        btnI("check", "cmpDone", "", "完成", ui.P.step == 6 ? "完成 · 看小节小结" : "完成 · 回跟读主屏", 996, by, 300, bh, true, false, "", Node.SCROLL_NONE, 22, 20);
        k.textL("再读一次 = 先重听原句 → 播完自动开始跟读录音 → 按 OK 结束即出分", 1312, by + 32, 15, Theme.MUTED, false);

        // ---------------------------------------------------------------- 左：评分卡
        float lx = 144, ly = 192, lw = 760, lh = 508;
        card(lx, ly, lw, lh, 22);
        k.textL("跟读评分", lx + 30, ly + 34, 16, Theme.TEAL, true);
        String tag = "本地信号评分 · 满分 100";
        float tw = chipW(tag, 28, 14);
        chip(tag, lx + lw - 28 - tw, ly + 18, 28, T_ORG, Theme.ORANGE, 14);
        k.line(lx + 30, ly + 52, lx + lw - 30, ly + 52, Theme.LINE, 1f);

        String[] tipList;
        if (sr == null) {
            k.textL("—", lx + 36, ly + 146, 84, Theme.MUTED, true);
            k.textL("/ 100", lx + 180, ly + 146, 26, Theme.MUTED, false);
            k.textL("还没有评分", lx + 36, ly + 190, 22, Theme.INK2, true);
            tipList = new String[]{"按下方「再读一次」：先听原句原声 → 自动开始跟读录音 → 按 OK 结束即可得到评分。"};
            k.textL("评分在本机用录音能量包络与原句词级时间轴计算", lx + 30, ly + lh - 26, 15, Theme.MUTED, false);
        } else if (!sr.valid) {
            k.textL("0", lx + 36, ly + 146, 84, Theme.RED, true);
            k.textL("/ 100", lx + 106, ly + 146, 26, Theme.MUTED, false);
            float gw = chipW("未检测到人声", 34, 16);
            chip("未检测到人声", lx + 210, ly + 104, 34, T_RED, Theme.RED, 16);
            k.textL("评分无效 · 需要重录", lx + 36, ly + 190, 22, Theme.INK2, true);
            k.wrap("麦克风没有采集到足够的人声（有效帧不足或平均音量过低），因此不打分。请确认电视 / 遥控器麦克风可用并靠近朗读；若设备无可用麦克风，可先用「重听原句」练节奏。",
                    lx + 30, ly + 228, lw - 60, 17, Theme.INK2, false, 1.45f, 5);
            k.textL("录音属性：时长 " + String.format(Locale.US, "%.1f", sr.recDurMs / 1000.0) + " 秒 · 平均 " + Math.round(ui.lastRec.avgDb) + " dB · 峰值 " + Math.round(ui.lastRec.peakDb) + " dB",
                    lx + 30, ly + lh - 26, 15, Theme.MUTED, false);
            tipList = sr.tips;
        } else {
            float totalW = k.textW(String.valueOf(sr.total), 84, true);
            k.textL(String.valueOf(sr.total), lx + 36, ly + 146, 84, sr.total >= 80 ? Theme.ORANGE : sr.total >= 65 ? Theme.INK : Theme.RED, true);
            k.textL("/ 100", lx + 36 + totalW + 10, ly + 146, 26, Theme.MUTED, false);
            float gw = chipW(sr.grade, 34, 16);
            int gbg = sr.total >= 80 ? T_ORG : sr.total >= 65 ? T_BG : T_RED;
            int gfg = sr.total >= 80 ? Theme.ORANGE : sr.total >= 65 ? Theme.TEAL : Theme.RED;
            chip(sr.grade, lx + 36 + totalW + 100, ly + 104, 34, gbg, gfg, 16);
            k.textL("总分 = 节奏 30 + 完整 20 + 流利 20 + 音量 15 + 起音 15", lx + 36, ly + 182, 15, Theme.MUTED, false);
            String[][] rows = {
                    {"节奏同步", "与原句词级节奏包络的相关度", String.valueOf(sr.rhythm), String.valueOf(ShadowScore.MAX_RHYTHM)},
                    {"时长完整", "录音 / 原句时长贴近度 + 有效发声占比", String.valueOf(sr.complete), String.valueOf(ShadowScore.MAX_COMPLETE)},
                    {"流利停顿", "发声段内的停顿占比（越少越好）", String.valueOf(sr.fluency), String.valueOf(ShadowScore.MAX_FLUENCY)},
                    {"音量清晰", "平均音量与峰值音量", String.valueOf(sr.volume), String.valueOf(ShadowScore.MAX_VOLUME)},
                    {"起音响应", "开口延迟（约 0.3–0.6 秒最佳）", String.valueOf(sr.onset), String.valueOf(ShadowScore.MAX_ONSET)}
            };
            for (int i = 0; i < rows.length; i++) {
                float ry = ly + 208 + i * 53;
                k.textL(rows[i][0], lx + 34, ry, 17, Theme.INK, true);
                k.textEll(rows[i][1], lx + 130, ry, 14, Theme.MUTED, false, 380);
                k.textR(rows[i][2] + " / " + rows[i][3], lx + lw - 32, ry, 17, Theme.ORANGE, true);
                int mx = Integer.parseInt(rows[i][3]);
                k.bar(lx + 34, ry + 10, lw - 68, 7, Math.min(1f, Integer.parseInt(rows[i][2]) / (float) Math.max(1, mx)),
                        Integer.parseInt(rows[i][2]) >= mx * 0.7f ? Theme.TEAL : Theme.ORANGE, Theme.CARD2);
            }
            k.textL("50ms 能量包络 vs 原句时间轴 · 本机计算 · 无 LLM / 无云端上传", lx + 30, ly + lh - 24, 14, Theme.MUTED, false);
            tipList = sr.tips;
        }

        // ---------------------------------------------------------------- 右：原句 vs 我的录音
        float rx = 928, ry0 = 192, rw = 848, rh = 508;
        card(rx, ry0, rw, rh, 22);
        k.textL("原句 vs 我的录音", rx + 28, ry0 + 34, 16, Theme.TEAL, true);
        k.textR(Fmt.fmtSec(s.startMs / 1000) + "–" + Fmt.fmtSec(s.endMs / 1000) + " · "
                + String.format(Locale.US, "%.1f", s.durMs / 1000.0) + " 秒 · " + s.words.length + " 词", rx + rw - 28, ry0 + 34, 15, Theme.MUTED, false);
        k.wrap(s.text, rx + 28, ry0 + 64, rw - 56, 20, Theme.INK, true, 1.38f, 2);
        k.line(rx + 28, ry0 + 138, rx + rw - 28, ry0 + 138, Theme.LINE, 1f);

        float recWpm = ok && ui.lastRec.durMs > 0 ? s.words.length / (ui.lastRec.durMs / 60000f) : 0;
        String[][] m = {
                {"原句时长", String.format(Locale.US, "%.1f 秒", s.durMs / 1000.0)},
                {"原句语速", Math.max(1, Math.round(ui.curSec.wpm)) + " wpm"},
                {"起音延迟", ok ? (ui.lastRec.onsetMs >= 0 ? ui.lastRec.onsetMs + " ms" : "未检测到") : "—"},
                {"我的录音", ok ? String.format(Locale.US, "%.1f 秒", ui.lastRec.durMs / 1000.0) : "—"},
                {"录音语速", ok ? Math.round(recWpm) + " wpm" : "—"},
                {"平均 / 峰值", ok ? Math.round(ui.lastRec.avgDb) + " / " + Math.round(ui.lastRec.peakDb) + " dB" : "—"}
        };
        for (int i = 0; i < m.length; i++) {
            int col = i % 2, row = i / 2;
            float cx = rx + 28 + col * 400, cy = ry0 + 166 + row * 46;
            k.textL(m[i][0], cx, cy, 14, Theme.MUTED, false);
            k.textL(m[i][1], cx + 108, cy, 20, Theme.INK, true);
        }
        // 包络图
        float gx = rx + 28, gy = ry0 + 320, gw = rw - 56, gh = 92;
        k.fillRound(gx, gy, gw, gh, 10, 0xFF14202B);
        if (ok && ui.lastRec.env != null && ui.lastRec.env.length > 0) {
            int bars = Math.min(ui.lastRec.env.length, 160);
            float bw = gw / bars;
            for (int i = 0; i < bars; i++) {
                int v = ui.lastRec.env[(int) ((long) i * ui.lastRec.env.length / bars)];
                float hh = Math.max(2f, Math.min(1f, v / 100f) * (gh - 10));
                k.fillRound(gx + i * bw, gy + gh - 4 - hh, Math.max(1.5f, bw - 1f), hh, 1.5f, v >= ShadowScore.VOICE_LEVEL ? Theme.TEAL : 0xFF3A4A58);
            }
        } else {
            k.textC(ok ? "无包络数据" : "还没有录音：按「再读一次」开始跟读", gx + gw / 2f, gy + gh / 2f, 19, Theme.MUTED, false);
        }
        k.textL("50ms 帧能量包络 0–100（青色 = 发声帧，阈值 " + ShadowScore.VOICE_LEVEL + "）", gx, gy + gh + 22, 14, Theme.MUTED, false);
        String extra = ok ? ("停顿占比 " + Math.round(ui.lastRec.pauseRatio * 100) + "% · 采样源 " + ((ui.micSource == null || ui.micSource.isEmpty()) ? "—" : ui.micSource)
                + " · 预标音变 " + (s.changes != null ? s.changes.length : 0) + " 处") : "还没有可用的录音数据";
        k.textL(extra, gx, ry0 + rh - 22, 14, Theme.MUTED, false);
        if (ui.micErr != null && !ui.micErr.isEmpty()) k.textR("麦克风：" + k.ellipsize(ui.micErr, 14, false, 300), rx + rw - 28, ry0 + rh - 22, 14, Theme.RED, false);

        // ---------------------------------------------------------------- 底部：反馈建议
        float dx = 144, dy = 712, dw = 1632, dh = 122;
        card(dx, dy, dw, dh, 22);
        k.textL("反馈建议", dx + 28, dy + 30, 15, Theme.TEAL, true);
        k.textR("本地规则生成 · 最多 3 条 · 不排名", dx + dw - 28, dy + 30, 14, Theme.MUTED, false);
        if (tipList != null) {
            for (int i = 0; i < tipList.length && i < 3; i++) {
                k.textEll((i + 1) + ". " + tipList[i], dx + 28, dy + 56 + i * 24, 16, Theme.INK2, false, dw - 56);
            }
        }
        hint("‹←→↑↓› 选按钮（默认停在「再读一次」） · ‹OK› 执行 · ‹返回› 跟读主屏");
    }

    private String changesLine(Model.Sentence s) {
        if (s.changes == null || s.changes.length == 0) return "无预标音变";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.changes.length && i < 4; i++) {
            if (i > 0) b.append("；");
            Model.Change c = s.changes[i];
            b.append(c.type).append(' ').append(c.from).append("→").append(c.to);
        }
        if (s.changes.length > 4) b.append(" 等 " + s.changes.length + " 处");
        return b.toString();
    }

    // ================================================================ 小节小结

    private void pageSummary() {
        Model.Video v = ui.curVideo;
        if (v == null || ui.curSec == null) { pageLoading(); return; }
        header("小节小结", "小节 " + (ui.secIdx + 1) + " 完成",
                Fmt.capFirst(v.title) + " · " + ui.curSec.startLabel + "–" + ui.curSec.endLabel + " · " + ui.curSents.length + " 句",
                "已记入学习记录");

        btnI("next", "summaryNext", "", "下一节", "下一节", 144, 578, 260, 58, true, false, "", Node.SCROLL_NONE, 22, 21);
        btnI("home", "summaryHome", "", "回首页", "回首页", 420, 578, 190, 58, false, false, "", Node.SCROLL_NONE, 22, 21);
        btnI("clock", "reviewOpen", "", "今日复习", "今日复习 " + ui.progress.reviewCount() + " 项（到期 " + ui.reviewDueCount() + "）", 626, 578, 340, 58, false, false, "", Node.SCROLL_NONE, 22, 20);
        k.textL("下一节按「易 / 难交替」自动跳转（已学完跳过）", 986, 607, 15, Theme.MUTED, false);

        // 左：本节重点
        float lx = 144, ly = 190, lw = 980, lh = 360;
        card(lx, ly, lw, lh, 22);
        k.textL("本节重点", lx + 30, ly + 30, 16, Theme.MUTED, true);
        long totalMs = 0;
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<String, Integer>();
        for (Model.Sentence s : ui.curSents) {
            totalMs += s.durMs;
            if (s.changes != null) for (Model.Change c : s.changes) {
                Integer n0 = counts.get(c.type);
                counts.put(c.type, n0 == null ? 1 : n0 + 1);
            }
        }
        String[][] m = {
                {"句子数", String.valueOf(ui.curSents.length)},
                {"总时长", Fmt.fmtMs((int) totalMs)},
                {"平均语速", Math.max(1, Math.round(ui.curSec.wpm)) + " wpm"}
        };
        for (int i = 0; i < 3; i++) {
            float cx = lx + 30 + i * 300;
            k.textL(m[i][0], cx, ly + 72, 15, Theme.MUTED, false);
            k.textL(m[i][1], cx, ly + 112, 36, Theme.INK, true);
        }
        chip(ui.curSec.level + " · " + ui.curSec.difficulty, lx + lw - 30 - chipW(ui.curSec.level + " · " + ui.curSec.difficulty, 30, 15), ly + 26, 30, T_AMB, Theme.AMBER, 15);
        k.line(lx + 30, ly + 150, lx + lw - 30, ly + 150, Theme.LINE, 1f);
        StringBuilder cb = new StringBuilder();
        if (counts.isEmpty()) cb.append("无预标音变");
        else {
            boolean first = true;
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                if (!first) cb.append(" · ");
                cb.append(e.getKey()).append(" ×").append(e.getValue());
                first = false;
            }
        }
        k.textL("预标音变", lx + 30, ly + 180, 15, Theme.MUTED, true);
        float h1 = k.wrap(cb.toString(), lx + 126, ly + 168, lw - 160, 19, Theme.AMBER, false, 1.42f, 2);
        float cy2 = ly + 180 + h1 + 16;
        k.textL("高频词块", lx + 30, cy2, 15, Theme.MUTED, true);
        List<String> chunks = ui.chunkList();
        String chLine = chunks.isEmpty() ? "本小节暂无高频词块" : Fmt.join(chunks.toArray(new String[chunks.size()]), "  /  ");
        k.wrap(chLine, lx + 126, cy2 - 12, lw - 160, 19, Theme.TEAL, false, 1.42f, 3);

        // 右：学习记录已更新
        float rx = 1148, ry = 190, rw = 628, rh = 360;
        card(rx, ry, rw, rh, 22);
        k.textL("学习记录已更新", rx + 30, ry + 30, 16, Theme.MUTED, true);
        String[][] rows = {
                {"本视频已完成", ui.progress.doneCount(v.id) + " / " + v.sections.length + " 节"},
                {"累计完成小节", ui.progress.totalDoneSections() + " 节"},
                {"今日专注", Math.max(0, ui.progress.focusOn(ui.today()) / 60) + " 分钟"},
                {"连续打卡", ui.progress.streak(ui.todayDays()) + " 天"},
                {"生词本", ui.vocab.size() + " 词 · 待复习 " + ui.vocab.dueCount() + " 词"}
        };
        for (int i = 0; i < rows.length; i++) {
            float cy = ry + 78 + i * 52;
            k.textL(rows[i][0], rx + 30, cy, 17, Theme.MUTED, false);
            k.textR(rows[i][1], rx + rw - 30, cy, 20, Theme.INK, true);
            if (i < rows.length - 1) k.line(rx + 30, cy + 26, rx + rw - 30, cy + 26, Theme.LINE, 1f);
        }
        k.textL("下次打开首页会从上次练到的位置继续", rx + 30, ry + rh - 26, 15, Theme.MUTED, false);

        // 词块加入复习队列
        float qx = 144, qy = 654, qw = 1632, qh = 262;
        card(qx, qy, qw, qh, 22);
        k.textL("加入明日复习队列 · 高频词块", qx + 30, qy + 32, 16, Theme.MUTED, true);
        k.textR("OK 切换 · 已加入 " + ui.progress.reviewCount() + " 项 · 今天到期 " + ui.reviewDueCount() + " 项", qx + qw - 30, qy + 32, 15, Theme.MUTED, false);
        if (chunks.isEmpty()) {
            k.textL("本小节暂无高频词块", qx + 30, qy + 90, 20, Theme.MUTED, false);
        } else {
            float x = qx + 30, y = qy + 66, hh = 54, gap = 12;
            int limit = Math.min(chunks.size(), 7);
            for (int i = 0; i < limit; i++) {
                String c = chunks.get(i);
                String label = c;
                float w = k.textW(label, 20, true) + 64;
                if (x + w > qx + qw - 30 && x > qx + 30) { x = qx + 30; y += hh + gap; }
                int idx = reg("chunk", c, "复习 " + c, "", x, y, w, hh, 27, Node.SCROLL_NONE);
                boolean in = ui.progress.inReview(c);
                k.fillRound(x, y, w, hh, 27, in ? 0x334FD1C5 : Theme.CARD2);
                k.strokeRound(x, y, w, hh, 27, in ? Theme.TEAL : Theme.LINE, in ? 1.8f : 1f);
                k.textC((in ? "✓ " : "+ ") + label, x + w / 2f, y + hh / 2f, 20, in ? Theme.TEAL : Theme.INK2, true);
                focusIf(idx, x, y, w, hh, 27);
                x += w + gap;
            }
            k.textL("次日到期后以「原声带读」出现在『今日复习』（首页进入）；在复习页点「记住了 / 忘了」按 1→3→7→15 天推进，第 4 轮掌握后移出。", qx + 30, qy + qh - 34, 16, Theme.MUTED, false);
        }
        hint("‹←→↑↓› 移动焦点 · ‹OK› 下一节 / 回首页 / 切换词块复习 · ‹返回› 跟读主屏");
    }

    // ================================================================ 学习记录

    private void pageStats() {
        header("学习记录", "学习记录",
                "8 周计划：每周 ≥" + Progress.WEEK_TARGET + " 次 · 每次 ≥" + Progress.DAY_TARGET_MIN + " 分钟 · 每 4 周基线对比（语速 wpm / 句中停顿）· 本机保存",
                "今天 " + ui.today());
        int todayM = ui.progress.todayMinutes(ui.todayDays());
        int wk = ui.progress.thisWeekDays(ui.todayDays());
        int planWeek = ui.progress.planWeek(ui.todayDays());
        boolean dayOk = todayM >= Progress.DAY_TARGET_MIN, weekOk = wk >= Progress.WEEK_TARGET;

        // 5 个统计卡
        String[][] st = {
                {String.valueOf(Math.max(0, ui.progress.focusOn(ui.today()) / 60)), "今日专注（分钟）",
                        dayOk ? "已达标（每日 ≥" + Progress.DAY_TARGET_MIN + " 分钟）" : "目标 " + Progress.DAY_TARGET_MIN + " 分钟 · 还差 " + Math.max(0, Progress.DAY_TARGET_MIN - todayM) + " 分钟"},
                {wk + "/" + Progress.WEEK_TARGET, "本周打卡（次）", weekOk ? "本周目标已达成" : "每周 ≥" + Progress.WEEK_TARGET + " 次"},
                {String.valueOf(ui.progress.streak(ui.todayDays())), "连续打卡（天）", "有专注记录即算一天"},
                {String.valueOf(ui.progress.totalDoneSections()), "完成小节（节）", "走到小节小结即记完成"},
                {String.valueOf(ui.vocab.size()), "生词本（词）", "待复习 " + ui.vocab.dueCount() + " 词"}
        };
        int[] accents = {dayOk ? Theme.TEAL : Theme.ORANGE, weekOk ? Theme.TEAL : Theme.ORANGE, Theme.VIOLET, Theme.TEAL, Theme.AMBER};
        for (int i = 0; i < st.length; i++) {
            float x = 144 + i * 328, y = 190, w = 320, h = 132;
            card(x, y, w, h, 20);
            k.fillRound(x + w / 2f - 22, y + 15, 44, 4, 2, accents[i]);
            k.textC(st[i][1], x + w / 2f, y + 37, 15.5f, Theme.INK2, false);
            int valCol = i == 0 ? (dayOk ? Theme.TEAL : Theme.ORANGE) : i == 1 ? (weekOk ? Theme.TEAL : Theme.ORANGE) : Theme.INK;
            k.textC(st[i][0], x + w / 2f, y + 74, 38, valCol, true);
            k.textC(st[i][2], x + w / 2f, y + 111, 13.5f, Theme.MUTED, false);
        }

        // 左：8 周打卡柱状图（最近 8 个自然周，本周在最右）
        float lx = 144, ly = 338, lw = 1000, lh = 286;
        card(lx, ly, lw, lh, 22);
        k.textL("8 周计划 · 每周打卡次数（目标 ≥ " + Progress.WEEK_TARGET + " 次）", lx + 30, ly + 30, 16, Theme.MUTED, true);
        k.textR("第 " + planWeek + " / " + Progress.PLAN_WEEKS + " 周 · 本周 " + wk + " / " + Progress.WEEK_TARGET + " 次 · 累计专注 "
                + Fmt.minutesLabel(ui.progress.totalFocusSec()), lx + lw - 30, ly + 30, 14, weekOk ? Theme.TEAL : Theme.ORANGE, true);
        int[] wDays = ui.progress.weekActiveDays(ui.todayDays());
        float baseY = ly + lh - 42, chartH = 162;
        float goalY = baseY - chartH * Progress.WEEK_TARGET / 7f;
        k.line(lx + 44, goalY, lx + lw - 44, goalY, 0x77FF8247, 1.2f);
        k.textR("目标 ≥" + Progress.WEEK_TARGET + " 次", lx + lw - 44, goalY - 12, 12, Theme.AMBER, true);
        for (int i = 0; i < 8; i++) {
            int d = wDays[i];
            float colX = lx + 69 + i * 114;
            float bh = Math.max(4f, Math.min(1f, d / 7f) * chartH);
            boolean isCurW = i == 7, hit = d >= Progress.WEEK_TARGET;
            int barC = isCurW ? (hit ? Theme.TEAL : Theme.ORANGE) : (d == 0 ? Theme.CARD2 : (hit ? 0xFF3D7C77 : 0xAA5A6E7C));
            k.fillRound(colX, baseY - bh, 64, bh, 10, barC);
            if (d == 0) k.strokeRound(colX, baseY - bh, 64, bh, 10, Theme.LINE, 1f);
            k.textC(String.valueOf(d), colX + 32, baseY - bh - 15, 16, (isCurW || hit) ? Theme.TEAL : Theme.INK2, true);
            String wl = isCurW ? "本周" : ("-" + (7 - i) + " 周");
            k.textC(wl, colX + 32, baseY + 24, 14, isCurW ? Theme.INK : Theme.MUTED, isCurW);
        }
        k.line(lx + 40, baseY + 2, lx + lw - 40, baseY + 2, Theme.LINE, 1.2f);

        // 右：每 4 周基线对比（语速 wpm · 句中停顿次数）
        float rx = 1168, ry = 338, rw = 608, rh = 286;
        card(rx, ry, rw, rh, 22);
        k.textL("每 4 周基线对比", rx + 28, ry + 30, 16, Theme.MUTED, true);
        k.textR("跟读录音自动采样 · 每 " + Progress.BASELINE_EVERY_DAYS + " 天重测", rx + rw - 28, ry + 30, 14, Theme.MUTED, false);
        Progress.Baseline lb = ui.progress.latestBaseline();
        Progress.Baseline pb = ui.progress.previousBaseline();
        if (lb == null) {
            k.wrap("还没有基线：在跟读主屏完成一次有效录音（「跟读评分」读完出分），会自动记录本次语速（wpm）与句中停顿次数；之后每 "
                    + Progress.BASELINE_EVERY_DAYS + " 天重测一次并与上次对比。", rx + 28, ry + 64, rw - 56, 17, Theme.INK2, false, 1.46f, 5);
        } else {
            int since = Math.max(0, ui.todayDays() - lb.day);
            int next = Math.max(0, Progress.BASELINE_EVERY_DAYS - since);
            float c0 = rx + 28, c1 = rx + rw / 2f + 8;
            k.textL("语速（wpm）", c0, ry + 96, 14, Theme.MUTED, false);
            k.textL(lb.wpm + " wpm", c0, ry + 138, 38, Theme.ORANGE, true);
            String wpmDelta = pb == null ? "首次基线 · 下次重测后对比" : ((lb.wpm - pb.wpm >= 0 ? "+" : "") + (lb.wpm - pb.wpm) + " wpm（上次 " + pb.wpm + "）");
            int wpmCol = pb == null ? Theme.MUTED : (lb.wpm >= pb.wpm ? Theme.TEAL : Theme.AMBER);
            k.textEll(wpmDelta, c0, ry + 172, 15, wpmCol, true, rw / 2f - 40);
            k.textL("句中停顿（次，越少越好）", c1, ry + 96, 14, Theme.MUTED, false);
            k.textL(lb.pauses + " 次", c1, ry + 138, 38, Theme.ORANGE, true);
            String pDelta = pb == null ? "首次基线 · 下次重测后对比" : ((lb.pauses - pb.pauses > 0 ? "+" : "") + (lb.pauses - pb.pauses) + " 次（上次 " + pb.pauses + "）");
            int pCol = pb == null ? Theme.MUTED : (lb.pauses <= pb.pauses ? Theme.TEAL : Theme.AMBER);
            k.textEll(pDelta, c1, ry + 172, 15, pCol, true, rw / 2f - 40);
            k.line(rx + 28, ry + 200, rx + rw - 28, ry + 200, Theme.LINE, 1f);
            k.textEll("最近采样：" + (since == 0 ? "今天" : since + " 天前") + " · 下次重测还有 " + next + " 天 · 已采样 " + ui.progress.baselines().size() + " 次",
                    rx + 28, ry + 228, 14, Theme.MUTED, false, rw - 56);
            k.textL("跟读录音在本机计算与保存，不上传", rx + 28, ry + 256, 14, Theme.MUTED, false);
        }

        // 左下：各视频完成小节
        float vx = 144, vy = 640, vw = 760, vh = 290;
        card(vx, vy, vw, vh, 22);
        k.textL("各视频完成小节", vx + 28, vy + 30, 16, Theme.MUTED, true);
        k.textR(ui.progress.totalDoneSections() + " / " + ui.corpus.videos.size() + " 个视频", vx + vw - 28, vy + 30, 14, Theme.MUTED, false);
        List<Model.Video> vs = ui.corpus.videos;
        int show = Math.min(vs.size(), 6);
        float rowH = Math.min(36f, (vh - 78) / Math.max(1, show));
        for (int i = 0; i < show; i++) {
            Model.Video v = vs.get(i);
            float cy = vy + 66 + i * rowH;
            int done = ui.progress.doneCount(v.id), total = Math.max(1, v.sections.length);
            k.textEll(Fmt.capFirst(v.title), vx + 28, cy, 16, v.id.equals(ui.curVideo == null ? "" : ui.curVideo.id) ? Theme.INK : Theme.INK2, false, 440);
            k.bar(vx + 500, cy - 4, 120, 8, done / (float) total, done > 0 ? Theme.TEAL : Theme.CARD2, Theme.CARD2);
            k.textR(done + "/" + total, vx + vw - 28, cy, 15, done > 0 ? Theme.TEAL : Theme.MUTED, false);
        }
        if (vs.size() > show) k.textR("另有 " + (vs.size() - show) + " 个视频 · 全部 " + vs.size() + " 个见在线语料册", vx + vw - 28, vy + vh - 16, 13, Theme.MUTED, false);

        // 右下：今日复习 / 明日队列
        float qx = 920, qy = 640, qw = 856, qh = 290;
        card(qx, qy, qw, qh, 22);
        k.textL("今日复习 · 明日复习队列", qx + 28, qy + 30, 16, Theme.MUTED, true);
        btnI("clock", "reviewOpen", "", "打开今日复习", "打开今日复习 · 到期 " + ui.reviewDueCount() + " / 共 " + ui.progress.reviewCount(),
                qx + qw - 28 - 286, qy + 14, 286, 40, true, false, "", Node.SCROLL_NONE, 20, 16);
        List<ReviewQueue.Item> items = ui.reviewItems();
        if (items.isEmpty()) {
            k.wrap("暂无复习项：在「小节小结」把高频词块加入明日复习队列，次日到期后在这里点「原声带读」并选「记住了 / 忘了」。",
                    qx + 28, qy + 70, qw - 56, 17, Theme.MUTED, false, 1.46f, 2);
        } else {
            float x = qx + 28, y = qy + 68, hh = 38, gap = 8;
            int lim = Math.min(items.size(), 15);
            for (int i = 0; i < lim; i++) {
                ReviewQueue.Item it = items.get(i);
                boolean due = it.dueDay <= ui.todayDays();
                String label = (due ? "● " : "○ ") + Ui.shortTxt(it.text, 16);
                float w = Math.min(qw - 56, k.textW(label, 16, true) + 34);
                if (x + w > qx + qw - 28 && x > qx + 28) { x = qx + 28; y += hh + gap; }
                if (y > qy + qh - 98) break;
                k.fillRound(x, y, w, hh, 19, due ? 0x334FD1C5 : Theme.CARD2);
                k.textC(label, x + w / 2f, y + hh / 2f, 16, due ? Theme.TEAL : Theme.INK2, true);
                x += w + gap;
            }
            if (items.size() > lim) k.textR("另有 " + (items.size() - lim) + " 项", qx + qw - 28, qy + qh - 86, 13, Theme.MUTED, false);
        }
        Progress.Last last = ui.progress.last;
        String lastTxt = (last != null && last.vid != null && !last.vid.isEmpty() && ui.corpus.byId(last.vid) != null)
                ? ("最近练习：" + Fmt.capFirst(ui.corpus.byId(last.vid).title) + " · 小节 " + (last.sec + 1) + " · 第 " + (last.s + 1) + " 句 · 第 " + (last.step + 1) + " 步")
                : "最近练习：尚未开始";
        k.textEll(lastTxt, qx + 28, qy + qh - 20, 14, Theme.MUTED, false, qw - 56);
        hint("8 周计划 / 基线对比 · ‹OK› 打开今日复习 · ‹返回› 首页 · ‹1–9/0› 切页（5 跟读主屏）");
    }

    // ================================================================ 设置与诊断

    private void pageSettings() {
        Model.Corpus c = ui.corpus;
        header("设置与诊断", "设置与诊断", "在线服务地址 · LLM 代理状态 · 播放 / 录音 / 渲染耗时与错误计数", "Parrot Shadowing TV " + Ui.VERSION + " · " + ui.corpus.videos.size() + " 视频");

        // 左卡：在线数据服务 + 数据流
        float lx = 144, ly = 190, lw = 800, lh = 740;
        card(lx, ly, lw, lh, 22);
        k.textL("在线数据服务", lx + 30, ly + 34, 17, Theme.TEAL, true);
        k.textEll(ui.api.base(), lx + 30, ly + 78, 26, Theme.INK, true, lw - 60);
        k.fillCircle(lx + 36, ly + 114, 5, Theme.TEAL);
        k.textL("连接正常 · 目录接口 /api/catalog 已就绪 · 客户端不保存任何媒体 / 字幕文件", lx + 50, ly + 114, 16, Theme.TEAL, true);
        k.line(lx + 30, ly + 136, lx + lw - 30, ly + 136, Theme.LINE, 1f);
        String llmSummary = ui.llmConfigured
                ? ("已配置 · " + (ui.llmModel.isEmpty() ? "模型未声明" : ui.llmModel) + " @ " + (ui.llmHost.isEmpty() ? "—" : ui.llmHost))
                : "未配置（客户端自动回退本地模板）";
        String[][] rows = {
                {"语料规模", c.videos.size() + " 个视频 · " + Shelf.topics(c).size() + " 个主题 · " + c.totalSentences + " 句 · " + Fmt.minutesLabel(c.totalDurationSec)},
                {"目录获取", ui.corpusMs >= 0 ? ui.corpusMs + " ms（GET /api/catalog）" : "—"},
                {"单视频获取", ui.videoFetchMs >= 0 ? ui.videoFetchMs + " ms（GET /api/video/<id>）" : "尚未请求"},
                {"词库装载", ui.deckMs + " ms（assets/anki_deck.json · " + ui.deck.entries + " 词条）"},
                {"跟读评分", "本地信号模型 · 节奏/完整/流利/音量/起音 · 最近 " + (ui.lastScore == null ? "—" : ui.lastScore.total + " 分")},
                {"语音指令", "电视 SpeechRecognizer 听写 · 调用 " + ui.voiceTries + " 次 / 成功 " + ui.voiceOks + " 次"},
                {"AI 解析（LLM）", llmSummary},
                {"使用者档位", "「" + ui.levelName() + "」· 语料册隐藏 " + ui.shelfHiddenCount() + " 个" + (ui.shelfShowAll ? " · 已选显示全部" : "")},
                {"字幕与音频", "不落地本地文件；服务端实时抓取 / yt-dlp 解析直链"}
        };
        float ry = ly + 160;
        for (String[] r : rows) {
            k.textL(r[0], lx + 30, ry, 15, Theme.MUTED, false);
            k.textEll(r[1], lx + 150, ry, 15, Theme.INK2, false, lw - 180);
            ry += 34;
        }
        k.line(lx + 30, ry - 6, lx + lw - 30, ry - 6, Theme.LINE, 1f);
        k.textL("数据流说明", lx + 30, ry + 18, 15, Theme.TEAL, true);
        String flow = "1. 启动 → GET /api/catalog（服务端后台抓取人工 CC 字幕并装配视频）。\n"
                + "2. 跟读 → GET /api/stream/<id> 解析直链 → MediaPlayer 流式播放，不保存媒体文件。\n"
                + "3. 评分 → AudioRecord 50ms 能量包络在本机与 ShadowScore 计算（WAV 仅存 App 私有目录用于回放）。\n"
                + "4. 语音 → SpeechRecognizer 调电视系统语音识别，VoiceCommands 解析执行；「交给电视助手」走 ACTION_ASSIST。\n"
                + "5. AI 解析 → POST /api/ai → 服务端代理 LLM；Key 只在服务端环境变量，不下发客户端、不写日志；未配置 / 失败回退本地模板。\n"
                + "6. 生词本 / 学习进度 / 复习队列 / 基线 / 档位 → SharedPreferences（本机）。";
        k.wrap(flow, lx + 30, ry + 34, lw - 60, 13.5f, Theme.MUTED, false, 1.4f, 11);

        // 右上：AI 解析（LLM）
        float rx = 968, ry0 = 190, rw = 808, rllmH = 258;
        card(rx, ry0, rw, rllmH, 22);
        k.textL("AI 解析（LLM）", rx + 30, ry0 + 30, 17, Theme.TEAL, true);
        k.fillCircle(rx + 36, ry0 + 64, 5, ui.llmConfigured ? Theme.TEAL : Theme.AMBER);
        String llmStat = ui.llmConfigured
                ? ("已配置 · 模型 " + (ui.llmModel.isEmpty() ? "—" : ui.llmModel))
                : "未配置 · 客户端自动回退本地模板";
        k.textL(llmStat, rx + 50, ry0 + 64, 18, ui.llmConfigured ? Theme.TEAL : Theme.AMBER, true);
        k.textR("服务端 " + (ui.llmVersion.isEmpty() ? "—" : "v" + ui.llmVersion), rx + rw - 28, ry0 + 64, 15, Theme.MUTED, false);
        String up = "上游 " + (ui.llmHost.isEmpty() ? "—" : ui.llmHost) + " · 代理接口 POST /api/ai" + (ui.llmNote.isEmpty() ? "" : " · " + ui.llmNote);
        k.textEll(up, rx + 30, ry0 + 90, 15, Theme.INK2, false, rw - 60);
        k.wrap("Key 只在服务端通过环境变量 LLM_BASE_URL / LLM_API_KEY / LLM_MODEL（或启动参数）配置，不下发给客户端、不写日志；未配置或调用失败时自动回退本地模板，并在解析浮层标注来源。",
                rx + 30, ry0 + 114, rw - 60, 14, Theme.MUTED, false, 1.38f, 2);
        String testTxt = ui.llmBusy ? "正在测试…"
                : ui.llmTestMs >= 0 ? ("最近测试耗时 " + ui.llmTestMs + " ms")
                : "尚未在本次会话测试";
        k.textEll(testTxt, rx + 356, ry0 + 192, 15, ui.llmBusy ? Theme.AMBER : Theme.MUTED, false, rw - 390);
        String noteLine = (ui.llmErr != null && !ui.llmErr.isEmpty())
                ? ("健康检查失败：" + Ui.shortTxt(ui.llmErr, 64))
                : "解析浮层来源标注：「LLM 生成 · model」/「LLM 未配置 · 本地模板输出」· 客户端未配置任何 Key";
        k.textEll(noteLine, rx + 30, ry0 + 230, 14, (ui.llmErr != null && !ui.llmErr.isEmpty()) ? Theme.AMBER : Theme.MUTED, false, rw - 60);

        // 右中：在线播放与录音诊断
        float my = 462, mh = 216;
        card(rx, my, rw, mh, 22);
        k.textL("在线播放与录音", rx + 30, my + 28, 17, Theme.TEAL, true);
        String[][] a = {
                {"取流解析 resolveMs", ui.audioResolveMs >= 0 ? ui.audioResolveMs + " ms" : "—"},
                {"播放器准备 prepareMs", ui.audioPrepareMs >= 0 ? ui.audioPrepareMs + " ms" : "—"},
                {"首帧出声 firstAudioMs", ui.firstAudioMs >= 0 ? ui.firstAudioMs + " ms" : "—"},
                {"取流次数 / 错误", ui.streamReopenCount + " 次 / " + ui.streamErrorCount + " 次"},
                {"最近错误", (ui.lastNetErr == null || ui.lastNetErr.isEmpty()) ? "无" : ui.lastNetErr},
                {"录音次数 / 最近时长", ui.recCount + " 次 / " + (ui.lastRec != null && ui.lastRec.ok ? ui.lastRec.durMs + " ms" : "—")},
                {"麦克风源 / 错误", (ui.micSource == null || ui.micSource.isEmpty() ? "—" : ui.micSource) + " / " + ((ui.micErr == null || ui.micErr.isEmpty()) ? "无" : ui.micErr)},
                {"基线采样", ui.progress.baselines().size() + " 次（每 " + Progress.BASELINE_EVERY_DAYS + " 天）"}
        };
        for (int i = 0; i < a.length; i++) {
            int col = i % 2, row = i / 2;
            float cx = rx + 30 + col * 392, cy = my + 62 + row * 36;
            k.textL(a[i][0], cx, cy - 8, 13, Theme.MUTED, false);
            k.textEll(a[i][1], cx, cy + 10, 16, Theme.INK, true, 360);
        }

        // 右下：渲染与性能
        float my2 = 692, mh2 = 154;
        card(rx, my2, rw, mh2, 22);
        k.textL("渲染与性能", rx + 30, my2 + 26, 17, Theme.TEAL, true);
        k.textR("画布 1920×1080 设计稿 · 7.5% 过扫描安全区", rx + rw - 30, my2 + 26, 14, Theme.MUTED, false);
        String[][] b = {
                {"最近绘制耗时", ui.lastDrawMs + " ms"},
                {"峰值绘制耗时", ui.maxDrawMs + " ms"},
                {"绘制帧数", String.valueOf(ui.drawFrames)},
                {"刷新方式", "Choreographer 帧回调 + 按需 invalidate"},
                {"在线目录时间", ui.onlineCatalogAt > 0 ? "已获取" : "—"},
                {"复读次数配置", ui.loopCfg.csv() + " = " + ui.loopCfg.total() + " 遍 / 句"}
        };
        for (int i = 0; i < b.length; i++) {
            int col = i % 2, row = i / 2;
            float cx = rx + 30 + col * 392, cy = my2 + 56 + row * 30;
            k.textL(b[i][0], cx, cy - 7, 12.5f, Theme.MUTED, false);
            k.textEll(b[i][1], cx, cy + 9, 16, Theme.INK, true, 360);
        }

        // 底部按钮：先注册「重新加载在线目录」（foc=0），再注册「测试 LLM 连接」
        btnI("replay", "reload", "", "重新加载在线目录", "重新加载在线目录", 144, 860, 300, 50, true, false, "", Node.SCROLL_NONE, 16, 20);
        k.textEll("OK 重新 GET /api/catalog（不清除生词本 / 学习进度 / 复习队列 / 档位）", 464, 886, 15, Theme.MUTED, false, 730);
        btnI("spark", "llmTest", "", "测试 LLM 连接", ui.llmBusy ? "测试中…" : "测试连接（调用 /api/ai）", rx + 30, ry0 + 166, 300, 46, false, false, "", Node.SCROLL_NONE, 14, 17);
        k.textL("Parrot Shadowing TV · 原生 Android TV 客户端 · Sony BRAVIA 4K VH22（Android 12 / 1920×1080 UI）", 144, 932, 13, Theme.MUTED, false);
        hint("只读诊断页 · ‹OK› 重新加载目录 / 测试 LLM 连接 · ‹←→↑↓› 切换按钮 · ‹返回› 首页");
    }

    // ================================================================ 今日复习（Anki 简化节奏：1→3→7→15 天）

    private void pageReview() {
        List<ReviewQueue.Item> items = ui.reviewItems();
        int due = ui.reviewDueCount();
        header("今日复习 · 明日复习队列", "今日复习",
                "原声带读到期词块 · 「记住了」+1 档（间隔 1 → 3 → 7 → 15 天），「忘了」回到今天 · 第 4 轮掌握后移出",
                "共 " + items.size() + " 项 · 今日到期 " + due + " 项");

        float top = 192, rh = 100, gap = 12, lx = 144, lw = 1632;
        float vTop = 186, vBot = 834;
        ui.vpPage[0] = (int) vTop; ui.vpPage[1] = (int) vBot;
        if (items.isEmpty()) {
            card(lx, top, lw, 150, 22);
            k.textC("复习队列为空：在「小节小结」底部把高频词块加入明日复习队列", 960, top + 58, 24, Theme.MUTED, false);
            k.textC("加入后次日到期，会出现在这里（首页「今日复习」卡片同步显示数量）", 960, top + 98, 17, Theme.MUTED, false);
            ui.pageMaxScroll = 0; ui.pageScroll = 0;
            btnI("home", "reviewBack", "", "回首页", "回首页", lx, 372, 220, 54, true, false, "", Node.SCROLL_NONE, 20, 20);
            hint("复习队列为空 · ‹OK› 回首页 · ‹返回› 首页");
            return;
        }
        float contentBottom = top + items.size() * rh + Math.max(0, items.size() - 1) * gap;
        int maxSc = Math.max(0, (int) Math.ceil(contentBottom - vBot + 8));
        ui.pageScroll = Math.max(0, Math.min(ui.pageScroll, maxSc));
        ui.pageMaxScroll = maxSc;
        int dy = -ui.pageScroll;
        k.c.save();
        k.c.clipRect(144, vTop, 1776, vBot);
        for (int i = 0; i < items.size(); i++) {
            ReviewQueue.Item it = items.get(i);
            float y = top + i * (rh + gap) + dy;
            boolean isDue = it.dueDay <= ui.todayDays();
            k.shadowDown(lx, y, lw, rh, 18);
            k.gradRound(lx, y, lw, rh, 18, isDue ? 0xFF1F3244 : 0xFF172430, isDue ? 0xFF182838 : 0xFF131E29, true);
            k.strokeRound(lx, y, lw, rh, 18, isDue ? 0xCCFF8B4B : Theme.LINE, isDue ? 1.8f : 1.2f);
            if (isDue) k.fillRound(lx + 6, y + 22, 5, rh - 44, 2.5f, Theme.ORANGE);
            k.fillRound(lx + 22, y + 28, 44, 44, 12, isDue ? Theme.ORANGE : Theme.CARD2);
            k.textC(String.valueOf(i + 1), lx + 42, y + 50, 18, isDue ? Theme.DARK_INK : Theme.INK2, true);
            String txt = it.text == null ? "" : it.text;
            k.textEll(txt, lx + 80, y + 36, 24, Theme.INK, true, 760);
            String meta = ui.reviewStageLabel(it) + " · " + ui.reviewLabel(it)
                    + (it.vid != null && !it.vid.isEmpty() ? " · 来源：小节 " + (it.sec + 1) + " 第 " + (it.si + 1) + " 句" : "");
            k.textEll(meta, lx + 80, y + 72, 15, isDue ? Theme.ORANGE : Theme.MUTED, false, 820);
            float bh = 48;
            float bx = lx + lw - 20 - (156 + 10 + 122 + 10 + 104);
            btnI("play", "reviewPlay", String.valueOf(i), "原声带读 " + Ui.shortTxt(txt, 16), "原声带读", bx, y + 26, 156, bh, false, false, "", Node.SCROLL_PAGE, 24, 17);
            btnI("check", "reviewKnow", String.valueOf(i), "记住了 " + Ui.shortTxt(txt, 16), "记住了", bx + 166, y + 26, 122, bh, false, false, "", Node.SCROLL_PAGE, 24, 17);
            btnI("close", "reviewForgot", String.valueOf(i), "忘了 " + Ui.shortTxt(txt, 16), "忘了", bx + 298, y + 26, 104, bh, false, false, "", Node.SCROLL_PAGE, 24, 17);
        }
        k.c.restore();
        vscroll(1784, vTop, vBot, ui.pageScroll, ui.pageMaxScroll);
        btnI("home", "reviewBack", "", "回首页", "回首页", lx, 848, 200, 50, true, false, "", Node.SCROLL_NONE, 22, 19);
        k.textL("到期项在前：「记住了」+1 档并顺延到 1 / 3 / 7 / 15 天后；「忘了」把到期日改回今天，稍后可再练一次", lx + 224, 873, 15, Theme.MUTED, false);
        hint("‹↑↓←→› 选择 原声带读 / 记住了 / 忘了 · ‹OK› 执行 · 首页「今日复习」卡片进入 · ‹返回› 首页");
    }

    // ================================================================ 泛听模式（连续播放 · 只累计专注时间）

    private void pageListen() {
        Model.Video v = ui.curVideo;
        if (v == null || ui.curSec == null || ui.curSents.length == 0) {
            header("泛听模式", "泛听模式", "连续播放整节 / 整个视频 · 只听不跟 · 只累计专注时间", null);
            hint("当前没有可播放的语料 · ‹返回› 首页");
            return;
        }
        int n = ui.curSents.length;
        int ls = Ui.clamp(ui.listenS, 0, n - 1);
        Model.Sentence s = ui.curSents[ls];
        boolean playing = ui.listenOn && !ui.listenPaused;
        header("泛听模式 · 被动输入", "泛听模式",
                "连续播放 · 只听不跟 · 只累计专注时间（每日目标 " + Progress.DAY_TARGET_MIN + " 分钟），不计跟读遍数、不评分",
                "小节 " + (ui.secIdx + 1) + " / " + v.sections.length + " · 第 " + (ls + 1) + " / " + n + " 句");

        // 舞台卡
        float cx0 = 144, cy0 = 190, cw0 = 1632, ch0 = 318;
        k.shadowDown(cx0, cy0, cw0, ch0, 24);
        k.gradRound(cx0, cy0, cw0, ch0, 24, 0xFF1A2B3B, 0xFF121D28, true);
        k.strokeRound(cx0, cy0, cw0, ch0, 24, Theme.LINE, 1.2f);
        k.strokeRound(cx0 + 1.5f, cy0 + 1.5f, cw0 - 3, ch0 - 3, 22.5f, 0x12FFFFFF, 1f);
        float ix = cx0 + 34, iw = cw0 - 68;
        String stateTxt = playing ? "● 连续播放中" : ui.listenPaused ? "❚❚ 已暂停"
                : ui.streamPreparing ? "… 正在准备在线流" : "■ 未播放 / 已播完";
        int stateCol = playing ? Theme.TEAL : ui.listenPaused ? Theme.AMBER : Theme.MUTED;
        int stateBg = playing ? T_BG : ui.listenPaused ? T_AMB : T_MUT;
        float chx = ix;
        chx += chip(stateTxt, chx, cy0 + 24, 30, stateBg, stateCol, 15) + 10;
        chx += chip(Fmt.capFirst(v.title), chx, cy0 + 24, 30, T_MUT, Theme.INK2, 15) + 10;
        chip("泛听 · 不评分", chx, cy0 + 24, 30, T_VIO, Theme.VIOLET, 15);
        k.wrap(s.text, ix, cy0 + 78, iw, 34, Theme.INK, true, 1.34f, 3);
        double durMs = Math.max(1, s.durMs);
        double el = 0;
        if (ui.listenOn) el = ui.listenPaused ? ui.listenElapsedMs : (double) (Ui.now() - ui.anchorUptime);
        el = Math.max(0, Math.min(durMs, el));
        k.bar(ix, cy0 + ch0 - 68, iw, 9, (float) (el / durMs), ui.listenPaused ? Theme.AMBER : Theme.TEAL, Theme.CARD2);
        k.textL(Fmt.fmtSec((int) (el / 1000)) + " / " + Fmt.fmtSec((int) (durMs / 1000)) + " 秒 · " + Math.max(1, Math.round(ui.curSec.wpm))
                        + " wpm · 第 " + (ls + 1) + " 句", ix, cy0 + ch0 - 38, 16, Theme.MUTED, false);
        k.textR("本节 " + n + " 句 · 还剩 " + (n - ls - 1) + " 句 · 今日专注 " + Math.max(0, ui.progress.focusOn(ui.today()) / 60) + " 分钟",
                cx0 + cw0 - 34, cy0 + ch0 - 38, 16, Theme.MUTED, false);

        // 控制按钮（foc=0 = 开始 / 暂停泛听）
        float by = 534, bh = 58, bx = 144;
        btnI(playing ? "pause" : "play", "listenToggle", "", playing ? "暂停泛听" : (ui.listenPaused ? "继续泛听" : "开始泛听"),
                playing ? "暂停泛听" : (ui.listenPaused ? "继续泛听" : "开始泛听"), bx, by, 280, bh, true, false, "", Node.SCROLL_NONE, 29, 21);
        bx += 294;
        btnI("next", "listenNextSec", "", "下一节", "下一节", bx, by, 200, bh, false, false, "", Node.SCROLL_NONE, 29, 20);
        bx += 214;
        btnI("mic", "listenPractice", "", "切到跟读练这句", "切到跟读练这句", bx, by, 260, bh, false, false, "", Node.SCROLL_NONE, 29, 20);
        bx += 274;
        btnI("home", "listenHome", "", "回首页", "回首页", bx, by, 180, bh, false, false, "", Node.SCROLL_NONE, 29, 20);
        k.textR("返回键 离开并停止播放", R, by + 82, 15.5f, Theme.MUTED, false);

        // 三张说明卡
        float iy = 624, ih = 232, iw3 = 528;
        card(144, iy, iw3, ih, 22);
        k.textL("泛听规则", 174, iy + 32, 16, Theme.TEAL, true);
        String[] rules = {
                "只计专注时间：在本页停留多久就累计多少；暂停、离开、息屏即停止计时",
                "不计遍数 / 不评分：不进入七步法步骤，不影响跟读进度与小结",
                "自动推进：一句播完自动下一句，小节播完自动下一节，全部播完自动停"
        };
        float ry = iy + 62;
        for (int i = 0; i < rules.length; i++) {
            k.fillCircle(180, ry + 10, 3.5f, Theme.ORANGE);
            ry += k.wrap(rules[i], 196, ry, iw3 - 78, 15.5f, Theme.INK2, false, 1.42f, 2) + 12;
        }

        card(688, iy, iw3, ih, 22);
        k.textL("今日专注目标", 718, iy + 32, 16, Theme.TEAL, true);
        int todayM = ui.progress.todayMinutes(ui.todayDays());
        boolean ok = todayM >= Progress.DAY_TARGET_MIN;
        k.textL(todayM + " / " + Progress.DAY_TARGET_MIN + " 分钟", 718, iy + 82, 34, ok ? Theme.TEAL : Theme.ORANGE, true);
        k.bar(718, iy + 108, iw3 - 60, 10, Math.min(1f, todayM / (float) Progress.DAY_TARGET_MIN), ok ? Theme.TEAL : Theme.ORANGE, Theme.CARD2);
        k.textL((ok ? "已达标" : "还差 " + Math.max(0, Progress.DAY_TARGET_MIN - todayM) + " 分钟") + " · 本周打卡 "
                + ui.progress.thisWeekDays(ui.todayDays()) + " / " + Progress.WEEK_TARGET + " 次 · 第 "
                + ui.progress.planWeek(ui.todayDays()) + " / " + Progress.PLAN_WEEKS + " 周", 718, iy + 142, 15, Theme.INK2, false);
        k.textL("泛听专注与跟读专注合并计入每日 / 每周目标", 718, iy + 172, 14, Theme.MUTED, false);
        k.textL("8 周计划：每周 ≥" + Progress.WEEK_TARGET + " 次 · 每次 ≥" + Progress.DAY_TARGET_MIN + " 分钟", 718, iy + 196, 14, Theme.MUTED, false);

        card(1220, iy, 556, ih, 22);
        k.textL("当前视频与小节", 1250, iy + 32, 16, Theme.TEAL, true);
        k.wrap(Fmt.capFirst(v.title), 1250, iy + 58, 500, 18, Theme.INK, true, 1.35f, 2);
        k.textL(spk(v) + " · " + v.channel, 1250, iy + 128, 15, Theme.INK2, false);
        k.textL("小节 " + (ui.secIdx + 1) + " / " + v.sections.length + " · " + ui.curSec.startLabel + "–" + ui.curSec.endLabel
                + " · " + n + " 句 · " + Math.max(1, Math.round(ui.curSec.wpm)) + " wpm · " + ui.curSec.difficulty, 1250, iy + 156, 15, Theme.MUTED, false);
        k.textL("想换视频 / 小节：回语料册或跟读主屏切小节后再进泛听", 1250, iy + 184, 14, Theme.MUTED, false);
        hint("‹←→› 选按钮 · ‹OK› 执行 · 进入本页即自动连续播放 · ‹返回› 首页并停止播放 · 泛听只累计专注时间，不计遍数不评分");
    }

    // ================================================================ 听力自测定级（3 句 · 使用者档位）

    private void pageLevel() {
        List<Model.Sentence> test = ui.levelSentences();
        header("听力自测定级", "3 句听力自测 · 使用者档位",
                "盲听当前小节前 3 句（不看原文），按能听懂的比例选档；语料册会按档位自动隐藏太难的内容，可随时重测",
                "当前档位：" + ui.levelName());

        // 左卡：三档选择（节点 0/1/2 对应 泛听档 / 精练档 / 暂缓档，进入页面默认焦点落在当前档）
        float lx = 144, ly = 190, lw = 760, lh = 620;
        card(lx, ly, lw, lh, 22);
        k.textL("选择档位", lx + 30, ly + 34, 17, Theme.TEAL, true);
        k.textR("OK 设定 · 即时生效", lx + lw - 30, ly + 34, 14, Theme.MUTED, false);
        String[][] lv = {
                {"1", "泛听档", "能听懂 90%+ 的内容", "推荐全部难度 A2 / B1 / B2 · 语料册不隐藏"},
                {"2", "精练档", "能听懂 70–90% 的内容", "推荐 A2 / B1 · 语料册自动隐藏 B2"},
                {"3", "暂缓档", "能听懂不足 70% 的内容", "先打基础 · 语料册只显示 A2，隐藏 B1 / B2"}
        };
        String[] lvBadge = {"90%+", "70–90%", "<70%"};
        int[] lvBg = {T_BG, T_VIO, T_AMB}, lvFg = {Theme.TEAL, Theme.VIOLET, Theme.AMBER};
        float oy = ly + 58, oh = 138, og = 12;
        for (int i = 0; i < lv.length; i++) {
            boolean sel = ui.userLevel == (i + 1);
            float yy = oy + i * (oh + og);
            int idx = reg("levelPick", lv[i][0], "选档 " + lv[i][1] + "（" + lv[i][2] + "）", "", lx + 28, yy, lw - 56, oh, 20, Node.SCROLL_NONE);
            k.fillRound(lx + 28, yy, lw - 56, oh, 20, sel ? 0xFF1F3448 : Theme.CARD2);
            k.strokeRound(lx + 28, yy, lw - 56, oh, 20, sel ? Theme.ORANGE : Theme.LINE, sel ? 2.2f : 1.2f);
            // 单选指示：当前档 = 橙色实心圆 + 对勾；其它 = 空心圆
            float rcx = lx + 68, rcy = yy + 44;
            if (sel) {
                k.fillCircle(rcx, rcy, 15, Theme.ORANGE);
                k.icon("check", rcx, rcy, 17, Theme.DARK_INK);
            } else {
                k.strokeCircle(rcx, rcy, 13, Theme.LINE2, 2.2f);
            }
            k.textL(lv[i][1], lx + 98, yy + 38, 27, Theme.INK, true);
            chip(lvBadge[i], lx + 98 + k.textW(lv[i][1], 27, true) + 16, yy + 22, 28, lvBg[i], lvFg[i], 14);
            if (sel) {
                String ct = "当前档位";
                chip(ct, lx + lw - 28 - 24 - chipW(ct, 28, 14), yy + 22, 28, T_ORG, Theme.ORANGE, 14);
            }
            k.textL(lv[i][2], lx + 98, yy + 82, 18, Theme.INK2, false);
            k.textL(lv[i][3], lx + 98, yy + 112, 15.5f, Theme.MUTED, false);
            focusIf(idx, lx + 28, yy, lw - 56, oh, 20);
        }
        k.wrap("当前：" + ui.levelName() + " · " + ui.levelDesc(), lx + 30, ly + lh - 66, lw - 60, 15, Theme.TEAL, false, 1.4f, 2);

        // 右卡：3 句听力自测句 + 试听
        float rx = 928, ry = 190, rw = 848, rh = 620;
        card(rx, ry, rw, rh, 22);
        k.textL("3 句听力自测（当前小节）", rx + 30, ry + 34, 17, Theme.TEAL, true);
        k.textR("先盲听试听 · 再凭理解估算", rx + rw - 30, ry + 34, 14, Theme.MUTED, false);
        if (test.isEmpty()) {
            k.textC("当前小节暂无可试听句子", rx + rw / 2f, ry + 200, 22, Theme.MUTED, false);
        } else {
            float sy = ry + 58, sh = 158, sg = 10;
            for (int i = 0; i < test.size() && i < 3; i++) {
                Model.Sentence s = test.get(i);
                float yy = sy + i * (sh + sg);
                k.fillRound(rx + 28, yy, rw - 56, sh, 18, Theme.CARD2);
                k.strokeRound(rx + 28, yy, rw - 56, sh, 18, Theme.LINE, 1f);
                k.fillRound(rx + 44, yy + 16, 40, 30, 10, T_ORG);
                k.textC(String.valueOf(i + 1), rx + 64, yy + 31, 16, Theme.ORANGE, true);
                k.textL(Fmt.fmtSec(s.startMs / 1000) + "–" + Fmt.fmtSec(s.endMs / 1000) + " · " + s.words.length + " 词 · "
                                + String.format(Locale.US, "%.1f", s.durMs / 1000.0) + " 秒",
                        rx + 98, yy + 32, 14, Theme.MUTED, false);
                btnI("play", "levelPlay", String.valueOf(i), "试听第 " + (i + 1) + " 句", "试听", rx + rw - 28 - 12 - 108, yy + 16, 108, 36, false, false, "", Node.SCROLL_NONE, 18, 15);
                k.wrap(s.text, rx + 44, yy + 60, rw - 88, 21, Theme.INK, true, 1.36f, 3);
            }
            if (test.size() < 3) k.textL("本小节只有 " + test.size() + " 句，自测句数相应减少", rx + 30, ry + rh - 76, 14, Theme.MUTED, false);
        }
        k.wrap("定级只是推荐：可在语料册点「显示全部难度」临时查看全部，或随时回到本页重测改档。", rx + 30, ry + rh - 52, rw - 60, 14, Theme.MUTED, false, 1.4f, 2);

        btnI("home", "levelBack", "", "回首页", "回首页", 144, 828, 220, 52, true, false, "", Node.SCROLL_NONE, 20, 20);
        btnI("library", "shelf", "", "去在线语料册看看", "去语料册看看（按档位过滤）", 378, 828, 340, 52, false, false, "", Node.SCROLL_NONE, 20, 19);
        hint("‹↑↓› 选档位 · ‹OK› 设定并即时生效 · ‹←→› 到试听 / 回首页 / 语料册 · ‹返回› 首页");
    }

    // ================================================================ 生词本 · 词库

    private void pageWords() {
        Model.Corpus c = ui.corpus;
        header("生词本 · 词库", "生词本 · 词库",
                "内置 Anki 词库 " + ui.deck.entries + " 词条 / " + ui.deck.forms + " 词形 · 词根 " + ui.deck.withRoots + " 条 / " + ui.deck.rootGroups
                        + " 组 · 功能词 100 · 例句来自在线语料",
                "已收藏 " + ui.vocab.size() + " 词 · 待复习 " + ui.vocab.dueCount());

        String[] tabs = {"生词本", "本节单词", "本视频", "全部内置"};
        float tx = 144, ty = 190, th = 40;
        for (int t = 0; t < tabs.length; t++) {
            String label = tabs[t] + (t == 0 ? " " + ui.vocab.size() : "");
            float w = Math.max(150, k.textW(label, 20, true) + 56);
            int idx = reg("wordTab", String.valueOf(t), "标签 " + tabs[t], "", tx, ty, w, th, 20, Node.SCROLL_NONE);
            boolean sel = ui.wordsTab == t;
            k.fillRound(tx, ty, w, th, 20, sel ? Theme.ORANGE : Theme.CARD2);
            if (!sel) k.strokeRound(tx, ty, w, th, 20, Theme.LINE, 1f);
            k.textC(label, tx + w / 2f, ty + th / 2f, 20, sel ? Theme.DARK_INK : Theme.INK2, true);
            focusIf(idx, tx, ty, w, th, 20);
            tx += w + 14;
        }
        ui.buildWordsCache();
        List<String[]> items = ui.wordsCache;
        float vTop = 244, vBot = 930;
        ui.vpPage[0] = (int) vTop; ui.vpPage[1] = (int) vBot;
        if (items.isEmpty()) {
            card(144, 250, 1632, 150, 22);
            String msg;
            if (ui.wordsTab == 0) msg = "生词本还没有词：在跟读主屏按 ↑ 进入选词 → 移到不认识的词 → OK 打开单词卡 → 加入生词本。";
            else if (ui.wordsTab == 1) msg = "本节暂无可收藏的实词（功能词不进入词库列表）。";
            else if (ui.wordsTab == 2) msg = "本视频暂无可收藏的实词（先在语料册打开一个视频并进入跟读）。";
            else msg = "内置词库为空。";
            k.textEll(msg, 176, 325, 22, Theme.MUTED, false, 1568);
            ui.pageMaxScroll = 0; ui.pageScroll = 0;
            hint("‹↑↓› 切标签 · ‹OK› 切换 · ‹返回› 首页");
            return;
        }
        float gx = 144, gy = 250, cw = 530, chh = 96, gapX = 20, gapY = 10;
        int rows = (items.size() + 2) / 3;
        float contentBottom = gy + rows * chh + Math.max(0, rows - 1) * gapY;
        int maxSc = Math.max(0, (int) Math.ceil(contentBottom - vBot + 8));
        ui.pageScroll = Math.max(0, Math.min(ui.pageScroll, maxSc));
        ui.pageMaxScroll = maxSc;
        int dy = -ui.pageScroll;
        k.c.save();
        k.c.clipRect(144, vTop, 1776, vBot);
        for (int i = 0; i < items.size(); i++) {
            String[] it = items.get(i);
            int col = i % 3, row = i / 3;
            float x = gx + col * (cw + gapX), y = gy + row * (chh + gapY) + dy;
            int idx = reg("openWordItem", it[5], "词条 " + it[5], "", x, y, cw, chh, 16, Node.SCROLL_PAGE);
            k.fillRound(x, y, cw, chh, 16, Theme.CARD);
            k.strokeRound(x, y, cw, chh, 16, Theme.LINE, 1.2f);
            k.textEll(it[0], x + 18, y + 30, 24, Theme.INK, true, cw - 150);
            if (it[1] != null && !it[1].isEmpty()) k.textEll("/" + it[1] + "/", x + 18, y + 54, 15, Theme.TEAL, false, cw - 40);
            k.textEll(it[2], x + 18, y + 77, 16, Theme.INK2, false, cw - 36);
            boolean teal = "teal".equals(it[4]), vio = "violet".equals(it[4]);
            int bg = teal ? T_BG : vio ? T_VIO : T_MUT;
            int fg = teal ? Theme.TEAL : vio ? Theme.VIOLET : Theme.MUTED;
            String tg = it[3];
            float tw = k.textW(tg, 13, true) + 20;
            float tcx = x + cw - 14 - tw;
            k.fillRound(tcx, y + 14, tw, 24, 12, bg);
            k.textC(tg, tcx + tw / 2f, y + 26, 13, fg, true);
            focusIf(idx, x, y, cw, chh, 16);
        }
        k.c.restore();
        vscroll(1784, vTop, vBot, ui.pageScroll, ui.pageMaxScroll);
        String low = "limit".equals(ui.infoExtra) ? ("仅显示前 90 项（共 " + ui.wordsTotal + " 项）· 切标签缩小范围") : ("共 " + ui.wordsItemsShown + " 项");
        hint("‹↑↓› 移动焦点（列表自动滚动） · ‹OK› 打开单词卡 · ‹←→› 切标签 · ‹返回› 首页 · " + low);
    }

    // ================================================================ 单词卡浮层

    private void modWord() {
        k.fillRound(0, 0, 1920, 1080, 0, 0xE0060B11);
        float px = 320, py = 92, pw = 1280, ph = 848; // 92..940
        panel(px, py, pw, ph, 26);
        final WordResolver.WordInfo wi = ui.wordInfo;
        if (wi == null) return;
        final Deck.Entry e = wi.e;
        final String key = ui.wordKey == null ? "" : ui.wordKey;
        final float byY = py + ph - 88;

        // 按钮先注册（foc=0 → AI 解析单词）
        float bxx = px + 40;
        btnI("spark", "aiWord", "", "AI 解析单词", "AI 解析单词", bxx, byY, 232, 56, true, false, "", Node.SCROLL_NONE, 16, 20); bxx += 244;
        boolean added = ui.vocab.contains(key);
        btnI(added ? "check" : "plus", "addWord", "", added ? "移出生词本" : "加入生词本", added ? "已在生词本 · 移出" : "加入生词本", bxx, byY, 256, 56, false, added, "", Node.SCROLL_NONE, 16, 20); bxx += 268;
        btnI("replay", "wordReplay", "", "回原句重听", "回原句重听", bxx, byY, 208, 56, false, false, "", Node.SCROLL_NONE, 16, 20); bxx += 220;
        btnI("close", "wordClose", "", "关闭单词卡", "关闭", bxx, byY, 128, 56, false, false, "", Node.SCROLL_NONE, 16, 20);
        k.textR("←→↑↓ 移动 · OK 执行 · 返回 关闭", px + pw - 36, byY + 28, 15, Theme.MUTED, false);

        // 头部
        String kd = k.ellipsize(key, 50, true, 760);
        k.textL(kd, px + 40, py + 62, 50, Theme.INK, true);
        float kw = k.textW(kd, 50, true);
        if (wi.raw != null && !wi.raw.isEmpty() && !wi.raw.equals(key)) {
            k.textL("原文 " + wi.raw, px + 40 + kw + 22, py + 74, 18, Theme.MUTED, false);
        }
        String srcTag = e == null ? "内置词库未收录" : (e.fx ? "功能词 · 100 词表" : (e.r.length > 0 ? "含词根拆解 · 词根 " + e.r.length + " 个" : "语境记忆"));
        float tw = k.textW(srcTag, 15, true) + 28;
        k.fillRound(px + pw - 40 - tw, py + 40, tw, 30, 15, e == null ? T_RED : T_BG);
        k.textC(srcTag, px + pw - 40 - tw / 2f, py + 55, 15, e == null ? Theme.RED : Theme.TEAL, true);

        float hx = px + 40, hy = py + 108;
        if (e != null) {
            if (e.p != null && !e.p.isEmpty()) {
                String ph0 = "/" + e.p + "/";
                k.textL(ph0, hx, hy, 22, Theme.TEAL, false);
                hx += k.textW(ph0, 22, false) + 18;
            }
            String pos = WordResolver.posZh(e);
            if (pos != null && !pos.isEmpty()) {
                float pwid = k.textW(pos, 16, true) + 24;
                k.fillRound(hx, hy - 15, pwid, 30, 15, T_VIO);
                k.textC(pos, hx + pwid / 2f, hy, 16, Theme.VIOLET, true);
                hx += pwid + 16;
            }
            if (wi.note != null && !wi.note.isEmpty()) {
                k.textEll(wi.note, hx, hy, 17, Theme.AMBER, false, px + pw - 40 - hx);
            }
        }
        k.line(px + 40, py + 138, px + pw - 40, py + 138, Theme.LINE, 1.2f);

        float cTop = py + 152, cBot = byY - 16;
        k.c.save();
        k.c.clipRect(px + 36, cTop - 6, px + pw - 36, cBot);

        float y = cTop;
        if (e == null) {
            String msg = "内置词库未收录「" + wi.raw + "」。" + (wi.note != null && !wi.note.isEmpty() ? "词形线索：" + wi.note + "。" : "")
                    + "它可能是人名 / 地名、专业术语或新词形；结合原句语境理解，或按「AI 解析单词」查看模板提示后可交给 LLM。";
            k.wrap(msg, px + 40, y, pw - 80, 24, Theme.INK2, false, 1.45f, 5);
            y += 150;
        } else {
            // 词义
            String zh = e.zh == null || e.zh.isEmpty() ? "—" : e.zh;
            float zhH = k.wrap(zh, px + 40, y, pw - 80, 30, Theme.INK, true, 1.32f, 2);
            y += zhH + 16;

            // 词根词缀
            k.textL("词根词缀", px + 40, y + 10, 15, Theme.TEAL, true);
            if (e.r.length > 0) {
                int maxR = Math.min(e.r.length, y < cTop + 150 ? 4 : 2);
                for (int i = 0; i < maxR; i++) {
                    Deck.RootPart rp = e.r[i];
                    float ry = y + 44 + i * 34;
                    if (ry > cBot - 30) break;
                    k.textL(rp.part, px + 40, ry, 22, Theme.ORANGE, true);
                    float kindW = 0;
                    if (rp.kind != null && !rp.kind.isEmpty()) {
                        float kdw = k.textW(rp.kind, 13, true) + 18;
                        float kdx = px + pw - 40 - kdw;
                        k.fillRound(kdx, ry - 13, kdw, 26, 13, T_MUT);
                        k.textC(rp.kind, kdx + kdw / 2f, ry, 13, Theme.MUTED, true);
                        kindW = kdw + 12;
                    }
                    k.textEll(rp.gloss, px + 210, ry, 19, Theme.INK2, false, pw - 80 - 170 - kindW);
                }
                y += 44 + maxR * 34 + 10;
            } else {
                String txt = e.fx ? "功能词不做词根拆解；难点在弱读与连读，一带而过、重音落在相邻实词上。"
                        : "规则词表未命中词根（基础词 / 借词 / 术语常见）；可整体当词块记，或让 AI 补充词源。";
                k.textEll(txt, px + 132, y + 10, 17, Theme.MUTED, false, pw - 180);
                y += 40;
            }

            // 相似词 / 同族词（可跳转节点）
            if (e.s.length > 0 && y + 40 < cBot - 40) {
                k.textL("相似词 / 同族词", px + 40, y + 12, 15, Theme.TEAL, true);
                y += 36;
                float sx2 = px + 40, sy2 = y;
                for (int i = 0; i < e.s.length && i < 12; i++) {
                    String sw = e.s[i];
                    if (sw == null || sw.isEmpty()) continue;
                    float w = k.textW(sw, 19, true) + 30;
                    if (sx2 + w > px + pw - 40 && sx2 > px + 40) { sx2 = px + 40; sy2 += 44; }
                    if (sy2 + 38 > cBot - 30) break;
                    int idx = reg("wordJump", sw, "跳转 " + sw, "", sx2, sy2, w, 38, 19, Node.SCROLL_NONE);
                    k.fillRound(sx2, sy2, w, 38, 19, Theme.CARD2);
                    k.strokeRound(sx2, sy2, w, 38, 19, Theme.LINE, 1f);
                    k.textC(sw, sx2 + w / 2f, sy2 + 19, 19, Theme.INK, true);
                    if (on(idx)) { k.focusRing(sx2, sy2, w, 38, 19); k.textC(sw, sx2 + w / 2f, sy2 + 19, 19, Theme.DARK_INK, true); }
                    sx2 += w + 10;
                }
                y = sy2 + 38 + 14;
            }

            // 记忆法
            if (e.m != null && !e.m.isEmpty() && y + 50 < cBot - 30) {
                k.textL("记忆法", px + 40, y + 10, 15, Theme.TEAL, true);
                float mh = k.wrap(e.m, px + 40, y + 28, pw - 80, 19, Theme.INK2, false, 1.45f, 3);
                y += 28 + mh + 12;
            }
            if (e.wk != null && !e.wk.isEmpty() && y + 30 < cBot - 30) {
                k.textEll("弱读 / 语流：" + e.wk, px + 40, y + 10, 17, Theme.MUTED, false, pw - 80);
                y += 30;
            }
        }

        // 原句出处
        if (ui.wordCtx != null && ui.wordCtx.s != null && y + 76 < cBot) {
            Model.Sentence cs = ui.wordCtx.s;
            String src = ui.wordCtx.same && ui.wordCtx.v != null && ui.curVideo != null && ui.wordCtx.v.id.equals(ui.curVideo.id)
                    ? "本句 · 小节 " + (ui.wordCtx.secIdx + 1) + " · 第 " + (ui.wordCtx.si + 1) + " 句"
                    : (ui.wordCtx.v != null ? "例句 · " + (ui.wordCtx.src != null && !ui.wordCtx.src.isEmpty() ? ui.wordCtx.src
                    : (ui.wordCtx.v.channel + "《" + Fmt.capFirst(ui.wordCtx.v.title) + "》· 小节 " + (ui.wordCtx.secIdx + 1))) : "例句");
            float bh2 = 52 + k.wrapH(cs.text, pw - 120, 20, false, 1.38f, 2);
            k.fillRound(px + 40, y, pw - 80, bh2, 14, Theme.CARD2);
            chip("原句", px + 58, y + 12, 26, T_ORG, Theme.ORANGE, 13);
            k.textEll(src, px + 116, y + 25, 15, Theme.MUTED, false, pw - 200);
            k.wrap(cs.text, px + 60, y + 44, pw - 120, 20, Theme.INK2, false, 1.38f, 2);
        }
        k.c.restore();
    }

    // ================================================================ AI 解析浮层

    private void modAi() {
        k.fillRound(0, 0, 1920, 1080, 0, 0xE0060B11);
        float px = 220, py = 86, pw = 1480, ph = 854; // 86..940
        panel(px, py, pw, ph, 26);
        boolean sent = "sent".equals(ui.aiKind);
        String title = sent ? "AI 解析 · 整句" : "AI 解析 · 单词「" + (ui.wordKey == null ? "" : ui.wordKey) + "」";
        String sub = sent ? "整句 5 段：句意 · 结构 · 关键词 · 音变 · 节奏建议（不评分、不排名）"
                : "单词 6 段：词义与读音 · 词根词缀 · 记忆 · 同根形近 · 原句用法 · 跟读提示";
        k.textEll(title, px + 40, py + 54, 32, Theme.INK, true, 1000);
        k.textEll(sub, px + 40, py + 92, 17, Theme.MUTED, false, 1060);
        String tag = ui.aiShowPrompt ? "提示词 · 可交给 LLM" : ui.aiTag();
        boolean llmOut = !ui.aiShowPrompt && "llm".equals(ui.aiSource) && ui.aiError.isEmpty() && !ui.llmBusy;
        float tw = k.textW(tag, 15, true) + 28;
        k.fillRound(px + pw - 40 - tw, py + 40, tw, 30, 15, llmOut ? T_BG : T_VIO);
        k.textC(tag, px + pw - 40 - tw / 2f, py + 55, 15, llmOut ? Theme.TEAL : Theme.VIOLET, true);
        k.line(px + 40, py + 120, px + pw - 40, py + 120, Theme.LINE, 1.2f);

        float cTop = py + 138, cBot = py + ph - 100;
        float by = py + ph - 82;

        // 按钮（foc=0 → 查看提示词 / 返回解析）
        btnI("prompt", "aiPrompt", "", ui.aiShowPrompt ? "返回解析" : "查看提示词", ui.aiShowPrompt ? "返回解析" : "查看 LLM 提示词", px + 40, by, 300, 54, false, ui.aiShowPrompt, "", Node.SCROLL_NONE, 16, 20);
        btnI("close", "aiCloseAll", "", "关闭解析", "关闭", px + 356, by, 150, 54, true, false, "", Node.SCROLL_NONE, 16, 20);
        k.textR("↑↓ 滚动内容 · 返回 关闭", px + pw - 40, by + 27, 15, Theme.MUTED, false);

        boolean llmWait = ui.llmBusy && !ui.aiShowPrompt;
        if ((!ui.aiRevealed && !ui.aiShowPrompt) || llmWait) {
            spinner(960, cTop + 150, 30, Theme.ORANGE);
            if (llmWait) {
                k.textC("LLM 正在生成解析…", 960, cTop + 224, 26, Theme.INK, true);
                k.textEll("经在线服务 /api/ai 代理调用 " + (ui.llmModel.isEmpty() ? "LLM" : ui.llmModel)
                        + " · 失败会自动回退本地模板", 960 - 480, cTop + 270, 17, Theme.MUTED, false, 960);
            } else {
                k.textC("AI 正在解析…", 960, cTop + 224, 26, Theme.INK, true);
                k.textEll("本地模板生成：先按词库 / 句意 / 音变拼装分段讲解，再逐段揭示", 960 - 480, cTop + 270, 17, Theme.MUTED, false, 960);
            }
            ui.aiMaxScroll = 0; ui.aiScroll = 0;
            return;
        }
        if (ui.aiShowPrompt) {
            String pr = ui.aiPrompt();
            k.c.save();
            k.c.clipRect(px + 40, cTop, px + pw - 40, cBot);
            StaticLayout sl = k.layout(pr, (int) (pw - 80), 19, Theme.INK2, false, Kit.MONO, 1.5f, 0);
            k.drawLayout(sl, px + 40, cTop + 2 - ui.aiScroll);
            k.c.restore();
            int maxS = Math.max(0, (int) Math.ceil(sl.getHeight() - (cBot - cTop)) + 10);
            ui.aiMaxScroll = maxS;
            ui.aiScroll = Math.max(0, Math.min(ui.aiScroll, maxS));
            vscroll(px + pw - 26, cTop, cBot, ui.aiScroll, ui.aiMaxScroll);
            if (maxS > 0) k.textR("↑↓ 滚动提示词（" + (ui.aiScroll / 150 + 1) + " 页）", px + pw - 44, cBot + 16, 14, Theme.MUTED, false);
            return;
        }
        List<AiTemplates.Sec> secs = ui.aiSections();
        k.c.save();
        k.c.clipRect(px + 40, cTop, px + pw - 40, cBot);
        float y = cTop + 6 - ui.aiScroll;
        for (AiTemplates.Sec sec : secs) {
            k.fillRound(px + 40, y + 2, 5, 26, 2.5f, Theme.ORANGE);
            k.textL(sec.h, px + 62, y + 15, 24, Theme.ORANGE, true);
            float hb = k.wrap(sec.t, px + 62, y + 36, pw - 80 - 62, 20, Theme.INK2, false, 1.5f, 12);
            y += 36 + hb + 24;
        }
        int contentH = (int) Math.ceil(y + ui.aiScroll - cTop);
        k.c.restore();
        int maxS = Math.max(0, contentH - (int) (cBot - cTop) + 8);
        ui.aiMaxScroll = maxS;
        ui.aiScroll = Math.max(0, Math.min(ui.aiScroll, maxS));
        vscroll(px + pw - 26, cTop, cBot, ui.aiScroll, ui.aiMaxScroll);
        if (maxS > 0) k.textR("↑↓ 滚动解析内容（共 " + secs.size() + " 段）", px + pw - 44, cBot + 14, 14, Theme.MUTED, false);
        String srcNote = llmOut ? ("LLM 生成 · " + (ui.aiModel.isEmpty() ? ui.llmModel : ui.aiModel))
                : (ui.aiError.isEmpty() ? "本地模板生成" : "本地模板 · LLM 失败已回退");
        if (!ui.aiError.isEmpty() && !llmOut) {
            k.textEll("LLM 未返回，已回退本地模板：" + Ui.shortTxt(ui.aiError, 64), px + 44, cBot + 14, 14, Theme.AMBER, false, 860);
        } else if (llmOut) {
            k.textEll("来源：在线服务 /api/ai 代理 · " + ui.llmModel, px + 44, cBot + 14, 14, Theme.TEAL, false, 860);
        }
        if (maxS > 0) k.textR("共 " + secs.size() + " 段 · " + srcNote, px + pw - 44, cBot + 28, 14, Theme.MUTED, false);
        else k.textR("共 " + secs.size() + " 段 · " + srcNote, px + pw - 44, cBot + 14, 14, Theme.MUTED, false);
    }

    // ================================================================ 复读次数浮层

    private void modLoop() {
        k.fillRound(0, 0, 1920, 1080, 0, 0xE0060B11);
        float px = 420, py = 110, pw = 1080, ph = 760; // 110..870
        panel(px, py, pw, ph, 26);
        k.textL("复读次数", px + 40, py + 48, 34, Theme.INK, true);
        k.textR("按 T / 返回 关闭", px + pw - 40, py + 48, 16, Theme.MUTED, false);
        k.textL("自定义每步遍数 · 范围 1–8 遍 · 每句共 " + ui.loopCfg.total() + " 遍", px + 40, py + 90, 18, Theme.MUTED, false);

        float ry = py + 120, rh = 74, rg = 8;
        for (int i = 0; i < Steps.LOOP_KEYS.length; i++) {
            String key = Steps.LOOP_KEYS[i];
            float y = ry + i * (rh + rg);
            k.fillRound(px + 40, y, pw - 80, rh, 16, Theme.CARD2);
            k.strokeRound(px + 40, y, pw - 80, rh, 16, Theme.LINE, 1f);
            k.textL(Steps.LOOP_NAMES[i], px + 66, y + 27, 25, Theme.INK, true);
            k.textL(Steps.LOOP_DESC[i], px + 66, y + 53, 15, Theme.MUTED, false);
            float decX = px + 760, incX = px + 930;
            btn("loopDec", key, Steps.LOOP_NAMES[i] + " 减 1 遍", "−", decX, y + 12, 50, 50, false, false, "", Node.SCROLL_NONE, 12, 28);
            int v = ui.loopCfg.get(key);
            k.textC(String.valueOf(v), (decX + 50 + incX) / 2f, y + 37, 34, Theme.ORANGE, true);
            btn("loopInc", key, Steps.LOOP_NAMES[i] + " 加 1 遍", "+", incX, y + 12, 50, 50, false, false, "", Node.SCROLL_NONE, 12, 28);
            k.textR("遍", incX + 50 + 8, y + 37, 15, Theme.MUTED, false);
        }
        float pyy = ry + 4 * (rh + rg) + 14;
        k.textL("快速预设", px + 40, pyy + 6, 20, Theme.INK, true);
        k.textR("当前 " + ui.loopCfg.slash() + " = " + ui.loopCfg.total() + " 遍 / 句", px + pw - 40, pyy + 6, 17, Theme.MUTED, false);
        float gy0 = pyy + 30, gw = (pw - 80 - 14) / 2f, gh = 48;
        for (int i = 0; i < Steps.PRESETS.length; i++) {
            String name = Steps.PRESETS[i][0], csv = Steps.PRESETS[i][1];
            float gx = px + 40 + (i % 2) * (gw + 14), gy = gy0 + (i / 2) * (gh + 10);
            boolean act = ui.loopCfg.csv().equals(csv);
            btn("loopPreset", csv, "预设 " + name, name, gx, gy, gw, gh, false, act, "", Node.SCROLL_NONE, 14, 19);
        }
        float fy = gy0 + 2 * (gh + 10) + 14;
        k.textEll("调整即时生效并保存 · 自动步按新遍数连播，确认步（4/6/7）不计遍数", px + 40, fy + 26, 16, Theme.MUTED, false, 640);
        btnI("check", "loopClose", "", "完成", "完成", px + pw - 40 - 180, fy, 180, 52, true, false, "", Node.SCROLL_NONE, 14, 21);
    }

    // ================================================================ 「更多」二级菜单浮层

    private void modMenu() {
        k.fillRound(0, 0, 1920, 1080, 0, 0xE0060B11);
        float px = 540, py = 140, pw = 840, ph = 800; // 140..940
        panel(px, py, pw, ph, 26);
        k.textL("更多功能", px + 40, py + 50, 32, Theme.INK, true);
        k.textR("按「更多」/ 返回 关闭", px + pw - 40, py + 50, 15.5f, Theme.MUTED, false);
        k.textEll("常用按钮保留在主屏：重听 · 播放/暂停 · 跟读评分 · 更多", px + 40, py + 86, 16, Theme.INK2, false, pw - 80);
        k.line(px + 40, py + 104, px + pw - 40, py + 104, Theme.LINE, 1.2f);

        String[][] items = {
                {"cc", "cc", "字幕", "显示 / 隐藏英文原文字幕（盲听与脱稿步默认关闭）", ui.P.cc ? "开" : "关"},
                {"speed", "speed", "语速", "0.8x 慢速精听 / 1.0x 原速，播放中即时生效", String.format(Locale.US, "%.1f", ui.P.speed) + "x"},
                {"word", "search", "选词查词", "进入选词模式：←→ 移动光标，OK 打开单词卡（词根 / 相似词 / 记忆法）", "↑ 快捷"},
                {"aiSent", "spark", "AI 讲整句", "整句 5 段解析：句意 · 结构 · 关键词 · 音变 · 节奏建议", ""},
                {"loop", "loop", "复读次数", "调整盲听 / 跟读 / 同步 / 脱稿每步遍数（1–8 遍）与快速预设", ui.loopCfg.total() + " 遍/句"},
                {"quick", "bolt", "快练 3 步", "时间紧时用：盲听 → 同步朗读 → 录音对比（省去跟读 / 难点 / 脱稿）",
                        ui.P.quick ? "快练中" : "七步法"},
                {"voice", "voice", "语音助手", "用电视系统语音识别说指令；或一键调起电视自带智能助手（V 键 / 语音键）", "V / 语音键"}
        };
        float y = py + 120, rh = 78, gap = 8;
        for (int i = 0; i < items.length; i++) {
            String key = items[i][0], icon = items[i][1], title = items[i][2], desc = items[i][3], val = items[i][4];
            float yy = y + i * (rh + gap);
            int idx = reg("menuItem", key, title, "", px + 40, yy, pw - 80, rh, 18, Node.SCROLL_NONE);
            boolean sel = on(idx);
            k.fillRound(px + 40, yy, pw - 80, rh, 18, sel ? 0xFF1F3448 : Theme.CARD2);
            k.strokeRound(px + 40, yy, pw - 80, rh, 18, sel ? 0xCCFF8B4B : Theme.LINE, sel ? 2f : 1f);
            k.fillRound(px + 56, yy + 19, 40, 40, 12, sel ? T_ORG : Theme.CARD);
            if (!sel) k.strokeRound(px + 56, yy + 19, 40, 40, 12, Theme.LINE, 1f);
            k.icon(icon, px + 76, yy + 39, 20, sel ? Theme.ORANGE : Theme.INK2);
            k.textL(title, px + 110, yy + 32, 24, Theme.INK, true);
            k.textEll(desc, px + 110, yy + 59, 15, Theme.MUTED, false, pw - 360);
            if (!val.isEmpty()) {
                float vw = k.textW(val, 14.5f, true) + 24;
                k.fillRound(px + pw - 62 - vw, yy + 25, vw, 28, 14, sel ? 0x40FF8B4B : T_MUT);
                k.textC(val, px + pw - 62 - vw / 2f, yy + 39, 14.5f, sel ? Theme.ORANGE : Theme.INK2, true);
            }
            focusIf(idx, px + 40, yy, pw - 80, rh, 18);
        }
        float fy = y + items.length * (rh + gap) + 4;
        btnI("back", "menuClose", "", "返回跟读主屏", "返回跟读主屏", px + pw - 40 - 220, fy, 220, 48, true, false, "", Node.SCROLL_NONE, 16, 19);
        k.textL("↑↓ 选择 · OK 执行 · 返回 关闭", px + 40, fy + 28, 15.5f, Theme.MUTED, false);
    }

    // ================================================================ 语音指令浮层（电视系统语音服务）

    private void modVoice() {
        k.fillRound(0, 0, 1920, 1080, 0, 0xE0060B11);
        float px = 340, py = 120, pw = 1240, ph = 840; // 120..960
        panel(px, py, pw, ph, 26);
        k.textL("语音指令 · 电视语音服务", px + 44, py + 54, 32, Theme.INK, true);
        k.textR("V / 语音键 / 返回 关闭", px + pw - 44, py + 54, 15, Theme.MUTED, false);
        k.textEll("由电视系统语音识别服务（SpeechRecognizer）负责听写，本应用把文字映射为跟读操作", px + 44, py + 92, 17, Theme.MUTED, false, pw - 88);
        k.line(px + 44, py + 112, px + pw - 44, py + 112, Theme.LINE, 1.2f);

        // 状态区
        float sx = px + 44, sy = py + 144, sw = pw - 88, sh = 236;
        k.fillRound(sx, sy, sw, sh, 20, 0xFF101B25);
        k.strokeRound(sx, sy, sw, sh, 20, Theme.LINE, 1f);
        if (ui.voiceListening) {
            spinner(sx + 70, sy + 78, 24, Theme.ORANGE);
            k.textL("正在听… 请对着遥控器 / 电视麦克风说指令", sx + 116, sy + 86, 26, Theme.INK, true);
            String pv = ui.voicePartial == null ? "" : ui.voicePartial;
            if (!pv.isEmpty()) k.textEll("“" + pv + "”", sx + 44, sy + 150, 24, Theme.ORANGE, true, sw - 88);
            else k.textEll("例如：跟读评分 / 重听原句 / 下一句 / 解释整句", sx + 44, sy + 150, 20, Theme.MUTED, false, sw - 88);
            k.textEll("若电视识别服务不支持中文，会自动去掉语言参数用系统默认语言重试一次", sx + 44, sy + 200, 15, Theme.MUTED, false, sw - 88);
        } else if (ui.voiceErr != null && !ui.voiceErr.isEmpty()) {
            k.textL("未识别 / 识别失败", sx + 44, sy + 56, 22, Theme.RED, true);
            k.textEll(ui.voiceErr, sx + 44, sy + 98, 22, Theme.INK, true, sw - 88);
            String say = ui.voiceSay != null && !ui.voiceSay.isEmpty() ? ui.voiceSay
                    : "可以点「重新听」再说一次，或点「交给电视助手」使用电视自带的智能助手";
            k.wrap(say, sx + 44, sy + 130, sw - 88, 17, Theme.INK2, false, 1.42f, 3);
        } else if (ui.voiceText != null && !ui.voiceText.isEmpty()) {
            k.textL("已识别", sx + 44, sy + 50, 18, Theme.TEAL, true);
            k.textEll("“" + ui.voiceText + "”", sx + 44, sy + 96, 32, Theme.INK, true, sw - 88);
            k.wrap(ui.voiceSay != null && !ui.voiceSay.isEmpty() ? ui.voiceSay : "正在执行…",
                    sx + 44, sy + 136, sw - 88, 18, Theme.INK2, false, 1.42f, 3);
        } else {
            k.textL("准备就绪", sx + 44, sy + 60, 24, Theme.INK, true);
            k.wrap("按「重新听」开始说话。可以说：跟读评分、重听原句、下一句、上一句、解释整句、查词 abandon、打开字幕、关闭字幕、语速慢一点、复读次数、选词、回首页、生词本、打开电视助手。",
                    sx + 44, sy + 92, sw - 88, 19, Theme.INK2, false, 1.45f, 3);
        }

        // 示例指令
        float ey = sy + sh + 30;
        k.textL("示例指令", px + 44, ey + 12, 15, Theme.TEAL, true);
        float x = px + 44, y = ey + 24, hh = 38;
        for (String ex : VoiceCommands.EXAMPLES) {
            float w = k.textW(ex, 17, true) + 34;
            if (x + w > px + pw - 44 && x > px + 44) { x = px + 44; y += hh + 10; }
            k.fillRound(x, y, w, hh, 19, Theme.CARD2);
            k.strokeRound(x, y, w, hh, 19, Theme.LINE, 1f);
            k.textC(ex, x + w / 2f, y + hh / 2f, 17, Theme.INK2, true);
            x += w + 10;
        }
        float infoY = y + hh + 30;
        k.wrap("说明：语音识别使用电视自带的 RecognitionService（本机 Sony 电视为 com.sony.dtv.searchapp 的 VoiceRecognitionService）；识别文字只在本机解析执行、不上传。若遥控器语音键被系统接管（如 Sony 语音助手），按 V 键或从「更多 → 语音助手」打开本浮层；也可点「交给电视助手」调起电视自带智能助手（ACTION_ASSIST）。",
                px + 44, infoY, pw - 88, 15, Theme.MUTED, false, 1.45f, 3);

        // 按钮（foc=0 → 重新听）
        float by = py + ph - 82;
        btnI("mic", "voiceRetry", "", "重新听", ui.voiceListening ? "正在听… 点我重听" : "重新听", px + 44, by, 340, 54, true, false, "", Node.SCROLL_NONE, 18, 20);
        btnI("tv", "voiceSystem", "", "交给电视助手", "交给电视助手（用电视自带 AI）", px + 400, by, 430, 54, false, false, "", Node.SCROLL_NONE, 18, 20);
        btnI("close", "voiceClose", "", "关闭语音浮层", "关闭", px + pw - 44 - 170, by, 170, 54, false, false, "", Node.SCROLL_NONE, 18, 20);
    }
}
