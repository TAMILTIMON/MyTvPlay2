package com.mytv.player;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 🐞 Crash logs: why ZH Play closed, kept for the last 15 times — to read, copy or share.
 *
 *  • A Java crash: the full error (caught by App's crash handler).
 *  • Closed by itself while on screen or while a video played (a crash inside the video engine, or
 *    Android stopping it): noticed on the next start, with ZH Play's own recent system log.
 *  • "Save log now": the recent log at any moment (e.g. right after something went wrong).
 */
final class CrashLog {
    private CrashLog() {
    }

    private static final String KEY = "crash_log";
    private static Context app;

    /** Called once at app start. */
    static void init(Context c) {
        app = c.getApplicationContext();
    }
    private static final int MAX = 15;

    /** Adds one entry (newest first). */
    static synchronized void record(String type, String text) {
        try {
            JSONArray old = list();
            JSONArray a = new JSONArray();
            JSONObject e = new JSONObject();
            e.put("t", System.currentTimeMillis());
            e.put("type", type);
            e.put("ver", app == null ? "?" : Updater.installedName(app));
            e.put("dev", Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            e.put("text", text.length() > 14000 ? text.substring(0, 14000) + "\n…" : text);
            a.put(e);
            for (int i = 0; i < old.length() && a.length() < MAX; i++) a.put(old.get(i));
            Store.putStr(KEY, a.toString());
        } catch (Throwable ignored) {
        }
    }

    static JSONArray list() {
        try {
            return new JSONArray(Store.getStr(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static int count() {
        return list().length();
    }

    static void clear() {
        Store.putStr(KEY, "[]");
    }

    /** One entry as plain text (for copying / sharing). */
    static String asText(JSONObject e) {
        return "ZH Play — " + e.optString("type") + "\n"
                + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(e.optLong("t"))) + "\n"
                + "Version: " + e.optString("ver") + "\n"
                + "Device: " + e.optString("dev") + "\n\n"
                + e.optString("text");
    }

    static String allText() {
        StringBuilder sb = new StringBuilder();
        JSONArray a = list();
        for (int i = 0; i < a.length(); i++) {
            JSONObject e = a.optJSONObject(i);
            if (e == null) continue;
            if (sb.length() > 0) sb.append("\n\n==========\n\n");
            sb.append(asText(e));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ the Java crash handler

    /** Full details of a crash (called from App's crash handler, before the app closes). */
    static void javaCrash(Thread th, Throwable ex) {
        StringBuilder sb = new StringBuilder();
        sb.append("Thread: ").append(th == null ? "?" : th.getName()).append('\n');
        Context top = App.top();
        if (top != null) sb.append("Screen: ").append(top.getClass().getSimpleName()).append('\n');
        sb.append('\n');
        java.io.StringWriter sw = new java.io.StringWriter();
        ex.printStackTrace(new java.io.PrintWriter(sw));
        sb.append(sw);
        Store.putBool("crash_java", true);                      // next start: don't count it twice
        record("Crash", sb.toString());
    }

    // ------------------------------------------------------------------ closed without a Java crash

    /** ZH Play is on screen / a video is playing (if the app dies now, it wasn't the user closing it). */
    static void alive(String what, boolean on) {
        Store.putBool("alive_" + what, on);
    }

    /** At app start: did the last run end suddenly? Then save why (as far as Android tells). */
    static void checkLastRun(Context c) {
        boolean javaCrash = Store.getBool("crash_java", false);
        boolean player = Store.getBool("alive_player", false), screen = Store.getBool("alive_screen", false);
        Store.putBool("crash_java", false);
        alive("player", false);
        alive("screen", false);
        String ver = Updater.installedName(c), lastVer = Store.getStr("crash_ver", ver);
        Store.putStr("crash_ver", ver);
        if (!ver.equals(lastVer)) return;                        // just updated: the installer closed it, not a crash
        if (javaCrash || (!player && !screen)) return;
        StringBuilder sb = new StringBuilder();
        String why = exitReason(c);
        String wl = why.toLowerCase(java.util.Locale.ROOT);
        if (wl.contains("webview") && (wl.contains("install") || wl.contains("package"))) {
            // Not a ZH Play crash: Android closes every app that shows web pages while it updates WebView
            sb.append("Android closed ZH Play because it was updating “Android System WebView” (the part that shows web pages). ")
                    .append("Every app using it is closed during that update. This is not a ZH Play crash — once the update finishes it stops.\n")
                    .append("Tip: let the Play Store finish its updates on the TV (or turn off auto-update while watching).\n");
            sb.append("\nAndroid says: ").append(why).append('\n');
            record("Closed by Android (WebView update)", sb.toString());
            return;
        }
        sb.append(player ? "ZH Play closed by itself while a video was playing.\n" : "ZH Play closed by itself while it was on the screen.\n");
        sb.append("(No Java error — usually a crash inside the video engine, or Android stopping the app.)\n");
        if (!why.isEmpty()) sb.append("\nAndroid says: ").append(why).append('\n');
        else if (Build.VERSION.SDK_INT >= 30) sb.append("\nAndroid didn't record a reason for this close.\n");
        sb.append("\n--- Recent log ---\n").append(logcat(3000));
        record(player ? "Closed while playing" : "Closed unexpectedly", sb.toString());
    }

    /** Android 11+: the system's own record of why the app last ended. */
    private static String exitReason(Context c) {
        if (Build.VERSION.SDK_INT < 30) return "";
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<android.app.ApplicationExitInfo> l = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 15);
            if (l == null || l.isEmpty()) return "";
            // The list also has the browser's page-engine helpers ("isolated" processes); the app itself is the one named like the package.
            android.app.ApplicationExitInfo i = null;
            for (android.app.ApplicationExitInfo x : l) {
                if (c.getPackageName().equals(x.getProcessName())) {
                    i = x;
                    break;
                }
            }
            if (i == null) return "";
            // Only a record newer than the last one we reported (it used to repeat an old reason every time)
            long ts = i.getTimestamp(), seen = Store.getLong("crash_exit_ts", 0);
            if (ts <= seen) return "";
            Store.putLong("crash_exit_ts", ts);
            String[] names = {"unknown", "exit itself", "signaled", "low memory", "crash", "native crash", "not responding (ANR)",
                    "initialization failure", "permission change", "excessive resource use", "user requested", "user stopped",
                    "dependency died", "other", "freezer", "package state change", "package updated"};
            int r = i.getReason();
            String s = (r >= 0 && r < names.length ? names[r] : "reason " + r) + (i.getDescription() != null ? " — " + i.getDescription() : "")
                    + " (" + new java.text.SimpleDateFormat("d MMM, h:mm:ss a", java.util.Locale.US).format(new java.util.Date(ts)) + ")";
            if (r == android.app.ApplicationExitInfo.REASON_ANR || r == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) {
                try (java.io.InputStream in = i.getTraceInputStream()) {
                    if (in != null) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(in));
                        StringBuilder t = new StringBuilder("\n");
                        String line;
                        int n = 0;
                        while ((line = br.readLine()) != null && n++ < 200) t.append(line).append('\n');
                        s += t;
                    }
                } catch (Throwable ignored) {
                }
            }
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** ZH Play's own recent system log lines (Android lets an app read its own). */
    static String logcat(int lines) {
        StringBuilder sb = new StringBuilder();
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "time", "-t", String.valueOf(lines)});
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("Davey!") || line.contains("Choreographer") && line.contains("Skipped")) continue;   // screen-timing noise
                sb.append(line).append('\n');
                if (sb.length() > 60000) sb.delete(0, sb.length() - 50000);   // keep the newest part
            }
        } catch (Throwable t) {
            sb.append("(log not available: ").append(t.getMessage()).append(")");
        } finally {
            if (p != null) p.destroy();
        }
        return sb.toString();
    }

    /** "Save log now" — the recent log at this moment. */
    static void saveNow() {
        record("Saved log", logcat(800));
    }
}
