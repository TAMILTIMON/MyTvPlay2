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

    // ---- stepping aside for protected videos (YouTube, Netflix…)
    // A screen copy is a display without copy protection. Protected videos check every display, so while
    // screen follow is on, YouTube's video itself turns black on the TV. When the copy sees no video while
    // sound is playing, the copy pauses (YouTube shows again) and comes back when the video stops.
    private static volatile boolean paused;
    private static volatile long blackSince, quietSince, pausedAt, nextPeek, peekUntil;
    private static long peekGap = 30000;
    private static Context app;
    private static Handler handler;
    private static int dpi;

    /** Screen follow has paused itself so a protected video can show. */
    static boolean paused() {
        return paused;
    }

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
            dpi = Math.max(1, c.getResources().getDisplayMetrics().densityDpi * BW
                    / Math.max(1, c.getResources().getDisplayMetrics().widthPixels));
            app = c.getApplicationContext();
            handler = h;
            paused = false;
            blackSince = 0;
            peekGap = 30000;
            display = projection.createVirtualDisplay("ZHPlayLed", BW, BH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, h);
            active = true;
            h.postDelayed(WATCH, 2000);
            startSound(c);
        } catch (Throwable t) {
            stop();
        }
    }

    static synchronized void stop() {
        active = false;
        soundActive = false;
        paused = false;
        if (handler != null) handler.removeCallbacks(WATCH);
        handler = null;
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

    // ------------------------------------------------------------------ stepping aside

    private static boolean soundPlaying() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    private static final Runnable WATCH = new Runnable() {
        @Override
        public void run() {
            Handler h = handler;
            if (!active || h == null) return;
            try {
                long now = System.currentTimeMillis();
                boolean sound = soundPlaying();
                if (sound) quietSince = 0;
                else if (quietSince == 0) quietSince = now;
                if (!LedSync.yieldOn()) {
                    if (paused) resume();
                } else if (!paused) {
                    if (peekUntil != 0 && now >= peekUntil) {        // looked: still black → step aside again, look later
                        peekUntil = 0;
                        peekGap = Math.min(300000, peekGap * 2);
                        pause(now);
                    } else if (peekUntil == 0 && blackSince != 0 && now - blackSince > 4000 && sound
                            && !LedSync.playerOnScreen()) {                // (ZH Play's own videos aren't copy-protected)
                        pause(now);                                  // no video in the copy + sound playing = a protected video
                    }
                } else {
                    if ((quietSince != 0 && now - quietSince > 4000) || LedSync.playerOnScreen()) {
                        peekGap = 30000;                             // the video stopped / ZH Play's player is up: follow again
                        resume();
                    } else if (now >= nextPeek) {                    // a short look: is a normal video on screen now?
                        resume();
                        peekUntil = now + 1500;
                        blackSince = now;
                    }
                }
            } catch (Throwable ignored) {
            }
            h.postDelayed(this, paused || peekUntil != 0 ? 500 : 2000);
        }
    };

    private static synchronized void pause(long now) {
        if (paused || display == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 34) display.setSurface(null);   // Android 14+: a copy can't be made twice
            else {
                display.release();
                display = null;
            }
            paused = true;
            pausedAt = now;
            nextPeek = now + peekGap;
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void resume() {
        if (!paused || projection == null || reader == null) return;
        try {
            if (display != null) display.setSurface(reader.getSurface());
            else display = projection.createVirtualDisplay("ZHPlayLed", BW, BH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
            paused = false;
            blackSince = 0;
        } catch (Throwable t) {
            paused = false;
            active = false;                                          // Android won't give a new copy: ask again in the LED screen
        }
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
            if (paused) return;                                      // (a last frame while pausing)
            for (int y = 0; y < h; y++)                              // 64×36 for the lights (every few pixels)
                for (int x = 0; x < w; x++) {
                    int o = (y * ih / h) * rs + (x * iw / w) * ps;
                    int rr = b.get(o) & 255, gg = b.get(o + 1) & 255, bb = b.get(o + 2) & 255;
                    if ((rr | gg | bb) > 2) anyLight = true;
                    px[y * w + x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
                }
            if (anyLight) LedSync.screenFrame(px, w, h, now);     // all black = protected video: keep the last colour
            else LedSync.screenBlack(now);
            if (anyLight && LedSync.screenHasVideo(px)) {
                blackSince = 0;
                if (now < peekUntil) {                               // a look while paused: the video is visible now → stay on
                    peekUntil = 0;
                    peekGap = 30000;
                }
            } else if (blackSince == 0) blackSince = now;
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
