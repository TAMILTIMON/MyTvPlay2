package com.mytv.player;

import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 🧠 AI scene engine for the LED strip: Google's on-device image recognition (ML Kit image labelling — the model is
 * inside the app, no internet, nothing leaves the TV) looks at the movie now and then and says what is in the
 * picture: rain, sea, snow, forest, fire, fireworks, a stadium, a party, a fight, a car chase, machines / space…
 * or people in a room (then no scene light).
 *
 * Light on memory (old TVs have ~1 GB): one picture buffer, reused; how often it looks depends on the TV's memory;
 * it pauses when Android says memory is low and frees the model when it isn't needed.
 *
 * Steady: a scene light stays at least ~7 s, changes only when several looks in a row agree, ignores the frames
 * right after a cut and face close-ups. The movie's genre (Movie mood tiles, or found from the movie's name)
 * tells it which scenes to expect.
 */
final class LedAi {
    private LedAi() {
    }

    // ------------------------------------------------------------------ switch & state

    static boolean enabled() {
        return Store.getBool("led_ai", true);
    }

    private static ImageLabeler labeler;
    private static boolean broken;                     // the model couldn't load on this device
    private static volatile boolean busy;
    private static volatile long lastStart, lastDone, lastUsed, pausedUntil, lastMemCheck;
    private static volatile int inferMs = 400;         // how long one look takes on this TV (measured)
    private static volatile int scene = LedScenes.NONE;
    private static volatile long sceneSince;
    private static volatile boolean indoor, outdoor;
    private static volatile float sceneConf;
    private static volatile String seen = "";          // top labels, for the screen
    private static final int HIST = 6;
    private static final int[] hist = new int[HIST];
    private static final float[] histConf = new float[HIST];
    private static int histN;
    private static Bitmap buf;                          // the one picture buffer, reused
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "zh-led-ai");
        t.setPriority(Thread.MIN_PRIORITY + 1);        // never slows the video
        return t;
    });

    // ------------------------------------------------------------------ memory: how much this TV can afford

    private static int tierMs = -1;
    private static Context app;

    /** Called once (LedSync.start): measures the TV's memory and listens for "memory low". */
    static synchronized void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        tierMs = DeviceProfile.aiTierMs(app);                       // TV profile: 1 GB every ~2 s · 2 GB ~1 s · 4 GB+ fast
        try {
            app.registerComponentCallbacks(new ComponentCallbacks2() {
                @Override
                public void onTrimMemory(int level) {
                    if (level >= TRIM_MEMORY_RUNNING_LOW && level < TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_MODERATE) memoryLow();
                }

                @Override
                public void onConfigurationChanged(Configuration n) {
                }

                @Override
                public void onLowMemory() {
                    memoryLow();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** Android is short of memory: free the model and rest for a minute (the movie matters more). */
    static void memoryLow() {
        pausedUntil = System.currentTimeMillis() + 60_000;
        close();
    }

    static boolean paused(long now) {
        return now < pausedUntil;
    }

    /** Time between looks: by the TV's memory, never faster than the model allows; calm genres look less often. */
    static int interval() {
        long now = System.currentTimeMillis();
        int phones = AiHub.count(now);
        if (phones > 0) {                                                       // 📱 phones do the work: as fast as they manage
            return Math.round(Math.max(350, Math.min(2500, AiHub.avgMs(now) * 1.2f / phones)) * LedGenre.pace());
        }
        int base = app != null ? DeviceProfile.aiTierMs(app) : tierMs > 0 ? tierMs : 1200;   // follows a changed TV profile
        int ms = Math.max(base, Math.min(3000, inferMs * 2));
        return Math.round(ms * LedGenre.pace());
    }

    /** Should the next frame be given to the engine? (cheap check, before making a bigger copy of the picture) */
    static boolean due(long now) {
        if (AiHub.active(now)) {                                                // 📱 phones: one picture waiting per phone at most
            return enabled() && now >= pausedUntil && now - lastStart >= interval() && now - LedScenes.lastCut() >= 600
                    && AiHub.pending() < AiHub.count(now);
        }
        if (!enabled() || broken || busy || now < pausedUntil || now - lastStart < interval()) return false;
        if (now - LedScenes.lastCut() < 600) return false;                    // just after a cut: wait for the new shot
        if (now - lastMemCheck > 5000 && app != null) {                         // ask Android every few seconds
            lastMemCheck = now;
            try {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                ((ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
                if (mi.lowMemory) {
                    memoryLow();
                    return false;
                }
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    /** The scene the engine sees right now (LedScenes.NONE when nothing special or the engine is off / out of date). */
    static int scene(long now) {
        return fresh(now) ? scene : LedScenes.NONE;
    }

    /** The engine has a recent answer. */
    static boolean fresh(long now) {
        return enabled() && (!broken || AiHub.active(now)) && now >= pausedUntil && now - lastDone < Math.max(4000, interval() * 3L);
    }

    /** A moment's rest (buffering, a seek): no pictures for the AI. */
    static void hold(long ms) {
        pausedUntil = Math.max(pausedUntil, System.currentTimeMillis() + ms);
    }

    static boolean indoor(long now) {
        return fresh(now) && indoor;
    }

    static boolean outdoor(long now) {
        return fresh(now) && outdoor;
    }

    static boolean working() {
        return enabled() && !broken && lastDone > 0;
    }

    static boolean broken() {
        return broken;
    }

    static String seen() {
        return seen;
    }

    static int speedMs() {
        return inferMs;
    }

    static float confidence() {
        return sceneConf;
    }

    /** The engine's picture buffer (AI_W × AI_H), reused for every look. */
    static synchronized Bitmap buffer(int w, int h) {
        if (buf == null || buf.isRecycled() || buf.getWidth() != w || buf.getHeight() != h) {
            if (buf != null && !buf.isRecycled()) buf.recycle();
            buf = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
        return buf;
    }

    /** A picture from the movie (best: the engine's own buffer). Returns at once; the answer comes a little later. */
    static void look(Bitmap b) {
        if (b == null || !due(System.currentTimeMillis())) return;
        long nowP = System.currentTimeMillis();
        if (AiHub.active(nowP)) {                                               // 📱 a phone recognises it — no model on the TV
            lastStart = nowP;
            try {
                AiHub.offer(b);
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            if (labeler == null) {
                labeler = ImageLabeling.getClient(new ImageLabelerOptions.Builder().setConfidenceThreshold(0.35f).build());
            }
        } catch (Throwable t) {
            broken = true;
            CrashLog.record("LED AI engine couldn't start", String.valueOf(t));
            return;
        }
        busy = true;
        final long t0 = System.currentTimeMillis();
        lastStart = t0;
        lastUsed = t0;
        try {
            labeler.process(InputImage.fromBitmap(b, 0))
                    .addOnSuccessListener(EXEC, labels -> {
                        long t1 = System.currentTimeMillis();
                        inferMs = (int) Math.max(50, Math.min(3000, inferMs * 0.7f + (t1 - t0) * 0.3f));
                        try {
                            String[] tx = new String[labels.size()];
                            float[] cf = new float[labels.size()];
                            for (int i = 0; i < tx.length; i++) {
                                tx[i] = labels.get(i).getText();
                                cf[i] = labels.get(i).getConfidence();
                            }
                            decide(tx, cf, t1);
                        } catch (Throwable ignored) {
                        }
                        lastDone = t1;
                        busy = false;
                    })
                    .addOnFailureListener(EXEC, e -> {
                        busy = false;
                        lastStart = System.currentTimeMillis() + 3000;          // wait a little before trying again
                    });
        } catch (Throwable t) {
            busy = false;
            broken = true;
            CrashLog.record("LED AI engine failed", String.valueOf(t));
        }
    }

    /** From pixels (screen follow, camera): copied into the one reused buffer. */
    static void look(int[] px, int w, int h) {
        if (!due(System.currentTimeMillis())) return;
        try {
            Bitmap b = buffer(w, h);
            b.setPixels(px, 0, w, 0, 0, w, h);
            look(b);
        } catch (Throwable ignored) {
        }
    }

    /** Frees the model when it hasn't been used for a while (no movie, effects off). Called by LedSync's loop. */
    static void idle(long now) {
        if (labeler != null && !busy && now - lastUsed > 30_000) close();
    }

    // ------------------------------------------------------------------ what the labels mean

    /**
     * Words in the model's labels → our scenes. Matching ignores case and also finds the word inside a longer
     * label ("Musical instrument" → "musical"). A label the model doesn't have just never matches.
     */
    static final Object[][] GROUPS = {
            {LedScenes.RAIN, new String[]{"rain", "storm", "umbrella", "puddle", "raincoat", "thunderstorm", "drizzle", "monsoon"}},
            {LedScenes.UNDERWATER, new String[]{"underwater", "sea", "ocean", "beach", "surfing", "swimming", "aquarium", "coral", "reef",
                    "wave", "boat", "ship", "sailing", "waterfall", "lake", "river", "diving", "scuba", "dolphin", "shark", "whale"}},
            {LedScenes.SNOW, new String[]{"snow", "skiing", "ski", "sled", "snowboarding", "iceberg", "glacier", "frost", "winter", "polar bear"}},
            {LedScenes.FOREST, new String[]{"forest", "jungle", "tree", "plant", "garden", "grass", "field", "farm", "leaf", "flower",
                    "rainforest", "woodland", "meadow", "vegetation", "park", "bamboo"}},
            {LedScenes.FIRE, new String[]{"bonfire", "fire", "flame", "campfire", "candle", "explosion", "lava", "volcano", "torch"}},
            {LedScenes.FIREWORKS, new String[]{"fireworks", "firework", "sparkler", "diwali"}},
            {LedScenes.STADIUM, new String[]{"stadium", "soccer", "football", "cricket", "sports", "team", "player", "athlete",
                    "basketball", "tennis", "hockey", "baseball", "rugby", "competition"}},
            {LedScenes.FIGHT, new String[]{"wrestling", "boxing", "martial arts", "karate", "kung fu", "combat", "fighting", "sword", "weapon",
                    "gun", "soldier", "army", "military", "battle", "war", "knight", "armour", "armor"}},
            {LedScenes.CHASE, new String[]{"car", "vehicle", "motorcycle", "racing", "race car", "truck", "police car", "sports car",
                    "motorbike", "highway", "helicopter", "speedboat", "jet"}},
            {LedScenes.TECH, new String[]{"robot", "machine", "computer", "spaceship", "spacecraft", "laser", "electronics", "screen",
                    "cyborg", "hologram", "technology", "server", "circuit", "monitor", "aircraft", "drone", "neon"}},
            {LedScenes.NEON, new String[]{"party", "concert", "nightclub", "disco", "dance", "dancing", "stage", "musical", "musician",
                    "festival", "carnival", "club", "dj", "performance"}},
            {LedScenes.SPACE, new String[]{"space", "galaxy", "star", "planet", "astronaut", "rocket", "nebula", "universe", "moon", "satellite"}},
            {LedScenes.SUNSET, new String[]{"sunset", "sunrise", "dusk", "dawn", "afterglow", "desert"}},
            {LedScenes.NIGHT, new String[]{"night", "darkness", "midnight", "skyline", "city lights"}},
    };

    /** Rooms: a scene light would be wrong. */
    private static final String[] ROOM = {"room", "sitting", "interaction", "television", "computer desk", "desk", "couch",
            "sofa", "bed", "kitchen", "restaurant", "office", "bathroom", "classroom", "living room", "shelf", "table", "chair", "curtain",
            "meeting", "car interior", "dashboard"};

    /** A face close-up: says nothing about the scene — the current scene light stays. */
    private static final String[] PERSON = {"face", "smile", "selfie", "portrait", "glasses", "beard", "hair", "eyelash", "lip",
            "skin", "nose", "chin", "forehead", "eyebrow", "moustache", "cool", "fun", "happy", "person"};

    /** Outside but nothing special: the colour rules may still find rain / night / a sunset. */
    private static final String[] OUTDOOR = {"sky", "cloud", "road", "street", "building", "skyscraper", "city", "town", "vehicle", "car",
            "bridge", "mountain", "hill", "landscape", "horizon", "rock", "cliff", "highway", "traffic"};

    private static boolean has(String label, String word) {
        if (label.equals(word)) return true;
        int i = label.indexOf(word);
        if (i < 0) return false;
        boolean startOk = i == 0 || label.charAt(i - 1) == ' ', endOk = i + word.length() == label.length() || label.charAt(i + word.length()) == ' ';
        return startOk && endOk;                                       // whole words only ("star" ≠ "starfish")
    }

    private static final int KEEP = -100;                             // a look that says nothing (face close-up)

    /** 📱 What a helping phone saw (AiHub). */
    static void fromPhones(String[] texts, float[] confs, int ms) {
        long now = System.currentTimeMillis();
        if (ms > 0) inferMs = ms;
        synchronized (LedAi.class) {
            decide(texts, confs, now);
        }
        lastDone = now;
    }

    private static void decide(String[] texts, float[] confs, long now) {
        float[] score = new float[32];
        float room = 0, person = 0, out = 0, any = 0;
        StringBuilder top = new StringBuilder();
        int shown = 0;
        for (int li = 0; li < texts.length; li++) {
            String raw = texts[li] == null ? "" : texts[li];
            String t = raw.toLowerCase(Locale.ROOT).trim();
            float c = confs[li];
            any = Math.max(any, c);
            if (shown < 4 && c >= 0.45f) {
                if (top.length() > 0) top.append(", ");
                top.append(raw).append(' ').append(Math.round(c * 100)).append('%');
                shown++;
            }
            for (Object[] g : GROUPS) {
                for (String w : (String[]) g[1]) {
                    if (has(t, w)) {
                        int s = (Integer) g[0];
                        score[s] = Math.max(score[s], c) + Math.min(score[s], c) * 0.25f;   // more matching labels → surer
                        break;
                    }
                }
            }
            for (String w : ROOM) if (has(t, w)) room = Math.max(room, c);
            for (String w : PERSON) if (has(t, w)) person = Math.max(person, c);
            for (String w : OUTDOOR) if (has(t, w)) out = Math.max(out, c);
        }
        // the movie's genre: expected scenes get a little help, unexpected ones must be very clear
        int best = LedScenes.NONE;
        float bc = 0;
        for (int s = 0; s < score.length; s++) {
            if (score[s] <= 0) continue;
            float v = score[s] + LedGenre.bonus(s);
            float need = LedGenre.expected(s) ? 0.5f
                    : s == LedScenes.CHASE || s == LedScenes.TECH ? 1.15f : 0.85f;   // cars / screens are everywhere: only in films that have them
            if (v >= need && v > bc) {
                bc = v;
                best = s;
            }
        }
        if (best != LedScenes.NONE && room > bc + 0.15f) best = LedScenes.NONE;       // clearly people in a room
        int look;
        if (best != LedScenes.NONE) look = best;
        else if (person >= 0.5f && room < 0.6f && out < 0.5f) look = KEEP;           // a face close-up: keep the scene
        else look = LedScenes.NONE;
        indoor = room >= 0.6f && best == LedScenes.NONE;
        outdoor = out >= 0.5f;
        seen = top.toString();
        if (look == KEEP) return;
        // history of the last looks
        if (histN == HIST) {
            System.arraycopy(hist, 1, hist, 0, HIST - 1);
            System.arraycopy(histConf, 1, histConf, 0, HIST - 1);
            histN--;
        }
        hist[histN] = look;
        histConf[histN] = bc;
        histN++;
        // steady: change only when the recent looks agree; a new scene light stays ≥ 7 s
        int recent = Math.min(histN, 4), votes = 0, last2Sure = 0;
        for (int i = histN - recent; i < histN; i++) if (hist[i] == look) votes++;
        for (int i = Math.max(0, histN - 2); i < histN; i++) if (hist[i] == look && histConf[i] >= 0.85f) last2Sure++;
        boolean held = scene != LedScenes.NONE && now - sceneSince < 7000;
        int pick = scene;
        if (look == LedScenes.NONE) {
            if (votes >= 3 && !held) pick = LedScenes.NONE;                           // 3 of the last 4 say "nothing"
        } else if (look != scene) {
            if (last2Sure >= 2 || votes >= 3 && !held || scene == LedScenes.NONE && votes >= 2) pick = look;
        }
        if (pick != scene) {
            scene = pick;
            sceneSince = now;
        }
        sceneConf = look == scene ? bc : sceneConf;
    }

    static synchronized void reset() {
        scene = LedScenes.NONE;
        histN = 0;
        indoor = outdoor = false;
        seen = "";
        lastDone = 0;
    }

    /** Frees the model and the picture buffer. */
    static synchronized void close() {
        try {
            if (labeler != null) labeler.close();
        } catch (Throwable ignored) {
        }
        labeler = null;
        boolean wasBusy = busy;
        busy = false;
        if (buf != null && !buf.isRecycled() && !wasBusy) buf.recycle();   // (in use by a look: just let it go)
        buf = null;
        reset();
    }
}
