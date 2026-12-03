package com.mytv.player;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A small QR code maker (byte mode, error correction M or L, versions 1–40), after the well-known
 * public-domain algorithm by Project Nayuki. Pure Java: modules() gives the black / white squares.
 */
final class QrCode {
    final int size;
    private final boolean[][] mod, fn;
    private final int version, ecl;        // ecl: 0 = L, 1 = M

    private static final int[][] ECC = {
            {-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30},
            {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28}};
    private static final int[][] BLOCKS = {
            {-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25},
            {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49}};
    private static final int[] FORMAT_BITS = {1, 0};          // L, M

    /** The QR code for a text (link). Medium error correction when it fits, else low. */
    static QrCode of(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        for (int e : new int[]{1, 0}) {
            for (int v = 1; v <= 40; v++) {
                int cap = dataCodewords(v, e) * 8;
                int need = 4 + (v < 10 ? 8 : 16) + data.length * 8;
                if (need <= cap) return new QrCode(v, e, data);
            }
        }
        throw new IllegalArgumentException("too long for a QR code");
    }

    boolean dark(int x, int y) {
        return x >= 0 && y >= 0 && x < size && y < size && mod[y][x];
    }

    private QrCode(int ver, int e, byte[] data) {
        version = ver;
        ecl = e;
        size = ver * 4 + 17;
        mod = new boolean[size][size];
        fn = new boolean[size][size];
        // data bits
        List<Integer> bits = new ArrayList<>();
        addBits(bits, 4, 4);                                   // byte mode
        addBits(bits, data.length, ver < 10 ? 8 : 16);
        for (byte b : data) addBits(bits, b & 0xFF, 8);
        int cap = dataCodewords(ver, e) * 8;
        addBits(bits, 0, Math.min(4, cap - bits.size()));
        addBits(bits, 0, (8 - bits.size() % 8) % 8);
        for (int pad = 0xEC; bits.size() < cap; pad ^= 0xEC ^ 0x11) addBits(bits, pad, 8);
        byte[] cw = new byte[bits.size() / 8];
        for (int i = 0; i < bits.size(); i++) cw[i >>> 3] |= bits.get(i) << (7 - (i & 7));
        drawFunctionPatterns();
        drawCodewords(addEcc(cw));
        // the best of the 8 masks
        int best = 0, bestPen = Integer.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            applyMask(m);
            drawFormat(m);
            int p = penalty();
            if (p < bestPen) {
                bestPen = p;
                best = m;
            }
            applyMask(m);                                      // undo (XOR)
        }
        applyMask(best);
        drawFormat(best);
    }

    private static void addBits(List<Integer> l, int val, int n) {
        for (int i = n - 1; i >= 0; i--) l.add((val >>> i) & 1);
    }

    private static int rawModules(int ver) {
        int r = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int na = ver / 7 + 2;
            r -= (25 * na - 10) * na - 55;
            if (ver >= 7) r -= 36;
        }
        return r;
    }

    private static int dataCodewords(int ver, int e) {
        return rawModules(ver) / 8 - ECC[e][ver] * BLOCKS[e][ver];
    }

    // ------------------------------------------------------------------ function patterns

    private void set(int x, int y, boolean dark) {
        mod[y][x] = dark;
        fn[y][x] = true;
    }

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        finder(3, 3);
        finder(size - 4, 3);
        finder(3, size - 4);
        int[] al = alignment();
        int n = al.length;
        for (int i = 0; i < n; i++)
            for (int j = 0; j < n; j++)
                if (!(i == 0 && j == 0 || i == 0 && j == n - 1 || i == n - 1 && j == 0)) align(al[i], al[j]);
        drawFormat(0);                                         // reserve (real bits later)
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            long b = ((long) version << 12) | rem;
            for (int i = 0; i < 18; i++) {
                boolean bit = ((b >>> i) & 1) != 0;
                int a = size - 11 + i % 3, c = i / 3;
                set(a, c, bit);
                set(c, a, bit);
            }
        }
    }

    private void finder(int x, int y) {
        for (int dy = -4; dy <= 4; dy++)
            for (int dx = -4; dx <= 4; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dy)), xx = x + dx, yy = y + dy;
                if (xx >= 0 && xx < size && yy >= 0 && yy < size) set(xx, yy, d != 2 && d != 4);
            }
    }

    private void align(int x, int y) {
        for (int dy = -2; dy <= 2; dy++)
            for (int dx = -2; dx <= 2; dx++) set(x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
    }

    private int[] alignment() {
        if (version == 1) return new int[0];
        int n = version / 7 + 2;
        int step = (version == 32) ? 26 : (version * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
        int[] r = new int[n];
        r[0] = 6;
        for (int i = n - 1, pos = size - 7; i >= 1; i--, pos -= step) r[i] = pos;
        return r;
    }

    private void drawFormat(int mask) {
        int data = FORMAT_BITS[ecl] << 3 | mask, rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int b = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(8, i, ((b >>> i) & 1) != 0);
        set(8, 7, ((b >>> 6) & 1) != 0);
        set(8, 8, ((b >>> 7) & 1) != 0);
        set(7, 8, ((b >>> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) set(14 - i, 8, ((b >>> i) & 1) != 0);
        for (int i = 0; i < 8; i++) set(size - 1 - i, 8, ((b >>> i) & 1) != 0);
        for (int i = 8; i < 15; i++) set(8, size - 15 + i, ((b >>> i) & 1) != 0);
        set(8, size - 8, true);                                 // the dark module
    }

    // ------------------------------------------------------------------ error correction (Reed–Solomon)

    private byte[] addEcc(byte[] data) {
        int nb = BLOCKS[ecl][version], eccLen = ECC[ecl][version];
        int raw = rawModules(version) / 8, shortBlocks = nb - raw % nb, shortLen = raw / nb;
        byte[] div = rsDivisor(eccLen);
        List<byte[]> blocks = new ArrayList<>();
        for (int i = 0, k = 0; i < nb; i++) {
            int dl = shortLen - eccLen + (i < shortBlocks ? 0 : 1);
            byte[] dat = new byte[dl];
            System.arraycopy(data, k, dat, 0, dl);
            k += dl;
            byte[] ecc = rsRemainder(dat, div);
            byte[] block = new byte[shortLen + 1];
            System.arraycopy(dat, 0, block, 0, dl);
            System.arraycopy(ecc, 0, block, block.length - eccLen, eccLen);
            if (i < shortBlocks) {                                // short blocks: leave the padding slot out
                byte[] b2 = new byte[shortLen + 1];
                System.arraycopy(dat, 0, b2, 0, dl);
                System.arraycopy(ecc, 0, b2, dl + 1, eccLen);
                block = b2;
            }
            blocks.add(block);
        }
        byte[] out = new byte[raw];
        int k = 0;
        for (int i = 0; i < shortLen + 1; i++)
            for (int j = 0; j < nb; j++)
                if (i != shortLen - eccLen || j >= shortBlocks) out[k++] = blocks.get(j)[i];
        return out;
    }

    private static byte[] rsDivisor(int deg) {
        byte[] r = new byte[deg];
        r[deg - 1] = 1;
        int root = 1;
        for (int i = 0; i < deg; i++) {
            for (int j = 0; j < r.length; j++) {
                r[j] = (byte) mul(r[j] & 0xFF, root);
                if (j + 1 < r.length) r[j] ^= r[j + 1];
            }
            root = mul(root, 0x02);
        }
        return r;
    }

    private static byte[] rsRemainder(byte[] data, byte[] div) {
        byte[] r = new byte[div.length];
        for (byte b : data) {
            int f = (b ^ r[0]) & 0xFF;
            System.arraycopy(r, 1, r, 0, r.length - 1);
            r[r.length - 1] = 0;
            for (int i = 0; i < r.length; i++) r[i] ^= mul(div[i] & 0xFF, f);
        }
        return r;
    }

    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    // ------------------------------------------------------------------ data placement & masks

    private void drawCodewords(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++)
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean up = ((right + 1) & 2) == 0;
                    int y = up ? size - 1 - vert : vert;
                    if (!fn[y][x] && i < data.length * 8) {
                        mod[y][x] = ((data[i >>> 3] >>> (7 - (i & 7))) & 1) != 0;
                        i++;
                    }
                }
        }
    }

    private void applyMask(int m) {
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++) {
                if (fn[y][x]) continue;
                boolean inv;
                switch (m) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                    case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                mod[y][x] ^= inv;
            }
    }

    /** A simple score: long runs, 2×2 blocks, finder-like patterns, dark balance (lower = better). */
    private int penalty() {
        int p = 0;
        for (int pass = 0; pass < 2; pass++)
            for (int a = 0; a < size; a++) {
                int run = 0;
                boolean prev = false;
                int pat = 0;
                for (int b = 0; b < size; b++) {
                    boolean c = pass == 0 ? mod[a][b] : mod[b][a];
                    if (b > 0 && c == prev) {
                        run++;
                        if (run == 5) p += 3;
                        else if (run > 5) p++;
                    } else run = 1;
                    prev = c;
                    pat = ((pat << 1) | (c ? 1 : 0)) & 0x7FF;
                    if (b >= 10 && (pat == 0x5D || pat == 0x5D0)) p += 40;
                }
            }
        for (int y = 0; y < size - 1; y++)
            for (int x = 0; x < size - 1; x++) {
                boolean c = mod[y][x];
                if (c == mod[y][x + 1] && c == mod[y + 1][x] && c == mod[y + 1][x + 1]) p += 3;
            }
        int dark = 0;
        for (boolean[] row : mod) for (boolean c : row) if (c) dark++;
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return p + Math.max(0, k) * 10;
    }

    /** As a picture (scale pixels per square, with a white border). */
    android.graphics.Bitmap bitmap(int scale) {
        int border = 4, n = (size + border * 2) * scale;
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
        b.eraseColor(0xFFFFFFFF);
        int[] row = new int[n];
        for (int y = 0; y < size; y++) {
            java.util.Arrays.fill(row, 0xFFFFFFFF);
            for (int x = 0; x < size; x++)
                if (mod[y][x]) java.util.Arrays.fill(row, (x + border) * scale, (x + border + 1) * scale, 0xFF000000);
            for (int s = 0; s < scale; s++) b.setPixels(row, 0, n, 0, (y + border) * scale + s, n, 1);
        }
        return b;
    }
}
