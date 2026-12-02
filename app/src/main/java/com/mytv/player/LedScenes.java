package com.mytv.player;

/**
 * 🎬 Movie effects for the LED strip — ZH Play watches the picture (and hears the sound) and plays
 * a short light effect that fits the scene. Pure Java (testable anywhere).
 *
 *  ⚡ Lightning / explosion — the picture suddenly turns bright, or a sudden boom: white (or fire-orange) flash
 *  🔥 Fire        — lots of flickering orange / red in the picture: orange-red flicker
 *  🚨 Police      — red and blue lights taking turns in the picture: red ↔ blue blink
 *  💓 Heartbeat   — a dark, still, quiet scene for a few seconds: a slow double pulse (lub-dub)
 *  🌬 Breathing   — nothing to follow (Colour mode, or no video): the colour slowly fades in and out
 *  ⚡ Strobe      — very loud beats (music modes): a short white flash on each beat
 */
final class LedScenes {
    private LedScenes() {
    }

    static final int NONE = 0, LIGHTNING = 1, BOOM = 2, STROBE = 3, POLICE = 4, FIRE = 5, HEART = 6, BREATH = 7;

    // ------------------------------------------------------------------ what the picture shows

    private static float lumSlow = -1, motionSlow, fireFrac, fireFlicker, prevFireLum = -1;
    private static float[] prevGray;
    private static long lightningAt, boomAt, strobeAt, policeUntil, darkSince, lastFrameAt;
    private static final int PN = 24;
    private static final long[] pt = new long[PN];
    private static final int[] pDom = new int[PN];        // +1 red stronger, -1 blue stronger, 0 neither
    private static int pn;

    /** One frame (ARGB pixels, ~8–15 a second). */
    static synchronized void frame(int[] px, int w, int h, long now) {
        int n = w * h;
        double lum = 0, motion = 0, fireLum = 0;
        int fire = 0, red = 0, blue = 0;
        float[] g = new float[n];
        float[] hsv = new float[3];
        for (int i = 0; i < n; i++) {
            int p = px[i];
            int r = (p >> 16) & 255, gg = (p >> 8) & 255, b = p & 255;
            float l = (0.299f * r + 0.587f * gg + 0.114f * b) / 255f;
            g[i] = l;
            lum += l;
            if (prevGray != null && prevGray.length == n) motion += Math.abs(l - prevGray[i]);
            hsv(r, gg, b, hsv);
            float hue = hsv[0], sat = hsv[1], val = hsv[2];
            if (sat > 0.55f && val > 0.35f && (hue <= 40 || hue >= 345)) {
                fire++;
                fireLum += l;
            }
            if (sat > 0.6f && val > 0.45f) {
                if (hue <= 12 || hue >= 345) red++;
                else if (hue >= 200 && hue <= 250) blue++;
            }
        }
        lum /= n;
        motion = prevGray != null && prevGray.length == n ? motion / n * 255 : 0;
        prevGray = g;
        if (lumSlow < 0) lumSlow = (float) lum;
        lastFrameAt = now;

        // ⚡ lightning: a sudden jump to bright, from a darker scene
        if (lum - lumSlow > 0.22f && lum > 0.4f && lumSlow < 0.35f) lightningAt = now;

        // 🔥 fire: plenty of orange / red that flickers (a still sunset doesn't)
        float ff = fire / (float) n;
        fireFrac = fireFrac * 0.7f + ff * 0.3f;
        float fl = fire > 0 ? (float) (fireLum / fire) : 0;
        if (prevFireLum >= 0 && fire > n / 20) fireFlicker = fireFlicker * 0.8f + Math.abs(fl - prevFireLum) * 0.2f;
        else fireFlicker *= 0.8f;
        prevFireLum = fl;

        // 🚨 police: red and blue taking turns
        float rf = red / (float) n, bf = blue / (float) n;
        int dom = rf > 0.03f && rf > bf * 2 ? 1 : bf > 0.03f && bf > rf * 2 ? -1 : 0;
        if (pn == PN) {
            System.arraycopy(pt, 1, pt, 0, PN - 1);
            System.arraycopy(pDom, 1, pDom, 0, PN - 1);
            pn--;
        }
        pt[pn] = now;
        pDom[pn] = dom;
        pn++;
        int last = 0, turns = 0, reds = 0, blues = 0;
        for (int i = 0; i < pn; i++) {
            if (now - pt[i] > 2500 || pDom[i] == 0) continue;
            if (pDom[i] > 0) reds++;
            else blues++;
            if (last != 0 && pDom[i] != last) turns++;
            last = pDom[i];
        }
        if (turns >= 3 && reds >= 2 && blues >= 2) policeUntil = now + 1500;

        // 💓 dark and still (and quiet, when the sound can be heard)
        motionSlow = motionSlow * 0.8f + (float) motion * 0.2f;
        lumSlow = lumSlow * 0.9f + (float) lum * 0.1f;
        boolean dark = lumSlow < 0.12f && motionSlow < 3f && (soundRaw < 0 || soundRaw < 0.05f);
        if (!dark) darkSince = 0;
        else if (darkSince == 0) darkSince = now;
    }

    // ------------------------------------------------------------------ what the sound does

    private static volatile float soundRaw = -1;
    private static float soundSlow = 0.05f;

    /** The TV's loudness (0..1) and whether this is a beat; ~15 a second (only when the sound can be heard). */
    static synchronized void sound(float raw, boolean beat, long now) {
        soundRaw = raw;
        if (raw > 0.28f && raw > soundSlow * 3.2f) boomAt = now;          // 💥 a sudden boom
        soundSlow = soundSlow * 0.97f + raw * 0.03f;
        if (beat && raw > 0.3f) strobeAt = now;
    }

    // ------------------------------------------------------------------ the light to show

    /** Which effects are switched on. */
    static final class On {
        boolean lightning = true, fire = true, police = true, heart = true, breath, strobe;
    }

    /**
     * The scene's normal colour + brightness in, the effect's colour + brightness out:
     * {r, g, b, level, instant (1 = no smoothing), which effect}. which = NONE: use the normal colour.
     */
    static synchronized float[] apply(long now, int r, int g, int b, float level, boolean picture, boolean musicMode, On on) {
        long t;
        // ⚡ lightning: flash – dark – flash, then back
        if (on.lightning && picture && (t = now - lightningAt) < 450) {
            if (t < 90) return out(255, 255, 255, 1f, 1, LIGHTNING);
            if (t < 180) return out(200, 210, 255, 0.15f, 1, LIGHTNING);
            if (t < 270) return out(255, 255, 255, 0.85f, 1, LIGHTNING);
            return out(r, g, b, level, 0, LIGHTNING);                  // fade back
        }
        // 💥 a boom: warm flash, fading out
        if (on.lightning && (t = now - boomAt) < 500) {
            float k = 1f - t / 500f;
            return out(255, Math.round(150 + 60 * k), Math.round(60 * k), Math.max(level, 0.35f + 0.65f * k), 1, BOOM);
        }
        // ⚡ strobe on loud beats (music modes only)
        if (on.strobe && musicMode && (t = now - strobeAt) < 70) return out(255, 255, 255, 1f, 1, STROBE);
        // 🚨 police lights
        if (on.police && picture && now < policeUntil) {
            boolean redTurn = (now / 250) % 2 == 0;
            return redTurn ? out(255, 0, 0, 1f, 1, POLICE) : out(0, 40, 255, 1f, 1, POLICE);
        }
        // 🔥 fire flicker
        if (on.fire && picture && fireFrac > 0.3f && fireFlicker > 0.015f && now - lastFrameAt < 1500) {
            double s = Math.sin(now / 37.0) * 0.5 + Math.sin(now / 91.0 + 1.7) * 0.3 + Math.sin(now / 13.0 + 0.4) * 0.2;
            float f = (float) (s + 1) / 2;                               // 0..1, irregular
            return out(255, Math.round(55 + 95 * f), Math.round(8 * f), 0.5f + 0.5f * f, 1, FIRE);
        }
        // 💓 heartbeat in a dark, still scene
        if (on.heart && picture && darkSince != 0 && now - darkSince > 3000 && now - lastFrameAt < 1500) {
            long p = now % 1100;
            float k = p < 120 ? 1f : p < 250 ? 0.25f : p < 370 ? 0.75f : 0.12f;
            return out(210, 0, 25, 0.12f + 0.55f * k, 1, HEART);
        }
        // 🌬 breathing when there's no picture to follow
        if (on.breath && !picture && !musicMode) {
            double s = Math.sin(now * Math.PI / 4000.0);
            return out(r, g, b, level * (float) (0.15 + 0.85 * s * s), 0, BREATH);
        }
        return out(r, g, b, level, 0, NONE);
    }

    private static void hsv(int ri, int gi, int bi, float[] o) {
        float r = ri / 255f, g = gi / 255f, b = bi / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), d = max - min;
        float hue;
        if (d == 0) hue = 0;
        else if (max == r) hue = 60 * (((g - b) / d) % 6);
        else if (max == g) hue = 60 * ((b - r) / d + 2);
        else hue = 60 * ((r - g) / d + 4);
        if (hue < 0) hue += 360;
        o[0] = hue;
        o[1] = max == 0 ? 0 : d / max;
        o[2] = max;
    }

    private static float[] out(int r, int g, int b, float level, int instant, int which) {
        return new float[]{r, g, b, level, instant, which};
    }

    static String name(int which) {
        switch (which) {
            case LIGHTNING:
                return T.t("Lightning");
            case BOOM:
                return T.t("Explosion");
            case STROBE:
                return T.t("Strobe");
            case POLICE:
                return T.t("Police lights");
            case FIRE:
                return T.t("Fire");
            case HEART:
                return T.t("Heartbeat");
            case BREATH:
                return T.t("Breathing");
            default:
                return "";
        }
    }

    static synchronized void reset() {
        lumSlow = -1;
        motionSlow = 0;
        fireFrac = 0;
        fireFlicker = 0;
        prevFireLum = -1;
        prevGray = null;
        lightningAt = boomAt = strobeAt = policeUntil = darkSince = lastFrameAt = 0;
        pn = 0;
        soundRaw = -1;
        soundSlow = 0.05f;
    }
}
