package com.mytv.player;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 📱→📺 Phones help the TV's AI (TV side). Phones with ZH Play and "Use this phone for the TV's AI" switched on ask
 * the TV for work (/aijob); the TV gives each a small picture of the movie (~10 KB JPEG); the phone recognises it
 * and sends the labels back (/airesult). The AI model then never loads on the TV — its memory stays for the movie.
 *
 * Any number of phones: each takes the next picture when it's free, so 3 phones look ~3 times as often.
 * Home Wi-Fi only, nothing leaves the house. No phone → the TV does it itself (as before).
 */
final class AiHub {
    private AiHub() {
    }

    /** On the TV: phones may help (LED strip → AI card → Phones help). */
    static boolean allowed() {
        return Store.getBool("led_ai_phones", true);
    }

    static final class Helper {
        String id, name;
        volatile long lastSeen;
        volatile int avgMs = 700, done;
    }

    private static final class Job {
        long id;
        String jpeg;
        long made;
    }

    static final Map<String, Helper> HELPERS = new ConcurrentHashMap<>();
    private static final ArrayDeque<Job> JOBS = new ArrayDeque<>();
    private static final Object LOCK = new Object();
    private static long nextId = 1, lastApplied;
    private static final ByteArrayOutputStream JPG = new ByteArrayOutputStream(16 * 1024);   // reused

    /** Phones that asked for work in the last few seconds. */
    static int count(long now) {
        if (!allowed()) return 0;
        int n = 0;
        for (Helper h : HELPERS.values()) if (now - h.lastSeen < 5000) n++;
        return n;
    }

    static boolean active(long now) {
        return count(now) > 0;
    }

    /** The phones' average time for one picture. */
    static int avgMs(long now) {
        int sum = 0, n = 0;
        for (Helper h : HELPERS.values())
            if (now - h.lastSeen < 5000) {
                sum += h.avgMs;
                n++;
            }
        return n == 0 ? 700 : sum / n;
    }

    /** Pictures waiting for a phone. */
    static int pending() {
        synchronized (LOCK) {
            return JOBS.size();
        }
    }

    /** A picture for the phones (the AI engine's reused buffer). */
    static void offer(Bitmap b) {
        if (b == null || b.isRecycled()) return;
        String s;
        synchronized (JPG) {
            JPG.reset();
            b.compress(Bitmap.CompressFormat.JPEG, 72, JPG);
            s = android.util.Base64.encodeToString(JPG.toByteArray(), android.util.Base64.NO_WRAP);
        }
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            Job j = new Job();
            j.id = nextId++;
            j.jpeg = s;
            j.made = now;
            JOBS.addLast(j);
            int keep = Math.max(1, count(now));
            while (JOBS.size() > keep) JOBS.pollFirst();                      // only the newest pictures matter
            LOCK.notifyAll();
        }
    }

    /** /aijob: a phone asks for work; waits up to waitMs for a picture. */
    static JSONObject take(String id, String name, long waitMs) throws Exception {
        JSONObject r = new JSONObject();
        if (!allowed()) return r.put("off", true);
        if (id == null || id.isEmpty()) return r;
        long now = System.currentTimeMillis();
        Helper h = HELPERS.get(id);
        if (h == null) {
            h = new Helper();
            h.id = id;
            HELPERS.put(id, h);
        }
        h.name = name == null || name.isEmpty() ? "Phone" : name;
        h.lastSeen = now;
        long until = now + Math.max(0, Math.min(2500, waitMs));
        Job j = null;
        synchronized (LOCK) {
            while (true) {
                Iterator<Job> it = JOBS.iterator();
                while (it.hasNext()) if (System.currentTimeMillis() - it.next().made > 3000) it.remove();   // too old
                j = JOBS.pollLast();                                       // the newest first
                if (j != null) break;
                long left = until - System.currentTimeMillis();
                if (left <= 0) break;
                LOCK.wait(left);
            }
        }
        h.lastSeen = System.currentTimeMillis();
        if (j != null) r.put("job", j.id).put("jpeg", j.jpeg);
        return r;
    }

    /** /airesult: what a phone saw. labels = [[text, confidence], …]. */
    static void result(String id, long job, int ms, String labels) {
        Helper h = id == null ? null : HELPERS.get(id);
        if (h != null) {
            h.lastSeen = System.currentTimeMillis();
            h.done++;
            if (ms > 0) h.avgMs = Math.round(h.avgMs * 0.7f + ms * 0.3f);
        }
        synchronized (LOCK) {
            if (job <= lastApplied) return;                                 // an older picture answered late
            lastApplied = job;
        }
        try {
            JSONArray a = new JSONArray(labels == null ? "[]" : labels);
            String[] t = new String[a.length()];
            float[] c = new float[a.length()];
            for (int i = 0; i < a.length(); i++) {
                JSONArray x = a.getJSONArray(i);
                t[i] = x.optString(0);
                c[i] = (float) x.optDouble(1, 0);
            }
            LedAi.fromPhones(t, c, ms);
        } catch (Exception ignored) {
        }
    }

    /** For the screens: the helping phones. */
    static JSONObject json() {
        JSONObject o = new JSONObject();
        long now = System.currentTimeMillis();
        try {
            JSONArray a = new JSONArray();
            for (Helper h : HELPERS.values())
                if (now - h.lastSeen < 5000) a.put(new JSONObject().put("name", h.name).put("ms", h.avgMs).put("done", h.done));
            o.put("allowed", allowed()).put("phones", a);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** "2 phones (Pixel 7, Redmi Note 12)". */
    static String label(long now) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (Helper h : HELPERS.values())
            if (now - h.lastSeen < 5000) {
                b.append(n++ > 0 ? ", " : "").append(h.name);
            }
        return n == 0 ? "" : n + " " + T.t(n == 1 ? "phone" : "phones") + " (" + b + ")";
    }
}
