package com.mytv.player;

import android.content.Context;
import android.graphics.ColorMatrix;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * ✨ Movie enhancer for ZH Play's player. Fits itself to the TV (DeviceProfile: HD / Full HD / 4K, 1 / 2 / 4 GB).
 *
 *   • Picture style by the movie's genre (the LED strip's Movie mood, or found from the movie's name), or chosen:
 *     colour / contrast / warmth — done on the graphics chip (a colour matrix on the video), nearly free.
 *   • Smart scene adjust: dark scenes get their shadows lifted a little, bright scenes held back, grey scenes a bit
 *     more colour — changes slowly as the scenes change (like a TV's "AI picture").
 *   • Crispness: VLC's sharpen filter, only on videos the TV can afford (by profile) and only with the software decoder.
 *   • Noise reduction: VLC's hqdn3d, only for low-resolution (SD) videos.
 *   • Stutter guard: if frames get lost, sharpening / noise reduction step down by themselves.
 */
final class VideoEnhance {
    private VideoEnhance() {
    }

    // ------------------------------------------------------------------ settings

    static boolean on() {
        return Store.getBool("enh_on", false);
    }

    /** 0 Auto (genre) · 1 Original · 2 Vivid · 3 Cinema · 4 Action · 5 Thriller · 6 Animation · 7 Romance · 8 Sci-fi · 9 Horror · 10 Natural (drama). */
    static int style() {
        return Store.getInt("enh_style", 0);
    }

    static boolean sceneOn() {
        return on() && Store.getBool("enh_scene", true);
    }

    /** 0 off · 1 low · 2 medium · 3 high · 4 auto (by the video's size and the screen). */
    static int sharp() {
        return Store.getInt("enh_sharp", 4);
    }

    static boolean denoise() {
        return Store.getBool("enh_denoise", true);
    }

    static final String[] STYLES = {"Auto (by genre)", "Original", "Vivid", "Cinema (warm)", "Action (punchy)", "Thriller (deep, cool)",
            "Animation (rich colours)", "Romance (soft, warm)", "Sci-fi (cool, crisp)", "Horror (dark)", "Natural (drama)",
            "Enhanced", "Auto (mood & emotions)"};
    static final int ENHANCED = 11, MOOD = 12;

    /** 🎨 Picture mode (quick choice in the player): Standard · Vivid · Enhanced · Cinema · Auto (mood & emotions). */
    static final String[] MODES = {"Standard", "Vivid", "Enhanced", "Cinema", "Auto (mood & emotions)"};
    private static final int[] MODE_STYLE = {-1, 2, ENHANCED, 3, MOOD};

    static int mode() {
        if (!on()) return 0;
        for (int i = 1; i < MODE_STYLE.length; i++) if (MODE_STYLE[i] == style()) return i;
        return -1;                                                   // another style (Movie enhancer → Picture style)
    }

    static void setMode(Context c, int m) {
        if (m <= 0) remote(c, "enh_on", "0");
        else {
            Store.putInt("enh_style", MODE_STYLE[Math.min(MODE_STYLE.length - 1, m)]);
            remote(c, "enh_on", "1");
        }
    }

    static String modeLabel() {
        int m = mode();
        return m < 0 ? styleLabel() : m == 4 ? styleLabel() : T.t(MODES[m]);
    }
    static final String[] SHARP = {"Off", "Low", "Medium", "High", "Auto"};

    /** {contrast, saturation, brightness offset (-255..255), warmth (+ warm / − cool)} for a style. */
    private static float[] params(int st) {
        switch (st) {
            case 2:
                return new float[]{1.08f, 1.30f, 2, 0};
            case 3:
                return new float[]{1.05f, 1.05f, 0, 7};
            case 4:
                return new float[]{1.15f, 1.20f, 0, 2};
            case 5:
                return new float[]{1.12f, 0.92f, -6, -8};
            case 6:
                return new float[]{1.08f, 1.45f, 4, 2};
            case 7:
                return new float[]{1.00f, 1.10f, 3, 12};
            case 8:
                return new float[]{1.10f, 1.10f, 0, -10};
            case 9:
                return new float[]{1.15f, 0.85f, -10, -4};
            case 10:
                return new float[]{1.03f, 1.00f, 0, 2};
            case ENHANCED:
                return new float[]{1.10f, 1.18f, 2, 1};
            default:
                return new float[]{1f, 1f, 0, 0};
        }
    }

    /** The genre → its style. */
    private static int styleFor(int genre) {
        switch (genre) {
            case LedMood.ACTION:
                return 4;
            case LedMood.SCIFI:
                return 8;
            case LedMood.MYSTERY:
                return 5;
            case LedMood.HORROR:
                return 9;
            case LedMood.ROMANTIC:
                return 7;
            case LedMood.HAPPY:
                return 2;
            case LedMood.SAD:
                return 10;
            case LedMood.CALM:
                return 3;
            case LedMood.ANIMATION:
                return 6;
            default:
                return 1;
        }
    }

    /** The style in use (for Auto: the genre's, two genres mixed). */
    static float[] styleParams() {
        int st = style();
        if (st == MOOD) return moodNow.clone();                       // follows the scenes' mood, smoothly
        if (st != 0) return params(st);
        Set<Integer> g = LedGenre.genres();
        if (g.isEmpty()) return new float[]{1.03f, 1.05f, 0, 0};             // no genre known: a gentle touch
        float[] sum = new float[4];
        int n = 0;
        for (int x : g) {
            float[] p = params(styleFor(x));
            for (int i = 0; i < 4; i++) sum[i] += p[i];
            n++;
        }
        for (int i = 0; i < 4; i++) sum[i] /= n;
        return sum;
    }

    static String styleLabel() {
        int st = style();
        if (st == MOOD) return T.t("Auto") + " · " + (LedMood.known() ? T.t("feels") + ": " + LedMood.name(LedMood.mood()) : T.t("watching the scenes…"));
        if (st != 0) return T.t(STYLES[Math.min(STYLES.length - 1, st)]);
        Set<Integer> g = LedGenre.genres();
        if (g.isEmpty()) return T.t("Auto") + " · " + T.t("gentle (genre not known)");
        StringBuilder b = new StringBuilder(T.t("Auto") + " · ");
        int n = 0;
        for (int x : g) b.append(n++ > 0 ? " + " : "").append(LedMood.name(x));
        return b.toString();
    }

    // ------------------------------------------------------------------ smart scene adjust

    // ------------------------------------------------------------------ 🎨 Auto (mood & emotions)

    private static final float[] moodNow = {1f, 1f, 0, 0};              // smoothed colour for the mood
    private static int[] prevGray;

    /** The colour for the movie's mood right now: the felt mood (or the one chosen), mixed with the genre's style. */
    private static float[] moodTarget() {
        float[] a = LedMood.known() ? params(styleFor(LedMood.mood())) : new float[]{1.03f, 1.05f, 0, 0};
        Set<Integer> g = LedGenre.genres();
        if (g.isEmpty()) return a;
        float[] b = new float[4];
        int n = 0;
        for (int x : g) {
            float[] p = params(styleFor(x));
            for (int i = 0; i < 4; i++) b[i] += p[i];
            n++;
        }
        for (int i = 0; i < 4; i++) a[i] = a[i] * 0.6f + b[i] / n * 0.4f;   // the scenes count more than the genre
        return a;
    }

    private static float sLift, sScale = 1f, sSat = 1f;                 // smoothed, applied
    private static float tLift, tScale = 1f, tSat = 1f;                 // targets from the last frames

    /** A tiny copy of the frame (e.g. 32×18). Sets the targets; call often, apply with step(). */
    static void analyze(int[] px) {
        if (px == null || px.length == 0) return;
        double lum = 0, sat = 0;
        int dark = 0, bright = 0;
        for (int p : px) {
            int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
            int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
            float l = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
            lum += l;
            sat += mx == 0 ? 0 : (mx - mn) / (float) mx;
            if (l < 0.08f) dark++;
            if (l > 0.9f) bright++;
        }
        int n = px.length;
        lum /= n;
        sat /= n;
        if (style() == MOOD && !LedSync.isRunning()) {                   // feel the mood here (the LED strip does it when on)
            double warm = 0, motion = 0;
            if (prevGray == null || prevGray.length != n) prevGray = new int[n];
            for (int i = 0; i < n; i++) {
                int p = px[i], r = (p >> 16) & 255, gg = (p >> 8) & 255, b = p & 255;
                warm += (r - b) / 255.0;
                int gy = (r * 3 + gg * 6 + b) / 10;
                motion += Math.abs(gy - prevGray[i]);
                prevGray[i] = gy;
            }
            LedMood.frame((float) lum, (float) sat, (float) (warm / n), (float) (motion / n), System.currentTimeMillis());
        }
        float df = dark / (float) n, bf = bright / (float) n;
        tLift = 0;
        tScale = 1f;
        tSat = 1f;
        if (df > 0.97f) return;                                            // black screen / fade: leave it
        if (lum < 0.18f) tLift = (float) (14 * (0.18 - lum) / 0.18);       // dark scene: lift the shadows (up to +14)
        if (lum > 0.6f && bf > 0.15f) tScale = 0.93f;                       // bright scene: hold back the highlights
        if (sat < 0.15f && lum > 0.12f) tSat = 1.15f;                       // grey, washed-out: a little more colour
    }

    /** Moves slowly towards the targets (about 2 s). Returns true when the picture should be updated. */
    static boolean step(float dtSec) {
        float k = Math.min(1f, dtSec / 2f);
        boolean moodMoved = false;
        if (on() && style() == MOOD) {                                  // the mood's colour changes over ~4 s
            float[] t = moodTarget();
            float km = Math.min(1f, dtSec / 4f);
            for (int i = 0; i < 4; i++) {
                float before = moodNow[i];
                moodNow[i] += (t[i] - moodNow[i]) * km;
                if (Math.abs(moodNow[i] - before) > (i < 2 ? 0.002f : 0.2f)) moodMoved = true;
            }
        }
        float l0 = sLift, s0 = sScale, c0 = sSat;
        sLift += (tLift - sLift) * k;
        sScale += (tScale - sScale) * k;
        sSat += (tSat - sSat) * k;
        return moodMoved || Math.abs(sLift - l0) > 0.3f || Math.abs(sScale - s0) > 0.003f || Math.abs(sSat - c0) > 0.004f;
    }

    static void resetScene() {
        sLift = tLift = 0;
        sScale = tScale = 1f;
        sSat = tSat = 1f;
    }

    // ------------------------------------------------------------------ the colour matrix (graphics chip)

    /** Needs the video drawn into a TextureView (for the colour matrix). */
    static boolean needsTexture() {
        return on() && (style() != 1 || sceneOn());
    }

    /**
     * The whole picture change: brightness boost (bright 100..150 %), style, smart scene adjust.
     * Returns null when nothing changes the picture.
     */
    static ColorMatrix matrix(int bright) {
        boolean enh = on();
        if (!enh && bright <= 100) return null;
        float c = 1f, s = 1f, off = 0, warm = 0, scale = 1f;
        if (enh) {
            float[] p = styleParams();
            c = p[0];
            s = p[1];
            off = p[2];
            warm = p[3];
            if (sceneOn()) {
                off += sLift;
                scale = sScale;
                s *= sSat;
            }
        }
        if (bright > 100) {                                                // the existing brightness boost
            scale *= bright / 100f;
            c *= 1f + (bright - 100) / 400f;
        }
        if (Math.abs(c - 1) < 0.001f && Math.abs(s - 1) < 0.001f && Math.abs(off) < 0.1f && Math.abs(warm) < 0.1f && Math.abs(scale - 1) < 0.001f)
            return null;
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(s);
        float k = scale * c, t = 128f * (1f - c) * scale + off;
        ColorMatrix ct = new ColorMatrix(new float[]{
                k, 0, 0, 0, t + warm,
                0, k, 0, 0, t,
                0, 0, k, 0, t - warm,
                0, 0, 0, 1, 0});
        m.postConcat(ct);
        return m;
    }

    // ------------------------------------------------------------------ VLC filters (software decoder only)

    private static int capSharp = 9;                                       // lowered by the stutter guard (this session)
    private static boolean capDenoise;

    /** The sharpening level for a video of this many lines on this TV (0 = none). */
    static int sharpLevel(Context c, int videoH) {
        if (!on() || videoH <= 0 || videoH > DeviceProfile.maxSharpHeight(c)) return 0;
        int lv = sharp();
        if (lv == 4) {                                                     // auto: smaller video on a bigger screen → more
            int screen = DeviceProfile.res(c);
            lv = videoH <= 576 ? 2 : videoH < screen ? 1 : 0;
        }
        return Math.max(0, Math.min(Math.min(lv, DeviceProfile.maxSharpLevel(c)), capSharp));
    }

    static boolean denoiseFor(Context c, int videoH) {
        return on() && denoise() && !capDenoise && videoH > 0 && videoH <= DeviceProfile.maxDenoiseHeight(c);
    }

    /** "s2|d1" — what the filters are for this video (to see if a restart is needed). */
    static String filterKey(Context c, int videoH, boolean software) {
        if (!software) return "";
        return "s" + sharpLevel(c, videoH) + "|d" + (denoiseFor(c, videoH) ? 1 : 0);
    }

    /** VLC options for the video (empty when none / hardware decoder). */
    static List<String> mediaOptions(Context c, int videoH, boolean software) {
        List<String> o = new ArrayList<>();
        if (!software || !on()) return o;
        int sl = sharpLevel(c, videoH);
        boolean dn = denoiseFor(c, videoH);
        List<String> f = new ArrayList<>();
        if (dn) f.add("hqdn3d");
        if (sl > 0) f.add("sharpen");
        if (f.isEmpty()) return o;
        o.add(":video-filter=" + android.text.TextUtils.join(":", f));
        if (sl > 0) o.add(":sharpen-sigma=" + new String[]{"0", "0.15", "0.30", "0.50"}[sl]);
        if (dn) {
            o.add(":hqdn3d-luma-spat=3");
            o.add(":hqdn3d-chroma-spat=2");
            o.add(":hqdn3d-luma-temp=4");
            o.add(":hqdn3d-chroma-temp=3");
        }
        return o;
    }

    /** Frames are being lost: lower the filters. Returns true when something was lowered (→ restart the video). */
    static boolean stepDown(Context c, int videoH) {
        if (denoiseFor(c, videoH)) {
            capDenoise = true;
            return true;
        }
        int sl = sharpLevel(c, videoH);
        if (sl > 0) {
            capSharp = sl - 1;
            return true;
        }
        return false;
    }

    /** A new playing session (player opened): the stutter guard starts fresh. */
    static void newSession() {
        capSharp = 9;
        capDenoise = false;
        resetScene();
    }

    static String filterLabel(Context c, int videoH, boolean software) {
        if (!on()) return T.t("Off");
        if (!software) return T.t("needs the Software decoder (Menu → Decoder & buffer)");
        if (videoH <= 0) return T.t("waiting for the video");
        int sl = sharpLevel(c, videoH);
        boolean dn = denoiseFor(c, videoH);
        if (sl == 0 && !dn) return videoH > DeviceProfile.maxSharpHeight(c) ? T.t("none — too big a video for this TV") : T.t("none needed");
        return (sl > 0 ? T.t("Crispness") + " " + T.t(SHARP[sl]) : "") + (sl > 0 && dn ? " + " : "") + (dn ? T.t("noise reduction") : "")
                + (capSharp < 9 || capDenoise ? "  (" + T.t("lowered: frames were lost") + ")" : "");
    }

    // ------------------------------------------------------------------ the phone remote

    static org.json.JSONObject json(Context c) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("on", on()).put("mode", mode()).put("modeLabel", modeLabel()).put("style", style()).put("styleLabel", styleLabel()).put("scene", Store.getBool("enh_scene", true))
                    .put("sharp", sharp()).put("denoise", denoise()).put("tv", DeviceProfile.json(c));
        } catch (Exception ignored) {
        }
        return o;
    }

    /** /cmd enh_on|enh_style|enh_scene|enh_sharp|enh_denoise|tv_res|tv_ram v=… */
    static String remote(Context c, String cmd, String v) {
        int n;
        try {
            n = Integer.parseInt(v == null ? "0" : v.trim());
        } catch (NumberFormatException e) {
            n = "true".equals(v) ? 1 : 0;
        }
        String msg;
        switch (cmd) {
            case "enh_on":
                Store.putBool("enh_on", n == 1);
                msg = T.t("Movie enhancer") + ": " + T.t(n == 1 ? "On" : "Off");
                break;
            case "enh_style":
                Store.putInt("enh_style", Math.max(0, Math.min(STYLES.length - 1, n)));
                msg = T.t("Picture style") + ": " + styleLabel();
                break;
            case "enh_mode":                                             // 🎨 picture mode (Standard … Auto)
                if (n <= 0) Store.putBool("enh_on", false);
                else {
                    Store.putInt("enh_style", MODE_STYLE[Math.min(MODE_STYLE.length - 1, n)]);
                    Store.putBool("enh_on", true);
                }
                msg = T.t("Picture mode") + ": " + modeLabel();
                break;
            case "enh_scene":
                Store.putBool("enh_scene", n == 1);
                msg = T.t("Smart scene adjust") + ": " + T.t(n == 1 ? "On" : "Off");
                break;
            case "enh_sharp":
                Store.putInt("enh_sharp", Math.max(0, Math.min(4, n)));
                msg = T.t("Crispness") + ": " + T.t(SHARP[sharp()]);
                break;
            case "enh_denoise":
                Store.putBool("enh_denoise", n == 1);
                msg = T.t("Noise reduction (SD videos)") + ": " + T.t(n == 1 ? "On" : "Off");
                break;
            case "tv_res":
                Store.putInt("tv_res", n == 720 || n == 1080 || n == 2160 ? n : DeviceProfile.AUTO);
                msg = T.t("TV profile") + ": " + DeviceProfile.label(c);
                break;
            case "tv_ram":
                Store.putInt("tv_ram", n == 1 || n == 2 || n == 4 ? n : DeviceProfile.AUTO);
                msg = T.t("TV profile") + ": " + DeviceProfile.label(c);
                break;
            default:
                return T.t("Unknown setting");
        }
        final PlayerActivity pl = Remote.player;
        if (pl != null) pl.runOnUiThread(pl::enhanceChanged);
        return msg;
    }
}
