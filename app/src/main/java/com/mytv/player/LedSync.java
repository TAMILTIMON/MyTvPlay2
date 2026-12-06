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

    static final String OFF = "off", MOVIE = "movie", SOUND = "sound", BOTH = "both", COLOR = "color", SCENE = "scene";

    /** Scene modes (64, LedSceneModes): which one, and how fast it moves (25 … 300 %). */
    static int sceneId() {
        return Math.max(0, Math.min(LedSceneModes.count() - 1, Store.getInt("led_scene_id", 0)));
    }

    static int sceneSpeed() {
        return Math.max(25, Math.min(300, Store.getInt("led_scene_speed", 100)));
    }

    /** The mode in words (Settings, LED strip screen). */
    static String modeLabel() {
        String m = mode();
        return OFF.equals(m) ? T.t("Off") : MOVIE.equals(m) ? T.t("Movie colours") : SOUND.equals(m) ? T.t("Sound")
                : COLOR.equals(m) ? T.t("Solid colour") : SCENE.equals(m) ? T.t("Scene") + ": " + LedSceneModes.name(sceneId())
                : T.t("Movie + sound");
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
        return cinematic() && Store.getBool("led_motion", false) && !aiOnly();
    }

    // ------------------------------------------------------------------ 🧠 AI scene engine: how it works with the rest

    /** 1. AI mode (AI + the effects and rules) · 2. AI with Cam (the camera's picture helps the AI) · 3. AI only. */
    static final int AI_MIX = 0, AI_CAM = 1, AI_ONLY = 2;

    static int aiMode() {
        int m = Store.getInt("led_ai_mode", AI_MIX);
        return m < AI_MIX || m > AI_ONLY ? AI_MIX : m;
    }

    /** AI only: movie effects, mood and moving light are switched off; only the AI picks scene lights. */
    static boolean aiOnly() {
        return LedAi.enabled() && aiMode() == AI_ONLY;
    }

    /** AI with Cam: the camera pointed at the TV gives the AI its picture when ZH Play can't see the video. */
    static boolean aiCamWanted() {
        return aiWanted() && aiMode() == AI_CAM;
    }

    /**
     * Sync style. "pure" (the default): the strip shows exactly the movie's colours, as fast as possible —
     * no mood tint, no movie effects, no moving light (nothing extra to work out, so no delay).
     * "cinema": colours + movie effects + mood + moving light.
     */
    static boolean cinematic() {
        return "cinema".equals(Store.getStr("led_style", "pure"));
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
        return cinematic() && Store.getBool("led_scenes", true) && !aiOnly();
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
        o.rain = sceneOn("rain", true);
        o.forest = sceneOn("forest", true);
        o.fight = sceneOn("fight", true);
        o.look = sceneOn("look", true);
        o.stadium = sceneOn("stadium", true);
        o.fireworks = sceneOn("fireworks", true);
        o.neon = sceneOn("neon", true);
        o.credits = sceneOn("credits", true);
        return o;
    }

    /** The movie's mood tints the glow (action, horror, romantic, happy, sad, mystery, calm). */
    static boolean moodOn() {
        return cinematic() && moodPick() != MOOD_OFF && !aiOnly();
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

    /** A second mood / genre (Sci-fi + Thriller…), or LedMood.NONE2. */
    static int moodPick2() {
        return Store.getInt("led_mood_pick2", LedMood.NONE2);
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

    /** Screen follow steps aside while a protected video (YouTube, Netflix…) plays, so it isn't blacked out. */
    static boolean yieldOn() {
        return Store.getBool("led_yield", true);
    }

    /** ZH Play's own player is on the screen. */
    static boolean playerOnScreen() {
        return playerShown;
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

    /** The LED strip is working (then it feels the movie's mood; else the player's picture mode does). */
    static boolean isRunning() {
        return running;
    }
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
        LedAi.init(c);                                           // measures the TV's memory, listens for "memory low"
        h.post(tick);
    }

    static synchronized void stop() {
        running = false;
        LedAi.close();                                           // frees the AI model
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
    private static volatile boolean playerShown, playerUsable;
    private static volatile long lastPlayerGood;
    private static volatile long lastScreenGood;
    /** Screen follow is getting pictures, but they are (almost) all black: the app on screen hides its video. */
    private static volatile long lastScreenBlack;
    static volatile int[] seen, seenArea;                       // the last picture used + where the movie is (preview)
    static volatile int seenW, seenH;
    private static boolean holding;
    private static int fxDir;
    private static int sentR = -1, sentG, sentB, sentL;

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                step();
                if (!aiWanted()) LedAi.idle(System.currentTimeMillis());   // frees the AI model when it isn't used
            } catch (Throwable ignored) {
            }
            if (h != null) h.postDelayed(this, 66);
        }
    };

    private static void step() {
        long now = System.currentTimeMillis();
        View pv = video.get();
        playerShown = pv != null && pv.isShown() && pv.getWindowVisibility() == View.VISIBLE;
        // some TVs (Mi TV…) draw the video on a hidden layer: ZH Play then reads only black → use the camera / screen
        // ZH Play's own picture is used (like the first version); only if it stays pure black for 4 s while
        // screen follow / the camera can see something, those take over
        playerUsable = playerShown && (now - lastPlayerGood < 4000 || !(LedCapture.active() || LedCamera.active()));
        boolean camera = !playerUsable && LedCamera.active() && movieRgb != null
                && !(LedCapture.active() && now - lastScreenGood < 2000);
        boolean screen = !playerUsable && (LedCapture.active() || camera) && movieRgb != null;   // protected video (black): keep the last colour
        boolean movie = movieOn() && (playerUsable || screen);
        boolean blind = movieOn() && playerShown && !playerUsable && !screen;
        // screen follow sees only black (+ maybe buttons / subtitles) for 5 s and nothing else sees the video:
        // a soft glow instead of a dark strip, and say why
        boolean yielded = LedCapture.active() && LedCapture.paused();
        boolean screenBlind = movieOn() && !playerUsable && !camera && LedCapture.active() && !yielded
                && now - lastScreenBlack < 3000 && now - lastScreenGood > 5000;
        if (screenBlind || (yielded && movieOn() && !playerUsable && !camera)) {
            movie = false;
            blind = true;                                        // a soft glow (the sound still moves it, if that's on)
        }
        if (playerShown && (movieOn() || motionOn()) && now - lastSample > 120) {
            lastSample = now;
            if (boostActive(now)) boostSample(now);             // 🚀 phone boost: the phone's pictures, timed to the TV
            else sampleMovie();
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
        // 🎆 scene modes: ZH Play animates the colour itself (party, fight, sunset… 64 of them)
        if (SCENE.equals(mode())) {
            runDir = 0;
            fxUntil = 0;
            float[] e = LedSceneModes.frame(sceneId(), now, sceneSpeed());
            float k = e[4] > 0 ? 1f : 0.35f;
            for (int i = 0; i < 3; i++) cur[i] += (e[i] - cur[i]) * k;
            curLevel += (e[3] - curLevel) * k;
            int r = Math.round(cur[0]), g = Math.round(cur[1]), b = Math.round(cur[2]);
            int l = Math.round(255 * brightness() / 100f * Math.max(0.02f, Math.min(1f, curLevel)));
            boolean changed = Math.abs(r - sentR) + Math.abs(g - sentG) + Math.abs(b - sentB) > 2 || Math.abs(l - sentL) > 2;
            if ((changed || now - lastSent > 1500) && LedStrip.connected()) {
                LedStrip.sendColor(r, g, b, l);
                showing(r, g, b, l);
                sentR = r;
                sentG = g;
                sentB = b;
                sentL = l;
                lastSent = now;
            }
            status = !LedStrip.connected() ? T.t("Waiting for the LED strip…") : T.t("Scene") + ": " + LedSceneModes.name(sceneId());
            return;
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
        } else if (blind) {                                      // can't see the video: a soft glow, not full white
            int c = soundColor();
            target = new int[]{Color.red(c), Color.green(c), Color.blue(c)};
            level = 0.35f;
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
        LedMood.pick2(moodPick2());
        if (moodOn() && movie) {                                 // the movie's mood under everything
            float[] md = LedMood.tint(target[0], target[1], target[2], level, moodStrength() / 100f, now);
            target = new int[]{Math.round(md[0]), Math.round(md[1]), Math.round(md[2])};
            level = md[3];
        }
        if (scenesOn() || moodOn() || aiOnly()) {
            float raw = soundOn() ? LedSound.raw() : LedSound.peek();
            if (raw >= 0) LedScenes.sound(raw, soundOn() && LedSound.beatNow(), now);
        }
        if (aiOnly()) {                                          // 🧠 AI only: nothing but the AI's scene lights
            float[] e = LedScenes.applyAi(now, target[0], target[1], target[2], level, movie);
            scene = (int) e[5];
            if (scene != LedScenes.NONE) {
                target = new int[]{(int) e[0], (int) e[1], (int) e[2]};
                level = e[3];
                instant = e[4] > 0;
            }
        } else if (scenesOn()) {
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
                : yielded ? T.t("Screen follow paused so the protected video (YouTube, Netflix…) can show — it comes back when the video stops. Camera / AI with Cam can follow it meanwhile")
                : screenBlind ? T.t("Screen follow sees only black — the app on screen (YouTube, Netflix…) draws its video where screen capture can't see it on this TV. Turn on Camera or AI with Cam so the lights see the picture")
                : blind ? T.t("This TV hides ZH Play's video picture from apps — turn on Camera (or Screen follow) so the lights see it")
                : movie ? (camera ? T.t("Following the camera") : screen ? T.t("Following the screen") : T.t("Following the movie"))
                        + (soundOn() ? " + " + T.t("sound") : "") + (motionOn() ? " + " + T.t("moving light") : "")
                : soundOn() ? (LedSound.hearing() ? T.t("Following the sound") : T.t("This TV doesn't share its sound"))
                : COLOR.equals(mode()) ? T.t("Solid colour")
                : LedCapture.wanted() && !LedCapture.active() ? T.t("Screen follow is waiting for permission — open LED strip and allow it again")
                : T.t("On — start a video in ZH Play to follow its colours");
        if (scene != LedScenes.NONE && LedStrip.connected()) {
            String lk = aiOnly() || sceneOn("look", true) ? LedScenes.lookName(scene) : "";
            status = LedScenes.name(scene) + (lk.isEmpty() ? "" : " → " + T.t("scene") + " " + T.t(lk)) + "  ·  " + status;
        }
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
                boolean ai = aiWanted() && LedAi.due(System.currentTimeMillis());   // 🧠 a bigger copy for the AI engine now and then
                // one small picture, reused for every copy (no new memory 8 times a second)
                if (small == null || small.isRecycled()) small = Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888);
                if (out instanceof TextureView) {
                    ((TextureView) out).getBitmap(small);
                    take(small);
                    if (ai) {
                        Bitmap big = LedAi.buffer(AI_W, AI_H);
                        ((TextureView) out).getBitmap(big);
                        LedAi.look(big);
                    }
                } else if (out instanceof SurfaceView && Build.VERSION.SDK_INT >= 24) {
                    if (!copying) {
                        copying = true;
                        final Bitmap b = small;
                        android.view.PixelCopy.request((SurfaceView) out, b, res -> {
                            copying = false;
                            if (res == android.view.PixelCopy.SUCCESS) take(b);
                        }, h != null ? h : mainH);
                    }
                    if (ai) {
                        final Bitmap big = LedAi.buffer(AI_W, AI_H);
                        android.view.PixelCopy.request((SurfaceView) out, big, res -> {
                            if (res == android.view.PixelCopy.SUCCESS && hasPictureBig(big)) LedAi.look(big);
                        }, h != null ? h : mainH);
                    }
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private static Bitmap small;                                 // the reused 48×27 copy
    private static volatile boolean copying;
    private static int[] bigPx;

    // ------------------------------------------------------------------ 🚀 phone boost: pictures from the phone

    private static final java.util.TreeMap<Long, int[]> BOOST = new java.util.TreeMap<>();   // media ms → 48×27 picture
    private static volatile String boostSid = "";
    private static volatile int boostW = 48, boostH = 27;
    private static volatile long boostLastIn, boostT0 = -1, playerMs = -1, playerMsAt;
    private static volatile boolean playerBoost;

    /** /boostframes from the phone: [{t: ms, px: RGB bytes (base64)}], plus now and then a bigger picture for the AI. */
    static void boostFrames(String sid, int w, int h, String frames, String aiT, String aiJpeg) {
        try {
            if (sid == null) return;
            synchronized (BOOST) {
                if (!sid.equals(boostSid)) {                            // a new session (seek): start over
                    BOOST.clear();
                    boostSid = sid;
                    boostT0 = -1;
                }
                org.json.JSONArray a = new org.json.JSONArray(frames == null ? "[]" : frames);
                for (int i = 0; i < a.length(); i++) {
                    org.json.JSONObject f = a.getJSONObject(i);
                    byte[] rgb = android.util.Base64.decode(f.optString("px"), android.util.Base64.DEFAULT);
                    int n = w * h;
                    if (rgb.length < n * 3) continue;
                    int[] px = new int[n];
                    for (int k = 0; k < n; k++)
                        px[k] = 0xFF000000 | ((rgb[k * 3] & 255) << 16) | ((rgb[k * 3 + 1] & 255) << 8) | (rgb[k * 3 + 2] & 255);
                    BOOST.put(f.optLong("t"), px);
                }
                long pos = boostPos();
                while (!BOOST.isEmpty() && (BOOST.size() > 420 || pos >= 0 && BOOST.firstKey() < pos - 5000)) BOOST.pollFirstEntry();
                boostW = w;
                boostH = h;
            }
            boostLastIn = System.currentTimeMillis();
            if (aiJpeg != null && !aiJpeg.isEmpty() && aiWanted() && LedAi.due(System.currentTimeMillis())) {   // the AI gets a bigger picture
                byte[] j = android.util.Base64.decode(aiJpeg, android.util.Base64.DEFAULT);
                Bitmap b = android.graphics.BitmapFactory.decodeByteArray(j, 0, j.length);
                if (b != null) {
                    Bitmap buf = LedAi.buffer(b.getWidth(), b.getHeight());
                    new android.graphics.Canvas(buf).drawBitmap(b, 0, 0, null);
                    b.recycle();
                    LedAi.look(buf);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** The player: where it is (ms) and whether it plays a phone boost stream. Called every tick. */
    static void playerTime(long ms, boolean boost) {
        playerMs = ms;
        playerMsAt = System.currentTimeMillis();
        playerBoost = boost;
        if (!boost) boostT0 = -1;
    }

    /** The boost stream's first picture is on screen: the player's clock at that moment = picture time 0. */
    static void boostStart(long playerMsNow) {
        boostT0 = playerMsNow;
    }

    /** Where the TV is in the phone's pictures (ms), or -1. */
    static long boostPos() {
        if (!playerBoost || playerMs < 0) return -1;
        long t0 = boostT0 < 0 ? 0 : boostT0;
        long drift = Math.min(1000, System.currentTimeMillis() - playerMsAt);   // since the last tick
        return Math.max(0, playerMs - t0 + drift) + Store.getInt("led_boost_delay", 0);
    }

    static boolean boostActive(long now) {
        return playerBoost && now - boostLastIn < 4000;
    }

    private static void boostSample(long now) {
        long pos = boostPos();
        if (pos < 0) return;
        int[] px;
        synchronized (BOOST) {
            java.util.Map.Entry<Long, int[]> e = BOOST.floorEntry(pos);
            if (e == null) e = BOOST.ceilingEntry(pos);
            px = e == null ? null : e.getValue();
        }
        if (px == null) return;
        if (hasPicture(px)) lastPlayerGood = now;
        use(px.clone(), boostW, boostH, now, true);
    }

    /** The AI engine's picture size (the model works on ~224 px; 16:9 keeps the whole frame). */
    static final int AI_W = 224, AI_H = 126;

    /** The AI scene engine runs only while movie effects are on (Cinematic) and the switch is on. */
    static boolean aiWanted() {
        return running && LedAi.enabled() && (scenesOn() || aiOnly()) && movieOn();
    }

    /** For the screen: what the AI engine sees and how fast it is. */
    static String aiStatus() {
        if (!LedAi.enabled()) return T.t("Off — the colour rules guess the scenes");
        long nowA = System.currentTimeMillis();
        String phones = AiHub.label(nowA);
        if (LedAi.broken() && phones.isEmpty()) return T.t("Couldn't start on this device — the colour rules are used");
        if (!aiOnly() && (!scenesOn() || !cinematic())) return T.t("Waiting — needs Movie effects (Cinematic) on");
        if (aiMode() == AI_CAM && !LedCamera.active() && !LedCapture.active() && !playerShown)
            return T.t("AI with Cam: waiting for the camera (switch Camera on)");
        if (!running || OFF.equals(mode())) return T.t("Waiting — switch the lights on");
        long now = System.currentTimeMillis();
        if (LedAi.paused(now)) return T.t("Resting a minute — the TV is short of memory (the movie comes first)");
        if (!LedAi.fresh(now)) return T.t("Ready — start a movie (or Screen follow)");
        int sc = LedAi.scene(now);
        String what = sc != LedScenes.NONE ? LedScenes.name(sc) : LedAi.indoor(now) ? T.t("people / room — no scene light") : T.t("nothing special");
        return (phones.isEmpty() ? T.t("AI on this TV") : "📱 " + T.t("AI on") + " " + phones) + "\n"
                + T.t("Sees") + ": " + what + "  ·  " + T.t("every") + " " + String.format(java.util.Locale.US, "%.1f s", LedAi.interval() / 1000f)
                + (LedAi.seen().isEmpty() ? "" : "\n" + LedAi.seen()) + "\n" + T.t("Genre") + ": " + LedGenre.label();
    }

    private static boolean hasPictureBig(Bitmap b) {
        try {
            int n = b.getWidth() * b.getHeight();
            if (bigPx == null || bigPx.length != n) bigPx = new int[n];   // reused
            int[] px = bigPx;
            b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
            return hasPicture(px);
        } catch (Throwable t) {
            return false;
        }
    }

    /** AI with Cam: a big camera frame — used when neither ZH Play's player nor screen follow has a picture. */
    static void aiCamera(int[] px, int w, int h, long now) {
        if (playerUsable || (LedCapture.active() && now - lastScreenGood < 2000) || !hasPicture(px)) return;
        LedAi.look(px, w, h);
    }

    /** A big screen-follow frame for the AI engine (only when ZH Play's own player isn't the picture source). */
    static void aiScreen(int[] px, int w, int h) {
        if (playerUsable || !aiWanted() || !hasPicture(px) || !screenHasVideo(px)) return;   // only buttons on black: nothing to learn
        LedAi.look(px, w, h);
    }

    private static void take(Bitmap b) {
        int w = b.getWidth(), hh = b.getHeight();
        int[] px = new int[w * hh];
        b.getPixels(px, 0, w, 0, 0, w, hh);
        long now = System.currentTimeMillis();
        if (hasPicture(px)) lastPlayerGood = now;               // (a hidden video layer gives only pure black)
        use(px, w, hh, now, true);                              // as in the first version: every frame counts
    }

    /**
     * A screen copy where the video is drawn on a hidden layer is black except the app's buttons,
     * progress bar or subtitles. A real (even dark) scene lights up much more of the picture. Pure Java.
     */
    static boolean screenHasVideo(int[] px) {
        int lit = 0;
        for (int p : px) if (((p >> 16) & 255) > 14 || ((p >> 8) & 255) > 14 || (p & 255) > 14) lit++;
        return lit > px.length * 6 / 100;
    }

    /** Anything visible at all (a copy of a hidden video layer comes back completely black). Pure Java. */
    static boolean hasPicture(int[] px) {
        int lit = 0;
        for (int p : px) if (((p >> 16) & 255) > 10 || ((p >> 8) & 255) > 10 || (p & 255) > 10) lit++;
        return lit > px.length / 200;                           // even a dark scene has a few lit points
    }

    /** Black bars cut off first, then colour, movie effects, mood and movement from the real picture. */
    private static void use(int[] px, int w, int hh, long now, boolean colour) {
        int[] a = AUTO_AREA.equals(areaMode()) ? steadyArea(px, w, hh) : fixedArea(areaMode(), areaCustom(), w, hh);
        seen = px;
        seenW = w;
        seenH = hh;
        seenArea = a;
        int cw = Math.max(1, a[2] - a[0]), ch = Math.max(1, a[3] - a[1]);
        int[] cp = px;
        if (cw != w || ch != hh) {
            cp = new int[cw * ch];
            for (int y = 0; y < ch; y++) System.arraycopy(px, (y + a[1]) * w + a[0], cp, y * cw, cw);
        }
        if (motionOn()) LedMotion.picture(cp, cw, ch, now);
        if (!colour) return;
        if (scenesOn() || moodOn() || aiOnly()) LedScenes.frame(cp, cw, ch, now);
        float[] res = frameColor(cp, cw, ch);
        if (res[3] >= 0) movieRgb = new int[]{(int) res[0], (int) res[1], (int) res[2]};
        movieLevel = res[4];
    }

    /** A frame from the camera looking at the TV — used whenever ZH Play's own player isn't showing. */
    static void cameraFrame(int[] px, int w, int hh, long now) {
        if (LedCapture.active() && now - lastScreenGood < 2000) return;   // screen follow sees the picture: it wins
        outside(px, w, hh, now);
    }

    /** A screen-follow picture that is completely black (LedCapture). */
    static void screenBlack(long now) {
        lastScreenBlack = now;
    }

    static void screenFrame(int[] px, int w, int hh, long now) {
        if (!hasPicture(px) || !screenHasVideo(px)) {          // black (protected / hidden video): the camera may help
            lastScreenBlack = now;
            return;
        }
        lastScreenGood = now;
        outside(px, w, hh, now);
    }

    private static void outside(int[] px, int w, int hh, long now) {
        if (!running || playerUsable) return;                    // ZH Play's own picture is better, when it can read it
        if (!hasPicture(px)) return;                             // only a logo / subtitles on black: keep the last colour
        lastScreen = now;
        use(px, w, hh, now, movieOn());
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
        return frameColor(px, w, h, new int[]{0, 0, w, h});
    }

    /**
     * The colour for the strip from the picture inside area {x0, y0, x1, y1} (black bars left out):
     * colourful pixels and the picture's edges count most, grey / dark ones little.
     */
    static float[] frameColor(int[] px, int w, int h, int[] area) {
        int x0 = area[0], y0 = area[1], x1 = area[2], y1 = area[3];
        int aw = Math.max(1, x1 - x0), ah = Math.max(1, y1 - y0);
        double sr = 0, sg = 0, sb = 0, sw = 0, lumAll = 0;
        float half = Math.min(aw, ah) / 2f;
        float[] hsv = new float[3];
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++) {
                int p = px[y * w + x];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                float lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
                lumAll += lum;
                if (lum < 0.06f) continue;                          // very dark: no colour
                float d = Math.min(Math.min(x - x0, x1 - 1 - x), Math.min(y - y0, y1 - 1 - y)) / Math.max(1f, half);
                float wt = 1f + 2f * (1f - Math.min(1f, d));           // the picture's edges count most (next to the strip)
                sr += r * wt;
                sg += g * wt;
                sb += b * wt;
                sw += wt;
            }
        float level = 0.12f + 0.88f * (float) Math.min(1.0, (lumAll / (aw * ah)) * 2.4);
        if (sw < 1) return new float[]{0, 0, 0, -1, 0.12f};
        int avg = (255 << 24) | ((int) (sr / sw) << 16) | ((int) (sg / sw) << 8) | (int) (sb / sw);
        rgbToHsv(avg, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.35f);                      // richer on LEDs
        hsv[2] = 1f;                                                // brightness is given by "level"
        int[] rgb = hsvToRgb(hsv);
        return new float[]{rgb[0], rgb[1], rgb[2], 1, level};
    }

    /**
     * Where the movie really is: black (or, through a camera, dark-grey) bars at the top / bottom
     * (or left / right) are found and left out. {x0, y0, x1, y1}. At most 35 % per side. Pure Java.
     */
    static int[] pictureArea(int[] px, int w, int h) {
        // a row / column is "bar" when nearly all of it is really black (a logo / subtitles in it are allowed)
        boolean[] dark = new boolean[w * h];
        for (int i = 0; i < w * h; i++) {
            int p = px[i];
            float l = (0.299f * ((p >> 16) & 255) + 0.587f * ((p >> 8) & 255) + 0.114f * (p & 255)) / 255f;
            dark[i] = l < 0.07f;
        }
        int top = edge(dark, w, h, 0, 1, true), bot = edge(dark, w, h, h - 1, -1, true);
        int left = edge(dark, w, h, 0, 1, false), right = edge(dark, w, h, w - 1, -1, false);
        // real movie bars are the same on both sides (subtitles may make one look smaller: take the smaller)
        int tb = Math.abs(top - bot) <= Math.max(2, h / 12) || Math.min(top, bot) >= 2 ? Math.min(top, bot) : 0;
        int lr = Math.abs(left - right) <= Math.max(2, w / 16) || Math.min(left, right) >= 2 ? Math.min(left, right) : 0;
        if (tb < 2) tb = 0;                                      // one dark line is not a bar
        if (lr < 2) lr = 0;
        // the whole picture dark (night scene / fade): no bars can be told from it
        if (tb * 2 >= h * 0.6f) tb = 0;
        if (lr * 2 >= w * 0.6f) lr = 0;
        return new int[]{lr, tb, w - lr, h - tb};
    }

    // ------------------------------------------------------------------ picture area chosen by the viewer

    static final String AUTO_AREA = "auto", CUSTOM_AREA = "custom";

    /** "auto" (find the black bars), a movie shape ("1.85", "2.39", "4:3", "16:9") or "custom" (drawn). */
    static String areaMode() {
        return Store.getStr("led_area", AUTO_AREA);
    }

    /** The drawn area: "left,top,right,bottom" in % of the screen. */
    static String areaCustom() {
        return Store.getStr("led_area_custom", "0,12,100,88");
    }

    /** The movie's part of a w×h picture for a chosen shape or the drawn area. Pure Java. */
    static int[] fixedArea(String mode, String custom, int w, int h) {
        if (CUSTOM_AREA.equals(mode)) {
            float[] c = parseArea(custom);
            int l = Math.round(c[0] * w / 100f), t = Math.round(c[1] * h / 100f);
            int r = Math.round(c[2] * w / 100f), b = Math.round(c[3] * h / 100f);
            if (r - l < 2 || b - t < 2) return new int[]{0, 0, w, h};
            return new int[]{Math.max(0, l), Math.max(0, t), Math.min(w, r), Math.min(h, b)};
        }
        float ratio;
        switch (mode) {
            case "4:3":
                ratio = 4f / 3f;
                break;
            case "1.85":
                ratio = 1.85f;
                break;
            case "2.0":
                ratio = 2.0f;
                break;
            case "2.39":
                ratio = 2.39f;
                break;
            default:
                return new int[]{0, 0, w, h};                    // 16:9 = the whole screen
        }
        float screen = w / (float) h;
        if (ratio > screen) {                                    // wider movie: bars at the top and bottom
            int ch = Math.round(w / ratio), bar = (h - ch) / 2;
            return new int[]{0, bar, w, h - bar};
        }
        int cw = Math.round(h * ratio), bar = (w - cw) / 2;      // narrower: bars at the sides
        return new int[]{bar, 0, w - bar, h};
    }

    /** "l,t,r,b" (%) → numbers, sensible if broken. Pure Java. */
    static float[] parseArea(String s) {
        float[] o = {0, 12, 100, 88};
        try {
            String[] p = s.split(",");
            for (int i = 0; i < 4; i++) o[i] = Math.max(0, Math.min(100, Float.parseFloat(p[i].trim())));
        } catch (Exception ignored) {
        }
        if (o[2] < o[0] + 5) o[2] = Math.min(100, o[0] + 5);
        if (o[3] < o[1] + 5) o[3] = Math.min(100, o[1] + 5);
        return o;
    }

    /** The last picture the lights used as a small JPEG in Base64 (for the phone's preview), or "". */
    static String seenJpeg() {
        int[] px = seen;
        int w = seenW, h = seenH;
        if (px == null || w <= 0 || h <= 0) return "";
        try {
            Bitmap b = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 80, o);
            return android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    /** The part counted as the movie, in % of the picture: {l, t, r, b} (null if nothing seen yet). */
    static float[] seenAreaPct() {
        int[] a = seenArea;
        int w = seenW, h = seenH;
        if (a == null || w <= 0 || h <= 0) return null;
        return new float[]{a[0] * 100f / w, a[1] * 100f / h, a[2] * 100f / w, a[3] * 100f / h};
    }

    /** How many rows (or columns) from this edge are bar. */
    private static int edge(boolean[] d, int w, int h, int start, int step, boolean rows) {
        int n = rows ? h : w, max = Math.round(n * 0.3f), bar = 0, gap = 0;
        for (int i = 0; i < max; i++) {
            int at = start + i * step;
            boolean dk = rows ? rowDark(d, w, at) : colDark(d, w, h, at);
            if (dk) {
                bar = i + 1;
                gap = 0;
            } else if (bar > 0 && ++gap <= 2) {
                // subtitles inside the bar: look one or two lines further
            } else break;
        }
        return bar;
    }

    private static boolean rowDark(boolean[] d, int w, int y) {
        int n = 0;
        for (int x = 0; x < w; x++) if (d[y * w + x]) n++;
        return n >= w * 0.94f;
    }

    private static boolean colDark(boolean[] d, int w, int h, int x) {
        int n = 0;
        for (int y = 0; y < h; y++) if (d[y * w + x]) n++;
        return n >= h * 0.94f;
    }

    private static int[] area;                                   // the picture area, kept steady between frames
    private static int areaW, areaH;

    /** pictureArea, smoothed: bars don't come and go with every dark frame. */
    private static synchronized int[] steadyArea(int[] px, int w, int h) {
        int[] a = pictureArea(px, w, h);
        if (area == null || areaW != w || areaH != h) {
            area = new int[]{0, 0, w, h};                        // start with the whole picture
            areaW = w;
            areaH = h;
            cand = null;
            candN = 0;
        }
        if (java.util.Arrays.equals(a, area)) {
            candN = 0;
            return area.clone();
        }
        // a dark frame shows no bars: keep what we had
        boolean none = a[0] == 0 && a[1] == 0 && a[2] == w && a[3] == h;
        if (none && !hasPicture(px)) return area.clone();
        if (cand != null && near(cand, a)) candN++;
        else {
            cand = a;
            candN = 1;
        }
        if (candN >= 8) {                                        // the same for ~1 s: the movie really changed shape
            area = a.clone();
            candN = 0;
        }
        return area.clone();
    }

    private static int[] cand;
    private static int candN;

    private static boolean near(int[] a, int[] b) {
        for (int i = 0; i < 4; i++) if (Math.abs(a[i] - b[i]) > 1) return false;
        return true;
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

    // ================================================================== control from the phone remote

    /** Everything the phone's LED strip panel shows (in the TV's /state). */
    static org.json.JSONObject stateJson() {
        return stateJson(false);
    }

    static org.json.JSONObject stateJson(boolean pic) {
        return stateJson(pic, false);
    }

    static org.json.JSONObject stateJson(boolean pic, boolean camView) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("area", areaMode());
            o.put("style", cinematic() ? "cinema" : "pure");
            o.put("order", LedStrip.order());
            o.put("areaCustom", areaCustom());
            float[] sa = seenAreaPct();
            if (sa != null) o.put("seenArea", sa[0] + "," + sa[1] + "," + sa[2] + "," + sa[3]);
            if (pic) o.put("pic", seenJpeg());
            o.put("has", !address().isEmpty());
            o.put("name", Store.getStr("led_name", "LED controller"));
            o.put("connected", LedStrip.connected());
            o.put("mode", mode());
            o.put("last", Store.getStr("led_last_mode", MOVIE));
            o.put("bright", brightness());
            o.put("smooth", smoothness());
            o.put("scene", sceneId());
            o.put("ai", LedAi.enabled());
            o.put("aiMode", aiMode());
            o.put("mood2", moodPick2());
            o.put("genreNet", LedGenre.netOn());
            o.put("genre", LedGenre.label());
            o.put("aiPhones", AiHub.allowed());
            o.put("camZoom", LedCamera.zoom());
            o.put("camQuad", Store.getStr("led_cam_quad", ""));
            if (camView) {                                       // the phone's corner editor is open
                LedCamera.wantView();
                o.put("campic", LedCamera.viewJpeg());
            }
            o.put("aiSees", aiStatus());
            o.put("sceneSpeed", sceneSpeed());
            o.put("mood", moodPick());
            o.put("moodNow", moodLabel());
            o.put("moodStr", moodStrength());
            o.put("scenes", scenesOn());
            o.put("motion", motionOn());
            o.put("yield", yieldOn());
            o.put("screenPaused", LedCapture.paused());
            o.put("fx", fxRight() > 0 || fxLeft() > 0);
            o.put("camera", LedCamera.wanted());
            o.put("cameraOn", LedCamera.active());
            o.put("screen", LedCapture.active());
            o.put("color", soundColor());
            o.put("status", OFF.equals(mode()) ? T.t("Off") : status());
            o.put("addr", address());
            o.put("fxR", fxRight());
            o.put("fxL", fxLeft());
            o.put("fxMs", fxMs());
            o.put("fxTry", Store.getInt("led_fx_try", 1));
            o.put("shown", shown());
            o.put("dir", runningDir());
            o.put("screenWanted", LedCapture.wanted());
            o.put("cameraErr", LedCamera.error());
            org.json.JSONObject sc = new org.json.JSONObject();
            String[][] keys = {{"lightning", "1"}, {"fire", "1"}, {"police", "1"}, {"heart", "1"}, {"breath", "0"}, {"strobe", "0"},
                    {"horror", "1"}, {"gunfire", "0"}, {"underwater", "1"}, {"sunset", "1"}, {"night", "1"}, {"snow", "1"},
                    {"space", "1"}, {"rain", "1"}, {"neon", "1"}, {"credits", "1"},
                    {"forest", "1"}, {"fight", "1"}, {"look", "1"}, {"stadium", "1"}, {"fireworks", "1"}};
            for (String[] k : keys) sc.put(k[0], sceneOn(k[0], "1".equals(k[1])));
            o.put("sc", sc);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** A change sent from the phone remote ("ledmode", "movie" …). Returns the message for the phone. */
    static String remote(final Context c, String cmd, String v) {
        final Context app = c.getApplicationContext();
        if (!"ledopen".equals(cmd) && address().isEmpty()) return T.t("Set up the LED strip on the TV first (LED strip → find controller)");
        int n;
        try {
            n = Integer.parseInt(v);
        } catch (Exception e) {
            n = 0;
        }
        final int num = n;
        switch (cmd) {
            case "ledpower":
                if ("1".equals(v)) {
                    String m = Store.getStr("led_last_mode", MOVIE);
                    Store.putStr("led_mode", OFF.equals(m) ? MOVIE : m);
                    main(() -> {
                        if (LedStrip.connected()) LedStrip.write(LedStrip.power(true));
                        settingsChanged(app);
                    });
                    return T.t("LED strip on");
                }
                if (!OFF.equals(mode())) Store.putStr("led_last_mode", mode());
                main(() -> {
                    if (LedStrip.connected()) LedStrip.write(LedStrip.power(false));
                });
                if (mainH == null) mainH = new Handler(Looper.getMainLooper());
                mainH.postDelayed(() -> {
                    Store.putStr("led_mode", OFF);
                    settingsChanged(app);
                }, 300);
                return T.t("LED strip off");
            case "ledmode":
                if (!(MOVIE.equals(v) || SOUND.equals(v) || BOTH.equals(v) || COLOR.equals(v) || SCENE.equals(v) || OFF.equals(v))) return T.t("Unknown mode");
                Store.putStr("led_mode", v);
                main(() -> {
                    if (!OFF.equals(v) && LedStrip.connected()) {
                        LedStrip.write(LedStrip.power(true));
                        LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));
                    }
                    settingsChanged(app);
                });
                return T.t("LED mode") + ": " + modeLabel();
            case "ledbright":
                Store.putInt("led_bright", Math.max(5, Math.min(100, num)));
                return T.t("Brightness") + " " + brightness() + "%";
            case "ledsmooth":
                Store.putInt("led_smooth", Math.max(0, Math.min(100, num)));
                return T.t("Smoothness") + " " + smoothness() + "%";
            case "ledmood":
                setMoodPick(Math.max(MOOD_OFF, Math.min(LedMood.SCIFI, num)));
                return T.t("Movie mood") + ": " + (moodPick() == MOOD_OFF ? T.t("Off") : moodPick() == LedMood.AUTO ? T.t("Auto") : LedMood.name(moodPick()));
            case "ledmoodstr":
                Store.putInt("led_mood_str", Math.max(0, Math.min(100, num)));
                return T.t("Mood strength") + " " + moodStrength() + "%";
            case "ledscenes":
                Store.putBool("led_scenes", "1".equals(v));
                return T.t("Movie effects") + ": " + T.t(scenesOn() ? "On" : "Off");
            case "ledmotion":
                if ("1".equals(v) && fxRight() <= 0 && fxLeft() <= 0)
                    return T.t("First choose the running effects on the TV: LED strip → Effects lab");
                Store.putBool("led_motion", "1".equals(v));
                return T.t("Moving light") + ": " + T.t(motionOn() ? "On" : "Off");
            case "ledcamera":
                if ("1".equals(v) && !LedCamera.cameraAllowed(app))
                    return T.t("Allow the camera on the TV first: LED strip → Camera");
                Store.putBool("led_camera", "1".equals(v));
                main(() -> settingsChanged(app));
                return T.t("Camera") + ": " + T.t(LedCamera.wanted() ? "On" : "Off");
            case "ledcolor":
                Store.putInt("led_color", num | 0xFF000000);
                return T.t("Colour set");
            case "ledset": {                                   // any LED setting: key=value
                int eq = v == null ? -1 : v.indexOf('=');
                if (eq <= 0) return T.t("Unknown LED setting");
                String k = v.substring(0, eq), val = v.substring(eq + 1);
                if (!k.startsWith("led_") || k.equals("led_addr") || k.equals("led_name")) return T.t("Unknown LED setting");
                if (k.equals("led_area") || k.equals("led_area_custom") || k.equals("led_style") || k.equals("led_order")
                        || k.equals("led_cam_quad")) {     // text settings
                    Store.putStr(k, val);
                    return "";
                }
                boolean isBool = k.startsWith("led_sc_") || k.equals("led_scenes") || k.equals("led_motion") || k.equals("led_ai")
                        || k.equals("led_genre_net") || k.equals("led_ai_phones")
                        || k.equals("led_screen") || k.equals("led_camera") || k.equals("led_yield");
                if (isBool) {
                    Store.putBool(k, "1".equals(val));
                    if (k.equals("led_screen") && !"1".equals(val)) main(LedCapture::stop);
                } else {
                    try {
                        Store.putInt(k, Integer.parseInt(val));
                    } catch (NumberFormatException e) {
                        Store.putStr(k, val);
                    }
                    if (k.equals("led_cam_zoom")) main(() -> LedCamera.zoomChanged(app));   // a bigger camera picture if needed
                }
                return "";
            }
            case "ledtest":
            case "ledtryfx":
            case "ledtestfx":
            case "ledendfx":
                main(() -> {
                    LedCtl.Local l = new LedCtl.Local(app);
                    if ("ledtest".equals(cmd)) {
                        if ("connect".equals(v)) LedStrip.connect(app, address());
                        else if ("off".equals(v)) l.test(-1, 0, 0);
                        else {
                            String[] p = v.split(",");
                            try {
                                l.test(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                            } catch (Exception ignored) {
                            }
                        }
                    } else if ("ledtryfx".equals(cmd)) l.tryFx(num);
                    else if ("ledtestfx".equals(cmd)) l.testFx(num);
                    else l.endFx();
                });
                return "";
            case "ledopen":
                main(() -> {
                    try {
                        LedActivity.open(app);
                    } catch (Throwable ignored) {
                    }
                });
                return T.t("LED strip opened on the TV");
            default:
                return T.t("Unknown LED command");
        }
    }

    private static void main(Runnable r) {
        if (mainH == null) mainH = new Handler(Looper.getMainLooper());
        mainH.post(r);
    }
}
