package com.mytv.player;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/**
 * True full screen: status + navigation bars hidden (swipe from the edge shows them for a moment),
 * and the picture also fills the strip beside a punch-hole / notch camera
 * (layoutInDisplayCutoutMode = SHORT_EDGES — without it Android keeps a black band there in landscape,
 * even with "Full screen apps" turned on in the phone's settings).
 * Used by the video player, browser full-screen video and browser App mode.
 */
public final class ZhFullscreen {
    private ZhFullscreen() {
    }

    /** Lets this window draw into the camera cutout area (Android 9+). */
    public static void cutout(Activity a, boolean on) {
        if (Build.VERSION.SDK_INT < 28) return;
        try {
            Window w = a.getWindow();
            WindowManager.LayoutParams lp = w.getAttributes();
            int mode = on ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            if (lp.layoutInDisplayCutoutMode != mode) {
                lp.layoutInDisplayCutoutMode = mode;
                w.setAttributes(lp);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    public static void enter(Activity a) {
        cutout(a, true);
        Window w = a.getWindow();
        View d = w.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
                    c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } catch (Throwable ignored) {
            }
        }
        // older phones (and a backup for some Android 11+ skins)
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @SuppressWarnings("deprecation")
    public static void exit(Activity a) {
        cutout(a, false);
        Window w = a.getWindow();
        View d = w.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                w.setDecorFitsSystemWindows(true);
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) c.show(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
            } catch (Throwable ignored) {
            }
        }
        int keep = d.getSystemUiVisibility() & (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        d.setSystemUiVisibility(keep);
    }
}
