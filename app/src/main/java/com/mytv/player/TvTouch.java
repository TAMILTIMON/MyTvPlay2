package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Touch the TV from the phone: the phone shows the live TV picture, you tap / hold / drag on it, and the
 * same spot is touched on the TV. Positions arrive as 0..1 of the screen, so any picture size fits.
 * Ways to touch, first that works:
 *  1. ZH Play itself in front (browser, player, ZH Home…): the touch goes straight into its window — no setup,
 *     and it reaches everything, like the browser's top bar that the cursor can't;
 *  2. any other app: ZH Play's accessibility helper draws the gesture (Android 7+);
 *  3. or the 🔌 Full remote (ADB): "input tap / swipe".
 */
final class TvTouch {
    private TvTouch() {
    }

    /** a: tap | long | swipe. x,y (and x2,y2 for swipe) in 0..1. Returns null when done, else why not. */
    static String run(Context c, String a, float x, float y, float x2, float y2, int ms) {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        } catch (Throwable e) {
            dm = c.getResources().getDisplayMetrics();
        }
        final float W = dm.widthPixels, H = dm.heightPixels;
        final float px = clamp(x) * (W - 1), py = clamp(y) * (H - 1);
        final float qx = clamp(x2) * (W - 1), qy = clamp(y2) * (H - 1);
        final boolean swipe = "swipe".equals(a);
        final int dur = swipe ? Math.max(80, Math.min(3000, ms)) : "long".equals(a) ? 750 : 60;

        // 1) ZH Play in front: straight into its window
        final Activity top = App.top();
        if (top != null && App.visible > 0 && ownInFront(top)) {
            try {
                Remote.MAIN.post(() -> inject(top, px, py, swipe ? qx : px, swipe ? qy : py, dur));
                return null;
            } catch (Throwable ignored) {
            }
        }
        // 2) another app: the accessibility helper
        TvAccess acc = TvAccess.inst;
        if (acc != null && Build.VERSION.SDK_INT >= 24 && acc.touch(px, py, swipe ? qx : px, swipe ? qy : py, dur)) return null;
        // 3) ADB
        if (AdbClient.enabled()) {
            try {
                String cmd = swipe ? "input swipe " + (int) px + " " + (int) py + " " + (int) qx + " " + (int) qy + " " + dur
                        : "long".equals(a) ? "input swipe " + (int) px + " " + (int) py + " " + (int) px + " " + (int) py + " 750"
                        : "input tap " + (int) px + " " + (int) py;
                AdbClient.shell(c, cmd);
                return null;
            } catch (Exception e) {
                return e.getMessage();
            }
        }
        return "Touch in other apps needs ZH Play's accessibility helper (TV Settings - Accessibility - ZH Play) or the Full remote (ADB)";
    }

    private static float clamp(float v) {
        return Float.isNaN(v) ? 0.5f : Math.max(0f, Math.min(1f, v));
    }

    /** ZH Play's own screen is the one in front (no other app or a dialog over it). */
    private static boolean ownInFront(Activity a) {
        try {
            TvAccess acc = TvAccess.inst;
            if (acc != null) {
                String p = acc.frontPackage();
                if (p != null) return p.equals(a.getPackageName()) && a.hasWindowFocus();
            }
            return a.hasWindowFocus();
        } catch (Throwable e) {
            return false;
        }
    }

    /** Down, (moves), up — given to the activity like a finger on a touch screen. Main thread. */
    private static void inject(final Activity a, final float x1, final float y1, final float x2, final float y2, final int dur) {
        final View root = a.getWindow().getDecorView();
        int[] loc = new int[2];
        root.getLocationOnScreen(loc);
        final float ox = loc[0], oy = loc[1];
        final long t0 = SystemClock.uptimeMillis();
        send(a, t0, t0, MotionEvent.ACTION_DOWN, x1 - ox, y1 - oy);
        final boolean moves = Math.abs(x2 - x1) > 2 || Math.abs(y2 - y1) > 2;
        final int steps = moves ? Math.max(4, dur / 16) : 0;
        for (int i = 1; i <= steps; i++) {
            final float f = i / (float) steps;
            Remote.MAIN.postDelayed(() -> send(a, t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                    x1 + (x2 - x1) * f - ox, y1 + (y2 - y1) * f - oy), (long) (dur * f));
        }
        Remote.MAIN.postDelayed(() -> send(a, t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2 - ox, y2 - oy), dur + 10);
    }

    private static void send(Activity a, long down, long now, int action, float x, float y) {
        try {
            MotionEvent e = MotionEvent.obtain(down, now, action, x, y, 0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            a.dispatchTouchEvent(e);
            e.recycle();
        } catch (Throwable ignored) {
        }
    }
}
