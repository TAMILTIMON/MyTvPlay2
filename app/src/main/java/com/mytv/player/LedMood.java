package com.mytv.player;

/**
 * The movie's mood, felt over the last ~20 seconds (not one frame): how bright and colourful it is,
 * warm or cold, how much moves, how often the picture cuts, how loud and how sudden the sound is.
 *
 *   Action    — fast cuts, lots of movement          → brighter, punchier colours
 *   Horror    — dark, cold, quiet with sudden stings → dim, deep red under it, small shudders
 *   Romantic  — warm, soft, slow                     → soft pink-warm glow, gently breathing
 *   Happy     — bright and colourful                 → sunny, lively
 *   Sad       — grey, dark-ish, slow                 → dim, cool blue
 *   Mystery   — cold blue / teal and dark            → purple-teal, slowly drifting
 *   Calm      — everything else                      → warm and steady
 *
 * The mood tints the strip's glow (how much: the "mood strength" setting). Pure Java.
 */
final class LedMood {
    private LedMood() {
    }

    static final int CALM = 0, ACTION = 1, HORROR = 2, ROMANTIC = 3, HAPPY = 4, SAD = 5, MYSTERY = 6, SCIFI = 7, ANIMATION = 8;
    static final int NONE2 = -99;                                    // no second mood
    static final int AUTO = -1;

    private static volatile int picked = AUTO;

    /** The viewer chose the mood for this movie (AUTO = ZH Play feels it by itself). */
    static void pick(int m) {
        picked = m;
    }

    static int picked() {
        return picked;
    }

    private static volatile int picked2 = NONE2;

    /** A second mood for movies that are two things (Sci-fi + Thriller…): the glow mixes both. */
    static void pick2(int m) {
        picked2 = m;
    }

    static int picked2() {
        return picked2;
    }

    private static float lum = -1, sat, warm, motion, cuts, loud, stings;
    private static long lastFrame, lastSound, frames;
    private static int mood = CALM, candidate = CALM;
    private static long candidateSince;

    /** One frame's summary: brightness 0..1, colour 0..1, warmth (-1 cold … +1 warm), movement (0..255). */
    static synchronized void frame(float l, float s, float w, float m, long now) {
        float dt = lastFrame == 0 ? 0.1f : Math.min(1f, (now - lastFrame) / 1000f);
        lastFrame = now;
        float a = Math.min(1f, dt / 20f);                                // ~20 s memory
        if (lum < 0) {
            lum = l;
            sat = s;
            warm = w;
            motion = m;
        }
        lum += (l - lum) * a;
        sat += (s - sat) * a;
        warm += (w - warm) * a;
        motion += (m - motion) * a;
        float cut = m > 55 ? 60f / Math.max(0.05f, dt) : 0;            // the cut rate this moment (per minute)
        cuts += (cut - cuts) * a;                                        // averaged ≈ cuts per minute
        frames++;
        decide(now);
    }

    /** The sound's loudness (0..1) and whether it was a sudden spike. */
    static synchronized void sound(float raw, boolean spike, long now) {
        float dt = lastSound == 0 ? 0.07f : Math.min(1f, (now - lastSound) / 1000f);
        lastSound = now;
        float a = Math.min(1f, dt / 20f);
        loud += (raw - loud) * a;
        stings += ((spike ? 60f / Math.max(0.05f, dt) : 0) - stings) * a;   // ≈ sudden sounds per minute
    }

    private static void decide(long now) {
        if (frames < 30) return;                                         // not enough seen yet
        boolean hearing = now - lastSound < 3000;
        int m;
        if (cuts > 14 || motion > 9) m = ACTION;
        else if (lum < 0.13f && warm < 0.02f && (!hearing || loud < 0.08f || stings > 3)) m = HORROR;
        else if (warm > 0.06f && sat > 0.22f && sat < 0.65f && motion < 5 && lum > 0.2f && cuts < 8) m = ROMANTIC;
        else if (lum > 0.42f && sat > 0.35f) m = HAPPY;
        else if (sat < 0.18f && lum < 0.35f && motion < 4) m = SAD;
        else if (warm < -0.05f && lum < 0.3f) m = MYSTERY;
        else m = CALM;
        if (m != candidate) {
            candidate = m;
            candidateSince = now;
        } else if (m != mood && now - candidateSince > 8000) {
            mood = m;                                                    // stays ≥ 8 s before changing
        }
    }

    /** The mood in use: the one the viewer chose, or the one ZH Play feels. */
    static int mood() {
        return picked != AUTO ? picked : mood;
    }

    static boolean known() {
        return picked != AUTO || frames >= 30;
    }

    static String name(int m) {
        switch (m) {
            case ACTION:
                return T.t("Action");
            case HORROR:
                return T.t("Horror / tense");
            case ROMANTIC:
                return T.t("Romantic");
            case HAPPY:
                return T.t("Happy");
            case SAD:
                return T.t("Sad / emotional");
            case MYSTERY:
                return T.t("Thriller / mystery");
            case SCIFI:
                return T.t("Sci-fi");
            case ANIMATION:
                return T.t("Animation / fantasy");
            default:
                return T.t("Calm");
        }
    }

    /**
     * The mood on top of the scene's colour: {r, g, b, level}. strength 0..1 (0 = no change).
     */
    static synchronized float[] tint(float r, float g, float b, float level, float strength, long now) {
        if (!known() || strength <= 0) return new float[]{r, g, b, level};
        float[] a = tintFor(mood(), r, g, b, level, strength, now);
        int m2 = picked != AUTO ? picked2 : NONE2;
        if (m2 == NONE2 || m2 == mood()) return a;
        float[] c = tintFor(m2, r, g, b, level, strength, now);           // two moods: half of each
        return new float[]{(a[0] + c[0]) / 2, (a[1] + c[1]) / 2, (a[2] + c[2]) / 2, (a[3] + c[3]) / 2};
    }

    private static float[] tintFor(int mood, float r, float g, float b, float level, float strength, long now) {
        float[] c;
        float lv = level;
        double slow = Math.sin(now * Math.PI / 2500.0);                  // 5 s wave
        switch (mood) {
            case ANIMATION: {                                            // colourful: rich colours, slowly drifting hue
                float[] bo = boost(r, g, b);
                bo = boost(bo[0], bo[1], bo[2]);
                float hue = (float) ((now / 40.0) % 360);
                int h = android.graphics.Color.HSVToColor(new float[]{hue, 0.8f, 1f});
                c = new float[]{bo[0] * 0.75f + ((h >> 16) & 255) * 0.25f, bo[1] * 0.75f + ((h >> 8) & 255) * 0.25f, bo[2] * 0.75f + (h & 255) * 0.25f};
                lv = Math.min(1f, level * (1f + 0.1f * strength));
                break;
            }
            case SCIFI: {
                float sh = (float) Math.max(0, Math.sin(now / 83.0) * Math.sin(now / 197.0 + 1));
                c = new float[]{20 + 60 * sh, 200 + 40 * sh, 255};
                lv = level * (0.9f + 0.1f * sh);
                break;
            }
            case ACTION:
                c = boost(r, g, b);
                lv = Math.min(1f, level * (1f + 0.2f * strength));
                break;
            case HORROR:
                c = new float[]{150, 0, 18};
                float shudder = (now / 140) % 37 == 0 ? 0.5f : 1f;      // now and then a small shudder
                lv = level * (1f - 0.45f * strength) * shudder;
                break;
            case ROMANTIC:
                c = new float[]{255, 70, 130};
                lv = level * (1f - 0.12f * strength * (float) ((slow + 1) / 2));
                break;
            case HAPPY:
                c = new float[]{255, 205, 70};
                lv = Math.min(1f, level * (1f + 0.08f * strength));
                break;
            case SAD:
                c = new float[]{60, 95, 210};
                lv = level * (1f - 0.3f * strength);
                break;
            case MYSTERY:
                float d = (float) ((slow + 1) / 2);
                c = new float[]{80 + 50 * d, 40, 200 - 40 * d};
                lv = level * (1f - 0.15f * strength);
                break;
            default:
                c = new float[]{255, 190, 120};
                break;
        }
        float w = mood == ACTION ? strength : strength * 0.7f;
        return new float[]{r + (c[0] - r) * w, g + (c[1] - g) * w, b + (c[2] - b) * w, lv};
    }

    /** Punchier: push the colour away from grey. */
    private static float[] boost(float r, float g, float b) {
        float avg = (r + g + b) / 3f;
        return new float[]{clamp(avg + (r - avg) * 1.5f), clamp(avg + (g - avg) * 1.5f), clamp(avg + (b - avg) * 1.5f)};
    }

    private static float clamp(float v) {
        return Math.max(0, Math.min(255, v));
    }

    static synchronized void reset() {
        lum = -1;
        sat = warm = motion = cuts = loud = stings = 0;
        lastFrame = lastSound = frames = 0;
        mood = candidate = CALM;
        candidateSince = 0;
    }
}
