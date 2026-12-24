package com.mytv.player;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ZH Home extras: ideas from Couch TV (github.com/Seagey/couch-tv, MIT), rebuilt natively so they stay light
 * on 1 GB TVs — no WebView, small decoded pictures, everything let go when another app is in front.
 *
 * Keep watching (Android's Watch Next list of every app) · Now playing · sleep timer · screen off · kids mode
 * with a parent PIN · light mode that switches itself on for slow TVs · day / night tint and weather accent ·
 * idle fade · where Home starts · click sound.
 */
final class ZhHomeExtras {
    private ZhHomeExtras() {
    }

    // ------------------------------------------------------------------ settings (Store keys)
    static final String K_KW = "zh_kw";                   // Keep watching row on (true)
    static final String K_NP = "zh_np";                   // Now playing card on (true)
    static final String K_LITE = "zh_lite";               // "auto" · "on" · "off"
    static final String K_TINT = "zh_tint";               // day / night tint on (true)
    static final String K_IDLE = "zh_idle";               // minutes before the home fades (5, 0 = never)
    static final String K_START = "zh_start";             // "apps" · "watch" · "top"
    static final String K_CLICK = "zh_click";             // "tv" · "soft" · "none"
    static final String K_KIDS = "zh_kids";               // kids mode on
    static final String K_KIDS_PIN = "zh_kids_pin";       // SHA-256 of the parent PIN
    static final String K_KIDS_APPS = "zh_kids_apps";     // pkg|pkg|…
    static final String K_SLEEP_AT = "zh_sleep_at";       // wall-clock ms the TV sleeps (0 = no timer)
    static final String K_LITE_UNTIL = "zh_lite_until";   // auto light mode until (ms)
    static final String K_STRIKES = "zh_lite_strikes";    // slow-start times, "t1,t2"
    static final String K_LITE_TOLD = "zh_lite_told";

    // ---- layout on the TV, adjusted from the phone (TV wallpaper → Layout on the TV)
    static final String L_CLOCK = "zh_lay_clock";         // clock size, % (100)
    static final String L_CLOCK_X = "zh_lay_clock_x";     // "left" · "center" · "right"
    static final String L_CLOCK_Y = "zh_lay_clock_y";     // clock up / down, dp (0)
    static final String L_TILES = "zh_lay_tiles";         // app icons size, % (100)
    static final String L_CARDS = "zh_lay_cards";         // Keep watching cards size, % (100)
    static final String L_DOCK_Y = "zh_lay_dock_y";       // bottom bar up / down, dp (0)
    static final String L_HERO = "zh_lay_hero";           // focused show's title: "clock" (under the clock) · "big" · "small" · "off"

    /** A size setting as a factor (0.5 – 1.6). */
    static float pct(String k) {
        return Math.max(50, Math.min(160, Store.getInt(k, 100))) / 100f;
    }

    static int off(String k) {
        return Math.max(-60, Math.min(260, Store.getInt(k, 0)));
    }

    /** "www.1TamilMV.fr - Mookuthi Amman 2 (2026) Tamil HQ HDRip.mkv" → "Mookuthi Amman 2 (2026)". */
    static String cleanTitle(String t) {
        if (t == null) return "";
        String s = t.trim();
        s = s.replaceAll("(?i)\\.(mkv|mp4|avi|mov|m4v|ts|webm)$", "");
        s = s.replaceAll("(?i)^\\s*(www\\.)?[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,6}\\s*[-–:|]+\\s*", "");
        s = s.replaceAll("(?i)^\\[[^\\]]*\\]\\s*", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(.*?[\\(\\[]\\s*(19|20)\\d\\d\\s*[\\)\\]])").matcher(s);
        if (m.find() && m.group(1).length() >= 4) s = m.group(1).replace('[', '(').replace(']', ')');
        else {
            java.util.regex.Matcher y = java.util.regex.Pattern.compile("^(.*?\\b(19|20)\\d\\d)\\b").matcher(s.replace('.', ' ').replace('_', ' '));
            if (y.find() && y.group(1).length() >= 6) s = y.group(1);
        }
        s = s.replace('_', ' ').replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? t.trim() : s;
    }

    static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    // ================================================================== light mode

    /** 1 GB-class TV (Mi TV 4A…): Android says low-RAM, or under ~1.7 GB. */
    static boolean lowRam(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            if (Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice()) return true;
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem > 0 && mi.totalMem < 1700L * 1024 * 1024;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Light mode: no glow, no zoom, smaller pictures. On by itself on small or slow TVs. */
    static boolean lite(Context c) {
        String m = Store.getStr(K_LITE, "auto");
        if ("on".equals(m)) return true;
        if ("off".equals(m)) return false;
        return lowRam(c) || Store.getLong(K_LITE_UNTIL, 0) > System.currentTimeMillis();
    }

    /** Animation length: 0 in light mode (nothing glides). */
    static long dur(Context c, long ms) {
        return lite(c) ? 0 : ms;
    }

    /**
     * Measures how smooth the focus moves are (frame gaps while a move animates). A slow start twice within a week
     * turns light mode on for 30 days (auto only). One probe per opening of the home.
     */
    static final class Probe implements android.view.ViewTreeObserver.OnDrawListener {
        private final View root;
        private long until, last;
        private final ArrayList<Long> gaps = new ArrayList<>();
        private boolean done;
        Runnable onSlow;

        Probe(View root) {
            this.root = root;
        }

        static Probe start(Activity a) {
            if (Build.VERSION.SDK_INT < 16 || !"auto".equals(Store.getStr(K_LITE, "auto")) || lite(a)) return null;
            View r = a.getWindow().getDecorView();
            Probe p = new Probe(r);
            try {
                r.getViewTreeObserver().addOnDrawListener(p);
            } catch (Throwable e) {
                return null;
            }
            return p;
        }

        /** An arrow key moved the focus: watch the next 250 ms of drawing. */
        void kick() {
            if (done) return;
            until = SystemClock.uptimeMillis() + 250;
            last = 0;
        }

        @Override
        public void onDraw() {
            if (done) return;
            long now = SystemClock.uptimeMillis();
            if (now > until) {
                last = 0;
                return;
            }
            if (last > 0 && now - last < 200) gaps.add(now - last);
            last = now;
            if (gaps.size() >= 60) {
                done = true;
                judge();
                root.post(() -> {
                    try {
                        root.getViewTreeObserver().removeOnDrawListener(this);
                    } catch (Throwable ignored) {
                    }
                });
            }
        }

        private void judge() {
            List<Long> g = new ArrayList<>(gaps);
            Collections.sort(g);
            long median = g.get(g.size() / 2);
            if (median <= 26) return;                              // ~40 fps or better: fine
            long now = System.currentTimeMillis();
            List<Long> keep = new ArrayList<>();
            for (String s : Store.getStr(K_STRIKES, "").split(",")) {
                try {
                    long t = Long.parseLong(s.trim());
                    if (now - t < 7L * 86400000L) keep.add(t);
                } catch (Throwable ignored) {
                }
            }
            keep.add(now);
            StringBuilder sb = new StringBuilder();
            for (Long t : keep) sb.append(sb.length() == 0 ? "" : ",").append(t);
            Store.putStr(K_STRIKES, sb.toString());
            if (keep.size() >= 2) {
                Store.putLong(K_LITE_UNTIL, now + 30L * 86400000L);
                Store.putBool(K_LITE_TOLD, false);
                if (onSlow != null) MAIN.post(onSlow);
            }
        }
    }

    // ================================================================== Keep watching

    /** One show you were part way through: ZH Play's own, or another app's (Android's Watch Next list). */
    static final class Card {
        String title = "", sub = "", pkg = "", intent = "", poster = "";
        long pos, dur, at;
        Store.Watch w;                                    // ZH Play's own
    }

    /** May ZH Home read other apps' Watch Next rows? (Android 8+, "TV listings" permission.) */
    static boolean kwCanRead(Context c) {
        if (Build.VERSION.SDK_INT < 26) return false;
        return c.checkSelfPermission("android.permission.READ_TV_LISTINGS") == PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission("com.android.providers.tv.permission.READ_EPG_DATA") == PackageManager.PERMISSION_GRANTED;
    }

    static boolean kwOn() {
        return Store.getBool(K_KW, true);
    }

    /** Newest first. only = allowed apps (kids mode), null = all. (Background thread is best; it is quick.) */
    static List<Card> cards(Context c, Set<String> only, int max) {
        List<Card> out = new ArrayList<>();
        String me = c.getPackageName();
        if (only == null || only.contains(me)) {
            try {
                for (Store.Watch w : Store.history()) {
                    if (Broadcast.fromBroadcast(w.t) || w.len <= 0 || w.pos <= 0 || w.pos > w.len - 60000) continue;
                    Card k = new Card();
                    k.w = w;
                    k.title = cleanTitle(w.t);
                    k.pkg = me;
                    k.pos = w.pos;
                    k.dur = w.len;
                    k.at = w.when;
                    k.sub = "ZH Play · " + Math.max(0, w.len - w.pos) / 60000 + " " + T.t("min left");
                    k.poster = Thumbs.uri(c, w.u);                // the frame where you stopped ("" → the app's banner)
                    out.add(k);
                    if (out.size() >= max) break;
                }
            } catch (Throwable ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            Cursor cu = null;
            try {
                cu = c.getContentResolver().query(android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI, null, null, null, null);
                Set<String> seen = new HashSet<>();
                while (cu != null && cu.moveToNext()) {
                    String pkg = str(cu, "package_name");
                    if (pkg.isEmpty() || pkg.equals(me)) continue;
                    if (only != null && !only.contains(pkg)) continue;
                    if (has(cu, "browsable") && lng(cu, "browsable") == 0) continue;
                    Card k = new Card();
                    k.pkg = pkg;
                    k.title = cleanTitle(str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_TITLE));
                    if (k.title.isEmpty() || !seen.add(pkg + "|" + k.title)) continue;
                    String ep = str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE);
                    String sn = str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER);
                    String en = str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER);
                    String app = AppsHub.label(c, pkg);
                    StringBuilder sub = new StringBuilder(app == null ? pkg : app);
                    if (!sn.isEmpty() && !en.isEmpty()) sub.append(" · S").append(sn).append(" E").append(en);
                    else if (!ep.isEmpty()) sub.append(" · ").append(ep);
                    k.sub = sub.toString();
                    k.poster = str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI);
                    if (k.poster.isEmpty()) k.poster = str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI);
                    k.intent = str(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_INTENT_URI);
                    k.pos = lng(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS);
                    k.dur = lng(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS);
                    k.at = lng(cu, android.media.tv.TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
                    out.add(k);
                }
            } catch (Throwable ignored) {
                // no permission / no TV provider on this TV: only ZH Play's own
            } finally {
                try {
                    if (cu != null) cu.close();
                } catch (Throwable ignored) {
                }
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.at, a.at));
        while (out.size() > max) out.remove(out.size() - 1);
        return out;
    }

    private static boolean has(Cursor c, String col) {
        return c.getColumnIndex(col) >= 0;
    }

    private static String str(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        if (i < 0 || c.isNull(i)) return "";
        String s = c.getString(i);
        return s == null ? "" : s.trim();
    }

    private static long lng(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        if (i < 0 || c.isNull(i)) return 0;
        try {
            return c.getLong(i);
        } catch (Throwable e) {
            return 0;
        }
    }

    /** Opens the show in its app (on the episode, when the app said where). */
    static void open(Activity a, Card k) {
        if (k.w != null) {
            try {
                a.startActivity(new Intent(a, LiveActivity.class).putExtra("url", k.w.u).putExtra("open", "player").putExtra("title", k.w.t));
            } catch (Throwable e) {
                toast(a, T.t("Couldn't open it"));
            }
            return;
        }
        if (!k.intent.isEmpty()) {
            try {
                Intent i = Intent.parseUri(k.intent, Intent.URI_INTENT_SCHEME);
                i.setSelector(null);
                i.setFlags((i.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)) | Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            Intent i = AppsHub.launchIntent(a, k.pkg);
            if (i == null) throw new IllegalStateException();
            a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable e) {
            toast(a, T.t("Couldn't open it"));
        }
    }

    // ---------------------------------------------------------------- posters (small, cached, let go when hidden)

    private static LruCache<String, Bitmap> cache;

    private static synchronized LruCache<String, Bitmap> cache(Context c) {
        if (cache == null) {
            int bytes = (lowRam(c) ? 3 : 8) * 1024 * 1024;
            cache = new LruCache<String, Bitmap>(bytes) {
                @Override
                protected int sizeOf(String k, Bitmap b) {
                    return b.getByteCount();
                }
            };
        }
        return cache;
    }

    /** Another app is in front / Android wants memory back. */
    static void trim() {
        LruCache<String, Bitmap> cc = cache;
        if (cc != null) cc.evictAll();
    }

    /** Loads a poster about w px wide into the image (RGB_565: half the memory). */
    static void poster(final Context c, final String uri, final int w, final ImageView iv) {
        if (uri == null || uri.isEmpty()) return;
        final String key = w + "|" + uri;                 // the card and the big hero picture are kept apart
        Bitmap b = cache(c).get(key);
        if (b != null) {
            iv.setTag(key);
            iv.setImageBitmap(b);
            return;
        }
        iv.setTag(key);
        final Context app = c.getApplicationContext();
        EXEC.execute(() -> {
            final Bitmap bm = decode(app, uri, w);
            if (bm != null) cache(app).put(key, bm);
            MAIN.post(() -> {
                if (bm != null && key.equals(iv.getTag())) iv.setImageBitmap(bm);
            });
        });
    }

    private static Bitmap decode(Context c, String uri, int w) {
        try {
            byte[] data;
            if (uri.startsWith("http://") || uri.startsWith("https://")) {
                HttpURLConnection h = (HttpURLConnection) new URL(uri).openConnection();
                h.setConnectTimeout(6000);
                h.setReadTimeout(8000);
                h.setInstanceFollowRedirects(true);
                try (InputStream in = h.getInputStream()) {
                    data = readMax(in, 4 * 1024 * 1024);
                } finally {
                    h.disconnect();
                }
            } else {
                try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri))) {
                    if (in == null) return null;
                    data = readMax(in, 4 * 1024 * 1024);
                }
            }
            if (data == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0) return null;
            int s = 1;
            while (o.outWidth / (s * 2) >= w) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b != null && b.getWidth() > w * 1.5f) {
                Bitmap sc = Bitmap.createScaledBitmap(b, w, Math.max(1, b.getHeight() * w / b.getWidth()), true);
                if (sc != b) b.recycle();
                b = sc;
            }
            return b;
        } catch (Throwable e) {
            return null;
        }
    }

    private static byte[] readMax(InputStream in, int max) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            o.write(buf, 0, n);
            if (o.size() > max) return null;
        }
        return o.toByteArray();
    }

    // ================================================================== Now playing

    static final class Now {
        String title = "", artist = "", app = "", pkg = "";
        boolean playing;
        Bitmap art;                                       // small copy (≤ 120 px)
    }

    private static long pausedSince;
    private static String artKey = "";
    private static Bitmap artSmall;

    /** The music (or other app) playing behind the home, or null. A paused one stays 10 minutes. */
    static Now now(Context c) {
        if (!Store.getBool(K_NP, true) || Build.VERSION.SDK_INT < 21) return null;
        MediaController mc = SessionWatcher.active(c);
        if (mc == null) {
            pausedSince = 0;
            return null;
        }
        try {
            Now n = new Now();
            MediaMetadata md = mc.getMetadata();
            PlaybackState st = mc.getPlaybackState();
            n.pkg = mc.getPackageName();
            n.app = AppsHub.label(c, n.pkg);
            n.playing = st != null && (st.getState() == PlaybackState.STATE_PLAYING || st.getState() == PlaybackState.STATE_BUFFERING);
            if (md != null) {
                String t = md.getString(MediaMetadata.METADATA_KEY_TITLE);
                if (t == null) t = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                String ar = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
                if (ar == null) ar = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
                n.title = t == null ? "" : t;
                n.artist = ar == null ? "" : ar;
                String key = n.pkg + "|" + n.title;
                if (!key.equals(artKey)) {                // one small copy per song
                    artKey = key;
                    artSmall = null;
                    Bitmap big = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (big == null) big = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (big == null) big = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                    if (big != null && big.getWidth() > 0) {
                        int s = 120;
                        artSmall = Bitmap.createScaledBitmap(big, s, Math.max(1, big.getHeight() * s / big.getWidth()), true);
                    }
                }
                n.art = artSmall;
            }
            if (n.title.isEmpty()) return null;
            if (n.playing) pausedSince = 0;
            else {
                long now = SystemClock.elapsedRealtime();
                if (pausedSince == 0) pausedSince = now;
                if (now - pausedSince > 10 * 60000L) return null;
            }
            return n;
        } catch (Throwable e) {
            return null;
        }
    }

    /** prev · toggle · next. */
    static void control(final Context c, final String cmd) {
        EXEC.execute(() -> {
            try {
                SessionWatcher.control(c, cmd, "");
            } catch (Throwable ignored) {
            }
        });
    }

    // ================================================================== sleep timer · screen off

    static final int[] SLEEPS = {0, 15, 30, 45, 60, 90, 120};

    static void sleepIn(Context c, int min) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getBroadcast(c, 7341, new Intent(c, ZhSleepReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            am.cancel(pi);
            if (min <= 0) {
                Store.putLong(K_SLEEP_AT, 0);
                return;
            }
            long at = System.currentTimeMillis() + min * 60000L;
            Store.putLong(K_SLEEP_AT, at);
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.set(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Throwable e) {
            Store.putLong(K_SLEEP_AT, 0);
        }
    }

    /** "25 min", or "" when no timer runs. */
    static String sleepLeft() {
        long left = Store.getLong(K_SLEEP_AT, 0) - System.currentTimeMillis();
        return left <= 0 ? "" : (left + 59999) / 60000 + " " + T.t("min");
    }

    static void sleepDialog(final Activity a, final Runnable after) {
        String[] n = new String[SLEEPS.length];
        for (int i = 0; i < n.length; i++) n[i] = SLEEPS[i] == 0 ? T.t("Off") : SLEEPS[i] + " " + T.t("minutes");
        String left = sleepLeft();
        new GlassDialog(a).setTitle(T.t("Sleep timer") + (left.isEmpty() ? "" : " · " + left + " " + T.t("left")))
                .setItems(n, (d, i) -> {
                    sleepIn(a, SLEEPS[i]);
                    toast(a, SLEEPS[i] == 0 ? T.t("Sleep timer off") : T.t("The TV sleeps in") + " " + SLEEPS[i] + " " + T.t("minutes"));
                    if (after != null) after.run();
                }).show();
    }

    /** Time's up: pause what plays, then the TV's own standby (ADB) — else the lock / screen-off page. (background) */
    static void sleepNow(Context c) {
        Store.putLong(K_SLEEP_AT, 0);
        try {
            SessionWatcher.control(c, "pause", "");
        } catch (Throwable ignored) {
        }
        try {
            if (AdbClient.enabled() && AdbClient.key(c, 223) == null) return;      // KEYCODE_SLEEP
        } catch (Throwable ignored) {
        }
        try {
            TvAccess t = TvAccess.inst;
            if (t != null && Build.VERSION.SDK_INT >= 28 && t.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN))
                return;
        } catch (Throwable ignored) {
        }
        try {
            c.startActivity(new Intent(c, ZhScreenOffActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
    }

    static void screenOff(Activity a) {
        try {
            a.startActivity(new Intent(a, ZhScreenOffActivity.class));
        } catch (Throwable e) {
            toast(a, T.t("Couldn't turn the picture off"));
        }
    }

    // ================================================================== day / night tint · weather accent

    private static int minutes(String hm, int def) {
        try {
            String[] p = hm.split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Throwable e) {
            return def;
        }
    }

    /** 0 night · 1 dawn · 2 day · 3 dusk (from today's sunrise / sunset when the weather knows them). */
    static int phase() {
        Calendar k = Calendar.getInstance();
        int m = k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE);
        int sr = minutes(ZhWeather.sunrise, 6 * 60), ss = minutes(ZhWeather.sunset, 18 * 60 + 20);
        if (Math.abs(m - sr) <= 45) return 1;
        if (Math.abs(m - ss) <= 60) return 3;
        if (m < sr || m > ss) return 0;
        return 2;
    }

    /** A soft colour over the photo: blue at night, warm at dawn and sunset, none by day. */
    static int tint() {
        if (!Store.getBool(K_TINT, true)) return 0;
        switch (phase()) {
            case 0: return 0x33081430;
            case 1: return 0x1AFF8A65;
            case 3: return 0x21FF8C1A;
            default: return 0;
        }
    }

    /** The small accent (progress bars, the playing dot): rain blue, storm violet, fog grey, else the sky's time. */
    static int accent() {
        if (Store.getBool(K_TINT, true) && ZhWeather.have) {
            int c = ZhWeather.code;
            if (c >= 95) return 0xFFA78BFA;
            if ((c >= 51 && c <= 67) || (c >= 80 && c <= 82)) return 0xFF60A5FA;
            if ((c >= 71 && c <= 77) || c == 85 || c == 86) return 0xFFE0F2FE;
            if (c == 45 || c == 48) return 0xFFB0B7C3;
        }
        switch (phase()) {
            case 0: return 0xFF818CF8;
            case 1: return 0xFFF9A8D4;
            case 3: return 0xFFFBBF24;
            default: return Ui.ACCENT;
        }
    }

    // ================================================================== click sound

    private static AudioTrack tickTrack;

    static String click() {
        return Store.getStr(K_CLICK, "tv");
    }

    /** A short soft tap (made here, 25 ms). */
    static void tick() {
        try {
            if (tickTrack == null) {
                int sr = 22050, n = sr * 25 / 1000;
                short[] s = new short[n];
                for (int i = 0; i < n; i++) {
                    double env = Math.exp(-i / (n / 5.0));
                    s[i] = (short) (Math.sin(2 * Math.PI * 1400 * i / sr) * env * 4200);
                }
                //noinspection deprecation
                tickTrack = new AudioTrack(AudioManager.STREAM_SYSTEM, sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        n * 2, AudioTrack.MODE_STATIC);
                tickTrack.write(s, 0, n);
            } else {
                tickTrack.stop();
                tickTrack.reloadStaticData();
            }
            tickTrack.play();
        } catch (Throwable ignored) {
        }
    }

    // ================================================================== PIN pad (remote-friendly)

    interface Got {
        void pin(String p);
    }

    static void pinPad(final Activity a, String title, final Got got) {
        final StringBuilder sb = new StringBuilder();
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(a, 16), dp(a, 8), dp(a, 16), dp(a, 4));
        final TextView dots = Ui.text(a, 30, Color.WHITE, true);
        dots.setGravity(Gravity.CENTER);
        dots.setLetterSpacing(0.4f);
        dots.setText("○ ○ ○ ○");
        box.addView(dots, new LinearLayout.LayoutParams(-1, -2));
        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        final Runnable show = () -> {
            StringBuilder d = new StringBuilder();
            for (int i = 0; i < 4; i++) d.append(i == 0 ? "" : " ").append(i < sb.length() ? "●" : "○");
            dots.setText(d.toString());
            if (sb.length() == 4) {
                final String p = sb.toString();
                MAIN.postDelayed(() -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    got.pin(p);
                }, 150);
            }
        };
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
        View first = null;
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 3; c++) {
                final String k = keys[r * 3 + c];
                final TextView b = Ui.text(a, 20, Color.WHITE, true);
                b.setText(k);
                b.setGravity(Gravity.CENTER);
                b.setFocusable(true);
                b.setClickable(true);
                b.setBackground(Ui.card(a, 0x1AFFFFFF, 0, 30));
                b.setOnFocusChangeListener((v, has) -> {
                    v.setBackground(Ui.card(a, has ? 0xFFFFFFFF : 0x1AFFFFFF, 0, 30));
                    ((TextView) v).setTextColor(has ? 0xFF111111 : Color.WHITE);
                });
                b.setOnClickListener(v -> {
                    if ("⌫".equals(k)) {
                        if (sb.length() > 0) sb.setLength(sb.length() - 1);
                    } else if ("✓".equals(k)) {
                        if (sb.length() < 4) toast(a, T.t("4 digits"));
                    } else if (sb.length() < 4) sb.append(k);
                    show.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 60), dp(a, 60));
                lp.setMargins(dp(a, 10), dp(a, 6), dp(a, 10), dp(a, 6));
                row.addView(b, lp);
                if (first == null && "5".equals(k)) first = b;
            }
            box.addView(row);
        }
        dlg[0] = new GlassDialog(a).setTitle(title).setView(box).setNegativeButton(T.t("Cancel"), null).create();
        dlg[0].setOnKeyListener((di, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                if (sb.length() < 4) sb.append((char) ('0' + code - KeyEvent.KEYCODE_0));
                show.run();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DEL) {
                if (sb.length() > 0) sb.setLength(sb.length() - 1);
                show.run();
                return true;
            }
            return false;
        });
        dlg[0].show();
        final View f = first;
        if (f != null) f.postDelayed(f::requestFocus, 120);
    }

    // ================================================================== kids mode

    static boolean kids() {
        return Store.getBool(K_KIDS, false) && !Store.getStr(K_KIDS_PIN, "").isEmpty();
    }

    static Set<String> kidsApps() {
        Set<String> s = new HashSet<>();
        for (String p : Store.getStr(K_KIDS_APPS, "").split("\\|")) if (!p.trim().isEmpty()) s.add(p.trim());
        return s;
    }

    private static String hash(String pin) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(("zhkids:" + pin).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Throwable e) {
            return pin;
        }
    }

    static boolean pinOk(String pin) {
        return pin != null && hash(pin).equals(Store.getStr(K_KIDS_PIN, ""));
    }

    /** Parent PIN, then onOk. */
    static void grownUps(final Activity a, final Runnable onOk) {
        pinPad(a, T.t("Parent PIN"), p -> {
            if (pinOk(p)) onOk.run();
            else toast(a, T.t("Wrong PIN"));
        });
    }

    /** Kids mode: a PIN (first time), the apps the child may open, on. */
    static void kidsSetup(final Activity a, final List<ZhLauncherActivity.AppEntry> apps, final Runnable done) {
        if (Store.getStr(K_KIDS_PIN, "").isEmpty()) {
            pinPad(a, T.t("Choose a 4-digit parent PIN"), p1 -> pinPad(a, T.t("Type the PIN again"), p2 -> {
                if (!p1.equals(p2)) {
                    toast(a, T.t("The PINs were different — try again"));
                    return;
                }
                Store.putStr(K_KIDS_PIN, hash(p1));
                kidsApps(a, apps, done);
            }));
        } else grownUps(a, () -> kidsApps(a, apps, done));
    }

    private static void kidsApps(final Activity a, final List<ZhLauncherActivity.AppEntry> apps, final Runnable done) {
        final List<ZhLauncherActivity.AppEntry> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ZhLauncherActivity.AppEntry e : apps) if (seen.add(e.pkg)) list.add(e);
        final Set<String> on = kidsApps();
        final CharSequence[] names = new CharSequence[list.size()];
        final boolean[] chk = new boolean[list.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = list.get(i).label;
            chk[i] = on.contains(list.get(i).pkg);
        }
        new GlassDialog(a).setTitle(T.t("Apps the child may open"))
                .setMultiChoiceItems(names, chk, (d, i, c) -> chk[i] = c)
                .setPositiveButton(T.t("Kids mode on"), (d, w) -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < chk.length; i++) if (chk[i]) sb.append(sb.length() == 0 ? "" : "|").append(list.get(i).pkg);
                    Store.putStr(K_KIDS_APPS, sb.toString());
                    Store.putBool(K_KIDS, true);
                    toast(a, T.t("Kids mode is on — Grown-ups (top right) + PIN to leave"));
                    if (done != null) done.run();
                })
                .setNeutralButton(T.t("Change PIN"), (d, w) -> pinPad(a, T.t("New 4-digit PIN"), p1 -> pinPad(a, T.t("Type the PIN again"), p2 -> {
                    if (p1.equals(p2)) {
                        Store.putStr(K_KIDS_PIN, hash(p1));
                        toast(a, T.t("PIN changed"));
                    } else toast(a, T.t("The PINs were different — try again"));
                })))
                .setNegativeButton(T.t("Cancel"), null).show();
    }

    // ================================================================== settings (TV) and the phone's switches

    /** "Home extras" menu on the TV. */
    static void settingsDialog(final ZhLauncherActivity a) {
        final String lite = Store.getStr(K_LITE, "auto");
        final int idle = Store.getInt(K_IDLE, 5);
        final String start = Store.getStr(K_START, "apps");
        final String click = click();
        String liteNow = lite(a) ? T.t("on now") : T.t("off now");
        String[] items = {
                (kwOn() ? "✓ " : "") + T.t("Keep watching row") + (kwOn() && !kwCanRead(a) && Build.VERSION.SDK_INT >= 26 ? "  — " + T.t("allow other apps' shows") : ""),
                (Store.getBool(K_NP, true) ? "✓ " : "") + T.t("Now playing card") + (Store.getBool(K_NP, true) && !SessionWatcher.allowed(a) ? "  — " + T.t("needs notification access") : ""),
                T.t("Light mode") + ": " + T.t("auto".equals(lite) ? "Auto" : "on".equals(lite) ? "On" : "Off") + " (" + liteNow + ")",
                (Store.getBool(K_TINT, true) ? "✓ " : "") + T.t("Day & night colours (follow the sun and the weather)"),
                T.t("Fade the home when idle") + ": " + (idle <= 0 ? T.t("Never") : idle + " " + T.t("min")),
                T.t("Home starts on") + ": " + T.t("watch".equals(start) ? "Keep watching" : "top".equals(start) ? "Top (profile / quick)" : "Apps"),
                T.t("Click sound") + ": " + T.t("soft".equals(click) ? "Soft tap" : "none".equals(click) ? "None" : "The TV's own"),
                T.t("Sleep timer") + (sleepLeft().isEmpty() ? "" : ": " + sleepLeft()),
        };
        new GlassDialog(a).setTitle(T.t("Home extras")).setItems(items, (d, w) -> {
            switch (w) {
                case 0:
                    if (kwOn() && !kwCanRead(a) && Build.VERSION.SDK_INT >= 26) {
                        askListings(a);
                        return;
                    }
                    Store.putBool(K_KW, !kwOn());
                    break;
                case 1:
                    if (Store.getBool(K_NP, true) && !SessionWatcher.allowed(a)) {
                        askSessions(a);
                        return;
                    }
                    Store.putBool(K_NP, !Store.getBool(K_NP, true));
                    break;
                case 2:
                    Store.putStr(K_LITE, "auto".equals(lite) ? "on" : "on".equals(lite) ? "off" : "auto");
                    if ("off".equals(Store.getStr(K_LITE, "auto"))) Store.putLong(K_LITE_UNTIL, 0);   // choosing wins
                    break;
                case 3:
                    Store.putBool(K_TINT, !Store.getBool(K_TINT, true));
                    break;
                case 4: {
                    int[] o = {0, 2, 5, 10, 20};
                    int i = 0;
                    for (int k = 0; k < o.length; k++) if (o[k] == idle) i = k;
                    Store.putInt(K_IDLE, o[(i + 1) % o.length]);
                    break;
                }
                case 5:
                    Store.putStr(K_START, "apps".equals(start) ? "watch" : "watch".equals(start) ? "top" : "apps");
                    break;
                case 6:
                    Store.putStr(K_CLICK, "tv".equals(click) ? "soft" : "soft".equals(click) ? "none" : "tv");
                    if ("soft".equals(click())) tick();
                    break;
                default:
                    sleepDialog(a, null);
                    return;
            }
            a.render();
            settingsDialog(a);                            // stay in the menu to change more
        }).setNegativeButton(T.t("Close"), null).show();
    }

    static void askListings(final Activity a) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                a.requestPermissions(new String[]{"android.permission.READ_TV_LISTINGS"}, 77);
            } catch (Throwable ignored) {
            }
        }
        toast(a, T.t("Press Allow. If the TV doesn't ask, the ZH Home .bat file allows it from a computer."));
    }

    static void askSessions(final Activity a) {
        if (AdbClient.enabled()) {
            EXEC.execute(() -> {
                String e = SessionWatcher.enableViaAdb(a);
                MAIN.post(() -> toast(a, e == null ? T.t("Now playing is ready") : e));
            });
            return;
        }
        try {
            a.startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            toast(a, T.t("Turn on ZH Play in the list"));
        } catch (Throwable e) {
            toast(a, T.t("This TV hides that screen — turn on the Full remote (ADB) in ZH Play, or use the .bat file"));
        }
    }

    /** For the phone (/wallcfg). */
    static void info(JSONObject o) {
        try {
            o.put("x_kw", kwOn()).put("x_np", Store.getBool(K_NP, true)).put("x_lite", Store.getStr(K_LITE, "auto"))
                    .put("x_tint", Store.getBool(K_TINT, true)).put("x_idle", Store.getInt(K_IDLE, 5))
                    .put("x_start", Store.getStr(K_START, "apps")).put("x_click", click()).put("x_kids", kids())
                    .put("x_sleep", Store.getLong(K_SLEEP_AT, 0) > System.currentTimeMillis() ? sleepLeft() : "")
                    .put("x_lay_clock", Store.getInt(L_CLOCK, 100)).put("x_lay_clock_x", Store.getStr(L_CLOCK_X, "center"))
                    .put("x_lay_clock_y", Store.getInt(L_CLOCK_Y, 0)).put("x_lay_tiles", Store.getInt(L_TILES, 100))
                    .put("x_lay_cards", Store.getInt(L_CARDS, 100)).put("x_lay_dock_y", Store.getInt(L_DOCK_Y, 0))
                    .put("x_lay_hero", Store.getStr(L_HERO, "clock"));
        } catch (Throwable ignored) {
        }
    }

    /** Switches from the phone. Kids mode can only be turned OFF from the phone, with the parent PIN. */
    static String apply(Context c, Map<String, String> p) {
        String msg = null;
        if (p.containsKey("x_kw")) Store.putBool(K_KW, yes(p.get("x_kw")));
        if (p.containsKey("x_np")) Store.putBool(K_NP, yes(p.get("x_np")));
        if (p.containsKey("x_lite")) {
            String v = p.get("x_lite");
            Store.putStr(K_LITE, "on".equals(v) || "off".equals(v) ? v : "auto");
            if ("off".equals(v)) Store.putLong(K_LITE_UNTIL, 0);
        }
        if (p.containsKey("x_tint")) Store.putBool(K_TINT, yes(p.get("x_tint")));
        if (p.containsKey("x_idle")) {
            try {
                Store.putInt(K_IDLE, Math.max(0, Math.min(60, Integer.parseInt(p.get("x_idle").trim()))));
            } catch (Throwable ignored) {
            }
        }
        if (p.containsKey("x_start")) {
            String v = p.get("x_start");
            Store.putStr(K_START, "watch".equals(v) || "top".equals(v) ? v : "apps");
        }
        if (p.containsKey("x_click")) {
            String v = p.get("x_click");
            Store.putStr(K_CLICK, "soft".equals(v) || "none".equals(v) ? v : "tv");
        }
        if (p.containsKey("x_sleep")) {
            try {
                sleepIn(c, Integer.parseInt(p.get("x_sleep").trim()));
            } catch (Throwable ignored) {
            }
        }
        for (String k : new String[]{L_CLOCK, L_TILES, L_CARDS}) {
            String v = p.get("x_" + k.substring(3));          // x_lay_clock, x_lay_tiles, x_lay_cards
            if (v != null) try {
                Store.putInt(k, Math.max(50, Math.min(160, Integer.parseInt(v.trim()))));
            } catch (Throwable ignored) {
            }
        }
        for (String k : new String[]{L_CLOCK_Y, L_DOCK_Y}) {
            String v = p.get("x_" + k.substring(3));
            if (v != null) try {
                Store.putInt(k, Math.max(-60, Math.min(260, Integer.parseInt(v.trim()))));
            } catch (Throwable ignored) {
            }
        }
        if (p.containsKey("x_lay_clock_x")) {
            String v = p.get("x_lay_clock_x");
            Store.putStr(L_CLOCK_X, "left".equals(v) || "right".equals(v) ? v : "center");
        }
        if (p.containsKey("x_lay_hero")) {
            String v = p.get("x_lay_hero");
            Store.putStr(L_HERO, "big".equals(v) || "small".equals(v) || "off".equals(v) ? v : "clock");
        }
        if (p.containsKey("x_lay_reset")) {
            for (String k : new String[]{L_CLOCK, L_TILES, L_CARDS, L_CLOCK_Y, L_DOCK_Y}) Store.remove(k);
            Store.putStr(L_CLOCK_X, "center");
            Store.putStr(L_HERO, "clock");
        }
        if (p.containsKey("x_kids_off")) {
            if (pinOk(p.get("x_kids_off"))) {
                Store.putBool(K_KIDS, false);
                msg = "Kids mode off";
            } else msg = "Wrong parent PIN";
        }
        return msg;
    }

    private static boolean yes(String v) {
        return "1".equals(v) || "true".equals(v) || "on".equals(v);
    }

    // ================================================================== small things

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static void toast(Context c, String s) {
        try {
            UiKit.makeToast(c, s, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unused")
    private static final List<String> NONE = Arrays.asList();
}
