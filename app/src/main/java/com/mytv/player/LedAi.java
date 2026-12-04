package com.mytv.player;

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
 * inside the app, no internet, nothing leaves the TV) looks at the movie about 1–2 times a second and says what is
 * in the picture: rain, sea, snow, forest, fire, fireworks, a stadium, a party, a fight, space, night, a sunset…
 * or a room with people (then no scene light, so a grey room isn't mistaken for rain).
 *
 * The fast rules in {@link LedScenes} still do the quick moments (lightning flashes, booms, hits); this engine
 * decides WHAT KIND of scene it is. Switch: LED strip → AI scene engine (top of the screen).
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
    private static volatile long lastStart, lastDone;
    private static volatile int inferMs = 400;         // how long one look takes on this TV (measured)
    private static volatile int scene = LedScenes.NONE;
    private static volatile boolean indoor, outdoor;
    private static volatile float sceneConf;
    private static volatile String seen = "";          // top labels, for the screen
    private static final int[] hist = new int[3];
    private static final float[] histConf = new float[3];
    private static int histN;
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "zh-led-ai");
        t.setPriority(Thread.MIN_PRIORITY + 1);        // never slows the video
        return t;
    });

    /** Time between looks: as fast as this TV allows (~twice the time one look takes), at least 0.45 s. */
    static int interval() {
        return Math.max(450, Math.min(2500, inferMs * 2));
    }

    /** Should the next frame be given to the engine? (cheap check, before making a bigger copy of the picture) */
    static boolean due(long now) {
        return enabled() && !broken && !busy && now - lastStart >= interval();
    }

    /** The scene the engine sees right now (LedScenes.NONE when nothing special or the engine is off / out of date). */
    static int scene(long now) {
        return fresh(now) ? scene : LedScenes.NONE;
    }

    /** The engine has a recent answer (≤ 4 s). */
    static boolean fresh(long now) {
        return enabled() && !broken && now - lastDone < 4000;
    }

    /** People in a room, an office, a car… → rule-based nature scenes are not allowed. */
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

    /** A picture from the movie (any size; ~224×126 is best). Returns at once; the answer comes ~0.2–0.5 s later. */
    static void look(Bitmap b) {
        if (b == null || !due(System.currentTimeMillis())) return;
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
        try {
            labeler.process(InputImage.fromBitmap(b, 0))
                    .addOnSuccessListener(EXEC, labels -> {
                        long t1 = System.currentTimeMillis();
                        inferMs = (int) Math.max(50, Math.min(3000, inferMs * 0.7f + (t1 - t0) * 0.3f));
                        try {
                            decide(labels, t1);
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

    /** From pixels (screen follow): makes the picture first. */
    static void look(int[] px, int w, int h) {
        if (!due(System.currentTimeMillis())) return;
        try {
            look(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ what the labels mean

    /**
     * Words in the model's labels → our scenes. Matching ignores case and also finds the word inside a longer
     * label ("Musical instrument" → "musical"). A label the model doesn't have just never matches.
     */
    private static final Object[][] GROUPS = {
            {LedScenes.RAIN, new String[]{"rain", "storm", "umbrella", "puddle", "raincoat", "thunderstorm", "drizzle", "monsoon"}},
            {LedScenes.UNDERWATER, new String[]{"underwater", "sea", "ocean", "beach", "surfing", "swimming", "aquarium", "coral", "reef",
                    "wave", "boat", "ship", "sailing", "waterfall", "lake", "river", "diving", "scuba", "fish", "dolphin", "shark", "whale"}},
            {LedScenes.SNOW, new String[]{"snow", "skiing", "ski", "sled", "snowboarding", "iceberg", "glacier", "frost", "winter", "polar bear"}},
            {LedScenes.FOREST, new String[]{"forest", "jungle", "tree", "plant", "garden", "grass", "field", "farm", "leaf", "flower",
                    "rainforest", "woodland", "meadow", "vegetation", "park", "bamboo"}},
            {LedScenes.FIRE, new String[]{"bonfire", "fire", "flame", "campfire", "candle", "explosion", "lava", "volcano", "torch"}},
            {LedScenes.FIREWORKS, new String[]{"fireworks", "firework", "sparkler", "diwali"}},
            {LedScenes.STADIUM, new String[]{"stadium", "soccer", "football", "cricket", "sports", "team", "player", "athlete", "racing",
                    "basketball", "tennis", "hockey", "baseball", "rugby", "competition", "race track"}},
            {LedScenes.FIGHT, new String[]{"wrestling", "boxing", "martial arts", "karate", "kung fu", "combat", "fighting", "sword", "weapon",
                    "gun", "soldier", "army", "military", "battle", "war"}},
            {LedScenes.NEON, new String[]{"party", "concert", "nightclub", "disco", "dance", "dancing", "stage", "musical", "musician",
                    "festival", "carnival", "club", "dj", "performance", "neon"}},
            {LedScenes.SPACE, new String[]{"space", "galaxy", "star", "planet", "astronaut", "rocket", "nebula", "universe", "moon", "satellite"}},
            {LedScenes.SUNSET, new String[]{"sunset", "sunrise", "dusk", "dawn", "afterglow", "desert"}},
            {LedScenes.NIGHT, new String[]{"night", "darkness", "midnight", "skyline", "city lights"}},
    };

    /** People and rooms: a scene light would be wrong. */
    private static final String[] INDOOR = {"room", "sitting", "interaction", "smile", "selfie", "television", "computer", "desk", "couch",
            "sofa", "bed", "kitchen", "restaurant", "office", "bathroom", "classroom", "living room", "shelf", "table", "chair", "curtain",
            "conversation", "meeting", "portrait", "face", "glasses", "suit", "car interior", "dashboard"};

    /** Outside but nothing special: the colour rules may still find rain / night / a sunset. */
    private static final String[] OUTDOOR = {"sky", "cloud", "road", "street", "building", "skyscraper", "city", "town", "vehicle", "car",
            "bridge", "mountain", "hill", "landscape", "horizon", "rock", "cliff", "highway", "traffic"};

    private static boolean has(String label, String word) {
        if (label.equals(word)) return true;
        int i = label.indexOf(word);
        if (i < 0) return false;
        boolean startOk = i == 0 || label.charAt(i - 1) == ' ', endOk = i + word.length() == label.length() || label.charAt(i + word.length()) == ' ';
        return startOk && endOk;                                       // whole words only ("star" ≠ "starfish"… nearly)
    }

    private static void decide(List<ImageLabel> labels, long now) {
        float[] score = new float[32];
        float in = 0, out = 0;
        StringBuilder top = new StringBuilder();
        int shown = 0;
        for (ImageLabel l : labels) {
            String t = l.getText() == null ? "" : l.getText().toLowerCase(Locale.ROOT).trim();
            float c = l.getConfidence();
            if (shown < 4 && c >= 0.45f) {
                if (top.length() > 0) top.append(", ");
                top.append(l.getText()).append(' ').append(Math.round(c * 100)).append('%');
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
            for (String w : INDOOR) if (has(t, w)) in = Math.max(in, c);
            for (String w : OUTDOOR) if (has(t, w)) out = Math.max(out, c);
        }
        int best = LedScenes.NONE;
        float bc = 0;
        for (int s = 0; s < score.length; s++) {
            if (score[s] > bc) {
                bc = score[s];
                best = s;
            }
        }
        if (bc < 0.55f || in > bc + 0.15f) {                          // not sure enough, or clearly people in a room
            best = LedScenes.NONE;
            bc = 0;
        }
        indoor = in >= 0.6f && best == LedScenes.NONE;
        outdoor = out >= 0.5f;
        seen = top.toString();
        // steady but quick: a very sure answer counts at once, otherwise 2 of the last 3 looks must agree
        if (histN == hist.length) {
            System.arraycopy(hist, 1, hist, 0, hist.length - 1);
            System.arraycopy(histConf, 1, histConf, 0, histConf.length - 1);
            histN--;
        }
        hist[histN] = best;
        histConf[histN] = bc;
        histN++;
        int pick = scene;
        if (best != LedScenes.NONE && bc >= 0.8f) pick = best;
        else {
            for (int i = 0; i < histN; i++) {
                int same = 0;
                for (int j = 0; j < histN; j++) if (hist[j] == hist[i]) same++;
                if (same >= 2) {
                    pick = hist[i];
                    break;
                }
            }
        }
        scene = pick;
        sceneConf = bc;
    }

    static float confidence() {
        return sceneConf;
    }

    static synchronized void reset() {
        scene = LedScenes.NONE;
        histN = 0;
        indoor = outdoor = false;
        seen = "";
        lastDone = 0;
    }

    /** Frees the model (when the LED strip is switched off). */
    static void close() {
        try {
            if (labeler != null) labeler.close();
        } catch (Throwable ignored) {
        }
        labeler = null;
        busy = false;
        reset();
    }
}
