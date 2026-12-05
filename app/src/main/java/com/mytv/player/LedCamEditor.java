package com.mytv.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * The camera picture with the TV's 4 corners on it. Drag a corner with a finger, or on the TV remote:
 * ← → ↑ ↓ choose a corner, OK picks it up, the arrows move it, OK puts it down.
 * The corners are kept 0..1 of the (zoomed) camera picture: TL, TR, BR, BL.
 */
final class LedCamEditor extends View {
    interface Changed {
        void quad(float[] q);
    }

    final float[] q = {0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f};
    Bitmap pic;
    boolean editable = true;
    Changed onChange;
    private int sel = 0, drag = -1;
    private boolean moving;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            dot = new Paint(Paint.ANTI_ALIAS_FLAG), txt = new Paint(Paint.ANTI_ALIAS_FLAG), bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final RectF box = new RectF();

    LedCamEditor(Context c) {
        super(c);
        setFocusable(true);
        line.setStyle(Paint.Style.STROKE);
        line.setColor(0xFF22C55E);
        txt.setColor(Color.WHITE);
        txt.setTextAlign(Paint.Align.CENTER);
    }

    /** Sets the corners from "x,y,…" (8 numbers); empty = the default frame. */
    void set(String s) {
        float[] d = {0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f};
        if (s != null && !s.isEmpty()) {
            try {
                String[] p = s.split(",");
                if (p.length == 8) for (int i = 0; i < 8; i++) d[i] = Math.max(0f, Math.min(1f, Float.parseFloat(p[i].trim())));
            } catch (Exception ignored) {
            }
        }
        System.arraycopy(d, 0, q, 0, 8);
        invalidate();
    }

    String text() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i > 0) b.append(',');
            b.append(String.format(java.util.Locale.US, "%.4f", q[i]));
        }
        return b.toString();
    }

    void picture(Bitmap b) {
        pic = b;
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onMeasure(int w, int h) {
        int W = MeasureSpec.getSize(w);
        int H = Math.round(W * 9f / 16f);
        if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) H = Math.min(H, MeasureSpec.getSize(h));
        setMeasuredDimension(W, H);
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        float pw = Math.min(W, H * 16f / 9f), ph = pw * 9f / 16f;      // the picture, 16:9, centred
        box.set((W - pw) / 2, (H - ph) / 2, (W + pw) / 2, (H + ph) / 2);
        fill.setColor(0xFF000000);
        c.drawRect(box, fill);
        if (pic != null && !pic.isRecycled()) c.drawBitmap(pic, null, box, bmp);
        else {
            txt.setTextSize(dp(13));
            c.drawText(T.t("Waiting for the camera picture…"), box.centerX(), box.centerY(), txt);
        }
        // darken outside the TV area
        path.reset();
        path.setFillType(Path.FillType.EVEN_ODD);
        path.addRect(box, Path.Direction.CW);
        path.moveTo(x(0), y(0));
        for (int i = 1; i < 4; i++) path.lineTo(x(i), y(i));
        path.close();
        fill.setColor(0x99000000);
        c.drawPath(path, fill);
        line.setStrokeWidth(dp(2));
        path.reset();
        path.moveTo(x(0), y(0));
        for (int i = 1; i < 4; i++) path.lineTo(x(i), y(i));
        path.close();
        c.drawPath(path, line);
        if (!editable) return;
        String[] names = {"1", "2", "3", "4"};
        for (int i = 0; i < 4; i++) {
            boolean on = i == sel && (hasFocus() || drag == i);
            dot.setColor(on ? (moving ? 0xFFF59E0B : 0xFF22C55E) : 0xCCFFFFFF);
            c.drawCircle(x(i), y(i), dp(on ? 13 : 10), dot);
            txt.setColor(on ? Color.WHITE : Color.BLACK);
            txt.setTextSize(dp(11));
            c.drawText(names[i], x(i), y(i) + dp(4), txt);
            txt.setColor(Color.WHITE);
        }
    }

    private float x(int i) {
        return box.left + q[i * 2] * box.width();
    }

    private float y(int i) {
        return box.top + q[i * 2 + 1] * box.height();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!editable) return super.onTouchEvent(e);
        float ex = e.getX(), ey = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float best = dp(48) * dp(48);
                drag = -1;
                for (int i = 0; i < 4; i++) {
                    float d = (ex - x(i)) * (ex - x(i)) + (ey - y(i)) * (ey - y(i));
                    if (d < best) {
                        best = d;
                        drag = i;
                    }
                }
                if (drag >= 0) {
                    sel = drag;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    invalidate();
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE:
                if (drag < 0) return false;
                q[drag * 2] = clamp((ex - box.left) / box.width());
                q[drag * 2 + 1] = clamp((ey - box.top) / box.height());
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (drag >= 0 && onChange != null) onChange.quad(q.clone());
                drag = -1;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    @Override
    public boolean onKeyDown(int k, KeyEvent e) {
        if (!editable) return super.onKeyDown(k, e);
        float step = e.getRepeatCount() > 3 ? 0.02f : 0.005f;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                moving = !moving;
                if (!moving && onChange != null) onChange.quad(q.clone());
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (moving) q[sel * 2] = clamp(q[sel * 2] - step);
                else sel = (sel + 3) % 4;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (moving) q[sel * 2] = clamp(q[sel * 2] + step);
                else sel = (sel + 1) % 4;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (moving) {
                    q[sel * 2 + 1] = clamp(q[sel * 2 + 1] - step);
                    invalidate();
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (moving) {
                    q[sel * 2 + 1] = clamp(q[sel * 2 + 1] + step);
                    invalidate();
                    return true;
                }
                break;
            default:
                break;
        }
        return super.onKeyDown(k, e);
    }

    @Override
    protected void onFocusChanged(boolean f, int dir, Rect prev) {
        super.onFocusChanged(f, dir, prev);
        if (!f && moving) {
            moving = false;
            if (onChange != null) onChange.quad(q.clone());
        }
        invalidate();
    }
}
