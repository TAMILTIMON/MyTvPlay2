package com.mytv.player;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * TV: the moving bars of the film's sound, for the phone's Equalizer Pro (the phone asks ~8 times a second while
 * that screen is open; the visualizer closes itself 4 s after the last ask). Listens to the video player's own
 * audio session when a film plays, else to the TV's whole output. Android calls this the "microphone" permission,
 * but only the played sound is read — with the Full remote (ADB) on, ZH Play grants it to itself.
 */
final class TvSpectrum {
    private TvSpectrum() {
    }

    static final int BARS = 48;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static Visualizer vis;
    private static int visSession = -1;
    private static byte[] fft;
    private static volatile long lastAsk;
    private static volatile String why = "";
    private static long grantTried, askedAt;

    static String why() {
        return why;
    }

    /** 48 bars 0..100 (log-spaced ~30 Hz … 16 kHz), or null (see why()). */
    static synchronized int[] bands(Context c) {
        lastAsk = System.currentTimeMillis();
        H.removeCallbacks(idle);
        H.postDelayed(idle, 4000);
        int want = Math.max(0, PlayerActivity.fxSessionNow);
        if (vis == null || visSession != want) open(c, want);
        if (vis == null) return null;
        try {
            if (vis.getFft(fft) != Visualizer.SUCCESS) {
                why = "busy";
                return null;
            }
        } catch (Throwable t) {
            close();
            why = "busy";
            return null;
        }
        int n = fft.length / 2;
        int[] out = new int[BARS];
        for (int i = 0; i < BARS; i++) {
            int a = (int) Math.max(1, Math.round(Math.pow(n, i / (double) BARS)));
            int b = (int) Math.max(a + 1, Math.round(Math.pow(n, (i + 1) / (double) BARS)));
            float m = 0;
            for (int k = a; k < b && k < n; k++) m = Math.max(m, (float) Math.hypot(fft[2 * k], fft[2 * k + 1]));
            out[i] = Math.round(100 * Math.min(1f, (float) (Math.log10(1 + m) / 2.2)));
        }
        why = "";
        return out;
    }

    private static void open(Context c, int session) {
        close();
        if (Build.VERSION.SDK_INT >= 23
                && c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            long now = System.currentTimeMillis();
            if (AdbClient.enabled() && now - grantTried > 60_000) {          // Full remote on: allow it ourselves
                grantTried = now;
                try {
                    AdbClient.shell(c, "pm grant " + c.getPackageName() + " android.permission.RECORD_AUDIO");
                } catch (Throwable ignored) {
                }
            }
            if (c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                // no Full remote: Android's own question on the TV ("Allow"), once every few minutes at most
                if (now - askedAt > 5 * 60_000) {
                    askedAt = now;
                    try {
                        c.startActivity(new android.content.Intent(c, MicPermActivity.class)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION));
                        why = "asked";
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                why = now - askedAt < 60_000 ? "asked" : "permission";
                return;
            }
        }
        for (int s : session > 0 ? new int[]{session, 0} : new int[]{0}) {
            try {
                Visualizer v = new Visualizer(s);
                int[] range = Visualizer.getCaptureSizeRange();
                int size = Math.max(range[0], Math.min(1024, range[1]));
                v.setCaptureSize(size);
                v.setEnabled(true);
                fft = new byte[size];
                vis = v;
                visSession = session;
                return;
            } catch (Throwable ignored) {
            }
        }
        why = "unavailable";                                         // this TV doesn't share its sound with apps
    }

    private static synchronized void close() {
        if (vis != null) {
            try {
                vis.setEnabled(false);
                vis.release();
            } catch (Throwable ignored) {
            }
        }
        vis = null;
        visSession = -1;
    }

    private static final Runnable idle = () -> {
        if (System.currentTimeMillis() - lastAsk >= 3500) close();
    };
}
