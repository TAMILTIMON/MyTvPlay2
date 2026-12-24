package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Phone, full screen sideways: the TV's live picture, and wherever you touch it the TV is touched —
 * tap = click, hold = long press, drag = swipe / scroll. Reaches what the TV's cursor can't (the browser's top bar).
 */
public class LiveTouchActivity extends Activity {
    static final String EXTRA_IP = "ip";

    static void open(Context c, String ip) {
        c.startActivity(new Intent(c, LiveTouchActivity.class).putExtra(EXTRA_IP, ip));
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private String ip;
    private LiveScreenView live;
    private ImageView still;
    private FrameLayout box;
    private boolean fallback, busy, resumed;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ip = getIntent().getStringExtra(EXTRA_IP);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        box = new FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);
        live = new LiveScreenView(this);
        box.addView(live, new FrameLayout.LayoutParams(-1, -1));
        still = new ImageView(this);
        still.setScaleType(ImageView.ScaleType.FIT_CENTER);
        still.setVisibility(View.GONE);
        box.addView(still, new FrameLayout.LayoutParams(-1, -1));
        Mapper.attach(live.picture(), box, () -> ip, null, this::afterTouch);
        Mapper.attach(still, box, () -> ip, Mapper.fitCenter(still), this::afterTouch);

        // the TV keys, small, on the right edge
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setGravity(Gravity.CENTER);
        String[] ic = {"x", "arrow-left", "house", "volume-1", "volume-2"};
        String[] ks = {null, "back", "home", "vol_down", "vol_up"};
        for (int i = 0; i < ic.length; i++) {
            final String k = ks[i];
            ImageView btn = UiKit.roundButton(this, ic[i], 40, false, v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                if (k == null) finish();
                else key(k);
            });
            btn.setAlpha(0.8f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
            lp.topMargin = lp.bottomMargin = Ui.dp(this, 5);
            side.addView(btn, lp);
        }
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, -1, Gravity.END | Gravity.CENTER_VERTICAL);
        sl.rightMargin = Ui.dp(this, 8);
        box.addView(side, sl);
        TextView hint = Ui.text(this, 12, 0xCCFFFFFF, false);
        hint.setText(T.t("Tap = click · hold = long press · drag = scroll"));
        hint.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0x99000000);
        hb.setCornerRadius(Ui.dp(this, 14));
        hint.setBackground(hb);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hl.bottomMargin = Ui.dp(this, 10);
        box.addView(hint, hl);
        main.postDelayed(() -> hint.animate().alpha(0f).setDuration(600).start(), 4000);
        setContentView(box);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        startLive();
    }

    @Override
    protected void onPause() {
        resumed = false;
        live.stop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        live.stop();
        io.shutdownNow();
        super.onDestroy();
    }

    private void startLive() {
        fallback = false;
        still.setVisibility(View.GONE);
        live.setVisibility(View.VISIBLE);
        live.start(ip, why -> {
            if (!resumed) return;
            fallback = true;                                     // no live video from this TV: a picture each second
            live.setVisibility(View.GONE);
            still.setVisibility(View.VISIBLE);
            tick();
        });
    }

    private void tick() {
        if (!resumed || !fallback || busy) return;
        busy = true;
        io.execute(() -> {
            android.graphics.Bitmap bm = null;
            try {
                byte[] b = TvClient.bytes(ip, "/screen.jpg?w=1280");
                bm = b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
            } catch (Exception ignored) {
            }
            final android.graphics.Bitmap f = bm;
            main.post(() -> {
                busy = false;
                if (f != null) still.setImageBitmap(f);
                main.postDelayed(this::tick, 700);
            });
        });
    }

    private void afterTouch() {
        if (fallback) main.postDelayed(this::tick, 350);        // see the result sooner
    }

    private void key(final String k) {
        io.execute(() -> {
            try {
                Map<String, String> p = new HashMap<>();
                p.put("k", k);
                TvClient.post(ip, "/key", p);
            } catch (Exception ignored) {
            }
        });
        afterTouch();
    }

    // ============================================================ touch → TV

    /**
     * Turns finger touches on a view showing the TV picture into TV touches. area: where the picture is inside
     * the view (null = the whole view). A small ring shows where you touched.
     */
    static final class Mapper implements View.OnTouchListener {
        interface Ip {
            String get();
        }

        interface Area {
            RectF get();
        }

        private static final ExecutorService NET = Executors.newSingleThreadExecutor();
        private static long lastErrorToast;
        private final Ip ip;
        private final Area area;
        private final FrameLayout overlay;
        private final Runnable after;
        private float dx, dy;
        private long dt;
        private boolean moved;

        private Mapper(Ip ip, Area area, FrameLayout overlay, Runnable after) {
            this.ip = ip;
            this.area = area;
            this.overlay = overlay;
            this.after = after;
        }

        static void attach(View v, FrameLayout overlay, Ip ip, Area area, Runnable after) {
            if (v != null) v.setOnTouchListener(new Mapper(ip, area, overlay, after));
        }

        /** Where a FIT_CENTER ImageView draws its picture. */
        static Area fitCenter(final ImageView iv) {
            return () -> {
                Drawable d = iv.getDrawable();
                if (d == null || d.getIntrinsicWidth() <= 0) return null;
                RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
                iv.getImageMatrix().mapRect(r);
                r.offset(iv.getPaddingLeft(), iv.getPaddingTop());
                return r;
            };
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dx = e.getX();
                    dy = e.getY();
                    dt = SystemClock.uptimeMillis();
                    moved = false;
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);   // not the page's scroll
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(e.getX() - dx, e.getY() - dy) > Ui.dp(v.getContext(), 12)) moved = true;
                    return true;
                case MotionEvent.ACTION_UP: {
                    RectF r = area != null ? area.get() : new RectF(0, 0, v.getWidth(), v.getHeight());
                    if (r == null || r.width() <= 0 || r.height() <= 0) return true;
                    float x1 = (dx - r.left) / r.width(), y1 = (dy - r.top) / r.height();
                    float x2 = (e.getX() - r.left) / r.width(), y2 = (e.getY() - r.top) / r.height();
                    if (x1 < 0 || y1 < 0 || x1 > 1 || y1 > 1) return true;        // started on the black bars
                    long held = SystemClock.uptimeMillis() - dt;
                    final Map<String, String> p = new HashMap<>();
                    p.put("x", String.valueOf(x1));
                    p.put("y", String.valueOf(y1));
                    if (moved) {
                        p.put("a", "swipe");
                        p.put("x2", String.valueOf(Math.max(0f, Math.min(1f, x2))));
                        p.put("y2", String.valueOf(Math.max(0f, Math.min(1f, y2))));
                        p.put("ms", String.valueOf(Math.max(120, Math.min(1500, held))));
                    } else p.put("a", held > 500 ? "long" : "tap");
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    ring(v, dx, dy);
                    final String to = ip.get();
                    final Context c = v.getContext().getApplicationContext();
                    NET.execute(() -> {
                        try {
                            org.json.JSONObject o = TvClient.post(to, "/touch", p);
                            if (!o.optBoolean("ok", true)) err(c, o.optString("error", o.optString("msg")));
                        } catch (Exception ex) {
                            err(c, ex.getMessage());
                        }
                    });
                    if (after != null) after.run();
                    return true;
                }
                default:
                    return true;
            }
        }

        private static void err(final Context c, final String m) {
            long now = SystemClock.uptimeMillis();
            if (now - lastErrorToast < 4000 || m == null || m.isEmpty()) return;
            lastErrorToast = now;
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, T.t(m), Toast.LENGTH_LONG).show());
        }

        /** A ring where the finger touched (on the overlay above the picture). */
        private void ring(View v, float x, float y) {
            if (overlay == null) return;
            int[] a = new int[2], b = new int[2];
            v.getLocationInWindow(a);
            overlay.getLocationInWindow(b);
            int s = Ui.dp(v.getContext(), 34);
            final View dot = new View(v.getContext());
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(0x33FFFFFF);
            g.setStroke(Ui.dp(v.getContext(), 2), Ui.ACCENT);
            dot.setBackground(g);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(s, s);
            lp.leftMargin = Math.round(a[0] - b[0] + x - s / 2f);
            lp.topMargin = Math.round(a[1] - b[1] + y - s / 2f);
            overlay.addView(dot, lp);
            dot.animate().scaleX(1.6f).scaleY(1.6f).alpha(0f).setDuration(450)
                    .withEndAction(() -> overlay.removeView(dot)).start();
        }
    }
}
