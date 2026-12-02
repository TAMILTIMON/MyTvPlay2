package com.mytv.player;

import android.media.audiofx.Visualizer;

/**
 * 🎵 The TV's sound → how bright the strip is: pulses with the music, flashes on the beat
 * (a sudden rise above the recent average), stays softly lit when it's quiet.
 * Uses Android's audio visualizer on the TV's output (some TVs don't share their sound with apps).
 */
final class LedSound {
    private LedSound() {
    }

    private static Visualizer vis;
    private static byte[] buf;
    private static volatile boolean ok;
    private static float fast, slow = 0.05f, flash;
    private static int quietTicks;

    static void open() {
        close();
        try {
            vis = new Visualizer(0);                                  // the TV's whole sound output
            int[] range = Visualizer.getCaptureSizeRange();
            int size = Math.max(range[0], Math.min(512, range[1]));
            vis.setCaptureSize(size);
            vis.setEnabled(true);
            buf = new byte[size];
            ok = true;
        } catch (Throwable t) {
            vis = null;
            ok = false;
        }
    }

    static void ensureOpen() {
        if (vis == null) open();
    }

    static void close() {
        if (vis != null) {
            try {
                vis.setEnabled(false);
                vis.release();
            } catch (Throwable ignored) {
            }
        }
        vis = null;
    }

    static boolean available() {
        return ok;
    }

    private static volatile float fed = -1;
    private static volatile long fedAt;

    /** The TV's loudness from screen-follow's stereo sound (used when the visualizer can't hear the TV). */
    static void feed(float level, long now) {
        fed = level;
        raw = level;
        fedAt = now;
    }

    /** Sound is reaching ZH Play (visualizer or screen-follow). */
    static boolean hearing() {
        return ok || System.currentTimeMillis() - fedAt < 2000;
    }

    /** 0.15 (quiet) … 1 (loud, on the beat). 1 when the sound can't be heard (then it doesn't dim). */
    static float intensity() {
        if (vis == null) {
            if (fed >= 0 && System.currentTimeMillis() - fedAt < 500) return next(fed);
            return 1f;
        }
        try {
            if (vis.getWaveForm(buf) != Visualizer.SUCCESS) return 1f;
        } catch (Throwable t) {
            return 1f;
        }
        return next(rms(buf, buf.length));
    }

    /** Loudness 0..1 of an 8-bit waveform (128 = silence). Pure Java. */
    static float rms(byte[] b, int n) {
        double s = 0;
        for (int i = 0; i < n; i++) {
            int v = (b[i] & 255) - 128;
            s += v * v;
        }
        return (float) Math.sqrt(s / Math.max(1, n)) / 128f;
    }

    private static volatile float raw = -1;
    private static volatile boolean beat;

    /** The newest loudness heard (0..1; -1 = nothing heard yet). */
    static float raw() {
        return raw;
    }

    /** The newest step was a beat. */
    static boolean beatNow() {
        return beat;
    }

    /** Loudness for the movie effects when no music mode is on (no pulsing): the visualizer, if open. */
    static float peek() {
        if (vis == null) return System.currentTimeMillis() - fedAt < 500 ? fed : -1;
        try {
            if (vis.getWaveForm(buf) != Visualizer.SUCCESS) return -1;
            return raw = rms(buf, buf.length);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** One step of the pulse / beat logic (called ~15 times a second). Pure Java. */
    static float next(float level) {
        raw = level;
        fast = fast * 0.5f + level * 0.5f;                        // now
        slow = slow * 0.97f + level * 0.03f;                      // the last couple of seconds
        beat = false;
        if (fast > slow * 1.6f && fast > 0.04f && flash < 0.3f) {
            flash = 1f;                                           // a beat
            beat = true;
        } else flash *= 0.72f;
        if (level < 0.004f) quietTicks++;
        else quietTicks = 0;
        if (quietTicks > 20) return 0.25f;                        // silence: softly lit
        float norm = Math.min(1f, fast / Math.max(slow * 2.2f, 0.06f));
        return Math.min(1f, 0.15f + 0.55f * norm + 0.30f * flash);
    }

    /** For tests: start from silence. */
    static void reset() {
        fast = 0;
        slow = 0.05f;
        flash = 0;
        quietTicks = 0;
    }
}
