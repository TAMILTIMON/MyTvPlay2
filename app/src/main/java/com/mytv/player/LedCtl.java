package com.mytv.player;

import android.content.Context;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * 💡 What the LED strip screen reads and changes — so the very same screen works on the TV (here,
 * directly) and on the phone remote (over Wi-Fi / from anywhere, through the TV's /state and /cmd).
 */
abstract class LedCtl {
    abstract boolean remote();

    // ------------------------------------------------------------------ reading
    abstract String mode();

    abstract String address();

    abstract String name();

    abstract boolean connected();

    abstract int brightness();

    abstract int smoothness();

    abstract boolean scenesOn();

    abstract boolean sceneOn(String key, boolean def);

    /** Scene modes: the chosen one (0 … 63) and its speed (25 … 300 %). */
    abstract int sceneId();

    abstract int sceneSpeed();

    /** 🧠 AI scene engine: on / off, and what it sees right now. */
    abstract boolean aiOn();

    abstract String aiStatus();

    /** 0 AI mode · 1 AI with Cam · 2 AI only (LedSync.AI_…). */
    abstract int aiMode();

    boolean aiOnly() {
        return aiOn() && aiMode() == LedSync.AI_ONLY;
    }

    /** A second mood / genre (LedMood.NONE2 = none). */
    abstract int moodPick2();

    /** Find the genre from the movie's name (internet). */
    abstract boolean genreNet();

    /** The genre the AI expects ("Sci-fi + Thriller (found…)"). */
    abstract String genreLabel();

    /** Phones may do the TV's AI work. */
    abstract boolean aiPhones();

    /** Camera zoom 100…400 % and the TV's 4 corners ("" = not drawn). */
    abstract int camZoom();

    abstract String camQuad();

    /** The whole (zoomed) camera picture for the corner editor, or null. Asks for it while called. */
    abstract android.graphics.Bitmap camView();

    abstract boolean motionOn();

    /** Screen follow steps aside for protected videos (YouTube…). */
    abstract boolean yieldOn();

    /** …and has paused for one right now. */
    abstract boolean screenPaused();

    abstract int moodPick();

    abstract String moodLabel();

    abstract int moodStrength();

    abstract int soundColor();

    abstract int fxRight();

    abstract int fxLeft();

    abstract int fxMs();

    abstract int fxTry();

    abstract String status();

    abstract int shown();

    abstract int runningDir();

    abstract boolean screenActive();

    abstract boolean screenWanted();

    abstract boolean cameraWanted();

    abstract boolean cameraActive();

    abstract String cameraError();

    abstract String lastMode();

    /** The strip's colour order ("RGB", "GRB" …). */
    abstract String order();

    /** Pure (exact colours, fastest) or cinematic (+ effects, mood, moving light). */
    abstract boolean cinematic();

    /** "auto", "16:9", "1.85", "2.0", "2.39", "4:3" or "custom". */
    abstract String areaMode();

    abstract String areaCustom();

    /** The last picture the lights used (small), or null. */
    abstract android.graphics.Bitmap seen();

    /** The part counted as the movie {l, t, r, b} in %, or null. */
    abstract float[] seenAreaPct();

    String modeLabel() {
        String m = mode();
        return LedSync.OFF.equals(m) ? T.t("Off") : LedSync.MOVIE.equals(m) ? T.t("Movie colours") : LedSync.SOUND.equals(m) ? T.t("Sound")
                : LedSync.COLOR.equals(m) ? T.t("Solid colour") : T.t("Movie + sound");
    }

    // ------------------------------------------------------------------ changing
    /** A setting (Store key → value: Boolean, Integer or String). */
    abstract void set(String key, Object value);

    /** Mode change (the screen already asked any permissions it needed). */
    abstract void mode(String m);

    abstract void power(boolean on);

    abstract void moodPick(int p);

    /** Test colour (r, g, b; brightness applied). r < 0 = switch the strip off. */
    abstract void test(int r, int g, int b);

    /** Plays built-in effect n (effects lab), the sync leaves the strip alone meanwhile. */
    abstract void tryFx(int n);

    /** Plays a marked effect for a moment, then back to colours. */
    abstract void testFx(int fx);

    /** Leaving the effects lab: back to colours. */
    abstract void endFx();

    abstract void camera(boolean on);

    // ================================================================== on the TV itself

    static final class Local extends LedCtl {
        private final Context c;

        Local(Context c) {
            this.c = c.getApplicationContext();
        }

        boolean remote() {
            return false;
        }

        String mode() {
            return LedSync.mode();
        }

        String address() {
            return LedSync.address();
        }

        String name() {
            return Store.getStr("led_name", "LED controller");
        }

        boolean connected() {
            return LedStrip.connected();
        }

        int brightness() {
            return LedSync.brightness();
        }

        int smoothness() {
            return LedSync.smoothness();
        }

        boolean scenesOn() {
            return LedSync.scenesOn();
        }

        boolean sceneOn(String key, boolean def) {
            return LedSync.sceneOn(key, def);
        }

        int sceneId() {
            return LedSync.sceneId();
        }

        int sceneSpeed() {
            return LedSync.sceneSpeed();
        }

        boolean aiOn() {
            return LedAi.enabled();
        }

        String aiStatus() {
            return LedSync.aiStatus();
        }

        int aiMode() {
            return LedSync.aiMode();
        }

        int moodPick2() {
            return LedSync.moodPick2();
        }

        boolean genreNet() {
            return LedGenre.netOn();
        }

        String genreLabel() {
            return LedGenre.label();
        }

        boolean aiPhones() {
            return AiHub.allowed();
        }

        int camZoom() {
            return LedCamera.zoom();
        }

        String camQuad() {
            return Store.getStr("led_cam_quad", "");
        }

        private android.graphics.Bitmap viewBmp;
        private int viewSeqShown = -1;

        android.graphics.Bitmap camView() {
            LedCamera.wantView();
            int[] v = LedCamera.view();
            if (v == null) return null;
            if (LedCamera.viewSeq() != viewSeqShown || viewBmp == null) {
                try {
                    if (viewBmp == null) viewBmp = android.graphics.Bitmap.createBitmap(LedCamera.VIEW_W, LedCamera.VIEW_H, android.graphics.Bitmap.Config.ARGB_8888);
                    viewBmp.setPixels(v, 0, LedCamera.VIEW_W, 0, 0, LedCamera.VIEW_W, LedCamera.VIEW_H);
                    viewSeqShown = LedCamera.viewSeq();
                } catch (Throwable ignored) {
                }
            }
            return viewBmp;
        }

        boolean motionOn() {
            return LedSync.motionOn();
        }

        boolean yieldOn() {
            return LedSync.yieldOn();
        }

        boolean screenPaused() {
            return LedCapture.paused();
        }

        int moodPick() {
            return LedSync.moodPick();
        }

        String moodLabel() {
            return LedSync.moodLabel();
        }

        int moodStrength() {
            return LedSync.moodStrength();
        }

        int soundColor() {
            return LedSync.soundColor();
        }

        int fxRight() {
            return LedSync.fxRight();
        }

        int fxLeft() {
            return LedSync.fxLeft();
        }

        int fxMs() {
            return LedSync.fxMs();
        }

        int fxTry() {
            return Store.getInt("led_fx_try", 1);
        }

        String status() {
            return LedSync.status();
        }

        int shown() {
            return LedSync.shown();
        }

        int runningDir() {
            return LedSync.runningDir();
        }

        boolean screenActive() {
            return LedCapture.active();
        }

        boolean screenWanted() {
            return LedCapture.wanted();
        }

        boolean cameraWanted() {
            return LedCamera.wanted();
        }

        boolean cameraActive() {
            return LedCamera.active();
        }

        String cameraError() {
            return LedCamera.error();
        }

        String lastMode() {
            return Store.getStr("led_last_mode", LedSync.MOVIE);
        }

        boolean cinematic() {
            return LedSync.cinematic();
        }

        String order() {
            return LedStrip.order();
        }

        String areaMode() {
            return LedSync.areaMode();
        }

        String areaCustom() {
            return LedSync.areaCustom();
        }

        android.graphics.Bitmap seen() {
            int[] px = LedSync.seen;
            int w = LedSync.seenW, h = LedSync.seenH;
            if (px == null || w <= 0 || h <= 0) return null;
            try {
                return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888);
            } catch (Throwable t) {
                return null;
            }
        }

        float[] seenAreaPct() {
            return LedSync.seenAreaPct();
        }

        void set(String key, Object v) {
            if (v instanceof Boolean) Store.putBool(key, (Boolean) v);
            else if (v instanceof Integer) Store.putInt(key, (Integer) v);
            else Store.putStr(key, String.valueOf(v));
        }

        void mode(String m) {
            Store.putStr("led_mode", m);
            if (!LedSync.OFF.equals(m) && LedStrip.connected()) {
                LedStrip.write(LedStrip.power(true));             // switched off with ⏻ before: light again
                LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));
            }
            LedSync.settingsChanged(c);
        }

        void power(boolean on) {
            LedSync.remote(c, "ledpower", on ? "1" : "0");
        }

        void moodPick(int p) {
            LedSync.setMoodPick(p);
        }

        void test(int r, int g, int b) {
            if (!LedStrip.connected()) {
                LedStrip.connect(c, LedSync.address());
                return;
            }
            if (r < 0) {
                LedStrip.write(LedStrip.power(false));
                LedSync.showing(0, 0, 0, 0);
                return;
            }
            int l = Math.round(255 * LedSync.brightness() / 100f);
            LedStrip.write(LedStrip.power(true));
            LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));
            LedStrip.sendColor(r, g, b, l);
            LedSync.showing(r, g, b, l);
        }

        void tryFx(int n) {
            Store.putInt("led_fx_try", n);
            if (!LedStrip.connected()) {
                LedStrip.connect(c, LedSync.address());
                return;
            }
            LedSync.hold(30000);                                   // the sync leaves the strip alone meanwhile
            LedStrip.write(LedStrip.power(true));
            LedStrip.write(LedStrip.effect(n));
        }

        void testFx(final int fx) {
            if (fx <= 0) return;
            if (!LedStrip.connected()) {
                LedStrip.connect(c, LedSync.address());
                return;
            }
            LedSync.hold(LedSync.fxMs() + 300);
            LedStrip.write(LedStrip.power(true));
            LedStrip.write(LedStrip.effect(fx));
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));       // back to a plain colour
                LedStrip.sendColor(255, 255, 255, Math.round(255 * LedSync.brightness() / 100f));
            }, LedSync.fxMs());
        }

        void endFx() {
            LedSync.hold(0);
        }

        void camera(boolean on) {
            Store.putBool("led_camera", on);
            if (on) LedCamera.start(c);
            else LedCamera.stop();
            LedSync.settingsChanged(c);
        }
    }

    // ================================================================== from the phone

    static final class Remote extends LedCtl {
        private final String ip;
        private volatile JSONObject L = new JSONObject();
        private final java.util.concurrent.ExecutorService io = java.util.concurrent.Executors.newSingleThreadExecutor();   // reading
        private final java.util.concurrent.ExecutorService out = java.util.concurrent.Executors.newSingleThreadExecutor();  // changes (never wait behind a slow read)
        private volatile boolean small = true;                  // the TV answers /led (newer TVs): much less to fetch
        private volatile long lastSend;
        private volatile Runnable onChange;
        private volatile boolean polling, stopped;
        private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

        Remote(String ip) {
            this.ip = ip;
        }

        /** Keeps the state fresh (every second) while the screen is open; onChange runs on the main thread. */
        void start(Runnable onChange) {
            this.onChange = onChange;
            stopped = false;
            poll.run();
        }

        void stop() {
            stopped = true;
            main.removeCallbacks(poll);
        }

        /** The TV's ZH Play knows the LED strip (new enough). */
        boolean known() {
            return L.has("mode");
        }

        private final Runnable poll = new Runnable() {
            @Override
            public void run() {
                if (stopped) return;
                refresh();
                main.postDelayed(this, 1000);
            }
        };

        void refresh() {
            if (polling) return;
            polling = true;
            io.execute(() -> {
                try {
                    JSONObject l = null;
                    if (small) {
                        try {
                            HashMap<String, String> q = new HashMap<>();
                            q.put("pic", "1");                  // + the little picture the lights see
                            if (System.currentTimeMillis() - camViewAskAt < 3000) q.put("cam", "1");   // + the camera picture (corner editor)
                            l = TvClient.postDirect(ip, "/led", q);
                            if (!l.has("mode")) l = null;
                        } catch (TvClient.AuthNeeded e) {
                            throw e;
                        } catch (Exception e) {
                            l = null;
                        }
                        if (l == null) small = false;           // an older TV: the full state has it
                    }
                    if (l == null) l = TvClient.postDirect(ip, "/state", new HashMap<String, String>()).optJSONObject("led");
                    if (l != null && System.currentTimeMillis() - lastSend < 700) l = null;   // a change is on its way: keep what the screen shows
                    if (l != null) {
                        L = l;
                        Runnable r = onChange;
                        if (r != null) main.post(r);
                    }
                } catch (Exception ignored) {
                } finally {
                    polling = false;
                }
            });
        }

        private void send(String c, String v) {
            final Map<String, String> m = new HashMap<>();
            m.put("c", c);
            m.put("v", v);
            m.put("b", "");
            lastSend = System.currentTimeMillis();
            out.execute(() -> {
                String msg = null;
                for (int i = 0; i < 3 && msg == null; i++) {           // a busy / slow moment: try again
                    try {
                        msg = TvClient.post(ip, "/cmd", m).optString("msg");
                    } catch (TvClient.AuthNeeded e) {
                        msg = T.t("Pair with the TV again");
                    } catch (Exception e) {
                        try {
                            Thread.sleep(300);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }
                final String show = msg == null ? T.t("Couldn't reach the TV — try again") : msg;
                if (!show.isEmpty()) main.post(() -> {
                    android.app.Activity a = App.top();
                    if (a != null) UiKit.makeToast(a, show, android.widget.Toast.LENGTH_SHORT).show();
                });
                lastSend = System.currentTimeMillis();
                main.postDelayed(this::refresh, 300);
            });
        }

        boolean remote() {
            return true;
        }

        String mode() {
            return L.optString("mode", LedSync.OFF);
        }

        String address() {
            return L.optBoolean("has") ? L.optString("addr", "-") : "";
        }

        String name() {
            return L.optString("name", "LED controller");
        }

        boolean connected() {
            return L.optBoolean("connected");
        }

        int brightness() {
            return L.optInt("bright", 70);
        }

        int smoothness() {
            return L.optInt("smooth", 50);
        }

        boolean scenesOn() {
            return L.optBoolean("scenes", true);
        }

        boolean sceneOn(String key, boolean def) {
            JSONObject s = L.optJSONObject("sc");
            return s == null ? def : s.optBoolean(key, def);
        }

        int sceneId() {
            return L.optInt("scene", 0);
        }

        int sceneSpeed() {
            return L.optInt("sceneSpeed", 100);
        }

        boolean aiOn() {
            return L.optBoolean("ai", true);
        }

        String aiStatus() {
            return L.optString("aiSees", "");
        }

        int aiMode() {
            return L.optInt("aiMode", 0);
        }

        int moodPick2() {
            return L.optInt("mood2", LedMood.NONE2);
        }

        boolean genreNet() {
            return L.optBoolean("genreNet", true);
        }

        String genreLabel() {
            return L.optString("genre", "");
        }

        boolean aiPhones() {
            return L.optBoolean("aiPhones", true);
        }

        int camZoom() {
            return L.optInt("camZoom", 100);
        }

        String camQuad() {
            return L.optString("camQuad", "");
        }

        volatile long camViewAskAt;
        private String camKey = "";
        private android.graphics.Bitmap camBmp;

        android.graphics.Bitmap camView() {
            camViewAskAt = System.currentTimeMillis();               // the next polls ask the TV for the camera picture
            String b64 = L.optString("campic", "");
            if (b64.isEmpty()) return camBmp;
            if (!b64.equals(camKey)) {
                try {
                    byte[] d = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                    camBmp = android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length);
                    camKey = b64;
                } catch (Throwable ignored) {
                }
            }
            return camBmp;
        }

        boolean motionOn() {
            return L.optBoolean("motion");
        }

        boolean yieldOn() {
            return L.optBoolean("yield", true);
        }

        boolean screenPaused() {
            return L.optBoolean("screenPaused");
        }

        int moodPick() {
            return L.optInt("mood", LedMood.AUTO);
        }

        String moodLabel() {
            return L.optString("moodNow", "");
        }

        int moodStrength() {
            return L.optInt("moodStr", 60);
        }

        int soundColor() {
            return L.optInt("color", 0xFFFF2DAA);
        }

        int fxRight() {
            return L.optInt("fxR", 0);
        }

        int fxLeft() {
            return L.optInt("fxL", 0);
        }

        int fxMs() {
            return L.optInt("fxMs", 1500);
        }

        int fxTry() {
            return L.optInt("fxTry", 1);
        }

        String status() {
            return L.optString("status", "");
        }

        int shown() {
            return L.optBoolean("connected") ? L.optInt("shown", 0) : 0;
        }

        int runningDir() {
            return L.optInt("dir", 0);
        }

        boolean screenActive() {
            return L.optBoolean("screen");
        }

        boolean screenWanted() {
            return L.optBoolean("screenWanted");
        }

        boolean cameraWanted() {
            return L.optBoolean("camera");
        }

        boolean cameraActive() {
            return L.optBoolean("cameraOn");
        }

        String cameraError() {
            return L.optString("cameraErr", "");
        }

        String lastMode() {
            return L.optString("last", LedSync.MOVIE);
        }

        boolean cinematic() {
            return "cinema".equals(L.optString("style", "pure"));
        }

        String order() {
            return L.optString("order", "RGB");
        }

        String areaMode() {
            return L.optString("area", LedSync.AUTO_AREA);
        }

        String areaCustom() {
            return L.optString("areaCustom", "0,12,100,88");
        }

        private String picKey = "";
        private android.graphics.Bitmap pic;

        android.graphics.Bitmap seen() {
            String b64 = L.optString("pic", "");
            if (b64.isEmpty()) return pic;
            if (!b64.equals(picKey)) {
                try {
                    byte[] d = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                    pic = android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length);
                    picKey = b64;
                } catch (Throwable ignored) {
                }
            }
            return pic;
        }

        float[] seenAreaPct() {
            String a = L.optString("seenArea", "");
            if (a.isEmpty()) return null;
            return LedSync.parseArea(a);
        }

        /** Set right away here (the screen shows it at once), then on the TV. */
        private void local(String k, Object v) {
            try {
                L.put(k, v);
            } catch (Exception ignored) {
            }
        }

        void set(String key, Object v) {
            String jk = key.startsWith("led_sc_") ? null : JSON_KEYS.get(key);
            if (jk != null) local(jk, v);
            if (key.startsWith("led_sc_")) {
                try {
                    JSONObject s = L.optJSONObject("sc");
                    if (s == null) L.put("sc", s = new JSONObject());
                    s.put(key.substring(7), v);
                } catch (Exception ignored) {
                }
            }
            String val = v instanceof Boolean ? ((Boolean) v ? "1" : "0") : String.valueOf(v);
            send("ledset", key + "=" + val);
        }

        void mode(String m) {
            local("mode", m);
            send("ledmode", m);
        }

        void power(boolean on) {
            if (!on) local("last", mode());
            local("mode", on ? lastMode() : LedSync.OFF);
            send("ledpower", on ? "1" : "0");
        }

        void moodPick(int p) {
            local("mood", p);
            send("ledmood", String.valueOf(p));
        }

        void test(int r, int g, int b) {
            send("ledtest", r == -2 ? "connect" : r < 0 ? "off" : r + "," + g + "," + b);
        }

        /** Opens the LED strip screen on the TV (for what only the TV can do). */
        void openOnTv() {
            send("ledopen", "");
        }

        void tryFx(int n) {
            local("fxTry", n);
            send("ledtryfx", String.valueOf(n));
        }

        void testFx(int fx) {
            send("ledtestfx", String.valueOf(fx));
        }

        void endFx() {
            send("ledendfx", "");
        }

        void camera(boolean on) {
            local("camera", on);
            send("ledcamera", on ? "1" : "0");
        }

        /** Store key → the name in the TV's LED state (so the phone shows a change before the TV answers). */
        private static final Map<String, String> JSON_KEYS = new HashMap<>();

        static {
            JSON_KEYS.put("led_bright", "bright");
            JSON_KEYS.put("led_scene_id", "scene");
            JSON_KEYS.put("led_ai", "ai");
            JSON_KEYS.put("led_ai_mode", "aiMode");
            JSON_KEYS.put("led_mood_pick2", "mood2");
            JSON_KEYS.put("led_genre_net", "genreNet");
            JSON_KEYS.put("led_ai_phones", "aiPhones");
            JSON_KEYS.put("led_cam_zoom", "camZoom");
            JSON_KEYS.put("led_cam_quad", "camQuad");
            JSON_KEYS.put("led_scene_speed", "sceneSpeed");
            JSON_KEYS.put("led_smooth", "smooth");
            JSON_KEYS.put("led_scenes", "scenes");
            JSON_KEYS.put("led_motion", "motion");
            JSON_KEYS.put("led_mood_str", "moodStr");
            JSON_KEYS.put("led_color", "color");
            JSON_KEYS.put("led_fx_right", "fxR");
            JSON_KEYS.put("led_fx_left", "fxL");
            JSON_KEYS.put("led_fx_ms", "fxMs");
            JSON_KEYS.put("led_fx_try", "fxTry");
            JSON_KEYS.put("led_screen", "screenWanted");
            JSON_KEYS.put("led_yield", "yield");
            JSON_KEYS.put("led_area", "area");
            JSON_KEYS.put("led_style", "style");
            JSON_KEYS.put("led_order", "order");
            JSON_KEYS.put("led_area_custom", "areaCustom");
        }
    }
}
