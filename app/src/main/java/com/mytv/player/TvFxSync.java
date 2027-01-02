package com.mytv.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * Equalizer Pro for the TV's video player, worked from the phone.
 * The phone keeps a copy of the TV's settings (MusicFx.TV, keys "tvfx_…"); the normal Equalizer Pro screen edits
 * it, and every change is sent to the TV (/vfx), which writes them to its own "vfx_…" settings and applies them to
 * the movie that is playing — no screen opens on the TV.
 */
final class TvFxSync {
    private TvFxSync() {
    }

    /** The settings that travel (name → kind: b = on/off, s = text, i = number). */
    static final String[][] KEYS = {{"on", "b"}, {"lim", "b"}, {"bands", "s"}, {"user_cur", "s"}, {"preset", "i"}, {"pre", "i"},
            {"tbass", "i"}, {"ttreble", "i"}, {"lim_th", "i"}, {"bass", "i"}, {"virt", "i"}, {"loud", "i"}, {"rev", "i"}, {"balance", "i"}};

    static volatile String ip = "";
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static volatile boolean sending, again;
    static volatile String lastError = "";
    /** What the TV said last: a film is playing · passthrough is on (effects can't reach Dolby/DTS) · 5.1 → 2.1 boost. */
    static volatile boolean tvPlaying, tvSpdif, tvMix51, heard;
    /** The phone's Equalizer Pro screen: refresh its status line (main thread). */
    static volatile Runnable onResult;

    private static void took(JSONObject r) {
        if (r == null) return;
        if (r.has("playing")) {
            heard = true;
            tvPlaying = r.optBoolean("playing");
            tvSpdif = r.optBoolean("spdif");
            tvMix51 = r.optBoolean("mix51");
        }
    }

    private static void told() {
        Runnable r = onResult;
        if (r != null) H.post(r);
    }

    /** Phone: a sound switch on the TV (mix51 = 5.1 → 2.1 boost, spdif = passthrough). */
    static void setSwitch(final String key, final boolean on) {
        final String to = ip;
        if (to == null || to.isEmpty()) return;
        new Thread(() -> {
            try {
                Map<String, String> p = new HashMap<>();
                p.put(key, on ? "1" : "0");
                JSONObject r = TvClient.post(to, "/vfx", p);
                lastError = r.optBoolean("ok", true) ? "" : r.optString("error", "");
                took(r);
            } catch (Throwable e) {
                lastError = T.t("Couldn't reach the TV");
            }
            told();
        }).start();
    }

    /** All settings of one engine as JSON. */
    static JSONObject state(String pfx) {
        JSONObject o = new JSONObject();
        try {
            for (String[] k : KEYS) {
                String key = pfx + k[0];
                if (!Store.has(key)) continue;
                if ("b".equals(k[1])) o.put(k[0], Store.getBool(key, false));
                else if ("s".equals(k[1])) o.put(k[0], Store.getStr(key, ""));
                else o.put(k[0], Store.getInt(key, 0));
            }
        } catch (Exception ignored) {
        }
        return o;
    }

    /** JSON → one engine's settings. */
    static void write(String pfx, JSONObject o) {
        for (String[] k : KEYS) {
            if (!o.has(k[0])) continue;
            String key = pfx + k[0];
            if ("b".equals(k[1])) Store.putBool(key, o.optBoolean(k[0]));
            else if ("s".equals(k[1])) Store.putStr(key, o.optString(k[0]));
            else Store.putInt(key, o.optInt(k[0]));
        }
    }

    /** Phone: a change was made → send it (soon; changes while sending are sent right after). */
    static void push() {
        if (ip == null || ip.isEmpty()) return;
        H.removeCallbacks(send);
        H.postDelayed(send, 180);
    }

    private static final Runnable send = new Runnable() {
        @Override
        public void run() {
            if (sending) {
                again = true;
                return;
            }
            sending = true;
            final String to = ip;
            final String st = state("tvfx_").toString();
            new Thread(() -> {
                try {
                    Map<String, String> p = new HashMap<>();
                    p.put("s", st);
                    JSONObject r = TvClient.post(to, "/vfx", p);
                    lastError = r.optBoolean("ok", true) ? "" : r.optString("error", "");
                    took(r);
                } catch (TvClient.AuthNeeded e) {
                    lastError = T.t("Pair this phone with the TV first");
                } catch (Throwable e) {
                    lastError = T.t("Couldn't reach the TV");
                }
                sending = false;
                told();
                if (again) {
                    again = false;
                    H.post(send);
                }
            }).start();
        }
    };

    /** Phone: fetch the TV's current settings, then open Equalizer Pro for the TV on this phone. */
    static void open(final Activity a, final String tvIp) {
        if (tvIp == null || tvIp.isEmpty()) {
            UiKit.makeToast(a, T.t("Connect to your TV first"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        ip = tvIp;
        new Thread(() -> {
            String err = null;
            try {
                Map<String, String> p = new HashMap<>();
                p.put("get", "1");
                JSONObject r = TvClient.post(tvIp, "/vfx", p);
                if (r.has("state")) write("tvfx_", r.getJSONObject("state"));
                took(r);
                lastError = "";
            } catch (TvClient.AuthNeeded e) {
                err = T.t("Pair this phone with the TV first");
            } catch (Throwable e) {
                err = T.t("Couldn't read the TV's sound settings — showing the last ones from this phone");
            }
            final String m = err;
            H.post(() -> {
                if (m != null) UiKit.makeToast(a, m, android.widget.Toast.LENGTH_LONG).show();
                PowerEqActivity.openTv(a);
            });
        }).start();
    }

    /** TV: settings from the phone → the video player's equalizer, live. */
    static String receive(String json) {
        try {
            write("vfx_", new JSONObject(json));
            MusicFx.VIDEO.apply();
            return "ok";
        } catch (Throwable e) {
            return "Bad settings";
        }
    }
}
