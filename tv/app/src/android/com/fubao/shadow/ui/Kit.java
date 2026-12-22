package com.fubao.shadow.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

/** 画布工具：全部坐标以 1920×1080 设计稿为准（绘制前由 Ui 统一缩放）。 */
public final class Kit {
    public Canvas c;
    public final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    public static final Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL);
    public static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    public static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface MONO = Typeface.create("monospace", Typeface.NORMAL);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final Path iconPath = new Path();

    public void use(Canvas canvas) { this.c = canvas; }

    // ---------------- 基础形状

    public final RectF rect(float x, float y, float w, float h) { r.set(x, y, x + w, y + h); return r; }

    public void fillRound(float x, float y, float w, float h, float rad, int color) {
        p.setStyle(Paint.Style.FILL); p.setColor(color); p.setShader(null);
        c.drawRoundRect(rect(x, y, w, h), rad, rad, p);
    }

    public void gradRound(float x, float y, float w, float h, float rad, int c1, int c2, boolean horizontal) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF); // 清掉上一次 setColor 残留的 alpha（否则渐变会被半透明调制变暗）
        p.setShader(new LinearGradient(x, y, horizontal ? x + w : x, horizontal ? y : y + h, c1, c2, Shader.TileMode.CLAMP));
        c.drawRoundRect(rect(x, y, w, h), rad, rad, p);
        p.setShader(null);
    }

    public void fillRoundGrad(float x, float y, float w, float h, float rad, int[] colors) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        p.setShader(new LinearGradient(x, y, x + w, y + h, colors, null, Shader.TileMode.CLAMP));
        c.drawRoundRect(rect(x, y, w, h), rad, rad, p);
        p.setShader(null);
    }

    public void strokeRound(float x, float y, float w, float h, float rad, int color, float width) {
        p.setStyle(Paint.Style.STROKE); p.setColor(color); p.setStrokeWidth(width); p.setShader(null);
        c.drawRoundRect(rect(x, y, w, h), rad, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    public void fillCircle(float cx, float cy, float rad, int color) {
        p.setStyle(Paint.Style.FILL); p.setColor(color); p.setShader(null);
        c.drawCircle(cx, cy, rad, p);
    }

    public void strokeCircle(float cx, float cy, float rad, int color, float width) {
        p.setStyle(Paint.Style.STROKE); p.setColor(color); p.setStrokeWidth(width); p.setShader(null);
        c.drawCircle(cx, cy, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    public void line(float x1, float y1, float x2, float y2, int color, float width) {
        p.setStyle(Paint.Style.STROKE); p.setColor(color); p.setStrokeWidth(width); p.setShader(null);
        p.setStrokeCap(Paint.Cap.BUTT);
        c.drawLine(x1, y1, x2, y2, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** 软投影垫底：给卡片 / 浮层建立层次（不用模糊，2 层半透明圆角）。 */
    public void shadowDown(float x, float y, float w, float h, float rad) {
        fillRound(x - 2, y + 5, w + 4, h, rad + 2, 0x33050A0F);
        fillRound(x, y + 2, w, h, rad, 0x22050A0F);
    }

    /** 进度条：底槽 + 前段。 */
    public void bar(float x, float y, float w, float h, float frac, int fg, int bg) {
        fillRound(x, y, w, h, h / 2f, bg);
        float fw = Math.max(0, Math.min(1, frac)) * w;
        if (fw > 0.5f) fillRound(x, y, fw, h, h / 2f, fg);
    }

    /**
     * 电视 10-foot 焦点环：外发光 + 深色对比外圈（保证在亮色封面 / 白字上仍清晰）+ 4.5px 橙色主环 + 内侧亮线。
     */
    public void focusRing(float x, float y, float w, float h, float rad) {
        fillRound(x - 9, y - 9, w + 18, h + 18, rad + 9, 0x24FF8B4B);
        strokeRound(x - 7, y - 7, w + 14, h + 14, rad + 7, 0xE6050A0F, 4.5f);
        strokeRound(x - 3.5f, y - 3.5f, w + 7, h + 7, rad + 3.5f, Theme.ORANGE, 4.5f);
        strokeRound(x - 0.75f, y - 0.75f, w + 1.5f, h + 1.5f, rad + 0.75f, 0xB3FFE6D2, 1.6f);
    }

    // ---------------- 文字

    private void setupText(float size, int color, boolean bold, Typeface tf) {
        tp.setTextSize(size);
        tp.setColor(color);
        tp.setTypeface(tf != null ? tf : (bold ? BOLD : REG));
    }

    public float textW(String s, float size, boolean bold) {
        tp.setTextSize(size); tp.setTypeface(bold ? BOLD : REG);
        return tp.measureText(s == null ? "" : s);
    }

    /** 左对齐、以 (x, cy) 为垂直中心。 */
    public float textL(String s, float x, float cy, float size, int color, boolean bold) {
        if (s == null || s.isEmpty()) return 0;
        setupText(size, color, bold, null);
        Paint.FontMetrics fm = tp.getFontMetrics();
        float y = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(s, x, y, tp);
        return tp.measureText(s);
    }

    public float textR(String s, float right, float cy, float size, int color, boolean bold) {
        float w = textW(s, size, bold);
        textL(s, right - w, cy, size, color, bold);
        return w;
    }

    public float textC(String s, float cx, float cy, float size, int color, boolean bold) {
        float w = textW(s, size, bold);
        textL(s, cx - w / 2f, cy, size, color, bold);
        return w;
    }

    /** 基线定位（多行排版时用）。 */
    public void textB(String s, float x, float baseline, float size, int color, boolean bold) {
        setupText(size, color, bold, null);
        c.drawText(s == null ? "" : s, x, baseline, tp);
    }

    public float baselineIn(float top, float h, float size, boolean bold) {
        setupText(size, 0, bold, null);
        Paint.FontMetrics fm = tp.getFontMetrics();
        return top + (h - (fm.descent - fm.ascent)) / 2f - fm.ascent;
    }

    /** 单行省略（超宽截断加 …）。 */
    public String ellipsize(String s, float size, boolean bold, float maxW) {
        if (s == null) return "";
        if (textW(s, size, bold) <= maxW) return s;
        return TextUtils.ellipsize(s, typePaint(size, bold), maxW, TextUtils.TruncateAt.END).toString();
    }

    public TextPaint typePaint(float size, boolean bold) {
        TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        t.setTextSize(size); t.setTypeface(bold ? BOLD : REG);
        return t;
    }

    /** 单行省略绘制（左对齐中心 y）。 */
    public void textEll(String s, float x, float cy, float size, int color, boolean bold, float maxW) {
        textL(ellipsize(s, size, bold, maxW), x, cy, size, color, bold);
    }

    /** 自动换行文本块（可限制行数，超出以 … 结尾）。返回实际高度。 */
    public float wrap(String text, float x, float y, float width, float size, int color, boolean bold, float mult, int maxLines) {
        StaticLayout sl = layout(text, (int) width, size, color, bold, null, mult, maxLines);
        c.save();
        c.translate(x, y);
        sl.draw(c);
        c.restore();
        return sl.getHeight();
    }

    public float wrapH(String text, float width, float size, boolean bold, float mult, int maxLines) {
        return layout(text, (int) width, size, 0, bold, null, mult, maxLines).getHeight();
    }

    public StaticLayout layout(String text, int width, float size, int color, boolean bold, Typeface tf, float mult, int maxLines) {
        TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        t.setTextSize(size); t.setColor(color); t.setTypeface(tf != null ? tf : (bold ? BOLD : REG));
        width = Math.max(8, width);
        if (Build.VERSION.SDK_INT >= 23) {
            StaticLayout.Builder b = StaticLayout.Builder.obtain(text == null ? "" : text, 0, text == null ? 0 : text.length(), t, width)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0, mult)
                    .setIncludePad(false);
            if (maxLines > 0) b.setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END);
            return b.build();
        }
        return new StaticLayout(text == null ? "" : text, t, width, Layout.Alignment.ALIGN_NORMAL, mult, 0, false);
    }

    public void drawLayout(StaticLayout sl, float x, float y) {
        c.save();
        c.translate(x, y);
        sl.draw(c);
        c.restore();
    }

    /** 圆角标签（chip / tag），左上角定位；返回宽度。 */
    public float tag(String text, float x, float y, float h, float size, int bg, int fg, boolean bold) {
        float w = textW(text, size, bold) + h * 0.9f;
        fillRound(x, y, w, h, h / 2f, bg);
        textC(text, x + w / 2f, y + h / 2f, size, fg, bold);
        return w;
    }

    /** 圆角矩形按钮底（不绘文字）。 */
    public void buttonBg(float x, float y, float w, float h, boolean primary, boolean active, float rad) {
        if (primary) {
            fillRound(x, y + 4, w, h, rad, 0x4D05090D);
            gradRound(x, y, w, h, rad, 0xFFFFA160, 0xFFEE6A28, false);
            strokeRound(x, y, w, h, rad, 0x80FFE2CC, 1.5f);
            strokeRound(x + 2, y + 2, w - 4, h - 4, Math.max(1f, rad - 2), 0x30FFFFFF, 1f);
        } else if (active) {
            fillRound(x, y, w, h, rad, 0xFF2B4358);
            strokeRound(x, y, w, h, rad, Theme.ORANGE, 1.8f);
        } else {
            fillRound(x, y, w, h, rad, 0xFF1C2B3A);
            strokeRound(x, y, w, h, rad, Theme.LINE2, 1.3f);
        }
    }

    // ---------------- 遥控器按键帽（底部提示条用）

    public float keycapWidth(String txt, float h, float fs) {
        return textW(txt, fs, true) + h * 0.78f;
    }

    /** 绘制一个按键帽（深色下沿 + 浅色键面 + 顶部高光），返回宽度。 */
    public float keycap(String txt, float x, float cy, float h, float fs, int bg, int fg) {
        float w = keycapWidth(txt, h, fs);
        float top = cy - h / 2f;
        fillRound(x, top + 3, w, h, h * 0.3f, 0xFF05090D);
        fillRound(x, top, w, h - 1, h * 0.3f, bg);
        strokeRound(x, top, w, h - 1, h * 0.3f, 0xFF4B647C, 1.2f);
        strokeRound(x + 2, top + 2, w - 4, h * 0.42f, h * 0.18f, 0x1FFFFFFF, 1f);
        textC(txt, x + w / 2f, cy - 0.5f, fs, fg, true);
        return w;
    }

    // ---------------- 图标（线性 / 面性混合，统一 24px 视觉盒；s 为外接方框边长）

    private void fl(int color) {
        p.setStyle(Paint.Style.FILL); p.setColor(color); p.setShader(null);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER);
    }

    private void st(float width, int color) {
        p.setStyle(Paint.Style.STROKE); p.setColor(color); p.setStrokeWidth(width); p.setShader(null);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
    }

    private void poly(int color, float width, float... pts) {
        st(width, color);
        iconPath.reset();
        iconPath.moveTo(pts[0], pts[1]);
        for (int i = 2; i + 1 < pts.length; i += 2) iconPath.lineTo(pts[i], pts[i + 1]);
        c.drawPath(iconPath, p);
    }

    private void arrowHead(float x, float y, float dx, float dy, float len, float halfW, int color) {
        float n = (float) Math.sqrt(dx * dx + dy * dy);
        if (n <= 0) return;
        dx /= n; dy /= n;
        float px = -dy, py = dx;
        fl(color);
        iconPath.reset();
        iconPath.moveTo(x + dx * len, y + dy * len);
        iconPath.lineTo(x - px * halfW, y - py * halfW);
        iconPath.lineTo(x + px * halfW, y + py * halfW);
        iconPath.close();
        c.drawPath(iconPath, p);
    }

    /**
     * 统一图标集：play pause stop mic replay next prev arrowRight arrowLeft arrowUp arrowDown
     * chevronRight chevronLeft check close plus minus menudots cc speed search spark loop bolt
     * voice library clock headphones signal chart gear book home tv prompt
     */
    public void icon(String name, float cx, float cy, float s, int color) {
        if (name == null || s <= 0) return;
        float sw = Math.max(2f, s * 0.13f);
        switch (name) {
            case "play":
                iconPlay(cx, cy, s * 0.86f, color);
                break;
            case "pause":
                iconPause(cx, cy, s * 0.86f, color);
                break;
            case "stop":
                fl(color);
                c.drawRoundRect(rect(cx - 0.28f * s, cy - 0.28f * s, 0.56f * s, 0.56f * s), 0.1f * s, 0.1f * s, p);
                break;
            case "mic": {
                fillRound(cx - 0.18f * s, cy - 0.46f * s, 0.36f * s, 0.54f * s, 0.18f * s, color);
                st(sw, color);
                c.drawArc(new RectF(cx - 0.32f * s, cy - 0.30f * s, cx + 0.32f * s, cy + 0.26f * s), 12, 156, false, p);
                poly(color, sw, cx, cy + 0.26f * s, cx, cy + 0.44f * s);
                poly(color, sw, cx - 0.16f * s, cy + 0.44f * s, cx + 0.16f * s, cy + 0.44f * s);
                break;
            }
            case "replay": {
                float rr = 0.36f * s;
                float a0 = -65f, sweep = 290f;
                st(sw, color);
                c.drawArc(new RectF(cx - rr, cy - rr, cx + rr, cy + rr), a0, sweep, false, p);
                double ae = Math.toRadians(a0 + sweep);
                float ex = cx + rr * (float) Math.cos(ae), ey = cy + rr * (float) Math.sin(ae);
                arrowHead(ex, ey, -(float) Math.sin(ae), (float) Math.cos(ae), 0.30f * s, 0.19f * s, color);
                break;
            }
            case "next": {
                fl(color);
                iconPath.reset();
                iconPath.moveTo(cx - 0.42f * s, cy - 0.38f * s);
                iconPath.lineTo(cx + 0.14f * s, cy);
                iconPath.lineTo(cx - 0.42f * s, cy + 0.38f * s);
                iconPath.close();
                c.drawPath(iconPath, p);
                fillRound(cx + 0.24f * s, cy - 0.4f * s, 0.13f * s, 0.8f * s, 0.05f * s, color);
                break;
            }
            case "prev": {
                fl(color);
                iconPath.reset();
                iconPath.moveTo(cx + 0.42f * s, cy - 0.38f * s);
                iconPath.lineTo(cx - 0.14f * s, cy);
                iconPath.lineTo(cx + 0.42f * s, cy + 0.38f * s);
                c.drawPath(iconPath, p);
                fillRound(cx - 0.37f * s, cy - 0.4f * s, 0.13f * s, 0.8f * s, 0.05f * s, color);
                break;
            }
            case "arrowRight":
                poly(color, sw, cx - 0.42f * s, cy, cx + 0.36f * s, cy);
                poly(color, sw, cx + 0.1f * s, cy - 0.26f * s, cx + 0.36f * s, cy, cx + 0.1f * s, cy + 0.26f * s);
                break;
            case "arrowLeft":
                poly(color, sw, cx + 0.42f * s, cy, cx - 0.36f * s, cy);
                poly(color, sw, cx - 0.1f * s, cy - 0.26f * s, cx - 0.36f * s, cy, cx - 0.1f * s, cy + 0.26f * s);
                break;
            case "arrowUp":
                poly(color, sw, cx, cy + 0.42f * s, cx, cy - 0.36f * s);
                poly(color, sw, cx - 0.26f * s, cy - 0.1f * s, cx, cy - 0.36f * s, cx + 0.26f * s, cy - 0.1f * s);
                break;
            case "arrowDown":
                poly(color, sw, cx, cy - 0.42f * s, cx, cy + 0.36f * s);
                poly(color, sw, cx - 0.26f * s, cy + 0.1f * s, cx, cy + 0.36f * s, cx + 0.26f * s, cy + 0.1f * s);
                break;
            case "chevronRight":
                poly(color, sw * 1.1f, cx - 0.14f * s, cy - 0.3f * s, cx + 0.16f * s, cy, cx - 0.14f * s, cy + 0.3f * s);
                break;
            case "chevronLeft":
                poly(color, sw * 1.1f, cx + 0.14f * s, cy - 0.3f * s, cx - 0.16f * s, cy, cx + 0.14f * s, cy + 0.3f * s);
                break;
            case "check":
                poly(color, sw * 1.18f, cx - 0.38f * s, cy + 0.02f * s, cx - 0.1f * s, cy + 0.28f * s, cx + 0.4f * s, cy - 0.28f * s);
                break;
            case "close":
                poly(color, sw * 1.15f, cx - 0.3f * s, cy - 0.3f * s, cx + 0.3f * s, cy + 0.3f * s);
                poly(color, sw * 1.15f, cx + 0.3f * s, cy - 0.3f * s, cx - 0.3f * s, cy + 0.3f * s);
                break;
            case "plus":
                poly(color, sw * 1.15f, cx - 0.32f * s, cy, cx + 0.32f * s, cy);
                poly(color, sw * 1.15f, cx, cy - 0.32f * s, cx, cy + 0.32f * s);
                break;
            case "minus":
                poly(color, sw * 1.15f, cx - 0.32f * s, cy, cx + 0.32f * s, cy);
                break;
            case "menudots":
                fillCircle(cx - 0.3f * s, cy, 0.09f * s, color);
                fillCircle(cx, cy, 0.09f * s, color);
                fillCircle(cx + 0.3f * s, cy, 0.09f * s, color);
                break;
            case "cc":
                strokeRound(cx - 0.48f * s, cy - 0.33f * s, 0.96f * s, 0.66f * s, 0.14f * s, color, sw);
                fillRound(cx - 0.28f * s, cy - 0.03f * s, 0.22f * s, 0.085f * s, 0.04f * s, color);
                fillRound(cx + 0.06f * s, cy - 0.03f * s, 0.22f * s, 0.085f * s, 0.04f * s, color);
                break;
            case "speed": {
                st(sw, color);
                c.drawArc(new RectF(cx - 0.38f * s, cy - 0.34f * s, cx + 0.38f * s, cy + 0.42f * s), 150, 240, false, p);
                poly(color, sw, cx, cy + 0.12f * s, cx + 0.2f * s, cy - 0.16f * s);
                fillCircle(cx, cy + 0.12f * s, 0.09f * s, color);
                break;
            }
            case "search":
                strokeCircle(cx - 0.07f * s, cy - 0.07f * s, 0.27f * s, color, sw);
                poly(color, sw * 1.25f, cx + 0.12f * s, cy + 0.12f * s, cx + 0.4f * s, cy + 0.4f * s);
                break;
            case "spark":
                fl(color);
                iconPath.reset();
                iconPath.moveTo(cx, cy - 0.52f * s);
                iconPath.lineTo(cx + 0.13f * s, cy - 0.13f * s);
                iconPath.lineTo(cx + 0.52f * s, cy);
                iconPath.lineTo(cx + 0.13f * s, cy + 0.13f * s);
                iconPath.lineTo(cx, cy + 0.52f * s);
                iconPath.lineTo(cx - 0.13f * s, cy + 0.13f * s);
                iconPath.lineTo(cx - 0.52f * s, cy);
                iconPath.lineTo(cx - 0.13f * s, cy - 0.13f * s);
                iconPath.close();
                c.drawPath(iconPath, p);
                fillCircle(cx + 0.36f * s, cy - 0.38f * s, 0.08f * s, color);
                break;
            case "loop":
                poly(color, sw, cx - 0.34f * s, cy - 0.2f * s, cx + 0.28f * s, cy - 0.2f * s);
                poly(color, sw, cx + 0.1f * s, cy - 0.36f * s, cx + 0.28f * s, cy - 0.2f * s, cx + 0.1f * s, cy - 0.04f * s);
                poly(color, sw, cx + 0.34f * s, cy + 0.2f * s, cx - 0.28f * s, cy + 0.2f * s);
                poly(color, sw, cx - 0.1f * s, cy + 0.04f * s, cx - 0.28f * s, cy + 0.2f * s, cx - 0.1f * s, cy + 0.36f * s);
                break;
            case "bolt":
                fl(color);
                iconPath.reset();
                iconPath.moveTo(cx + 0.14f * s, cy - 0.52f * s);
                iconPath.lineTo(cx - 0.34f * s, cy + 0.06f * s);
                iconPath.lineTo(cx - 0.04f * s, cy + 0.06f * s);
                iconPath.lineTo(cx - 0.16f * s, cy + 0.52f * s);
                iconPath.lineTo(cx + 0.36f * s, cy - 0.08f * s);
                iconPath.lineTo(cx + 0.05f * s, cy - 0.08f * s);
                iconPath.close();
                c.drawPath(iconPath, p);
                break;
            case "voice": {
                float[] off = {-0.32f, -0.16f, 0f, 0.16f, 0.32f};
                float[] hh = {0.3f, 0.6f, 0.9f, 0.52f, 0.24f};
                for (int i = 0; i < off.length; i++) {
                    float bw = 0.11f * s, bh = hh[i] * s;
                    fillRound(cx + off[i] * s - bw / 2f, cy - bh / 2f, bw, bh, bw / 2f, color);
                }
                break;
            }
            case "library":
                fillRound(cx - 0.42f * s, cy - 0.42f * s, 0.34f * s, 0.34f * s, 0.08f * s, color);
                fillRound(cx + 0.08f * s, cy - 0.42f * s, 0.34f * s, 0.34f * s, 0.08f * s, color);
                fillRound(cx - 0.42f * s, cy + 0.08f * s, 0.34f * s, 0.34f * s, 0.08f * s, color);
                strokeRound(cx + 0.08f * s, cy + 0.08f * s, 0.34f * s, 0.34f * s, 0.08f * s, color, sw * 0.9f);
                break;
            case "clock":
                strokeCircle(cx, cy, 0.4f * s, color, sw);
                poly(color, sw, cx, cy, cx, cy - 0.22f * s);
                poly(color, sw, cx, cy, cx + 0.16f * s, cy + 0.08f * s);
                break;
            case "headphones":
                st(sw, color);
                c.drawArc(new RectF(cx - 0.36f * s, cy - 0.36f * s, cx + 0.36f * s, cy + 0.44f * s), 180, 180, false, p);
                fillRound(cx - 0.44f * s, cy + 0.02f * s, 0.2f * s, 0.36f * s, 0.08f * s, color);
                fillRound(cx + 0.24f * s, cy + 0.02f * s, 0.2f * s, 0.36f * s, 0.08f * s, color);
                break;
            case "signal": {
                float[] hh = {0.24f, 0.42f, 0.62f, 0.82f};
                for (int i = 0; i < 4; i++) {
                    float bw = 0.13f * s, bh = hh[i] * s;
                    fillRound(cx - 0.335f * s + i * 0.18f * s, cy + 0.4f * s - bh, bw, bh, 0.05f * s, color);
                }
                break;
            }
            case "chart":
                poly(color, sw, cx - 0.4f * s, cy + 0.28f * s, cx - 0.14f * s, cy - 0.02f * s, cx + 0.06f * s, cy + 0.16f * s, cx + 0.4f * s, cy - 0.3f * s);
                fillCircle(cx + 0.4f * s, cy - 0.3f * s, 0.08f * s, color);
                poly(color, sw * 0.8f, cx - 0.42f * s, cy + 0.42f * s, cx + 0.42f * s, cy + 0.42f * s);
                break;
            case "gear":
                strokeCircle(cx, cy, 0.24f * s, color, sw * 1.05f);
                fillCircle(cx, cy, 0.07f * s, color);
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45);
                    float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
                    poly(color, sw * 1.45f, cx + ca * 0.3f * s, cy + sa * 0.3f * s, cx + ca * 0.44f * s, cy + sa * 0.44f * s);
                }
                break;
            case "book":
                strokeRound(cx - 0.36f * s, cy - 0.42f * s, 0.72f * s, 0.84f * s, 0.1f * s, color, sw);
                poly(color, sw, cx - 0.16f * s, cy - 0.42f * s, cx - 0.16f * s, cy + 0.42f * s);
                poly(color, sw * 0.9f, cx - 0.02f * s, cy - 0.16f * s, cx + 0.22f * s, cy - 0.16f * s);
                poly(color, sw * 0.9f, cx - 0.02f * s, cy + 0.06f * s, cx + 0.22f * s, cy + 0.06f * s);
                break;
            case "home":
                poly(color, sw, cx - 0.42f * s, cy - 0.02f * s, cx, cy - 0.4f * s, cx + 0.42f * s, cy - 0.02f * s);
                poly(color, sw, cx - 0.3f * s, cy + 0.04f * s, cx - 0.3f * s, cy + 0.38f * s, cx + 0.3f * s, cy + 0.38f * s, cx + 0.3f * s, cy + 0.04f * s);
                break;
            case "tv":
                strokeRound(cx - 0.44f * s, cy - 0.36f * s, 0.88f * s, 0.58f * s, 0.1f * s, color, sw);
                poly(color, sw, cx, cy + 0.22f * s, cx, cy + 0.38f * s);
                poly(color, sw, cx - 0.22f * s, cy + 0.38f * s, cx + 0.22f * s, cy + 0.38f * s);
                break;
            case "prompt":
                poly(color, sw * 1.05f, cx - 0.34f * s, cy - 0.26f * s, cx + 0.34f * s, cy - 0.26f * s);
                poly(color, sw * 1.05f, cx - 0.34f * s, cy, cx + 0.12f * s, cy);
                poly(color, sw * 1.05f, cx - 0.34f * s, cy + 0.26f * s, cx + 0.26f * s, cy + 0.26f * s);
                break;
            default:
                fillCircle(cx, cy, 0.16f * s, color);
                break;
        }
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    /** 播放三角图标（面性 + 圆角）。 */
    public void iconPlay(float cx, float cy, float s, int color) {
        fl(color);
        iconPath.reset();
        iconPath.moveTo(cx - 0.36f * s, cy - 0.52f * s);
        iconPath.lineTo(cx + 0.56f * s, cy);
        iconPath.lineTo(cx - 0.36f * s, cy + 0.52f * s);
        iconPath.close();
        c.drawPath(iconPath, p);
        st(s * 0.1f, color);
        c.drawPath(iconPath, p);
    }

    public void iconPause(float cx, float cy, float s, int color) {
        fillRound(cx - 0.42f * s, cy - 0.52f * s, s * 0.28f, s * 1.04f, s * 0.09f, color);
        fillRound(cx + 0.14f * s, cy - 0.52f * s, s * 0.28f, s * 1.04f, s * 0.09f, color);
    }

    public void iconDot(float cx, float cy, float rad, int color) { fillCircle(cx, cy, rad, color); }

    /** 把颜色按给定 alpha 覆盖一层（用于暗化 / 遮罩）。 */
    public int withAlpha(int color, float a) {
        int al = Math.max(0, Math.min(255, Math.round(Color.alpha(color) * a)));
        return (color & 0x00FFFFFF) | (al << 24);
    }
}
