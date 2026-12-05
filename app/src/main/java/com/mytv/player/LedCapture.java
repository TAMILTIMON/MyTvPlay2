package com.mytv.player;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;

import java.nio.ByteBuffer;

/**
 * 💡 Screen follow: a tiny live copy of the whole TV screen (64×36) — so the LED strip follows any app,
 * not only ZH Play's player — and, on Android 10+, the TV's sound in stereo (left / right speaker),
 * so a sound moving across the room moves the light too.
 * Apps that protect their videos (Netflix, Prime…) show black here: then the strip keeps its last colour.
 */
final class LedCapture {
    private LedCapture() {
    }

    static final int W = 64, H = 36;
    /** The copy is made at this size; the lights use a 64×36 version of it, the AI scene engine the whole of it. */
    static final int BW = 224, BH = 126;
    private static int[] big;

    private static MediaProjection projection;
    private static VirtualDisplay display;
    private static ImageReader reader;
    private static HandlerThread thread;
    private static volatile boolean active;
    private static volatile boolean soundActive;
    private static Thread audioThread;
    private static long lastFrame;

    /** The screen is being followed right now. */
    static boolean active() {
        return active;
    }

    /** The TV's stereo sound is being heard right now. */
    static boolean soundActive() {
        return soundActive;
    }

    /** Switched on in the LED strip screen (Android asks permission again after a restart). */
    static boolean wanted() {
        return Store.getBool("led_screen", false);
    }

    /** Starts from the permission Android gave (called by LedService, already in the foreground). */
    static synchronized void start(Context c, int code, Intent data) {
        stop();
        if (Build.VERSION.SDK_INT < 21 || data == null) return;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) c.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) return;
            thread = new HandlerThread("led-screen");
            thread.start();
            Handler h = new Handler(thread.getLooper());
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    active = false;                                 // stopped by Android / another screen cast
                    soundActive = false;
                }
            }, h);
            reader = ImageReader.newInstance(BW, BH, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(r -> frame(r), h);
            int dpi = Math.max(1, c.getResources().getDisplayMetrics().densityDpi * BW
                    / Math.max(1, c.getResources().getDisplayMetrics().widthPixels));
            display = projection.createVirtualDisplay("ZHPlayLed", BW, BH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, h);
            active = true;
            startSound(c);
        } catch (Throwable t) {
            stop();
        }
    }

    static synchronized void stop() {
        active = false;
        soundActive = false;
        Thread a = audioThread;
        audioThread = null;
        if (a != null) a.interrupt();
        try {
            if (display != null) display.release();
        } catch (Throwable ignored) {
        }
        display = null;
        try {
            if (reader != null) reader.close();
        } catch (Throwable ignored) {
        }
        reader = null;
        try {
            if (projection != null) projection.stop();
        } catch (Throwable ignored) {
        }
        projection = null;
        if (thread != null) thread.quitSafely();
        thread = null;
    }

    // ------------------------------------------------------------------ picture

    private static int[] px = new int[W * H];

    private static void frame(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            long now = System.currentTimeMillis();
            if (now - lastFrame < 66) return;                       // ~15 a second is plenty
            lastFrame = now;
            Image.Plane p = img.getPlanes()[0];
            ByteBuffer b = p.getBuffer();
            int ps = p.getPixelStride(), rs = p.getRowStride();
            int iw = img.getWidth(), ih = img.getHeight();
            int w = Math.min(W, iw), h = Math.min(H, ih);
            if (px.length != w * h) px = new int[w * h];
            boolean anyLight = false;
            for (int y = 0; y < h; y++)                              // 64×36 for the lights (every few pixels)
                for (int x = 0; x < w; x++) {
                    int o = (y * ih / h) * rs + (x * iw / w) * ps;
                    int rr = b.get(o) & 255, gg = b.get(o + 1) & 255, bb = b.get(o + 2) & 255;
                    if ((rr | gg | bb) > 2) anyLight = true;
                    px[y * w + x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
                }
            if (anyLight) LedSync.screenFrame(px, w, h, now);     // all black = protected video: keep the last colour
            if (anyLight && LedSync.aiWanted() && LedAi.due(now)) {   // 🧠 the whole copy for the AI scene engine
                if (big == null || big.length != iw * ih) big = new int[iw * ih];   // reused: no new memory each time
                for (int y = 0; y < ih; y++)
                    for (int x = 0; x < iw; x++) {
                        int o = y * rs + x * ps;
                        big[y * iw + x] = 0xFF000000 | ((b.get(o) & 255) << 16) | ((b.get(o + 1) & 255) << 8) | (b.get(o + 2) & 255);
                    }
                LedSync.aiScreen(big, iw, ih);
            }
        } catch (Throwable ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    // ------------------------------------------------------------------ sound (left / right)

    @SuppressLint("MissingPermission")
    private static void startSound(Context c) {
        if (Build.VERSION.SDK_INT < 29 || projection == null) return;
        if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        final AudioRecord rec;
        try {
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(44100)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();
            int min = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(Math.max(min, 8820))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            rec.startRecording();
        } catch (Throwable t) {
            return;                                                  // this TV doesn't share its sound
        }
        soundActive = true;
        Thread t = new Thread(() -> {
            short[] buf = new short[4410];                           // 2 × 2205 = 50 ms of stereo
            try {
                while (!Thread.currentThread().isInterrupted() && active) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n <= 0) {
                        if (n < 0) break;
                        continue;
                    }
                    float[] lr = leftRight(buf, n);
                    long now = System.currentTimeMillis();
                    LedMotion.sound(lr[0], lr[1], now);
                    LedSound.feed(Math.max(lr[0], lr[1]), now);
                }
            } catch (Throwable ignored) {
            } finally {
                soundActive = false;
                try {
                    rec.stop();
                } catch (Throwable ignored) {
                }
                rec.release();
            }
        }, "led-sound");
        audioThread = t;
        t.start();
    }

    /** Loudness 0..1 of the left and right channel (interleaved 16-bit). Pure Java. */
    static float[] leftRight(short[] b, int n) {
        double l = 0, r = 0;
        int frames = n / 2;
        for (int i = 0; i + 1 < n; i += 2) {
            l += (double) b[i] * b[i];
            r += (double) b[i + 1] * b[i + 1];
        }
        frames = Math.max(1, frames);
        return new float[]{(float) (Math.sqrt(l / frames) / 32768), (float) (Math.sqrt(r / frames) / 32768)};
    }
}
