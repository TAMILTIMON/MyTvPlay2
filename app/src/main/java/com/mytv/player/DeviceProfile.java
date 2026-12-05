package com.mytv.player;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

/**
 * 📺 Which TV ZH Play runs on: screen (HD / Full HD / 4K) and memory (1 / 2 / 4+ GB). Found by itself, or chosen in
 * Settings → TV profile (also from the phone remote). The heavy features read this and fit themselves to the TV:
 *   • Movie enhancer: how much sharpening / noise reduction a video may get without stutter.
 *   • LED strip AI: how often it looks at the picture.
 */
final class DeviceProfile {
    private DeviceProfile() {
    }

    static final int AUTO = 0;

    /** 0 auto · 720 HD · 1080 Full HD · 2160 4K. */
    static int resChoice() {
        return Store.getInt("tv_res", AUTO);
    }

    /** 0 auto · 1 · 2 · 4 (GB). */
    static int ramChoice() {
        return Store.getInt("tv_ram", AUTO);
    }

    private static int detectedRes = -1, detectedRam = -1;

    /** The screen's real lines: 720, 1080 or 2160. */
    static int res(Context c) {
        int ch = resChoice();
        if (ch == 720 || ch == 1080 || ch == 2160) return ch;
        if (detectedRes < 0) detectedRes = detectRes(c);
        return detectedRes;
    }

    /** Memory in GB: 1, 2 or 4 (4 = 4 or more). */
    static int ramGb(Context c) {
        int ch = ramChoice();
        if (ch == 1 || ch == 2 || ch == 4) return ch;
        if (detectedRam < 0) detectedRam = detectRam(c);
        return detectedRam;
    }

    private static int detectRes(Context c) {
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            Display d = wm.getDefaultDisplay();
            int lines;
            if (Build.VERSION.SDK_INT >= 23) {
                int best = 0;
                for (Display.Mode m : d.getSupportedModes())                    // the panel's own size (UI may be smaller)
                    best = Math.max(best, Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()));
                lines = best > 0 ? best : Math.min(d.getMode().getPhysicalWidth(), d.getMode().getPhysicalHeight());
            } else {
                DisplayMetrics dm = new DisplayMetrics();
                d.getRealMetrics(dm);
                lines = Math.min(dm.widthPixels, dm.heightPixels);
            }
            return lines >= 1800 ? 2160 : lines >= 900 ? 1080 : 720;
        } catch (Throwable t) {
            return 1080;
        }
    }

    private static int detectRam(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long mb = mi.totalMem / (1024 * 1024);
            if (am.isLowRamDevice() || mb <= 1300) return 1;
            return mb <= 2600 ? 2 : 4;
        } catch (Throwable t) {
            return 1;
        }
    }

    static String resName(int r) {
        return r >= 2160 ? "4K" : r >= 1080 ? "Full HD" : "HD";
    }

    /** "Full HD · 1 GB (found by itself)". */
    static String label(Context c) {
        boolean auto = resChoice() == AUTO && ramChoice() == AUTO;
        return resName(res(c)) + " · " + ramGb(c) + (ramGb(c) >= 4 ? "+ GB" : " GB") + (auto ? "  (" + T.t("found by itself") + ")" : "");
    }

    // ------------------------------------------------------------------ what the TV can afford

    /** Biggest video (lines) that may get sharpening: software filters cost CPU. */
    static int maxSharpHeight(Context c) {
        int g = ramGb(c);
        return g <= 1 ? 720 : 1080;                     // 4K videos: never (they need the hardware decoder)
    }

    /** Strongest sharpening allowed: 1 low · 2 medium · 3 high. */
    static int maxSharpLevel(Context c) {
        return ramGb(c) >= 4 ? 3 : 2;
    }

    /** Biggest video that may get noise reduction (heavier than sharpening). */
    static int maxDenoiseHeight(Context c) {
        int g = ramGb(c);
        return g <= 1 ? 480 : g == 2 ? 576 : 720;
    }

    /** LED strip AI: ms between looks. */
    static int aiTierMs(Context c) {
        int g = ramGb(c);
        return g <= 1 ? 1800 : g == 2 ? 900 : 450;
    }

    /** For the phone remote. */
    static org.json.JSONObject json(Context c) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("resChoice", resChoice()).put("ramChoice", ramChoice()).put("res", res(c)).put("ram", ramGb(c)).put("label", label(c));
        } catch (Exception ignored) {
        }
        return o;
    }

    /** Settings → TV profile (on the TV). */
    static void dialog(final android.app.Activity a, final Runnable after) {
        final int[] resV = {AUTO, 720, 1080, 2160}, ramV = {AUTO, 1, 2, 4};
        String[] items = {T.t("Screen") + ": " + (resChoice() == AUTO ? T.t("Auto") + " (" + resName(res(a)) + ")" : resName(resChoice())),
                T.t("Memory (RAM)") + ": " + (ramChoice() == AUTO ? T.t("Auto") + " (" + ramGb(a) + " GB)" : ramChoice() + " GB")};
        new UiDialog(a).setTitle("📺 " + T.t("TV profile") + " — " + label(a)).setItems(items, (d, w) -> {
            if (w == 0) {
                String[] n = {T.t("Auto (find it)"), "HD (720p)", "Full HD (1080p)", "4K (2160p)"};
                new UiDialog(a).setTitle(T.t("Screen")).setItems(n, (d2, k) -> {
                    Store.putInt("tv_res", resV[k]);
                    dialog(a, after);
                }).show();
            } else {
                String[] n = {T.t("Auto (find it)"), "1 GB", "2 GB", "4 GB " + T.t("or more")};
                new UiDialog(a).setTitle(T.t("Memory (RAM)")).setItems(n, (d2, k) -> {
                    Store.putInt("tv_ram", ramV[k]);
                    dialog(a, after);
                }).show();
            }
        }).setNegativeButton(T.t("Done"), (d, w) -> {
            if (after != null) after.run();
        }).show();
    }
}
