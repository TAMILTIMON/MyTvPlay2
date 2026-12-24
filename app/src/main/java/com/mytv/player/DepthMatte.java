package com.mytv.player;

import java.util.ArrayDeque;

/**
 * Clean edges for the depth effect (person in front of the clock). The AI gives only a rough, blurry person
 * mask; drawn over the clock that shows as a ghost halo of the old background and blocky / jagged outlines.
 * This snaps the mask to the photo's real edges and cleans the colours at the rim:
 *  1. stray blobs the AI marked by mistake are dropped (only the person-sized pieces stay);
 *  2. a colour guided filter (He, Sun &amp; Tang) moves the mask's edge onto the photo's colour edges —
 *     worked out at low resolution, then applied at full resolution with the full photo as the guide
 *     ("fast guided filter"), so hair / shoulders follow the picture, not the AI's 256-px grid;
 *  3. rim pixels get the person's own colour (from the nearby solid inside), not the background blended in,
 *     so no light / dark fringe shows over the clock.
 * Pure Java (no Android) so it can be tested anywhere; ~20 MB at 1920×1080.
 */
final class DepthMatte {
    private DepthMatte() {
    }

    /**
     * conf: AI confidence 0..1 at low res (lw×lh); low: the photo at low res (ARGB); full: the photo at
     * full res (W×H, ARGB). Returns the finished person layer: full-res ARGB pixels, transparent outside.
     */
    static int[] cutout(float[] conf, int[] low, int lw, int lh, int[] full, int W, int H) {
        float[] p = conf.clone();
        dropStrays(p, lw, lh);
        int n = lw * lh;
        float[] R = new float[n], G = new float[n], B = new float[n];
        for (int i = 0; i < n; i++) {
            int c = low[i];
            R[i] = ((c >> 16) & 255) / 255f;
            G[i] = ((c >> 8) & 255) / 255f;
            B[i] = (c & 255) / 255f;
        }
        int r = Math.max(2, Math.round(Math.min(lw, lh) / 135f));      // ~4 px at 960×540
        float[][] ab = guidedCoeffs(R, G, B, p, lw, lh, r, 1e-4f);

        // the matte at low res too: used to find the person's own rim colours
        float[] aLow = new float[n];
        for (int i = 0; i < n; i++) aLow[i] = curve(ab[0][i] * R[i] + ab[1][i] * G[i] + ab[2][i] * B[i] + ab[3][i]);
        int[] fg = foregroundColours(R, G, B, aLow, lw, lh, r + 2);

        int[] out = new int[W * H];
        float sx = (float) lw / W, sy = (float) lh / H;
        for (int y = 0; y < H; y++) {
            float fy = Math.max(0, Math.min(lh - 1.001f, (y + 0.5f) * sy - 0.5f));
            int y0 = (int) fy;
            float ty = fy - y0;
            for (int x = 0; x < W; x++) {
                float fx = Math.max(0, Math.min(lw - 1.001f, (x + 0.5f) * sx - 0.5f));
                int x0 = (int) fx;
                float tx = fx - x0;
                int i00 = y0 * lw + x0, i01 = i00 + 1, i10 = i00 + lw, i11 = i10 + 1;
                float w00 = (1 - tx) * (1 - ty), w01 = tx * (1 - ty), w10 = (1 - tx) * ty, w11 = tx * ty;
                int c = full[y * W + x];
                float cr = ((c >> 16) & 255) / 255f, cg = ((c >> 8) & 255) / 255f, cb = (c & 255) / 255f;
                float q = 0;
                for (int k = 0; k < 4; k++) {
                    float[] a = ab[k];
                    float v = a[i00] * w00 + a[i01] * w01 + a[i10] * w10 + a[i11] * w11;
                    q += k == 0 ? v * cr : k == 1 ? v * cg : k == 2 ? v * cb : v;
                }
                int al = Math.round(255 * curve(q));
                if (al <= 2) continue;                              // transparent
                if (al >= 250) {
                    out[y * W + x] = 0xFF000000 | (c & 0xFFFFFF);
                    continue;
                }
                // rim: the person's own colour from inside, not the background showing through
                int f = fg[(Math.round(fy)) * lw + Math.round(fx)];
                out[y * W + x] = (al << 24) | (f & 0xFFFFFF);
            }
        }
        return out;
    }

    /** Guided-filter output → alpha with a crisp but smooth edge at 0.5. */
    static float curve(float q) {
        float v = (q - 0.32f) / 0.36f;
        if (v <= 0) return 0;
        if (v >= 1) return 1;
        return v * v * (3 - 2 * v);
    }

    /** Removes pieces of the mask much smaller than the biggest one (the AI's mistakes in the background). */
    static void dropStrays(float[] p, int w, int h) {
        int n = w * h;
        int[] lab = new int[n];
        int[] size = new int[n / 4 + 2];
        int next = 0, best = 0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int s = 0; s < n; s++) {
            if (lab[s] != 0 || p[s] < 0.5f) continue;
            if (++next >= size.length) size = java.util.Arrays.copyOf(size, size.length * 2);
            int cnt = 0;
            lab[s] = next;
            q.add(s);
            while (!q.isEmpty()) {
                int i = q.poll();
                cnt++;
                int x = i % w, y = i / w;
                if (x > 0) cnt += push(p, lab, q, i - 1, next);
                if (x < w - 1) cnt += push(p, lab, q, i + 1, next);
                if (y > 0) cnt += push(p, lab, q, i - w, next);
                if (y < h - 1) cnt += push(p, lab, q, i + w, next);
            }
            size[next] = cnt;
            best = Math.max(best, cnt);
        }
        if (next <= 1) return;
        int min = Math.max(1, best / 25);                     // keep pieces ≥ 4 % of the person (a 2nd person stays)
        boolean[] drop = new boolean[next + 1];
        for (int l = 1; l <= next; l++) drop[l] = size[l] < min;
        for (int i = 0; i < n; i++) if (lab[i] != 0 && drop[lab[i]]) p[i] = 0;
    }

    private static int push(float[] p, int[] lab, ArrayDeque<Integer> q, int j, int l) {
        if (lab[j] != 0 || p[j] < 0.5f) return 0;
        lab[j] = l;
        q.add(j);
        return 0;
    }

    /** Colour guided filter coefficients (a_r, a_g, a_b, b) per pixel, already box-averaged. */
    static float[][] guidedCoeffs(float[] R, float[] G, float[] B, float[] p, int w, int h, int r, float eps) {
        int n = w * h;
        float[] mR = box(R, w, h, r), mG = box(G, w, h, r), mB = box(B, w, h, r), mP = box(p, w, h, r);
        float[] t = new float[n];
        float[] mRP = box(mul(R, p, t), w, h, r), mGP = box(mul(G, p, t), w, h, r), mBP = box(mul(B, p, t), w, h, r);
        float[] vRR = box(mul(R, R, t), w, h, r), vRG = box(mul(R, G, t), w, h, r), vRB = box(mul(R, B, t), w, h, r);
        float[] vGG = box(mul(G, G, t), w, h, r), vGB = box(mul(G, B, t), w, h, r), vBB = box(mul(B, B, t), w, h, r);
        float[] ar = new float[n], ag = new float[n], ab = new float[n], bb = new float[n];
        for (int i = 0; i < n; i++) {
            float cR = mRP[i] - mR[i] * mP[i], cG = mGP[i] - mG[i] * mP[i], cB = mBP[i] - mB[i] * mP[i];
            float rr = vRR[i] - mR[i] * mR[i] + eps, rg = vRG[i] - mR[i] * mG[i], rb = vRB[i] - mR[i] * mB[i];
            float gg = vGG[i] - mG[i] * mG[i] + eps, gb = vGB[i] - mG[i] * mB[i], b2 = vBB[i] - mB[i] * mB[i] + eps;
            // inverse of the symmetric 3×3 covariance
            float i00 = gg * b2 - gb * gb, i01 = gb * rb - rg * b2, i02 = rg * gb - gg * rb;
            float i11 = rr * b2 - rb * rb, i12 = rb * rg - rr * gb, i22 = rr * gg - rg * rg;
            float det = rr * i00 + rg * i01 + rb * i02;
            if (Math.abs(det) < 1e-12f) {
                bb[i] = mP[i];
                continue;
            }
            float a0 = (i00 * cR + i01 * cG + i02 * cB) / det;
            float a1 = (i01 * cR + i11 * cG + i12 * cB) / det;
            float a2 = (i02 * cR + i12 * cG + i22 * cB) / det;
            ar[i] = a0;
            ag[i] = a1;
            ab[i] = a2;
            bb[i] = mP[i] - a0 * mR[i] - a1 * mG[i] - a2 * mB[i];
        }
        return new float[][]{box(ar, w, h, r), box(ag, w, h, r), box(ab, w, h, r), box(bb, w, h, r)};
    }

    /** The person's own colour near every pixel: average of nearby pixels weighted by how surely they are person. */
    static int[] foregroundColours(float[] R, float[] G, float[] B, float[] a, int w, int h, int r) {
        int n = w * h;
        float[] wt = new float[n], t = new float[n];
        for (int i = 0; i < n; i++) {
            float v = a[i] > 0.9f ? a[i] * a[i] * a[i] * a[i] : 0;          // only the solid inside counts
            wt[i] = v;
        }
        float[] sw = box(wt, w, h, r);
        float[] sr = box(mul(R, wt, t), w, h, r), sg = box(mul(G, wt, t), w, h, r), sb = box(mul(B, wt, t), w, h, r);
        int[] o = new int[n];
        for (int i = 0; i < n; i++) {
            float cr = R[i], cg = G[i], cb = B[i];
            if (sw[i] > 1e-4f) {
                cr = sr[i] / sw[i];
                cg = sg[i] / sw[i];
                cb = sb[i] / sw[i];
            }
            o[i] = 0xFF000000 | (c8(cr) << 16) | (c8(cg) << 8) | c8(cb);
        }
        return o;
    }

    private static int c8(float v) {
        return Math.max(0, Math.min(255, Math.round(v * 255)));
    }

    private static float[] mul(float[] a, float[] b, float[] o) {
        for (int i = 0; i < a.length; i++) o[i] = a[i] * b[i];
        return o;
    }

    /** Mean over a (2r+1)² square, edges handled by counting only pixels inside. */
    static float[] box(float[] s, int w, int h, int r) {
        float[] tmp = new float[w * h], o = new float[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            double acc = 0;
            for (int x = 0; x <= Math.min(r, w - 1); x++) acc += s[row + x];
            for (int x = 0; x < w; x++) {
                int lo = Math.max(0, x - r), hi = Math.min(w - 1, x + r);
                tmp[row + x] = (float) (acc / (hi - lo + 1));
                if (x + r + 1 < w) acc += s[row + x + r + 1];
                if (x - r >= 0) acc -= s[row + x - r];
            }
        }
        for (int x = 0; x < w; x++) {
            double acc = 0;
            for (int y = 0; y <= Math.min(r, h - 1); y++) acc += tmp[y * w + x];
            for (int y = 0; y < h; y++) {
                int lo = Math.max(0, y - r), hi = Math.min(h - 1, y + r);
                o[y * w + x] = (float) (acc / (hi - lo + 1));
                if (y + r + 1 < h) acc += tmp[(y + r + 1) * w + x];
                if (y - r >= 0) acc -= tmp[(y - r) * w + x];
            }
        }
        return o;
    }
}
