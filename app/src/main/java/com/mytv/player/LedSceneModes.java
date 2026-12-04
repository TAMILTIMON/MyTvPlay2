package com.mytv.player;

/**
 * 64 scene modes for the LED strip (like the light makers' apps): Sports, Surge, Party, Fight, Movie, Relax, Nature,
 * Festive and Gaming. Each one is a set of colours and a way of moving (breathing, flicker, strobe, waves…).
 * ZH Play works out the colour ~15 times a second and sends it to the controller — no internet, nothing to download.
 */
final class LedSceneModes {
    private LedSceneModes() {
    }

    // ways of moving
    static final int STATIC = 0, BREATHE = 1, CYCLE = 2, JUMP = 3, FLICKER = 4, STROBE = 5, PULSE = 6, WAVE = 7,
            SPARKLE = 8, LIGHTNING = 9, POLICE = 10, SURGE = 11, CANDLE = 12, RAINBOW = 13, RAINFALL = 14;

    static final String[] CATEGORIES = {"Sports", "Surge", "Party", "Fight", "Movie", "Relax", "Nature", "Festive", "Gaming"};
    static final String[] CATEGORY_ICONS = {"trophy", "waves", "party-popper", "swords", "clapperboard", "sofa", "trees", "sparkles", "gamepad-2"};

    static final class Scene {
        final String name, icon;
        final int cat, anim, period;          // period: ms for one step at normal speed
        final int[] colors;

        Scene(int cat, String name, String icon, int anim, int period, int... colors) {
            this.cat = cat;
            this.name = name;
            this.icon = icon;
            this.anim = anim;
            this.period = period;
            this.colors = colors;
        }
    }

    static final Scene[] ALL = {
            // ── Sports (0)
            new Scene(0, "Stadium", "trophy", WAVE, 2600, 0x00FF40, 0xFFFFFF, 0x00C030),
            new Scene(0, "Goal!", "goal", STROBE, 260, 0xFF1010, 0xFFFFFF, 0xFFD000),
            new Scene(0, "Cricket", "circle-dot", BREATHE, 3800, 0x22C55E, 0xFFF4D6),
            new Scene(0, "Racing", "gauge", SURGE, 900, 0xFF2000, 0xFF8000, 0xFFFFFF),
            new Scene(0, "Match night", "flag", PULSE, 1100, 0x1E40FF, 0xFFFFFF),
            new Scene(0, "Victory", "medal", SPARKLE, 140, 0xFFB000, 0xFFFFFF, 0xFFE070),
            // ── Surge (1)
            new Scene(1, "Surge", "waves", SURGE, 1800, 0x0040FF, 0x00E5FF, 0x8000FF),
            new Scene(1, "Tide", "waves", WAVE, 4200, 0x0050FF, 0x00D0C0),
            new Scene(1, "Thunder surge", "cloud-lightning", LIGHTNING, 100, 0x3010A0, 0xE8E0FF),
            new Scene(1, "Lava surge", "flame", SURGE, 2000, 0xFF2000, 0xFF7000, 0xFF0030),
            new Scene(1, "Energy", "zap", SURGE, 700, 0x00F0FF, 0xFF00D0),
            new Scene(1, "Pulse wave", "activity", WAVE, 1500, 0x8B00FF, 0x2040FF),
            // ── Party (2)
            new Scene(2, "Party", "party-popper", JUMP, 450, 0xFF0000, 0x00FF00, 0x0040FF, 0xFFE000, 0xFF00C0, 0x00FFFF),
            new Scene(2, "Disco", "disc-3", JUMP, 220, 0xFF0080, 0x00FFFF, 0xFFFF00, 0x8000FF, 0x00FF40),
            new Scene(2, "Club", "music", STROBE, 180, 0xFF00D0, 0x2030FF),
            new Scene(2, "Birthday", "cake", SPARKLE, 160, 0xFF5AA0, 0xFFE000, 0x00E5FF, 0xFFFFFF),
            new Scene(2, "Neon night", "lamp", CYCLE, 1800, 0xFF0090, 0x00E5FF, 0x8B00FF),
            new Scene(2, "Dance", "music", JUMP, 330, 0xFF2000, 0xFF00FF, 0x0050FF, 0x00FF80),
            new Scene(2, "Cocktail", "wine", CYCLE, 3200, 0xFF6A00, 0xFF2D8A, 0xFFC400),
            new Scene(2, "DJ drop", "audio-lines", SURGE, 1200, 0xFF0000, 0xFFFF00, 0x00FF00, 0x00FFFF, 0x0000FF, 0xFF00FF),
            // ── Fight (3)
            new Scene(3, "Fight", "swords", FLICKER, 70, 0xFF0000, 0xFFFFFF),
            new Scene(3, "Boxing", "zap", PULSE, 700, 0xFF0010, 0xFF6000),
            new Scene(3, "Sword clash", "sword", SPARKLE, 110, 0x3050A0, 0xFFFFFF, 0xC8E0FF),
            new Scene(3, "Battlefield", "bomb", FLICKER, 90, 0xFF5000, 0xFF0000, 0xFFD000),
            new Scene(3, "Martial arts", "shield", JUMP, 520, 0xFF1000, 0xFFB000),
            new Scene(3, "Showdown", "crosshair", BREATHE, 2400, 0xB00000, 0xFF2000),
            // ── Movie (4)
            new Scene(4, "Cinema", "film", STATIC, 6000, 0xFF8A30),
            new Scene(4, "Horror", "ghost", FLICKER, 140, 0x700000, 0x200000),
            new Scene(4, "Thriller", "eye", BREATHE, 4200, 0x6A00C0, 0x00A0A0),
            new Scene(4, "Sci-fi", "orbit", WAVE, 2600, 0x00E5FF, 0x2040FF, 0x7000FF),
            new Scene(4, "Action", "bomb", JUMP, 600, 0xFF6000, 0x0060FF),
            new Scene(4, "Romance", "heart", BREATHE, 4500, 0xFF2D6A, 0xFF7090),
            new Scene(4, "Comedy", "laugh", CYCLE, 2400, 0xFFD000, 0xFF8000, 0x80FF40),
            new Scene(4, "Fantasy", "wand-sparkles", SPARKLE, 220, 0x7000E0, 0xFFC040, 0xFF80FF),
            // ── Relax (5)
            new Scene(5, "Reading", "book-open", STATIC, 6000, 0xFFD8A0),
            new Scene(5, "Candlelight", "flame-kindling", CANDLE, 160, 0xFF7A10, 0xFF5000),
            new Scene(5, "Meditation", "flower", BREATHE, 7000, 0x4030FF, 0x9040FF),
            new Scene(5, "Sleep", "bed", BREATHE, 9000, 0xFF6000),
            new Scene(5, "Spa", "droplets", BREATHE, 6000, 0x00C8B0, 0x40E0FF),
            new Scene(5, "Cozy", "sofa", CANDLE, 300, 0xFFA040, 0xFF8020),
            new Scene(5, "Sunset", "sunset", CYCLE, 9000, 0xFF5000, 0xFF2D6A, 0xFFA000),
            new Scene(5, "Moonlight", "moon", BREATHE, 8000, 0x8090FF, 0x5060C0),
            // ── Nature (6)
            new Scene(6, "Ocean", "waves", WAVE, 5000, 0x0040FF, 0x00B0FF, 0x00E0C0),
            new Scene(6, "Forest", "trees", CYCLE, 6000, 0x10A020, 0x60D000, 0x008040),
            new Scene(6, "Aurora", "sparkles", CYCLE, 4500, 0x00FF80, 0x00C0FF, 0xA000FF, 0x00FFC0),
            new Scene(6, "Fireplace", "flame", FLICKER, 110, 0xFF4000, 0xFFA000),
            new Scene(6, "Rainbow", "rainbow", RAINBOW, 12000, 0xFF0000),
            new Scene(6, "Starry sky", "star", SPARKLE, 240, 0x080830, 0xFFFFFF, 0xA0C0FF),
            new Scene(6, "Rainstorm", "cloud-rain", LIGHTNING, 100, 0x102060, 0xFFFFFF),
            new Scene(6, "Spring", "flower", CYCLE, 5000, 0xFFA0D0, 0xA0FF80, 0xFFFF90),
            new Scene(6, "Autumn", "leaf", CYCLE, 5000, 0xFF6000, 0xFF2000, 0xFFB000),
            new Scene(6, "Snowfall", "snowflake", SPARKLE, 260, 0xA0C8FF, 0xFFFFFF),
            // ── Festive (7)
            new Scene(7, "Diwali", "sparkles", SPARKLE, 150, 0xFF9000, 0xFFD040, 0xFF3000),
            new Scene(7, "Pongal", "sun", CYCLE, 3500, 0xFFC000, 0xFF7000, 0x40C020),
            new Scene(7, "Christmas", "tree-pine", JUMP, 900, 0xFF0000, 0x00C020),
            new Scene(7, "Holi", "palette", JUMP, 380, 0xFF0080, 0x00E000, 0xFFE000, 0x0080FF, 0xFF6000, 0x9000FF),
            new Scene(7, "New Year", "party-popper", STROBE, 300, 0xFFD040, 0xFFFFFF, 0xFF3060),
            new Scene(7, "Halloween", "ghost", FLICKER, 160, 0xFF6000, 0x7000C0),
            new Scene(7, "Valentine", "heart", PULSE, 1000, 0xFF0030, 0xFF60A0),
            new Scene(7, "Eid", "moon-star", BREATHE, 5000, 0x00A040, 0xFFC040),
            // ── Gaming (8)
            new Scene(8, "Gaming", "gamepad-2", RAINBOW, 4000, 0xFF0000),
            new Scene(8, "Esports", "trophy", JUMP, 500, 0x0050FF, 0xFF0020),
            new Scene(8, "Retro arcade", "joystick", JUMP, 400, 0xFF00C0, 0x00FFFF, 0xFFFF00, 0x00FF40),
            new Scene(8, "Alert", "siren", POLICE, 1000, 0xFF0000, 0x0030FF),
    };

    /** Looks used only by the movie scene detection (not in the list of 64). */
    static final Scene GENTLE_RAIN = new Scene(6, "Rain", "cloud-rain", RAINFALL, 90, 0x3C5AB4, 0x7890DC, 0xA0B4F0);

    /** A scene's number by its name (-1 if there's none). */
    static int find(String name) {
        for (int i = 0; i < ALL.length; i++) if (ALL[i].name.equals(name)) return i;
        return -1;
    }

    static int count() {
        return ALL.length;
    }

    static Scene get(int i) {
        return ALL[Math.max(0, Math.min(ALL.length - 1, i))];
    }

    static String name(int i) {
        return T.t(get(i).name);
    }

    // ================================================================== the colour at a moment

    private static float hash(long n) {
        n = (n ^ 0x5DEECE66DL) * 0x2545F4914F6CDD1DL;
        n ^= (n >>> 29);
        return ((n >>> 40) & 0xFFFF) / 65535f;
    }

    /** Smooth random 0..1. */
    private static float noise(double x, long seed) {
        long i = (long) Math.floor(x);
        float f = (float) (x - i), u = f * f * (3 - 2 * f);
        return hash(i * 31 + seed) * (1 - u) + hash((i + 1) * 31 + seed) * u;
    }

    private static int r(int c) {
        return (c >> 16) & 255;
    }

    private static int g(int c) {
        return (c >> 8) & 255;
    }

    private static int b(int c) {
        return c & 255;
    }

    private static float[] mix(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        return new float[]{r(a) + (r(b) - r(a)) * t, g(a) + (g(b) - g(a)) * t, b(a) + (b(b) - b(a)) * t};
    }

    private static float[] out(float[] rgb, float level, boolean instant) {
        return new float[]{rgb[0], rgb[1], rgb[2], Math.max(0.02f, Math.min(1f, level)), instant ? 1 : 0};
    }

    private static float[] out(int c, float level, boolean instant) {
        return out(new float[]{r(c), g(c), b(c)}, level, instant);
    }

    /**
     * Scene i at time now (ms), speed in % (100 = normal).
     * Returns {r, g, b, level 0..1, instant (1 = jump straight there)}.
     */
    static float[] frame(int i, long now, int speedPct) {
        return frame(get(i), i, now, speedPct);
    }

    /** Any scene (also the movie-only looks); seed makes each scene's random sparkles its own. */
    static float[] frame(Scene s, int i, long now, int speedPct) {
        int[] c = s.colors;
        int n = c.length;
        double p = now * (Math.max(20, speedPct) / 100.0) / s.period;     // steps so far
        long step = (long) Math.floor(p);
        float f = (float) (p - step);
        switch (s.anim) {
            case STATIC: {
                if (n == 1) return out(c[0], 1f, false);
                long k = (long) Math.floor(p / 4);
                return out(mix(c[(int) (k % n)], c[(int) ((k + 1) % n)], (float) (p / 4 - k)), 1f, false);
            }
            case BREATHE: {
                float lv = (float) Math.pow(Math.sin(Math.PI * f), 2);
                return out(c[(int) (step % n)], 0.08f + 0.92f * lv, true);
            }
            case CYCLE: {
                float t = f * f * (3 - 2 * f);
                return out(mix(c[(int) (step % n)], c[(int) ((step + 1) % n)], t), 1f, true);
            }
            case JUMP:
                return out(c[(int) (step % n)], 1f, true);
            case FLICKER: {
                float a = noise(p, 7), b2 = noise(p * 0.37, 13);
                return out(mix(c[0], c[Math.min(1, n - 1)], b2), 0.35f + 0.65f * a, true);
            }
            case STROBE: {
                boolean on = f < 0.35f;
                return out(c[(int) (step % n)], on ? 1f : 0.02f, true);
            }
            case PULSE: {                                        // lub-dub
                float lv = Math.max(bump(f, 0.08f, 0.09f), 0.8f * bump(f, 0.30f, 0.09f));
                return out(c[(int) (step % n)], 0.1f + 0.9f * lv, true);
            }
            case WAVE: {
                float lv = 0.5f + 0.5f * (float) Math.sin(2 * Math.PI * p);
                double q = p / 3;
                long k = (long) Math.floor(q);
                return out(mix(c[(int) (k % n)], c[(int) ((k + 1) % n)], (float) (q - k)), 0.3f + 0.7f * lv, true);
            }
            case SPARKLE: {
                float h = hash(step * 7 + i);
                if (n > 1 && h > 0.72f) return out(c[1 + (int) (hash(step * 13 + 5) * (n - 1)) % (n - 1)], 1f, true);
                return out(c[0], 0.35f + 0.15f * noise(p * 0.2, 3), true);
            }
            case LIGHTNING: {
                long burst = step / 30;                              // a storm moment every ~3 s
                float h = hash(burst * 17 + i);
                int k = (int) (step % 30);
                boolean flash = h > 0.35f && (k == 0 || k == 2 || (h > 0.7f && k == 5));
                return flash ? out(c[Math.min(1, n - 1)], 1f, true) : out(c[0], 0.12f + 0.06f * noise(p * 0.1, 9), true);
            }
            case POLICE: {
                int slot = (int) (f * 8);
                if (slot == 0 || slot == 2) return out(c[0], 1f, true);
                if (slot == 4 || slot == 6) return out(c[Math.min(1, n - 1)], 1f, true);
                return out(c[0], 0.02f, true);
            }
            case SURGE: {
                float lv = f < 0.8f ? (float) Math.pow(f / 0.8f, 2.2) : 1f - (f - 0.8f) / 0.2f * 0.9f;
                return out(mix(c[(int) (step % n)], c[(int) ((step + 1) % n)], f), 0.08f + 0.92f * lv, true);
            }
            case CANDLE: {
                float a = noise(p, 21);
                return out(mix(c[0], c[Math.min(1, n - 1)], noise(p * 0.3, 5)), 0.6f + 0.35f * a, true);
            }
            case RAINFALL: {                                     // rain: cool blue-grey, many small soft drops
                float base = 0.34f + 0.1f * noise(p * 0.05, 17);
                float drop = hash(step * 11 + 3) > 0.8f ? 0.18f * (1 - f) : 0f;
                return out(mix(c[0], c[Math.min(1, n - 1)], noise(p * 0.02, 29)), base + drop, true);
            }
            case RAINBOW: {
                float hue = (float) ((p % 1.0) * 360.0);
                int rgb = android.graphics.Color.HSVToColor(new float[]{hue, 1f, 1f});
                return out(rgb & 0xFFFFFF, 1f, true);
            }
            default:
                return out(c[0], 1f, false);
        }
    }

    private static float bump(float x, float at, float width) {
        float d = Math.abs(x - at) / width;
        return d >= 1 ? 0 : (1 - d) * (1 - d);
    }
}
