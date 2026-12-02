package com.mytv.player;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;

/**
 * 💡 The LED strip follows the TV: 🎬 the movie's colours (ZH Play's player — edges count more, like Ambilight;
 * black bars ignored) and/or 🎵 the sound (pulses with the music, flashes on the beat).
 */
final class LedSync {
    private LedSync() {
    }

    static final String OFF = "off", MOVIE = "movie", SOUND = "sound", BOTH = "both", COLOR = "color";

    /** The mode in words (Settings, LED strip screen). */
    static String modeLabel() {
        String m = mode();
        return OFF.equals(m) ? T.t("Off") : MOVIE.equals(m) ? T.t("Movie colours") : SOUND.equals(m) ? T.t("Sound")
                : COLOR.equals(m) ? T.t("Solid colour") : T.t("Movie + sound");
    }

    private static volatile int shown;

    /** What the strip shows right now (ARGB, alpha = brightness; 0 = dark) — for the preview picture. */
    static int shown() {
        return LedStrip.connected() ? shown : 0;
    }

    /** The test buttons / colour picker set a colour: show it in the preview too. */
    static void showing(int r, int g, int b, int level) {
        shown = (Math.max(0, Math.min(255, level)) << 24) | (r << 16) | (g << 8) | b;
    }

    static String mode() {
        return Store.getStr("led_mode", OFF);
    }

    static String address() {
        return Store.getStr("led_addr", "");
    }

    static int brightness() {                 // 5..100 %
        return Store.getInt("led_bright", 80);
    }

    static int smoothness() {                 // 0..100
        return Store.getInt("led_smooth", 50);
    }

    static int soundColor() {
        return Store.getInt("led_color", 0xFF8B5CF6);
    }

    /** ↔ Moving light: play a running effect when the action moves left / right. */
    static boolean motionOn() {
        return Store.getBool("led_motion", false);
    }

    /** The controller's built-in effect that runs to the right / left on the wall (0 = not chosen yet). */
    static int fxRight() {
        return Store.getInt("led_fx_right", 0);
    }

    static int fxLeft() {
        return Store.getInt("led_fx_left", 0);
    }

    /** How long a running effect plays (ms). */
    static int fxMs() {
        return Store.getInt("led_fx_ms", 1500);
    }

    /** 🎬 Movie effects (lightning, fire, police lights, heartbeat, breathing, strobe). */
    static boolean scenesOn() {
        return Store.getBool("led_scenes", true);
    }

    static boolean sceneOn(String key, boolean def) {
        return Store.getBool("led_sc_" + key, def);
    }

    private static LedScenes.On sceneFlags() {
        LedScenes.On o = new LedScenes.On();
        o.lightning = sceneOn("lightning", true);
        o.fire = sceneOn("fire", true);
        o.police = sceneOn("police", true);
        o.heart = sceneOn("heart", true);
        o.breath = sceneOn("breath", false);
        o.strobe = sceneOn("strobe", false);
        o.horror = sceneOn("horror", true);
        o.gunfire = sceneOn("gunfire", false);
        o.underwater = sceneOn("underwater", true);
        o.sunset = sceneOn("sunset", true);
        o.night = sceneOn("night", true);
        o.snow = sceneOn("snow", true);
        o.space = sceneOn("space", true);
        o.rain = sceneOn("rain", false);
        o.neon = sceneOn("neon", true);
        o.credits = sceneOn("credits", true);
        return o;
    }

    /** The movie's mood tints the glow (action, horror, romantic, happy, sad, mystery, calm). */
    static boolean moodOn() {
        return moodPick() != MOOD_OFF;
    }

    static final int MOOD_OFF = -2;

    /** The mood chosen in the LED strip screen: MOOD_OFF, LedMood.AUTO (ZH Play feels it) or a fixed mood for the movie. */
    static int moodPick() {
        int p = Store.getInt("led_mood_pick", -99);
        if (p == -99) p = Store.getBool("led_mood", true) ? LedMood.AUTO : MOOD_OFF;   // from the older on / off switch
        return p;
    }

    static void setMoodPick(int p) {
        Store.putInt("led_mood_pick", p);
        LedMood.pick(Math.max(LedMood.AUTO, p));
    }

    /** How strongly the mood tints the glow, 0..100. */
    static int moodStrength() {
        return Store.getInt("led_mood_str", 60);
    }

    /** The mood felt right now, in words ("" while still watching). */
    static String moodLabel() {
        return moodOn() && LedMood.known() ? LedMood.name(LedMood.mood()) : "";
    }

    private static volatile long holdUntil;
    private static volatile int runDir;

    /** The moving light is running right (+1) / left (-1) now, or 0 — for the preview picture. */
    static int runningDir() {
        return runDir;
    }

    /** The LED strip screen is trying effects: don't send colours for a while. */
    static void hold(long ms) {
        holdUntil = System.currentTimeMillis() + ms;
    }

    static boolean movieOn() {
        return MOVIE.equals(mode()) || BOTH.equals(mode());
    }

    static boolean soundOn() {
        return SOUND.equals(mode()) || BOTH.equals(mode());
    }

    // ================================================================== start / stop

    /** Starts or stops the background service to match the settings. */
    static void apply(Context c) {
        Context app = c.getApplicationContext();
        Intent i = new Intent(app, LedService.class);
        try {
            if (!OFF.equals(mode()) && !address().isEmpty()) {
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
                else app.startService(i);
            } else {
                app.stopService(i);
            }
        } catch (Throwable ignored) {
            // not allowed to start from the background right now: it starts the next time ZH Play is opened
        }
    }

    /** A setting changed: start / stop the service, and hear the sound only when a sound mode is on. */
    static void settingsChanged(Context c) {
        apply(c);
        if (running) {
            if (soundOn()) LedSound.ensureOpen();
            else LedSound.close();
            if (LedCamera.wanted()) LedCamera.start(c.getApplicationContext());
            else LedCamera.stop();
        }
    }

    private static WeakReference<View> video = new WeakReference<>(null);

    /** ZH Play's player: this is where the movie is drawn (null when the player closes). */
    static void setVideo(View v) {
        video = new WeakReference<>(v);
        if (v == null) LedScenes.progress(-1);
    }

    private static HandlerThread thread;
    private static Handler h;
    private static Handler mainH;
    private static volatile boolean running;
    private static volatile String status = "";

    static String status() {
        return status;
    }

    static synchronized void start(Context c) {
        if (running) return;
        running = true;
        if (mainH == null) mainH = new Handler(Looper.getMainLooper());
        LedStrip.connect(c, address());
        thread = new HandlerThread("led-sync");
        thread.start();
        h = new Handler(thread.getLooper());
        if (soundOn()) LedSound.open();
        if (LedCamera.wanted()) LedCamera.start(c);              // optional camera looking at the TV
        h.post(tick);
    }

    static synchronized void stop() {
        running = false;
        if (h != null) h.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        thread = null;
        h = null;
        LedSound.close();
        LedMotion.reset();
        LedScenes.reset();
        LedCamera.stop();
        fxUntil = 0;
        LedStrip.disconnect();
    }

    // ================================================================== the loop (~15 times a second)

    private static final float[] cur = {0, 0, 0};
    private static float curLevel;
    private static volatile int[] movieRgb;                    // latest movie colour
    private static volatile float movieLevel = 1f;             // how bright the scene is
    private static long lastSample, lastSent, fxUntil, lastScreen;
    private static volatile boolean playerShown;
    private static boolean holding;
    private static int fxDir;
    private static int sentR = -1, sentG, sentB, sentL;

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                step();
            } catch (Throwable ignored) {
            }
            if (h != null) h.postDelayed(this, 66);
        }
    };

    private static void step() {
        long now = System.currentTimeMillis();
        View pv = video.get();
        playerShown = pv != null && pv.isShown();
        boolean camera = !playerShown && LedCamera.active() && movieRgb != null;
        boolean screen = !playerShown && (LedCapture.active() || camera) && movieRgb != null;   // protected video (black): keep the last colour
        boolean movie = movieOn() && (playerShown || screen);
        if (playerShown && (movieOn() || motionOn()) && now - lastSample > 120) {
            lastSample = now;
            sampleMovie();
        }
        // the LED strip screen is trying effects: leave the strip alone, then back to colours
        if (now < holdUntil) {
            holding = true;
            status = T.t("Trying effects…");
            runDir = 0;
            return;
        }
        if (holding) {
            holding = false;
            if (LedStrip.connected()) LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));
            sentR = -1;
        }
        // ↔ moving light: the action went left / right → the strip runs that way for a moment
        int dir = motionOn() ? LedMotion.poll(now) : LedMotion.NONE;
        if (dir != LedMotion.NONE && fxUntil == 0 && LedStrip.connected()) {
            int fx = dir == LedMotion.RIGHT ? fxRight() : fxLeft();
            if (fx > 0) {
                LedStrip.write(LedStrip.effect(fx));
                fxUntil = now + fxMs();
                fxDir = dir;
            }
        }
        if (fxUntil != 0) {
            if (now < fxUntil) {
                status = T.t("Moving light") + (fxDir > 0 ? " →" : " ←");
                runDir = fxDir;
                return;
            }
            fxUntil = 0;
            if (LedStrip.connected()) LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));   // back to colours
            sentR = -1;
        }
        runDir = 0;
        int[] target;
        float level;
        if (movie && movieRgb != null) {
            target = movieRgb;
            level = movieLevel;
        } else {
            int c = soundColor();
            target = new int[]{Color.red(c), Color.green(c), Color.blue(c)};
            level = 1f;
        }
        if (soundOn()) level *= LedSound.intensity();           // pulse with the music, flash on the beat
        // 🎬 movie effects: lightning, explosion, strobe, police lights, fire, heartbeat, breathing
        int scene = LedScenes.NONE;
        boolean instant = false;
        LedMood.pick(Math.max(LedMood.AUTO, moodPick()));
        if (moodOn() && movie) {                                 // the movie's mood under everything
            float[] md = LedMood.tint(target[0], target[1], target[2], level, moodStrength() / 100f, now);
            target = new int[]{Math.round(md[0]), Math.round(md[1]), Math.round(md[2])};
            level = md[3];
        }
        if (scenesOn() || moodOn()) {
            float raw = soundOn() ? LedSound.raw() : LedSound.peek();
            if (raw >= 0) LedScenes.sound(raw, soundOn() && LedSound.beatNow(), now);
        }
        if (scenesOn()) {
            float[] e = LedScenes.apply(now, target[0], target[1], target[2], level, movie, soundOn(), sceneFlags());
            scene = (int) e[5];
            if (scene != LedScenes.NONE) {
                target = new int[]{(int) e[0], (int) e[1], (int) e[2]};
                level = e[3];
                instant = e[4] > 0;
            }
        }
        float k = instant ? 1f : 1f - smoothness() / 120f;       // 1 = instant … 0.17 = very smooth
        for (int i = 0; i < 3; i++) cur[i] += (target[i] - cur[i]) * k;
        curLevel += (level - curLevel) * (instant ? 1f : soundOn() ? Math.max(k, 0.6f) : k);
        int r = Math.round(cur[0]), g = Math.round(cur[1]), b = Math.round(cur[2]);
        int l = Math.round(255 * brightness() / 100f * Math.max(0.02f, Math.min(1f, curLevel)));
        boolean changed = Math.abs(r - sentR) + Math.abs(g - sentG) + Math.abs(b - sentB) > 3 || Math.abs(l - sentL) > 3;
        if ((changed || now - lastSent > 1500) && LedStrip.connected()) {
            LedStrip.sendColor(r, g, b, l);
            showing(r, g, b, l);
            sentR = r;
            sentG = g;
            sentB = b;
            sentL = l;
            lastSent = now;
        }
        status = !LedStrip.connected() ? T.t("Waiting for the LED strip…")
                : movie ? (camera ? T.t("Following the camera") : screen ? T.t("Following the screen") : T.t("Following the movie"))
                        + (soundOn() ? " + " + T.t("sound") : "") + (motionOn() ? " + " + T.t("moving light") : "")
                : soundOn() ? (LedSound.hearing() ? T.t("Following the sound") : T.t("This TV doesn't share its sound"))
                : COLOR.equals(mode()) ? T.t("Solid colour")
                : LedCapture.wanted() && !LedCapture.active() ? T.t("Screen follow is waiting for permission — open LED strip and allow it again")
                : T.t("On — start a video in ZH Play to follow its colours");
        if (scene != LedScenes.NONE && LedStrip.connected()) status = LedScenes.name(scene) + "  ·  " + status;
        if (movie && LedStrip.connected() && !moodLabel().isEmpty()) status += "  ·  " + T.t("Mood") + ": " + moodLabel();
    }

    // ================================================================== movie colours

    /** A tiny copy of the current frame (48×27) → movieRgb / movieLevel. */
    private static void sampleMovie() {
        final View v = video.get();
        if (v == null || mainH == null) return;
        mainH.post(() -> {
            try {
                View out = videoSurface(v);
                if (out instanceof TextureView) {
                    Bitmap b = ((TextureView) out).getBitmap(48, 27);
                    if (b != null) take(b);
                } else if (out instanceof SurfaceView && Build.VERSION.SDK_INT >= 24) {
                    final Bitmap b = Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888);
                    android.view.PixelCopy.request((SurfaceView) out, b, res -> {
                        if (res == android.view.PixelCopy.SUCCESS) take(b);
                    }, h != null ? h : mainH);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private static void take(Bitmap b) {
        int w = b.getWidth(), hh = b.getHeight();
        int[] px = new int[w * hh];
        b.getPixels(px, 0, w, 0, 0, w, hh);
        long now = System.currentTimeMillis();
        if (motionOn()) LedMotion.picture(px, w, hh, now);
        if (scenesOn() || moodOn()) LedScenes.frame(px, w, hh, now);
        float[] res = frameColor(px, w, hh);
        if (res[3] >= 0) movieRgb = new int[]{(int) res[0], (int) res[1], (int) res[2]};
        movieLevel = res[4];
    }

    /** 📺 A frame of the whole screen (screen follow) — used whenever ZH Play's own player isn't showing. */
    /** A frame from the camera looking at the TV — used whenever ZH Play's own player isn't showing. */
    static void cameraFrame(int[] px, int w, int hh, long now) {
        outside(px, w, hh, now);
    }

    static void screenFrame(int[] px, int w, int hh, long now) {
        if (LedCamera.active()) return;                         // the camera sees the real screen: it wins
        outside(px, w, hh, now);
    }

    private static void outside(int[] px, int w, int hh, long now) {
        if (!running || playerShown) return;
        lastScreen = now;
        if (motionOn()) LedMotion.picture(px, w, hh, now);
        if (!movieOn()) return;
        if (scenesOn() || moodOn()) LedScenes.frame(px, w, hh, now);
        float[] res = frameColor(px, w, hh);
        if (res[3] >= 0) movieRgb = new int[]{(int) res[0], (int) res[1], (int) res[2]};
        movieLevel = res[4];
    }

    /** The view the video is drawn into (VLC uses a SurfaceView, or a TextureView with the brightness boost). */
    private static View videoSurface(View v) {
        if (v instanceof TextureView || v instanceof SurfaceView) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {          // the first one is the video (subtitles come after)
                View f = videoSurface(g.getChildAt(i));
                if (f != null) return f;
            }
        }
        return null;
    }

    /**
     * Pure Java (testable anywhere). Returns {r, g, b, found, level}:
     * the scene's colour — edges weigh 3×, the centre 1×, near-black pixels (black bars, night) ignored —
     * with a little extra colour; found = -1 when the frame is all dark; level 0.12..1 = how bright the scene is.
     */
    static float[] frameColor(int[] px, int w, int h) {
        double sr = 0, sg = 0, sb = 0, sw = 0, lumAll = 0;
        float half = Math.min(w, h) / 2f;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int p = px[y * w + x];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                float lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
                lumAll += lum;
                if (lum < 0.06f) continue;                          // black bars / very dark: no colour
                float d = Math.min(Math.min(x, w - 1 - x), Math.min(y, h - 1 - y)) / half;
                float wt = 1f + 2f * (1f - Math.min(1f, d));
                sr += r * wt;
                sg += g * wt;
                sb += b * wt;
                sw += wt;
            }
        float level = 0.12f + 0.88f * (float) Math.min(1.0, (lumAll / (w * h)) * 2.4);
        if (sw < 1) return new float[]{0, 0, 0, -1, 0.12f};
        float[] hsv = new float[3];
        int avg = (255 << 24) | ((int) (sr / sw) << 16) | ((int) (sg / sw) << 8) | (int) (sb / sw);
        rgbToHsv(avg, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.35f);                      // richer on LEDs
        hsv[2] = 1f;                                                // brightness is given by "level"
        int[] rgb = hsvToRgb(hsv);
        return new float[]{rgb[0], rgb[1], rgb[2], 1, level};
    }

    // (own HSV maths so frameColor needs nothing from Android)
    static void rgbToHsv(int c, float[] out) {
        float r = ((c >> 16) & 255) / 255f, g = ((c >> 8) & 255) / 255f, b = (c & 255) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), d = max - min;
        float hue;
        if (d == 0) hue = 0;
        else if (max == r) hue = 60 * (((g - b) / d) % 6);
        else if (max == g) hue = 60 * ((b - r) / d + 2);
        else hue = 60 * ((r - g) / d + 4);
        if (hue < 0) hue += 360;
        out[0] = hue;
        out[1] = max == 0 ? 0 : d / max;
        out[2] = max;
    }

    static int[] hsvToRgb(float[] hsv) {
        float c = hsv[2] * hsv[1], x = c * (1 - Math.abs((hsv[0] / 60f) % 2 - 1)), m = hsv[2] - c;
        float r, g, b;
        float hh = hsv[0];
        if (hh < 60) { r = c; g = x; b = 0; } else if (hh < 120) { r = x; g = c; b = 0; } else if (hh < 180) { r = 0; g = c; b = x; }
        else if (hh < 240) { r = 0; g = x; b = c; } else if (hh < 300) { r = x; g = 0; b = c; } else { r = c; g = 0; b = x; }
        return new int[]{Math.round((r + m) * 255), Math.round((g + m) * 255), Math.round((b + m) * 255)};
    }
}
