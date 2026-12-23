package com.mytv.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * ZH StandBy: full-screen clock faces for the TV — Drift, Minimal, Analog, Flip, Photo (your ZH Home wallpaper).
 * Everything shifts a few pixels every minute so a still picture never burns in. Used by the StandBy screen
 * (from ZH Home) and by the TV's screensaver ("ZH StandBy").
 */
public class StandByView extends View {
    static final String K_FACE = "zh_standby_face";
    static final String[] FACES = {"Drift", "Minimal", "Analog", "Flip", "Photo"};

    private int face;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap photo;
    private final long born = SystemClock.elapsedRealtime();
    private final boolean h24;

    public StandByView(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        face = Math.max(0, Math.min(FACES.length - 1, Store.getInt(K_FACE, 0)));
        h24 = android.text.format.DateFormat.is24HourFormat(c);
        setKeepScreenOn(true);
    }

    int face() {
        return face;
    }

    void step(int dir) {
        face = (face + dir + FACES.length) % FACES.length;
        Store.putInt(K_FACE, face);
        invalidate();
    }

    private Bitmap photo() {
        if (photo == null) photo = ZhLauncherActivity.Wall.load(ZhLauncherActivity.Wall.file(getContext(), false), 1920);
        return photo;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        photo = null;
    }

    private float dpx(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0) return;
        Calendar now = Calendar.getInstance();
        // burn-in guard: a different small offset every minute
        int m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        float nx = (float) Math.sin(m * 1.7) * dpx(14), ny = (float) Math.cos(m * 1.3) * dpx(10);
        String hh = new SimpleDateFormat(h24 ? "HH" : "h", Locale.getDefault()).format(now.getTime());
        String mm = new SimpleDateFormat("mm", Locale.getDefault()).format(now.getTime());
        String time = hh + ":" + mm;
        String date = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(new Date());
        long redraw = 1000;
        c.drawColor(Color.BLACK);
        p.setShader(null);
        p.setTextAlign(Paint.Align.CENTER);
        switch (face) {
            case 0: {                                             // Drift: a slow colour glow, the clock wandering over it
                float t = (SystemClock.elapsedRealtime() - born) / 1000f;
                float gx = w * (0.5f + 0.32f * (float) Math.sin(t / 23f)), gy = h * (0.5f + 0.28f * (float) Math.cos(t / 31f));
                int hue = (int) ((t * 2) % 360);
                int col = Color.HSVToColor(110, new float[]{hue, 0.65f, 0.75f});
                glow.setShader(new RadialGradient(gx, gy, Math.max(w, h) * 0.45f, col, Color.TRANSPARENT, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, glow);
                float cx = w * (0.5f + 0.18f * (float) Math.sin(t / 41f)), cy = h * (0.5f + 0.14f * (float) Math.cos(t / 37f));
                text(c, time, cx, cy + dpx(30), dpx(92), Color.WHITE, Typeface.create("sans-serif-light", Typeface.NORMAL));
                text(c, date, cx, cy + dpx(66), dpx(18), 0x99FFFFFF, Typeface.DEFAULT);
                redraw = 100;
                break;
            }
            case 1:                                               // Minimal: huge digits and the date
                text(c, time, w / 2f + nx, h / 2f + dpx(60) + ny, dpx(210), 0xFFEDEDED, Typeface.create("sans-serif-thin", Typeface.NORMAL));
                text(c, date, w / 2f + nx, h / 2f + dpx(120) + ny, dpx(24), 0x80FFFFFF, Typeface.DEFAULT);
                break;
            case 2: {                                             // Analog: quiet dial, thin violet second hand
                float cx = w / 2f + nx, cy = h / 2f + ny, r = Math.min(w, h) * 0.36f;
                p.setStyle(Paint.Style.STROKE);
                for (int i = 0; i < 60; i++) {
                    double a = Math.PI * 2 * i / 60;
                    float in = i % 5 == 0 ? r * 0.88f : r * 0.95f;
                    p.setStrokeWidth(i % 5 == 0 ? dpx(3) : dpx(1.2f));
                    p.setColor(i % 5 == 0 ? 0xCCFFFFFF : 0x55FFFFFF);
                    c.drawLine(cx + (float) Math.sin(a) * in, cy - (float) Math.cos(a) * in, cx + (float) Math.sin(a) * r, cy - (float) Math.cos(a) * r, p);
                }
                float sec = now.get(Calendar.SECOND), min = now.get(Calendar.MINUTE) + sec / 60f, hr = now.get(Calendar.HOUR) + min / 60f;
                p.setStrokeCap(Paint.Cap.ROUND);
                hand(c, cx, cy, hr / 12f, r * 0.5f, dpx(7), 0xFFFFFFFF);
                hand(c, cx, cy, min / 60f, r * 0.78f, dpx(4.5f), 0xFFFFFFFF);
                hand(c, cx, cy, sec / 60f, r * 0.86f, dpx(1.6f), 0xFFA78BFA);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFA78BFA);
                c.drawCircle(cx, cy, dpx(6), p);
                break;
            }
            case 3: {                                             // Flip: two dark cards
                float cw = Math.min(w * 0.3f, dpx(300)), ch = cw * 1.12f, gap = dpx(24);
                float x0 = w / 2f - cw - gap / 2 + nx, y0 = h / 2f - ch / 2 + ny;
                for (int i = 0; i < 2; i++) {
                    RectF r = new RectF(x0 + i * (cw + gap), y0, x0 + i * (cw + gap) + cw, y0 + ch);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xFF1C1E24);
                    c.drawRoundRect(r, dpx(22), dpx(22), p);
                    p.setColor(0xFF0B0C0F);
                    c.drawRect(r.left, r.centerY() - dpx(1.5f), r.right, r.centerY() + dpx(1.5f), p);
                    text(c, i == 0 ? (hh.length() == 1 ? "0" + hh : hh) : mm, r.centerX(), r.centerY() + ch * 0.2f, ch * 0.58f, 0xFFE9E9EC,
                            Typeface.create("sans-serif-medium", Typeface.NORMAL));
                }
                text(c, date, w / 2f + nx, y0 + ch + dpx(48), dpx(20), 0x80FFFFFF, Typeface.DEFAULT);
                break;
            }
            default: {                                            // Photo: the ZH Home wallpaper, dimmed, small clock
                Bitmap b = photo();
                if (b != null) {
                    float s = Math.max((float) w / b.getWidth(), (float) h / b.getHeight());
                    float bw = b.getWidth() * s, bh = b.getHeight() * s;
                    RectF dst = new RectF((w - bw) / 2 + nx, (h - bh) / 2 + ny, (w + bw) / 2 + nx, (h + bh) / 2 + ny);
                    Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG);
                    c.drawBitmap(b, new Rect(0, 0, b.getWidth(), b.getHeight()), dst, bp);
                    p.setStyle(Paint.Style.FILL);
                    p.setShader(new LinearGradient(0, h * 0.45f, 0, h, 0x00000000, 0xCC000000, Shader.TileMode.CLAMP));
                    c.drawRect(0, 0, w, h, p);
                    p.setShader(null);
                    p.setColor(0x59000000);
                    c.drawRect(0, 0, w, h, p);
                }
                p.setTextAlign(Paint.Align.LEFT);
                p.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
                p.setTextSize(dpx(64));
                p.setColor(Color.WHITE);
                c.drawText(time, dpx(56) + nx, h - dpx(78) + ny, p);
                p.setTypeface(Typeface.DEFAULT);
                p.setTextSize(dpx(18));
                p.setColor(0xB3FFFFFF);
                c.drawText(date, dpx(58) + nx, h - dpx(48) + ny, p);
                p.setTextAlign(Paint.Align.CENTER);
            }
        }
        postInvalidateDelayed(redraw);
    }

    private void text(Canvas c, String s, float x, float y, float size, int color, Typeface tf) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setColor(color);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y, p);
    }

    private void hand(Canvas c, float cx, float cy, float turn, float len, float width, int color) {
        double a = Math.PI * 2 * turn;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setColor(color);
        c.drawLine(cx, cy, cx + (float) Math.sin(a) * len, cy - (float) Math.cos(a) * len, p);
    }
}
