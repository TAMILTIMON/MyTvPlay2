package com.mytv.player;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.Locale;

/**
 * Admin broadcasts and announcements (Firebase, written only by the admin — see the database rules):
 *   pub/ticker     {text}                                  → scrolling bar on the home screens
 *   pub/broadcast  {id, title, kind: youtube|premiere|hls, url, start, end, state: scheduled|live|ended}
 *   members/{uid}  {name, email, device, tv, ver, last}    → the admin's user list (each user writes their own)
 *   perms/{uid}    {off: [tile…], blocked}                 → which menus each user gets (admin writes)
 *   live/{bid}/{uid} {name, email, joined, at}             → who is watching (each viewer writes their own)
 */
final class Broadcast {
    private Broadcast() {
    }

    static final String CH = "zh_live";            // announcements (and older live alerts)
    static final String CH_LIVE = "zh_bcast";      // live broadcast alerts — their own channel, so they can be cleared / turned off alone

    /** The person's choice: live broadcast alerts / announcements (both on by default). */
    static boolean liveAlertsOn() {
        return Store.getBool("notif_live", true);
    }

    static boolean newsOn() {
        return Store.getBool("notif_news", true);
    }
    private static long lastSync, lastMember;
    static volatile String watching;              // broadcast id this app joined

    // ------------------------------------------------------------------ cached data

    static JSONObject pub() {
        try {
            return new JSONObject(Store.getStr("pub_json", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static JSONObject perms() {
        try {
            return new JSONObject(Store.getStr("my_perms", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static boolean permOff(String key) {
        JSONArray a = perms().optJSONArray("off");
        if (a != null) for (int i = 0; i < a.length(); i++) if (key.equals(a.optString(i))) return true;
        return false;
    }

    static boolean blockedHere() {
        return perms().optBoolean("blocked", false);
    }

    static JSONObject current() {
        return pub().optJSONObject("broadcast");
    }

    /** "live" now (started by the admin, or inside its time frame and not ended), "soon", or "". */
    static String phase(JSONObject b) {
        if (b == null || b.optString("url").isEmpty()) return "";
        long now = System.currentTimeMillis(), start = b.optLong("start", 0), end = b.optLong("end", 0);
        String st = b.optString("state", "scheduled");
        if ("ended".equals(st) || (end > 0 && now > end && !"live".equals(st))) return "";
        if ("live".equals(st) || (start > 0 && now >= start)) return "live";
        if (start > now && start - now < 7 * 24 * 3600 * 1000L) return "soon";
        return "";
    }

    // ------------------------------------------------------------------ sync (on app start / every minute)

    static void sync(final Context c, boolean force) {
        if (!Cloud.signedIn()) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastSync < 55000) return;
        lastSync = now;
        new Thread(() -> {
            try {
                // only the small parts (pictures in pub/thumbs are loaded once, when shown)
                JSONObject pub = new JSONObject();
                for (String part : new String[]{"ticker", "broadcast", "inbox", "blocked"}) {
                    String v = Cloud.http("GET", url("/pub/" + part), null);
                    if (v != null && !v.trim().equals("null")) pub.put(part, new org.json.JSONTokener(v).nextValue());
                }
                Store.putStr("pub_json", pub.toString());
                String m = Cloud.http("GET", url("/perms/" + Cloud.uid()), null);
                Store.putStr("my_perms", m == null || m.trim().equals("null") ? "{}" : m);
                long so = perms().optLong("signout", 0);
                if (so > 0 && so > Store.getLong("au_at", 0) && Auth.signedIn()) {      // the admin signed this user out
                    Auth.signOut();
                    Cloud.signOut();
                    Remote.MAIN.post(() -> {
                        android.app.Activity top = App.top();
                        if (top != null) AuthActivity.open(top);
                    });
                    return;
                }
                if (System.currentTimeMillis() - lastMember > 30 * 60 * 1000L) {     // "I'm using ZH Play"
                    JSONObject me = new JSONObject().put("name", Auth.name()).put("email", Auth.email())
                            .put("device", Build.MANUFACTURER + " " + Build.MODEL).put("tv", Ui.isTv(c))
                            .put("ver", Updater.installedName(c)).put("last", new JSONObject().put(".sv", "timestamp"));
                    Cloud.http("PUT", url("/members/" + Cloud.uid()), me.toString());
                    lastMember = System.currentTimeMillis();
                }
                if (!"live".equals(phase(current()))) {
                    cleanUpEnded(c);                                    // ended: nothing left to replay, no stale notification
                    if (watching != null) {
                        watching = null;
                        Remote.MAIN.post(() -> {                        // stop it for people still watching
                            android.app.Activity top = App.top();
                            if (top instanceof PlayerActivity) ((PlayerActivity) top).broadcastEnded();
                        });
                    }
                }
                if (watching != null && App.visible > 0) beat(watching);
                remind(c);
                TvHome.refresh(c);                                  // TV home screen: live / upcoming card
                Remote.MAIN.post(() -> refreshBars());
            } catch (Exception ignored) {
            }
        }).start();
    }

    /** Firebase REST address for a path outside users/{uid}. */
    static String url(String path) throws Exception {
        return Cloud.dbUrl() + path + ".json?auth=" + java.net.URLEncoder.encode(Cloud.idToken(), "UTF-8");
    }

    // ------------------------------------------------------------------ the bar on the home screens

    private static final java.util.WeakHashMap<Activity, TextView> bars = new java.util.WeakHashMap<>();

    /** Adds / updates the scrolling bar (announcement or 🔴 LIVE) at the bottom of a home screen. */
    static void attach(final Activity a) {
        FrameLayout root = a.findViewById(android.R.id.content);
        if (root == null) return;
        TextView t = bars.get(a);
        if (t == null) {
            t = new ZhText(a);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            t.setMarqueeRepeatLimit(-1);
            t.setHorizontallyScrolling(true);
            t.setSelected(true);
            t.setTextSize(15);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(Color.WHITE);
            int pad = Math.round(12 * a.getResources().getDisplayMetrics().density);
            t.setPadding(pad, pad * 2 / 3, pad, pad * 2 / 3);
            t.setFocusable(true);
            t.setOnClickListener(v -> {
                if ("live".equals(phase(current()))) watch(a);
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            root.addView(t, lp);
            bars.put(a, t);
        }
        update(t);
    }

    static void refreshBars() {
        for (TextView t : bars.values()) if (t != null) update(t);
    }

    private static void update(TextView t) {
        JSONObject b = current();
        String ph = phase(b), ticker = pub().optJSONObject("ticker") == null ? "" : pub().optJSONObject("ticker").optString("text", "").trim();
        String txt;
        int bg;
        if ("live".equals(ph)) {
            txt = "🔴 " + T.t("LIVE NOW") + ":  " + b.optString("title") + "   —   " + T.t("tap to watch") + (ticker.isEmpty() ? "" : "      •      " + ticker);
            bg = 0xEED81B1B;
        } else if ("soon".equals(ph)) {
            txt = "📅 " + b.optString("title") + "  —  " + T.t("live at") + " " + when(b.optLong("start")) + (ticker.isEmpty() ? "" : "      •      " + ticker);
            bg = 0xEE1E3A8A;
        } else if (!ticker.isEmpty()) {
            txt = "📢  " + ticker;
            bg = 0xEE111827;
        } else {
            t.setVisibility(View.GONE);
            return;
        }
        if (!txt.contentEquals(t.getText())) t.setText(txt + "            ");
        t.setBackgroundColor(bg);
        t.setVisibility(View.VISIBLE);
        t.setSelected(true);
    }

    static String when(long ms) {
        return java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(new java.util.Date(ms));
    }

    // ------------------------------------------------------------------ watching

    /** Opens the broadcast: YouTube Live in YouTube, a premiere at the current point, a live .m3u8 in ZH Play. */
    static void watch(Activity a) {
        JSONObject b = current();
        if (b == null || !"live".equals(phase(b))) {
            UiKit.makeToast(a, T.t("Nothing is live right now"), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        String id = b.optString("id"), url = b.optString("url"), title = b.optString("title", "Live");
        if (!"youtube".equals(b.optString("kind"))) url = Links.direct(url);       // Drive / Dropbox share links → direct
        remember(b.optString("url"));                       // its link may only play while it is live
        remember(url);
        watching = id;
        join(a.getApplicationContext(), id);
        String kind = b.optString("kind", "hls");
        if ("youtube".equals(kind)) {
            try {
                a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                a.startActivity(new Intent(a, BrowserActivity.class).putExtra(BrowserActivity.EXTRA_URL, url));
            }
            return;
        }
        Store.Item it = new Store.Item("🔴 " + title, url, "");
        if ("premiere".equals(kind)) {                    // everyone at the same point: join where it is now
            long start = "live".equals(b.optString("state")) && b.optLong("startedAt", 0) > 0 ? b.optLong("startedAt") : b.optLong("start");
            Store.setPos(url, Math.max(0, System.currentTimeMillis() - start));
        } else {
            Store.setPos(url, 0);
        }
        Remote.play(a, Collections.singletonList(it), 0);
    }

    private static void join(final Context c, final String bid) {
        new Thread(() -> {
            try {
                JSONObject me = new JSONObject().put("name", Auth.name()).put("email", Auth.email())
                        .put("tv", Ui.isTv(c)).put("joined", new JSONObject().put(".sv", "timestamp"))
                        .put("at", new JSONObject().put(".sv", "timestamp"));
                Cloud.http("PUT", url("/live/" + bid + "/" + Cloud.uid()), me.toString());
            } catch (Exception ignored) {
            }
        }).start();
    }

    /** "Still watching" (every minute while ZH Play shows it). */
    private static void beat(String bid) {
        try {
            Cloud.http("PUT", url("/live/" + bid + "/" + Cloud.uid() + "/at"), new JSONObject().put(".sv", "timestamp").toString());
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ reminder at start time (also without push)

    static void channel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(CH, "ZH Play announcements", NotificationManager.IMPORTANCE_HIGH));
                nm.createNotificationChannel(new NotificationChannel(CH_LIVE, "ZH Play live broadcasts", NotificationManager.IMPORTANCE_HIGH));
            }
        }
    }

    private static void remind(Context c) {
        JSONObject b = current();
        if (b == null) return;
        long start = b.optLong("start", 0);
        String key = b.optString("id") + ":" + start;
        if (start <= System.currentTimeMillis() || key.equals(Store.getStr("live_alarm", ""))) return;
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getBroadcast(c, 4401, new Intent(c, Reminder.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            if (am != null) {
                if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, start, pi);
                else am.set(AlarmManager.RTC_WAKEUP, start, pi);
                long end = b.optLong("end", 0);
                if (end > start) {                    // at the end time: clear its notification, even if the app isn't opened
                    PendingIntent pe = PendingIntent.getBroadcast(c, 4404, new Intent(c, Reminder.class).setAction(ACTION_END),
                            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
                    if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end + 60000, pe);
                    else am.set(AlarmManager.RTC_WAKEUP, end + 60000, pe);
                }
                Store.putStr("live_alarm", key);
            }
        } catch (Exception ignored) {
        }
    }

    /** A notification that opens the broadcast. */
    static void notify(Context c, String title, String body) {
        notify(c, title, body, "");
    }

    static void notify(Context c, String title, String body, String link) {
        notify(c, title, body, link, "auto");
    }

    static void notify(Context c, String title, String body, String link, String mode) {
        notify(c, title, body, link, mode, false);
    }

    /** live = a broadcast alert (its own channel); otherwise an announcement. Nothing is shown if the person turned it off. */
    static void notify(Context c, String title, String body, String link, String mode, boolean live) {
        if (live ? !liveAlertsOn() : !newsOn()) return;
        try {
            channel(c);
            Intent open = new Intent(c, LiveActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("url", link == null ? "" : link).putExtra("open", mode == null ? "auto" : mode);
            PendingIntent pi = PendingIntent.getActivity(c, 4402, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            android.app.Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(c, live ? CH_LIVE : CH) : new android.app.Notification.Builder(c);
            nb.setSmallIcon(R.drawable.lc_tv).setContentTitle(UiKit.noEmoji(title)).setContentText(UiKit.noEmoji(body)).setAutoCancel(true).setContentIntent(pi)
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(body));      // full message, not one cut line
            if (Build.VERSION.SDK_INT >= 21) nb.setColor(0xFF8B5CF6).setCategory(android.app.Notification.CATEGORY_RECOMMENDATION);
            try {
                nb.setLargeIcon(android.graphics.BitmapFactory.decodeResource(c.getResources(), R.drawable.zh_logo));
            } catch (Throwable ignored) {
            }
            if (Build.VERSION.SDK_INT < 26) nb.setPriority(android.app.Notification.PRIORITY_HIGH);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(live ? 4403 : 4405, nb.build());
        } catch (Exception ignored) {
        }
    }

    /** Alarm at the broadcast's start time. */
    static final String ACTION_END = "com.tamil.castplay.BROADCAST_END";

    public static class Reminder extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (ACTION_END.equals(i.getAction())) {          // the broadcast's end time has passed
                clearNotifications(c, true);
                return;
            }
            JSONObject b = current();
            if (b == null || "ended".equals(b.optString("state"))) return;
            Broadcast.notify(c, "🔴 " + T.t("LIVE NOW") + ": " + b.optString("title"), T.t("Tap to watch on ZH Play"), "", "auto", true);
        }
    }

    /**
     * Removes ZH Play's broadcast notifications from the shade — the ones the app posted and the ones Google's
     * push service posted by itself while the app was closed. liveOnly: just live / scheduled broadcast alerts;
     * otherwise announcements too.
     */
    static void clearNotifications(Context c, boolean liveOnly) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.cancel(4403);
            if (!liveOnly) nm.cancel(4405);
            if (Build.VERSION.SDK_INT < 23) return;
            for (android.service.notification.StatusBarNotification sbn : nm.getActiveNotifications()) {
                android.app.Notification n = sbn.getNotification();
                String ch = Build.VERSION.SDK_INT >= 26 ? n.getChannelId() : null;
                CharSequence t = n.extras == null ? null : n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE);
                String title = t == null ? "" : t.toString();
                boolean liveAlert = CH_LIVE.equals(ch) || title.startsWith("🔴") || title.startsWith("📅");
                boolean news = CH.equals(ch);
                if (liveAlert || (!liveOnly && news)) nm.cancel(sbn.getTag(), sbn.getId());
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ admin helpers

    // ------------------------------------------------------------------ ended broadcasts can't be replayed

    private static java.util.Set<String> keys() {
        java.util.Set<String> s = new java.util.HashSet<>();
        try {
            JSONArray a = new JSONArray(Store.getStr("bc_urls", "[]"));
            for (int i = 0; i < a.length(); i++) s.add(a.optString(i));
        } catch (Exception ignored) {
        }
        return s;
    }

    private static void remember(String url) {
        if (url == null || url.isEmpty()) return;
        java.util.Set<String> s = keys();
        if (s.add(Store.resumeKey(url))) {
            JSONArray a = new JSONArray();
            for (String k : s) a.put(k);
            while (a.length() > 40) a.remove(0);
            Store.putStr("bc_urls", a.toString());
        }
    }

    /** Broadcast items are titled "🔴 …" (so the same movie from your own Seedr isn't affected). */
    static boolean fromBroadcast(String title) {
        return title != null && title.startsWith("🔴 ");
    }

    /** A link that came from an admin broadcast (kept out of Recent / Continue watching). */
    static boolean isBroadcastUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String k = Store.resumeKey(url);
        if (keys().contains(k)) return true;
        JSONObject b = current();                                  // also the current one, before anyone tapped it
        if (b == null) return false;
        String u = b.optString("url");
        return !u.isEmpty() && (Store.resumeKey(u).equals(k) || Store.resumeKey(Links.direct(u)).equals(k));
    }

    /** True while this broadcast link is live (otherwise it must not play). */
    static boolean liveUrl(String url) {
        JSONObject b = current();
        if (b == null || !"live".equals(phase(b))) return false;
        String k = Store.resumeKey(url), u = b.optString("url");
        return Store.resumeKey(u).equals(k) || Store.resumeKey(Links.direct(u)).equals(k);
    }

    /** The broadcast is over: remove its links from Recent / Continue watching and their positions. */
    private static void cleanUpEnded(Context c) {
        for (String k : keys()) {
            if (liveUrl(k)) continue;
            Store.removeRecent(k);
            Store.removeHistory(k);
        }
        clearNotifications(c, true);                  // the "🔴 LIVE NOW" / scheduled notifications, now stale — wherever they came from
    }

    static String kindLabel(String k) {
        return "youtube".equals(k) ? "YouTube Live" : "premiere".equals(k) ? T.t("Premiere (video file, in sync)") : T.t("Live stream (.m3u8)");
    }

    static String newId() {
        return Long.toString(System.currentTimeMillis(), 36).toUpperCase(Locale.ROOT);
    }
}
