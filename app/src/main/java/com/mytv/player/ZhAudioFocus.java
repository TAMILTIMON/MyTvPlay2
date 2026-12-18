package com.mytv.player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Calls and other apps' sound pause ZH Play — for every player in the app (video player, ZH Browser's web
 * videos and songs, music…), like any good media app:
 *  · a call (ringing, phone call, WhatsApp / Meet / any app call) → paused; it continues by itself after the call;
 *  · another app starts playing → paused (and stays paused);
 *  · a short sound (a notification, navigation) → the volume goes down for a moment.
 * Two ways to notice, so it works on every phone: Android's audio focus, and the phone's call state
 * (checked once a second while something plays — no permission needed).
 * Only what ZH Play paused itself is continued — never something you paused.
 */
final class ZhAudioFocus {
    private ZhAudioFocus() {
    }

    /** A player of the app. All calls on the main thread. */
    interface Player {
        void pause();

        void resume();

        /** Lower the volume for a moment (true) / back to normal (false). */
        void duck(boolean on);
    }

    private static final Map<String, Player> players = new LinkedHashMap<>();   // registered (playing or paused by us)
    private static final Set<String> playing = new HashSet<>();
    private static final Set<String> pausedByUs = new HashSet<>();
    private static final Set<String> ownFocus = new HashSet<>();                 // handles audio focus itself (music)
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static AudioManager am;
    private static Context app;
    private static Object request;                                               // AudioFocusRequest (API 26+)
    private static boolean held, ducked, callPaused, watching;
    /** The phone was seen NOT in a call since playing started — only a call that starts after that pauses. */
    private static boolean sawNoCall;
    /** A page in ZH Browser is using the microphone (Meet, WhatsApp Web, Discord…): its own call mode isn't a phone call. */
    private static volatile boolean selfCall;

    static void selfCall(boolean on) {
        selfCall = on;
    }
    private static long normalSince;

    /** Pause for calls and other apps' sound. */
    static boolean enabled() {
        return Store.getBool("af_pause", true);
    }

    /** Continue by itself after a call / a short interruption. */
    static boolean resumeAfter() {
        return Store.getBool("af_resume", true);
    }

    /** A player started (or continued) playing. ownsFocus = it asks Android for audio focus itself. */
    static synchronized void playing(Context c, String id, Player p, boolean ownsFocus) {
        if (c != null && app == null) {
            app = c.getApplicationContext();
            am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        }
        players.put(id, p);
        playing.add(id);
        pausedByUs.remove(id);
        if (ownsFocus) ownFocus.add(id);
        else ownFocus.remove(id);
        if (!enabled()) return;
        if (!ownsFocus) take();
        watch();
    }

    /** The player paused or stopped by itself / by you. */
    static synchronized void paused(String id) {
        playing.remove(id);
        if (pausedByUs.contains(id)) return;                     // paused by a call: wait to continue it
        players.remove(id);
        maybeRelease();
    }

    /** The player is gone (screen closed). */
    static synchronized void gone(String id) {
        playing.remove(id);
        pausedByUs.remove(id);
        players.remove(id);
        ownFocus.remove(id);
        maybeRelease();
    }

    private static void maybeRelease() {
        boolean needFocus = false;
        for (String id : players.keySet()) if (!ownFocus.contains(id)) needFocus = true;
        if (!needFocus) release();
    }

    // ------------------------------------------------------------------ audio focus

    private static final AudioManager.OnAudioFocusChangeListener LISTENER = change -> MAIN.post(() -> onFocus(change));

    private static void take() {
        if (held || am == null) return;
        try {
            int r;
            if (Build.VERSION.SDK_INT >= 26) {
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                        .setOnAudioFocusChangeListener(LISTENER, MAIN)
                        .setWillPauseWhenDucked(false)
                        .build();
                request = req;
                r = am.requestAudioFocus(req);
            } else {
                //noinspection deprecation
                r = am.requestAudioFocus(LISTENER, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            held = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Throwable ignored) {
        }
    }

    private static void release() {
        if (!held || am == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && request != null) am.abandonAudioFocusRequest((AudioFocusRequest) request);
            else //noinspection deprecation
                am.abandonAudioFocus(LISTENER);
        } catch (Throwable ignored) {
        }
        held = false;
    }

    private static synchronized void onFocus(int change) {
        if (!enabled()) return;
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:                    // another app plays now: pause and stay paused
                held = false;
                pauseAll(false, false);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:          // a call, a voice note…: pause, continue afterwards
                pauseAll(true, false);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: // a notification sound: quieter for a moment
                duckAll(true);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                duckAll(false);
                if (!inCall()) resumeAll(false);
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ calls (every phone, any calling app)

    /** Ringing, in a phone call, or in an app call (WhatsApp, Meet…). */
    private static boolean inCall() {
        if (am == null) return false;
        try {
            int m = am.getMode();
            if (m == AudioManager.MODE_IN_COMMUNICATION && selfCall) return false;   // ZH Browser's own web call
            return m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void watch() {
        if (watching) return;
        watching = true;
        sawNoCall = false;                                          // must see "no call" first (a phone stuck in call mode never pauses)
        MAIN.postDelayed(WATCH, 1000);
    }

    private static final Runnable WATCH = new Runnable() {
        @Override
        public void run() {
            synchronized (ZhAudioFocus.class) {
                if (players.isEmpty()) {                            // nothing playing or waiting: stop checking
                    watching = false;
                    callPaused = false;
                    return;
                }
                if (enabled()) {
                    boolean call = inCall();
                    if (!call) sawNoCall = true;
                    if (call) {
                        normalSince = 0;
                        // only a call that STARTS while something plays — not one already going on when you pressed
                        // play (you chose to play), and not a phone whose call mode got stuck after a call
                        if (!callPaused && !playing.isEmpty() && sawNoCall) {
                            callPaused = true;
                            pauseAll(true, true);
                            toast(T.t("Paused for the call — it continues after the call"));
                        }
                    } else if (callPaused) {
                        long now = System.currentTimeMillis();
                        if (normalSince == 0) normalSince = now;
                        if (now - normalSince > 1500) {             // the call really ended
                            callPaused = false;
                            normalSince = 0;
                            resumeAll(true);
                        }
                    }
                }
            }
            MAIN.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------ the players

    /** includeOwn: also the players that handle audio focus themselves (only for calls). */
    private static void pauseAll(boolean continueLater, boolean includeOwn) {
        List<String> ids = new ArrayList<>(playing);
        for (String id : ids) {
            Player p = players.get(id);
            if (p == null || (!includeOwn && ownFocus.contains(id))) continue;
            if (continueLater) pausedByUs.add(id);
            try {
                p.pause();
            } catch (Throwable ignored) {
            }
        }
        if (!continueLater) pausedByUs.removeAll(ids);
    }

    private static void resumeAll(boolean afterCall) {
        if (pausedByUs.isEmpty()) return;
        List<String> ids = new ArrayList<>(pausedByUs);
        pausedByUs.clear();
        if (!resumeAfter()) {                                     // stay paused: forget them
            for (String id : ids) if (!playing.contains(id)) players.remove(id);
            maybeRelease();
            return;
        }
        for (String id : ids) {
            Player p = players.get(id);
            if (p == null) continue;
            try {
                p.resume();
            } catch (Throwable ignored) {
            }
        }
        if (afterCall) toast(T.t("Continuing after the call"));
    }

    private static void duckAll(boolean on) {
        if (ducked == on) return;
        ducked = on;
        for (String id : new ArrayList<>(playing)) {
            Player p = players.get(id);
            if (p == null || ownFocus.contains(id)) continue;
            try {
                p.duck(on);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void toast(String msg) {
        if (app == null) return;
        try {
            Toast.makeText(app, UiKit.noEmoji(msg), Toast.LENGTH_SHORT).show();   // a plain toast works from the background too
        } catch (Throwable ignored) {
        }
    }
}
