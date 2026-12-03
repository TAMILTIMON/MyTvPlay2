package com.mytv.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;

/**
 * WebView that keeps playing when it can't be seen (other app opened, screen locked, another screen on top).
 * Android's WebView pauses video as soon as its window becomes invisible; with "Background play" on,
 * this one keeps telling the engine it is visible (the usual technique of background-play browsers).
 *
 * Also: pull down at the top of a page to reload it (Browser settings → General → Pull to refresh).
 */
public class BgWebView extends WebView {
    public BgWebView(Context c) {
        super(c);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        if (visibility != View.VISIBLE && Store.getBool("b_bgplay", true)) {
            super.onWindowVisibilityChanged(View.VISIBLE);
            return;
        }
        super.onWindowVisibilityChanged(visibility);
    }

    // ------------------------------------------------------------------ pull to refresh

    private float downX, downY, pull;
    private boolean tracking, cancelled, overTop;      // overTop: the page itself is at its top (not a box inside it)
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    static boolean pullOn() {
        return Store.getBool("b_pull", true);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (pullOn()) pullTouch(e);
        return super.dispatchTouchEvent(e);
    }

    private void pullTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                tracking = getScrollY() == 0;
                cancelled = false;
                overTop = false;
                pull = 0;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:                    // pinch zoom: not a pull
                cancelled = true;
                setPull(0);
                break;
            case MotionEvent.ACTION_MOVE:
                if (!tracking || cancelled) return;
                float dy = e.getY() - downY, dx = Math.abs(e.getX() - downX);
                if (getScrollY() > 0 || dy < -8 || dx > Math.max(60, dy)) {   // the page scrolled, or a sideways swipe
                    cancelled = true;
                    setPull(0);
                    return;
                }
                setPull(overTop ? Math.max(0, dy) : 0);
                break;
            case MotionEvent.ACTION_UP:
                if (tracking && !cancelled && overTop && getScrollY() == 0 && pull >= threshold()) {
                    reload();
                    UiKit.makeToast(getContext(), T.t("Reloading…"), android.widget.Toast.LENGTH_SHORT).show();
                }
                tracking = false;
                setPull(0);
                break;
            case MotionEvent.ACTION_CANCEL:
                tracking = false;
                setPull(0);
                break;
        }
    }

    @Override
    protected void onOverScrolled(int scrollX, int scrollY, boolean clampedX, boolean clampedY) {
        if (tracking && clampedY && scrollY <= 0) overTop = true;   // pulled past the top of the page
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY);
    }

    private float threshold() {
        return Math.max(Ui.dp(getContext(), 110), getHeight() * 0.22f);
    }

    private void setPull(float p) {
        if (p == pull) return;
        pull = p;
        invalidate();
    }

    @Override
    public void draw(Canvas c) {
        super.draw(c);
        if (pull <= Ui.dp(getContext(), 24)) return;
        float f = Math.min(1f, pull / threshold());
        float r = Ui.dp(getContext(), 18);
        float cx = getScrollX() + getWidth() / 2f;
        float cy = getScrollY() + Math.min(pull * 0.5f, Ui.dp(getContext(), 72));
        disc.setColor(0xF0FFFFFF);
        disc.setShadowLayer(Ui.dp(getContext(), 3), 0, Ui.dp(getContext(), 1), 0x55000000);
        c.drawCircle(cx, cy, r, disc);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Ui.dp(getContext(), 3));
        ring.setStrokeCap(Paint.Cap.ROUND);
        ring.setColor(f >= 1f ? Ui.ACCENT : 0xFF8A8A8A);
        float ir = r * 0.55f;
        oval.set(cx - ir, cy - ir, cx + ir, cy + ir);
        c.drawArc(oval, -90, 330 * f, false, ring);
    }
}
