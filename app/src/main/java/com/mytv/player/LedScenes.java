package com.mytv.player;

/**
 * Movie effects for the LED strip — ZH Play watches the picture (and hears the sound) and plays
 * a light effect that fits the scene. Pure Java (testable anywhere).
 *
 * Short moments:  lightning · explosion (horror sting in a dark scene) · gunfire · strobe on loud beats
 * Lights in the picture:  police lights · fire
 * Whole scenes:  underwater · sunrise / sunset · night · snow · space · rain · neon / party · end credits
 * Quiet moments:  heartbeat (dark, still, quiet) · breathing (nothing to follow)
 * Under all of it the movie's mood ({@link LedMood}) tints the glow.
 */
final class LedScenes {
    private LedScenes() {
    }

    static final int NONE = 0, LIGHTNING = 1, BOOM = 2, STROBE = 3, POLICE = 4, FIRE = 5, HEART = 6, BREATH = 7,
            HORROR = 8, GUNFIRE = 9, UNDERWATER = 10, SUNSET = 11, NIGHT = 12, SNOW = 13, SPACE = 14, RAIN = 15,
            NEON = 16, CREDITS = 17, FOREST = 18, FIGHT = 19, STADIUM = 20, FIREWORKS = 21, TECH = 22, CHASE = 23;

    // ------------------------------------------------------------------ what the picture shows

    private static float lumSlow = -1, motionSlow, fireFrac, fireFlicker, prevFireLum = -1;
    private static float aqua, gold, nightBlue, snow, spots, rainy, neon, credits, forest;   // smoothed scene scores 0..1
    private static float[] prevGray;
    private static long lightningAt, boomAt, strobeAt, policeUntil, darkSince, lastFrameAt;
    private static int ambient = NONE;
    private static long ambientSince;
    private static final int PN = 24;
    private static final long[] pt = new long[PN];
    private static final int[] pDom = new int[PN];        // +1 red stronger, -1 blue stronger, 0 neither
    private static int pn;
    private static volatile float progress = -1;          // how far into the video (0..1; -1 unknown)

    /** How far the video is (ZH Play's player): end credits are only looked for near the end. */
    static void progress(float p) {
        progress = p;
    }

    /** One frame (ARGB pixels, ~8–15 a second). */
    static synchronized void frame(int[] px, int w, int h, long now) {
        int n = w * h;
        double lum = 0, motion = 0, fireLum = 0, sat = 0, rr = 0, bb = 0;
        int greenN = 0;
        int fire = 0, red = 0, blue = 0, aquaN = 0, goldN = 0, whiteN = 0, darkN = 0, spotN = 0, satN = 0,
                lit = 0, blueLit = 0, moving = 0;
        int[] hueBins = new int[12];
        float[] g = new float[n];
        float[] hsv = new float[3];
        boolean hasPrev = prevGray != null && prevGray.length == n;
        for (int i = 0; i < n; i++) {
            int p = px[i];
            int r = (p >> 16) & 255, gg = (p >> 8) & 255, b = p & 255;
            float l = (0.299f * r + 0.587f * gg + 0.114f * b) / 255f;
            g[i] = l;
            lum += l;
            rr += r;
            bb += b;
            if (hasPrev) {
                float d = Math.abs(l - prevGray[i]);
                motion += d;
                if (d > 0.08f) moving++;
            }
            hsv(r, gg, b, hsv);
            float hue = hsv[0], s = hsv[1], val = hsv[2];
            sat += s;
            if (val < 0.12f) darkN++;
            else {
                lit++;
                if (hue >= 190 && hue <= 260 && s > 0.25f) blueLit++;
            }
            if (s > 0.55f && val > 0.35f && (hue <= 40 || hue >= 345)) {
                fire++;
                fireLum += l;
            }
            if (s > 0.6f && val > 0.45f) {
                if (hue <= 12 || hue >= 345) red++;
                else if (hue >= 200 && hue <= 250) blue++;
            }
            if (s > 0.35f && val > 0.2f && hue >= 165 && hue <= 215) aquaN++;
            if (s > 0.4f && val > 0.45f && hue >= 22 && hue <= 55) goldN++;
            if (s > 0.3f && val > 0.15f && hue >= 75 && hue <= 160) greenN++;
            if (s < 0.18f && val > 0.72f) whiteN++;
            if (val > 0.75f && s < 0.5f) spotN++;
            if (s > 0.5f && val > 0.4f) {
                satN++;
                hueBins[(int) (hue / 30) % 12]++;
            }
        }
        lum /= n;
        sat /= n;
        motion = hasPrev ? motion / n * 255 : 0;
        if (motion > 55) lastCut = now;                                  // the picture changed completely: a cut
        prevGray = g;
        if (lumSlow < 0) lumSlow = (float) lum;
        lastFrameAt = now;
        float darkF = darkN / (float) n, whiteF = whiteN / (float) n, spotF = spotN / (float) n;

        // lightning: a sudden jump to bright, from a darker scene
        if (lum - lumSlow > 0.22f && lum > 0.4f && lumSlow < 0.35f) lightningAt = now;

        // fire: plenty of orange / red that flickers (a still sunset doesn't)
        float ff = fire / (float) n;
        fireFrac = fireFrac * 0.7f + ff * 0.3f;
        float fl = fire > 0 ? (float) (fireLum / fire) : 0;
        if (prevFireLum >= 0 && fire > n / 20) fireFlicker = fireFlicker * 0.8f + Math.abs(fl - prevFireLum) * 0.2f;
        else fireFlicker *= 0.8f;
        prevFireLum = fl;

        // police: red and blue taking turns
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

        // whole scenes (smoothed over ~1–2 s so they don't flap)
        int colours = 0;
        for (int c : hueBins) if (c > Math.max(4, satN / 12)) colours++;
        float k = 0.12f;
        aqua += ((aquaN / (float) n > 0.45f && motionSlow < 6 ? 1 : 0) - aqua) * k;
        gold += ((goldN / (float) n > 0.35f && fireFlicker < 0.012f ? 1 : 0) - gold) * k;
        nightBlue += ((lumSlow > 0.03f && lumSlow < 0.2f && lit > n / 10 && blueLit > lit * 0.45f ? 1 : 0) - nightBlue) * k;
        snow += ((whiteF > 0.45f && bb >= rr * 0.95 ? 1 : 0) - snow) * k;
        spots += ((darkF > 0.75f && spotF > 0.001f && spotF < 0.03f && motionSlow < 2.5f ? 1 : 0) - spots) * k;
        rainy += ((lum > 0.08f && lum < 0.38f && sat < 0.2f && bb > rr && moving > n / 4 && motion < 45 ? 1 : 0) - rainy) * k;
        neon += ((sat > 0.5f && colours >= 4 && lum > 0.2f ? 1 : 0) - neon) * k;
        forest += ((greenN / (float) n > 0.42f && aquaN / (float) n < 0.3f ? 1 : 0) - forest) * k;
        credits += ((progress > 0.88f && darkF > 0.75f && whiteF > 0.005f && whiteF < 0.2f && satN < n / 50 ? 1 : 0) - credits) * 0.08f;

        int pick = credits > 0.6f ? CREDITS : aqua > 0.6f ? UNDERWATER : snow > 0.6f ? SNOW : spots > 0.6f ? SPACE
                : nightBlue > 0.6f ? NIGHT : rainy > 0.6f ? RAIN : gold > 0.6f ? SUNSET : neon > 0.6f ? NEON
                : forest > 0.6f ? FOREST : NONE;
        // 🧠 the AI scene engine (when on) knows WHAT KIND of scene it is; the colour rules only fill in
        boolean aiDriven = false;
        if (LedAi.fresh(now)) {
            int ai = LedAi.scene(now);
            boolean sure = LedAi.confidence() >= 0.8f;
            // the picture must agree for "colour" scenes, unless the AI is very sure
            if (ai == RAIN && !sure && rainy < 0.3f && lumSlow > 0.45f) ai = NONE;
            if (ai == NIGHT && !sure && lumSlow > 0.35f) ai = NONE;
            if (ai == SNOW && !sure && lumSlow < 0.25f) ai = NONE;
            if (ai == SUNSET && !sure && gold < 0.2f && lumSlow < 0.12f) ai = NONE;
            if (ai == CHASE && motionSlow < 7f) ai = NONE;                 // cars standing still are no chase
            if (ai != NONE && ai != FIRE && ai != FIGHT) {
                pick = ai;
                aiDriven = true;
            } else if (ai == NONE) {
                if (LedAi.indoor(now)) {                                   // people in a room: no nature scene
                    if (pick != CREDITS && pick != NEON) pick = NONE;
                } else if (!LedAi.outdoor(now) && pick != CREDITS && pick != NEON && pick != NIGHT && score(pick) < 0.85f) {
                    pick = NONE;                                            // the engine sees nothing like it: only a very clear match
                }
                aiDriven = true;
            } else pick = NONE;                                             // fire / fight: played as moments (below)
        }
        if (pick != ambient && (aiDriven || ambient == NONE || now - ambientSince > 3000 || pick != NONE && score(ambient) < 0.4f)) {
            ambient = pick;                                             // hold each one ≥ 3 s
            ambientSince = now;
        } else if (pick == NONE && ambient != NONE && score(ambient) < 0.3f) {
            ambient = NONE;
            ambientSince = now;
        }

        // dark and still (and quiet, when the sound can be heard)
        motionSlow = motionSlow * 0.8f + (float) motion * 0.2f;
        lumSlow = lumSlow * 0.9f + (float) lum * 0.1f;
        boolean dark = lumSlow < 0.12f && motionSlow < 3f && (soundRaw < 0 || soundRaw < 0.05f);
        if (!dark) darkSince = 0;
        else if (darkSince == 0) darkSince = now;

        LedMood.frame((float) lum, (float) sat, (float) ((rr - bb) / n / 255), (float) motion, now);
    }

    private static float score(int s) {
        switch (s) {
            case CREDITS:
                return credits;
            case UNDERWATER:
                return aqua;
            case SNOW:
                return snow;
            case SPACE:
                return spots;
            case NIGHT:
                return nightBlue;
            case RAIN:
                return rainy;
            case SUNSET:
                return gold;
            case NEON:
                return neon;
            case FOREST:
                return forest;
            default:
                return 0;
        }
    }

    // ------------------------------------------------------------------ what the sound does

    private static volatile float soundRaw = -1;
    private static float soundSlow = 0.05f;
    private static final long[] spikes = new long[8];
    private static int spikeN;
    private static long gunUntil, lastSpike, fightUntil, loudSince;

    /** The TV's loudness (0..1) and whether this is a beat; ~15 a second (only when the sound can be heard). */
    static synchronized void sound(float raw, boolean beat, long now) {
        soundRaw = raw;
        boolean spike = raw > 0.2f && raw > soundSlow * 2.6f;
        if (raw > 0.28f && raw > soundSlow * 3.2f) boomAt = now;          // a sudden boom
        // gunfire: several short sharp spikes close together
        if (spike && now - lastSpike > 90) {
            lastSpike = now;
            if (spikeN == spikes.length) {
                System.arraycopy(spikes, 1, spikes, 0, spikes.length - 1);
                spikeN--;
            }
            spikes[spikeN++] = now;
            int recent = 0;
            for (int i = 0; i < spikeN; i++) if (now - spikes[i] < 1300) recent++;
            if (recent >= 3) gunUntil = now + 700;
            // a fight: hits / clashes again and again, lots of movement, not a dark scene
            int hits = 0;
            for (int i = 0; i < spikeN; i++) if (now - spikes[i] < 2500) hits++;
            if (hits >= 2 && motionSlow > 10f && lumSlow > 0.12f) fightUntil = now + 2500;
        }
        // a storm: loud for a while (rain + thunder in the sound)
        if (raw > 0.22f) {
            if (loudSince == 0) loudSince = now;
        } else if (raw < 0.12f) loudSince = 0;
        soundSlow = soundSlow * 0.97f + raw * 0.03f;
        if (beat && raw > 0.3f) strobeAt = now;
        LedMood.sound(raw, spike, now);
    }

    // ------------------------------------------------------------------ the light to show

    /** Which effects are switched on. */
    static final class On {
        boolean lightning = true, fire = true, police = true, heart = true, breath, strobe;
        boolean horror = true, gunfire, underwater = true, sunset = true, night = true, snow = true, space = true,
                rain = true, neon = true, credits = true, forest = true, fight = true, stadium = true, fireworks = true;
        /** Detected scenes play the matching one of the 64 scenes (Rain → rain glow, Sunset → Sunset…). */
        boolean look = true;
    }

    /**
     * The scene's normal colour + brightness in, the effect's colour + brightness out:
     * {r, g, b, level, instant (1 = no smoothing), which effect}. which = NONE: use the normal colour.
     */
    static synchronized float[] apply(long now, int r, int g, int b, float level, boolean picture, boolean musicMode, On on) {
        long t;
        boolean darkScene = lumSlow >= 0 && lumSlow < 0.15f;
        // lightning: flash – dark – flash, then back
        if (on.lightning && picture && (t = now - lightningAt) < 450) {
            if (t < 90) return out(255, 255, 255, 1f, 1, LIGHTNING);
            if (t < 180) return out(200, 210, 255, 0.15f, 1, LIGHTNING);
            if (t < 270) return out(255, 255, 255, 0.85f, 1, LIGHTNING);
            return out(r, g, b, level, 0, LIGHTNING);                  // fade back
        }
        // gunfire: quick white-yellow pops on each shot
        if (on.gunfire && now < gunUntil) {
            boolean pop = now - lastSpike < 70;
            return out(255, 225, 140, pop ? 1f : Math.max(0.15f, level * 0.5f), 1, GUNFIRE);
        }
        // a boom: in a dark scene a red horror sting, otherwise a warm explosion flash
        if ((t = now - boomAt) < 500) {
            float k = 1f - t / 500f;
            if (on.horror && picture && darkScene)
                return out(255, 0, Math.round(10 * k), Math.max(0.08f, k), 1, HORROR);
            if (on.lightning)
                return out(255, Math.round(150 + 60 * k), Math.round(60 * k), Math.max(level, 0.35f + 0.65f * k), 1, BOOM);
        }
        // while the AI plays a scene light, only the big moments above may interrupt it
        boolean aiHolds = LedAi.fresh(now) && LedAi.scene(now) != NONE && ambient != NONE;
        // strobe on loud beats (music modes only)
        if (on.strobe && musicMode && !aiHolds && (t = now - strobeAt) < 70) return out(255, 255, 255, 1f, 1, STROBE);
        // police lights
        if (on.police && picture && !aiHolds && now < policeUntil) {
            boolean redTurn = (now / 250) % 2 == 0;
            return redTurn ? out(255, 0, 0, 1f, 1, POLICE) : out(0, 40, 255, 1f, 1, POLICE);
        }
        boolean fresh = now - lastFrameAt < 1500;
        // a fight scene
        boolean aiFight = LedAi.scene(now) == FIGHT && motionSlow > 6f;      // the engine sees a fight + things move
        boolean aiFire = LedAi.scene(now) == FIRE;
        if (on.fight && picture && fresh && (now < fightUntil || aiFight))
            return look(on.look ? sceneFight : -1, null, now, r, g, b, level, FIGHT, 255, 40, 20, 0.9f);
        // fire flicker
        if (on.fire && picture && fresh && (aiFire || fireFrac > 0.3f && fireFlicker > 0.015f) && on.look)
            return look(sceneFire, null, now, r, g, b, level, FIRE, 0, 0, 0, 0);
        if (on.fire && picture && fresh && (aiFire || fireFrac > 0.3f && fireFlicker > 0.015f)) {
            double s = Math.sin(now / 37.0) * 0.5 + Math.sin(now / 91.0 + 1.7) * 0.3 + Math.sin(now / 13.0 + 0.4) * 0.2;
            float f = (float) (s + 1) / 2;                               // 0..1, irregular
            return out(255, Math.round(55 + 95 * f), Math.round(8 * f), 0.5f + 0.5f * f, 1, FIRE);
        }
        // whole scenes
        if (picture && fresh && ambient != NONE && on.look) {          // the matching one of the 64 scenes
            switch (ambient) {
                case UNDERWATER:
                    if (on.underwater) return look(sceneOcean, null, now, r, g, b, level, UNDERWATER, 0, 0, 0, 0);
                    break;
                case SNOW:
                    if (on.snow) return look(sceneSnow, null, now, r, g, b, level, SNOW, 0, 0, 0, 0);
                    break;
                case SPACE:
                    if (on.space) return look(sceneStars, null, now, r, g, b, level, SPACE, 0, 0, 0, 0);
                    break;
                case NIGHT:
                    if (on.night) return look(sceneMoon, null, now, r, g, b, level * 0.6f, NIGHT, 0, 0, 0, 0);
                    break;
                case RAIN:
                    if (on.rain) {
                        boolean storm = now - lightningAt < 30000 || (loudSince != 0 && now - loudSince > 4000);
                        return storm ? look(sceneStorm, null, now, r, g, b, level, RAIN, 0, 0, 0, 0)
                                : look(-1, LedSceneModes.GENTLE_RAIN, now, r, g, b, level, RAIN, 0, 0, 0, 0);
                    }
                    break;
                case SUNSET:
                    if (on.sunset) return look(sceneSunset, null, now, r, g, b, level, SUNSET, 0, 0, 0, 0);
                    break;
                case NEON:
                    if (on.neon) return look(sceneNeon, null, now, r, g, b, level, NEON, 0, 0, 0, 0);
                    break;
                case FOREST:
                    if (on.forest) return look(sceneForest, null, now, r, g, b, level, FOREST, 0, 0, 0, 0);
                    break;
                case STADIUM:
                    if (on.stadium) return look(sceneStadium, null, now, r, g, b, level, STADIUM, 0, 0, 0, 0);
                    break;
                case FIREWORKS:
                    if (on.fireworks) return look(sceneFireworks, null, now, r, g, b, level, FIREWORKS, 0, 0, 0, 0);
                    break;
                case TECH:
                    return look(sceneTech, null, now, r, g, b, level, TECH, 0, 0, 0, 0);
                case CHASE:
                    return look(sceneChase, null, now, r, g, b, level, CHASE, 0, 0, 0, 0);
                default:
                    break;                                              // end credits: the dim warm look below
            }
        }
        if (picture && fresh && ambient != NONE) {
            double sl = Math.sin(now * Math.PI / 3000.0);                // a slow wave (6 s)
            switch (ambient) {
                case CREDITS:
                    if (on.credits) return out(255, 196, 140, 0.18f, 0, CREDITS);
                    break;
                case UNDERWATER:
                    if (on.underwater) {
                        float w = (float) (sl + 1) / 2;
                        return out(0, Math.round(150 + 70 * w), Math.round(200 + 55 * (1 - w)), 0.45f + 0.35f * w, 0, UNDERWATER);
                    }
                    break;
                case SNOW:
                    if (on.snow) {
                        float sh = (float) (Math.sin(now / 53.0) * Math.sin(now / 131.0));
                        return out(205, 228, 255, 0.75f + 0.12f * sh, 0, SNOW);
                    }
                    break;
                case SPACE:
                    if (on.space) {
                        float tw = (float) Math.max(0, Math.sin(now / 97.0) * Math.sin(now / 241.0 + 2));
                        return out(Math.round(70 + 120 * tw), Math.round(25 + 150 * tw), 200, 0.25f + 0.45f * tw, 0, SPACE);
                    }
                    break;
                case NIGHT:
                    if (on.night) return out(55, 85, 255, 0.22f + 0.04f * (float) sl, 0, NIGHT);
                    break;
                case RAIN:
                    if (on.rain) {
                        float fl = (float) Math.max(0, Math.sin(now / 71.0) * Math.sin(now / 173.0 + 1));
                        return out(80, 110, 210, 0.25f + 0.25f * fl, 0, RAIN);
                    }
                    break;
                case SUNSET:
                    if (on.sunset) return out(255, 135, 35, 0.65f + 0.3f * (float) ((sl + 1) / 2), 0, SUNSET);
                    break;
                case FOREST:
                    if (on.forest) return out(40, 200, 60, 0.7f, 0, FOREST);
                    break;
                case STADIUM:
                    if (on.stadium) return out(60, 230, 90, 0.8f, 0, STADIUM);
                    break;
                case FIREWORKS:
                    if (on.fireworks) {
                        float pu = (float) ((Math.sin(now / 90.0) + 1) / 2);
                        return out(r, g, b, Math.min(1f, Math.max(level, 0.6f) * (0.7f + 0.3f * pu)), 1, FIREWORKS);
                    }
                    break;
                case NEON:
                    if (on.neon) {                                        // jump straight to the picture's colours, pulsing
                        float pu = (float) ((Math.sin(now / 120.0) + 1) / 2);
                        return out(r, g, b, Math.min(1f, Math.max(level, 0.6f) * (0.8f + 0.2f * pu)), 1, NEON);
                    }
                    break;
            }
        }
        // heartbeat in a dark, still scene
        if (on.heart && picture && fresh && darkSince != 0 && now - darkSince > 3000) {
            long p = now % 1100;
            float k = p < 120 ? 1f : p < 250 ? 0.25f : p < 370 ? 0.75f : 0.12f;
            return out(210, 0, 25, 0.12f + 0.55f * k, 1, HEART);
        }
        // breathing when there's no picture to follow
        if (on.breath && !picture && !musicMode) {
            double s = Math.sin(now * Math.PI / 4000.0);
            return out(r, g, b, level * (float) (0.15 + 0.85 * s * s), 0, BREATH);
        }
        return out(r, g, b, level, 0, NONE);
    }

    // ------------------------------------------------------------------ 🧠 AI only

    /**
     * AI only: no rules, no flashes — the light follows the picture, and when the AI engine recognises a scene
     * the matching scene light plays. Same output as apply().
     */
    static synchronized float[] applyAi(long now, int r, int g, int b, float level, boolean picture) {
        int ai = LedAi.scene(now);
        if (!picture || ai == NONE || now - lastFrameAt > 1500) {
            lookWhich = NONE;
            return out(r, g, b, level, 0, NONE);
        }
        switch (ai) {
            case FIRE:
                return look(sceneFire, null, now, r, g, b, level, FIRE, 0, 0, 0, 0);
            case FIGHT:
                return look(sceneFight, null, now, r, g, b, level, FIGHT, 0, 0, 0, 0);
            case UNDERWATER:
                return look(sceneOcean, null, now, r, g, b, level, UNDERWATER, 0, 0, 0, 0);
            case SNOW:
                return look(sceneSnow, null, now, r, g, b, level, SNOW, 0, 0, 0, 0);
            case SPACE:
                return look(sceneStars, null, now, r, g, b, level, SPACE, 0, 0, 0, 0);
            case NIGHT:
                return look(sceneMoon, null, now, r, g, b, level * 0.6f, NIGHT, 0, 0, 0, 0);
            case RAIN:
                return loudSince != 0 && now - loudSince > 4000 ? look(sceneStorm, null, now, r, g, b, level, RAIN, 0, 0, 0, 0)
                        : look(-1, LedSceneModes.GENTLE_RAIN, now, r, g, b, level, RAIN, 0, 0, 0, 0);
            case SUNSET:
                return look(sceneSunset, null, now, r, g, b, level, SUNSET, 0, 0, 0, 0);
            case NEON:
                return look(sceneNeon, null, now, r, g, b, level, NEON, 0, 0, 0, 0);
            case FOREST:
                return look(sceneForest, null, now, r, g, b, level, FOREST, 0, 0, 0, 0);
            case STADIUM:
                return look(sceneStadium, null, now, r, g, b, level, STADIUM, 0, 0, 0, 0);
            case FIREWORKS:
                return look(sceneFireworks, null, now, r, g, b, level, FIREWORKS, 0, 0, 0, 0);
            case TECH:
                return look(sceneTech, null, now, r, g, b, level, TECH, 0, 0, 0, 0);
            case CHASE:
                return motionSlow > 6f ? look(sceneChase, null, now, r, g, b, level, CHASE, 0, 0, 0, 0) : out(r, g, b, level, 0, NONE);
            default:
                return out(r, g, b, level, 0, NONE);
        }
    }

    // ------------------------------------------------------------------ the 64 scenes, played inside movies

    private static final int sceneOcean = LedSceneModes.find("Ocean"), sceneSnow = LedSceneModes.find("Snowfall"),
            sceneStars = LedSceneModes.find("Starry sky"), sceneMoon = LedSceneModes.find("Moonlight"),
            sceneStorm = LedSceneModes.find("Rainstorm"), sceneSunset = LedSceneModes.find("Sunset"),
            sceneNeon = LedSceneModes.find("Neon night"), sceneForest = LedSceneModes.find("Forest"),
            sceneFire = LedSceneModes.find("Fireplace"), sceneFight = LedSceneModes.find("Fight"),
            sceneStadium = LedSceneModes.find("Stadium"), sceneFireworks = LedSceneModes.find("Diwali"),
            sceneTech = LedSceneModes.find("Sci-fi"), sceneChase = LedSceneModes.find("Racing");
    private static volatile long lastCut;

    /** When the picture last cut to a new shot (the AI waits a moment after a cut). */
    static long lastCut() {
        return lastCut;
    }
    private static int lookWhich = NONE;
    private static long lookSince;

    /**
     * Plays a scene (by number, or a movie-only look) for the detected scene. It fades in over ~0.8 s from the
     * picture's colour and keeps a little of the picture's colour in it, so it still belongs to the movie.
     * id < 0 and sc == null: plain colour fr/fg/fb at level fl.
     */
    private static float[] look(int id, LedSceneModes.Scene sc, long now, int r, int g, int b, float level, int which,
                                int fr, int fg, int fb, float fl) {
        if (which != lookWhich) {
            lookWhich = which;
            lookSince = now;
        }
        float[] e;
        if (sc != null) e = LedSceneModes.frame(sc, 90 + which, now, 100);
        else if (id >= 0) e = LedSceneModes.frame(id, now, 100);
        else e = new float[]{fr, fg, fb, fl, 1};
        float[] gt = LedGenre.lookTweak();                            // the movie's genre: richer / darker
        if (gt[1] != 1f) {
            float avg = (e[0] + e[1] + e[2]) / 3f;
            for (int i = 0; i < 3; i++) e[i] = Math.max(0, Math.min(255, avg + (e[i] - avg) * gt[1]));
        }
        e[3] = Math.min(1f, e[3] * gt[0]);
        float in = Math.min(1f, (now - lookSince) / 1500f);          // a slow fade in (no jumps)
        float keep = 0.15f + 0.85f * (1 - in);                         // the picture's share
        float lv = Math.max(level * 0.35f, e[3]);
        return out(Math.round(e[0] + (r - e[0]) * keep), Math.round(e[1] + (g - e[1]) * keep), Math.round(e[2] + (b - e[2]) * keep),
                lv + (level - lv) * (1 - in), 1, which);
    }

    /** The scene look being played, for "What the lights see" (empty when none). */
    static String lookName(int which) {
        switch (which) {
            case RAIN:
                return now() - lightningAt < 30000 || (loudSince != 0 && now() - loudSince > 4000) ? "Rainstorm" : "Rain";
            case UNDERWATER:
                return "Ocean";
            case SNOW:
                return "Snowfall";
            case SPACE:
                return "Starry sky";
            case NIGHT:
                return "Moonlight";
            case SUNSET:
                return "Sunset";
            case NEON:
                return "Neon night";
            case FOREST:
                return "Forest";
            case FIRE:
                return "Fireplace";
            case FIGHT:
                return "Fight";
            case STADIUM:
                return "Stadium";
            case FIREWORKS:
                return "Diwali";
            case TECH:
                return "Sci-fi";
            case CHASE:
                return "Racing";
            default:
                return "";
        }
    }

    private static long now() {
        return System.currentTimeMillis();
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
            case HORROR:
                return T.t("Horror sting");
            case GUNFIRE:
                return T.t("Gunfire");
            case UNDERWATER:
                return T.t("Sea / underwater");
            case SUNSET:
                return T.t("Sunrise / sunset");
            case NIGHT:
                return T.t("Night");
            case SNOW:
                return T.t("Snow");
            case SPACE:
                return T.t("Space");
            case RAIN:
                return T.t("Rain");
            case NEON:
                return T.t("Neon / party");
            case CREDITS:
                return T.t("End credits");
            case FOREST:
                return T.t("Forest / green");
            case FIGHT:
                return T.t("Fight");
            case STADIUM:
                return T.t("Sports / stadium");
            case FIREWORKS:
                return T.t("Fireworks");
            case TECH:
                return T.t("Machines / technology");
            case CHASE:
                return T.t("Car chase / speed");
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
        aqua = gold = nightBlue = snow = spots = rainy = neon = credits = forest = 0;
        fightUntil = loudSince = 0;
        lookWhich = NONE;
        LedAi.reset();
        ambient = NONE;
        ambientSince = 0;
        pn = 0;
        soundRaw = -1;
        soundSlow = 0.05f;
        spikeN = 0;
        gunUntil = lastSpike = 0;
        LedMood.reset();
    }
}
