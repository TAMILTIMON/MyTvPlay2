package com.mytv.player;

/**
 * 💡 Which way is the action going? Pure Java (testable anywhere).
 *
 * 🎬 Picture: two small checks on every frame (a 48×27 / 64×36 copy of the screen) —
 *   • the whole picture slides (camera pan, a car crossing the screen): the column brightness pattern
 *     of this frame matches the last one shifted left or right;
 *   • something moves inside a still picture (a sword swing, a punch): the part of the picture that
 *     changes travels from one side to the other.
 * 🔊 Sound (needs the TV's sound in stereo, from screen-follow): the sound moves from the left
 *   speaker to the right one, or back.
 *
 * Gives RIGHT (+1) or LEFT (-1) once per movement, at most every 2 s.
 */
final class LedMotion {
    private LedMotion() {
    }

    static final int NONE = 0, RIGHT = 1, LEFT = -1;
    private static final int N = 16;                     // history (~1 s)

    // ------------------------------------------------------------------ picture

    private static float[] prevGray;
    private static float[] prevProfile;
    private static int pw, ph;
    private static final long[] pt = new long[N];
    private static final float[] pShift = new float[N];  // how far the picture slid (part of the width, + = right)
    private static final float[] pCx = new float[N];     // where the change is (0 = left … 1 = right, -1 = none)
    private static int pn;

    /** One frame (ARGB pixels). Call ~8–15 times a second. */
    static synchronized void picture(int[] px, int w, int h, long now) {
        int n = w * h;
        float[] g = new float[n];
        float[] prof = new float[w];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int p = px[y * w + x];
                float v = (0.299f * ((p >> 16) & 255) + 0.587f * ((p >> 8) & 255) + 0.114f * (p & 255));
                g[y * w + x] = v;
                prof[x] += v / h;
            }
        if (prevGray == null || w != pw || h != ph) {
            prevGray = g;
            prevProfile = prof;
            pw = w;
            ph = h;
            pn = 0;
            return;
        }
        // what changed, and where
        double total = 0;
        double[] col = new double[w];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                float d = Math.abs(g[y * w + x] - prevGray[y * w + x]);
                if (d < 18) continue;                                  // noise / grain
                col[x] += d;
                total += d;
            }
        double mean = total / n;
        if (mean > 70) {                                               // a cut to a new scene: start again
            prevGray = g;
            prevProfile = prof;
            pn = 0;
            return;
        }
        float cx = -1;
        if (mean > 1.5) {
            double s = 0;
            for (int x = 0; x < w; x++) s += col[x] * x;
            cx = (float) (s / total / (w - 1));
            // the change must be in one place, not all over (all over = a pan, measured below)
            double spread = 0;
            for (int x = 0; x < w; x++) {
                float dx = x / (float) (w - 1) - cx;
                spread += col[x] * dx * dx;
            }
            if (Math.sqrt(spread / total) > 0.24) cx = -1;
        }
        float shift = slide(prevProfile, prof, w);
        prevGray = g;
        prevProfile = prof;
        push(now, shift, cx);
        decidePicture(now);
    }

    /** How far the column pattern slid between two frames (part of the width; 0 if unsure). */
    static float slide(float[] a, float[] b, int w) {
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        for (float v : b) {
            mn = Math.min(mn, v);
            mx = Math.max(mx, v);
        }
        if (mx - mn < 12) return 0;                                    // a flat picture: nothing to follow
        int maxD = Math.max(2, w / 8);
        float best = Float.MAX_VALUE, at0 = 0;
        int bestD = 0;
        for (int d = -maxD; d <= maxD; d++) {
            float e = 0;
            int c = 0;
            for (int x = maxD; x < w - maxD; x++) {
                e += Math.abs(b[x] - a[x - d]);
                c++;
            }
            e /= Math.max(1, c);
            if (d == 0) at0 = e;
            if (e < best) {
                best = e;
                bestD = d;
            }
        }
        if (bestD == 0 || at0 < 1.5f || best > at0 * 0.6f) return 0;    // not a clear slide
        return bestD / (float) w;
    }

    private static void push(long now, float shift, float cx) {
        if (pn == N) {
            System.arraycopy(pt, 1, pt, 0, N - 1);
            System.arraycopy(pShift, 1, pShift, 0, N - 1);
            System.arraycopy(pCx, 1, pCx, 0, N - 1);
            pn--;
        }
        pt[pn] = now;
        pShift[pn] = shift;
        pCx[pn] = cx;
        pn++;
    }

    private static void decidePicture(long now) {
        // 1) the picture slid ≥ 25 % of its width within ~0.8 s, steadily one way
        float sum = 0;
        int pos = 0, neg = 0;
        for (int i = 0; i < pn; i++) {
            if (now - pt[i] > 800) continue;
            sum += pShift[i];
            if (pShift[i] > 0) pos++;
            else if (pShift[i] < 0) neg++;
        }
        if (sum > 0.25f && pos >= 3 && neg <= pos / 3) {
            fire(RIGHT, now);
            return;
        }
        if (sum < -0.25f && neg >= 3 && pos <= neg / 3) {
            fire(LEFT, now);
            return;
        }
        // 2) the moving part crossed from one side to the other within ~0.8 s
        float first = -1, last = -1, lo = 2, hi = -1;
        int seen = 0, steps = 0, back = 0;
        float prev = -1;
        for (int i = 0; i < pn; i++) {
            if (now - pt[i] > 800 || pCx[i] < 0) continue;
            float c = pCx[i];
            if (first < 0) first = c;
            last = c;
            lo = Math.min(lo, c);
            hi = Math.max(hi, c);
            if (prev >= 0) {
                if (Math.signum(c - prev) == Math.signum(last - first)) steps++;
                else if (Math.abs(c - prev) > 0.05f) back++;
            }
            prev = c;
            seen++;
        }
        if (seen >= 3 && Math.abs(last - first) > 0.35f && back <= steps / 2)
            fire(last > first ? RIGHT : LEFT, now);
    }

    // ------------------------------------------------------------------ sound

    private static final long[] st = new long[N * 2];
    private static final float[] sPan = new float[N * 2];
    private static int sn;
    private static float panSmooth;

    /** Loudness of the left and right speaker (0..1), ~20 times a second. */
    static synchronized void sound(float left, float right, long now) {
        float loud = (left + right) / 2;
        if (loud < 0.015f) return;                                     // too quiet to tell
        float pan = (right - left) / (right + left + 1e-6f);          // -1 left … +1 right
        panSmooth = panSmooth * 0.5f + pan * 0.5f;
        if (sn == st.length) {
            System.arraycopy(st, 1, st, 0, st.length - 1);
            System.arraycopy(sPan, 1, sPan, 0, st.length - 1);
            sn--;
        }
        st[sn] = now;
        sPan[sn] = panSmooth;
        sn++;
        // swept from one side (|pan| > 0.3) to the other within 1.2 s
        int iLo = -1, iHi = -1;
        for (int i = 0; i < sn; i++) {
            if (now - st[i] > 1200) continue;
            if (iLo < 0 || sPan[i] < sPan[iLo]) iLo = i;
            if (iHi < 0 || sPan[i] > sPan[iHi]) iHi = i;
        }
        if (iLo < 0 || sPan[iLo] > -0.3f || sPan[iHi] < 0.3f) return;
        if (iLo < iHi && iHi >= sn - 3) {
            fire(RIGHT, now);
            sn = 0;
        } else if (iHi < iLo && iLo >= sn - 3) {
            fire(LEFT, now);
            sn = 0;
        }
    }

    // ------------------------------------------------------------------ result

    private static int pending;
    private static long pendingAt, lastFired;
    static final long GAP = 2000;

    private static void fire(int dir, long now) {
        if (now - lastFired < GAP) return;
        pending = dir;
        pendingAt = now;
        pn = 0;                                                        // one movement = one event
    }

    /** The newest movement (RIGHT / LEFT), or NONE. Each one is given only once. */
    static synchronized int poll(long now) {
        int d = pending;
        pending = NONE;
        if (d == NONE || now - pendingAt > 600) return NONE;           // too old: the moment has passed
        lastFired = now;
        return d;
    }

    /** For tests / when following stops. */
    static synchronized void reset() {
        prevGray = null;
        prevProfile = null;
        pn = 0;
        sn = 0;
        panSmooth = 0;
        pending = NONE;
        lastFired = 0;
    }
}
