package com.mytv.player;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Skip intro", per series. The intro is remembered for a series (start – end), so every episode of
 * that series offers "Skip intro" at the right moment — and movies never show it.
 * A series is recognised from the episode's name: "Dark S01E03", "Dark.S01E04.1080p", "Dark 1x05",
 * "Dark - Episode 6" … all become "dark".
 */
final class Intro {
    private Intro() {
    }

    private static final Pattern EP = Pattern.compile(
            "(?i)(\\bs\\d{1,2}\\s*[ ._-]?\\s*e\\d{1,3}|\\b\\d{1,2}x\\d{1,3}\\b|\\bseason\\s*\\d+|\\bep(isode)?\\s*[ ._-]?\\s*\\d{1,4}\\b|\\be\\d{1,3}\\b|\\bpart\\s*\\d+)");

    /** The series a title belongs to, or "" when it doesn't look like an episode (a movie). Pure Java. */
    static String seriesKey(String title) {
        return seriesKey(title, false);
    }

    /** loose = also "Show - 12" (a number at the end) — used when a whole folder / playlist is playing. */
    static String seriesKey(String title, boolean loose) {
        if (title == null) return "";
        String t = title;
        int slash = Math.max(t.lastIndexOf('/'), t.lastIndexOf('\\'));
        if (slash >= 0) t = t.substring(slash + 1);
        t = t.replaceAll("\\.(mkv|mp4|avi|mov|webm|m4v|ts|flv|wmv)$", "");
        t = t.replaceAll("[\\[(][^\\])]*[\\])]", " ");          // [group] (2019) …
        t = t.replace('.', ' ').replace('_', ' ');
        Matcher m = EP.matcher(t);
        if (!m.find()) {
            if (!loose) return "";
            Matcher n = Pattern.compile("^(.*?\\D)[\\s-]+\\d{1,4}\\s*(1080p|720p|480p|2160p)?\\s*$").matcher(t.trim());
            if (!n.find()) return "";
            return n.group(1).replaceAll("[-–—:|]+\\s*$", " ").trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        }
        String s = t.substring(0, m.start());
        s = s.replaceAll("[-–—:|]+\\s*$", " ").trim().toLowerCase(Locale.ROOT);
        s = s.replaceAll("\\s+", " ");
        return s;
    }

    static boolean on() {
        return Store.getBool("intro_on", true);
    }

    static boolean auto() {
        return Store.getBool("intro_auto", false);
    }

    /** {start, end} in ms for this series, or null when not set. */
    static long[] get(String key) {
        if (key == null || key.isEmpty()) return null;
        String v = Store.getStr("intro_" + key, "");
        int c = v.indexOf(',');
        if (c <= 0) return null;
        try {
            long a = Long.parseLong(v.substring(0, c)), b = Long.parseLong(v.substring(c + 1));
            return b > a ? new long[]{a, b} : null;
        } catch (Exception e) {
            return null;
        }
    }

    static void set(String key, long start, long end) {
        if (key == null || key.isEmpty()) return;
        Store.putStr("intro_" + key, Math.max(0, start) + "," + end);
    }

    static void setStart(String key, long t) {
        long[] g = get(key);
        set(key, t, g != null && g[1] > t ? g[1] : t + 60000);
    }

    static void setEnd(String key, long t) {
        long[] g = get(key);
        long s = g != null && g[0] < t ? g[0] : Math.max(0, t - 60000);
        set(key, s, t);
    }

    static void clear(String key) {
        if (key == null || key.isEmpty()) return;
        Store.putStr("intro_" + key, "");
    }

    /** "1:23:45" / "23:45" / "95" (seconds) / "1h 5m" → ms, or -1. Pure Java. */
    static long parseTime(String s) {
        if (s == null) return -1;
        s = s.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return -1;
        try {
            if (s.matches("[0-9]+([.:][0-9]{1,2}){0,2}")) {
                String[] p = s.split("[.:]");
                long v = 0;
                for (String x : p) v = v * 60 + Long.parseLong(x);
                if (p.length == 1) v = Long.parseLong(p[0]) * 60;      // "45" = 45 minutes
                return v * 1000;
            }
            Matcher m = Pattern.compile("(?:(\\d+)\\s*h)?\\s*(?:(\\d+)\\s*m(?:in)?)?\\s*(?:(\\d+)\\s*s)?").matcher(s);
            if (m.matches() && (m.group(1) != null || m.group(2) != null || m.group(3) != null)) {
                long h = m.group(1) == null ? 0 : Long.parseLong(m.group(1));
                long mi = m.group(2) == null ? 0 : Long.parseLong(m.group(2));
                long se = m.group(3) == null ? 0 : Long.parseLong(m.group(3));
                return ((h * 60 + mi) * 60 + se) * 1000;
            }
        } catch (Exception ignored) {
        }
        return -1;
    }
}
