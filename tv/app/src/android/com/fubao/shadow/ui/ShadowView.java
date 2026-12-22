package com.fubao.shadow.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * 自绘 View：把 1920×1080 设计稿等比缩放到实际屏幕后交给 {@link Pages} 绘制。
 * 帧回调每 ~33ms 调一次 {@link Ui#onFrame()}，仅在需要时 invalidate（播放进度 / 揭示动画 / 录音电平）。
 */
public final class ShadowView extends View {
    private final Ui ui;
    private final Pages pages;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean looping = false;

    public ShadowView(Context ctx, Ui ui) {
        super(ctx);
        this.ui = ui;
        this.pages = new Pages(ui);
        setFocusable(true);
        setFocusableInTouchMode(false);
        setClickable(true);
        setBackgroundColor(Theme.BG);
    }

    public Pages pages() { return pages; }

    /**
     * 按键全部交给 Activity.onKeyDown 统一映射（方向 / OK / 返回 / 语音键 / 数字键）。
     * 本 View 虽可点击（支持空鼠 / 触摸命中节点），但绝不能消费 DPAD_CENTER / ENTER，
     * 否则 View 会把它当 click 吃掉，Activity.onKeyDown 收不到，表现为「按 OK 没反应」。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return false;
    }

    /** 触摸 / 鼠标 / 空鼠点击：把屏幕坐标换算到 1920×1080 设计稿并命中节点。 */
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) return true;
        if (act == MotionEvent.ACTION_UP && ui != null && getWidth() > 0 && getHeight() > 0) {
            float dx = ev.getX() * Ui.W / getWidth();
            float dy = ev.getY() * Ui.H / getHeight();
            ui.tap(dx, dy);
            return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        ui.viewW = w;
        ui.viewH = h;
        ui.scaleX = w / (float) Ui.W;
        ui.scaleY = h / (float) Ui.H;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        long t0 = SystemClock.uptimeMillis();
        float sx = getWidth() / (float) Ui.W, sy = getHeight() / (float) Ui.H;
        int save = canvas.save();
        canvas.scale(sx, sy);
        pages.draw(canvas);
        canvas.restoreToCount(save);
        long ms = SystemClock.uptimeMillis() - t0;
        ui.lastDrawMs = ms;
        if (ms > ui.maxDrawMs) ui.maxDrawMs = ms;
        ui.drawFrames++;
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!looping) return;
            boolean need = ui.onFrame();
            if (need) invalidate();
            handler.postDelayed(this, 33);
        }
    };

    public void startLoop() {
        if (looping) return;
        looping = true;
        handler.postDelayed(ticker, 500);
    }

    public void stopLoop() {
        looping = false;
        handler.removeCallbacks(ticker);
    }
}
