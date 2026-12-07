package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * 📱→📺 "This phone downloads, the TV plays" — a free stand-in for Seedr with no space limit but the phone's.
 *
 * The phone's torrent engine downloads only the chosen episode(s), in order, into the phone's storage,
 * and the TV plays them from the phone over Wi-Fi (http://phone:8080/torrent/…, the same streaming the
 * TV uses for its own torrents). The TV only plays a normal video stream: no torrent work, no storage,
 * easy on a 1 GB TV. While the TV watches episode 1, the phone keeps going with episode 2, 3…
 * A notification shows progress with a Stop button; it stops by itself 15 min after the TV last asked.
 */
final class PhoneTorrent {
    private PhoneTorrent() {
    }

    private static final String CH = "zh_phone_torrent";
    private static final int NOTE = 4951;
    private static final String ACTION_STOP = "com.tamil.castplay.PHONE_TORRENT_STOP";
    private static final long IDLE_STOP_MS = 15 * 60 * 1000L;

    private static volatile long lastServe;
    private static volatile int runToken;
    private static volatile String title = "";
    private static boolean stopRegistered;

    /** The TV read a piece from this phone (WebServer /torrent/). */
    static void served() {
        lastServe = System.currentTimeMillis();
    }

    /**
     * Start: items = {torrent link with a file choice ("#zhfile=N"), title}. The first plays now on the TV,
     * the rest are queued there and downloaded here one after another.
     */
    static void cast(final Context c, final String tvIp, final List<String[]> items) {
        if (items == null || items.isEmpty() || tvIp == null || tvIp.isEmpty()) return;
        final Context app = c.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        final int token = ++runToken;
        toast(main, app, "📱 " + T.t("This phone is getting the torrent… the TV starts in a moment"));
        RemoteService.start(app);                                       // the phone's server the TV reads from
        new Thread(() -> {
            try {
                TorrentEngine te = TorrentEngine.get(app);
                // the same link as "Look inside" used: its saved file list is reused, no second wait
                List<Store.Item> got = te.open(items.get(0)[0]);            // metadata + start the chosen file
                if (got.isEmpty()) throw new Exception(T.t("This torrent has no video"));
                String hash = te.currentHash();
                String phone = Net.ip();
                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < items.size(); i++) {
                    int idx = TorrentEngine.chosenFile(items.get(i)[0]);
                    order.add(idx);
                    String name = items.get(i)[1];
                    String url = "http://" + phone + ":" + RemoteService.PORT + "/torrent/" + hash + "/" + idx + "/" + Uri.encode(name);
                    HashMap<String, String> p = new HashMap<>();
                    p.put("url", url);
                    p.put("title", name);
                    p.put("mode", i == 0 ? "now" : "queue");
                    JSONObject r = TvClient.post(tvIp, "/play", p);
                    if (i == 0 && !r.optBoolean("ok", true)) throw new Exception(r.optString("msg", T.t("The TV said no")));
                }
                title = items.get(0)[1];
                served();
                toast(main, app, "📺 " + T.t("Playing on TV — this phone downloads it") + (items.size() > 1 ? " (" + items.size() + " " + T.t("episodes") + ")" : ""));
                watch(app, te, hash, order, items, token);
            } catch (TvClient.AuthNeeded e) {
                toast(main, app, T.t("Open the remote and enter the TV PIN first"));
            } catch (Exception e) {
                toast(main, app, "⚠ " + e.getMessage());
                cancelNote(app);
            }
        }, "phone-torrent").start();
    }

    /** Download the episodes in order (ahead of the TV), keep the notification up to date, stop when idle. */
    private static void watch(Context app, TorrentEngine te, String hash, List<Integer> order, List<String[]> items, int token) {
        registerStop(app);
        while (token == runToken) {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                break;
            }
            if (!te.isActiveHash(hash)) break;                          // another torrent opened / stopped
            if (System.currentTimeMillis() - lastServe > IDLE_STOP_MS) {   // the TV stopped watching long ago
                te.stop();                                               // (the downloaded data stays)
                break;
            }
            // the file being downloaded is the one the TV asked for last (it may have skipped ahead).
            // Once it is fully on the phone, go on with the next ticked one that isn't (the TV keeps
            // playing the finished one from storage).
            int cur = te.activeFile();
            if (cur >= 0 && te.fileComplete(hash, cur)) {
                int from = Math.max(0, order.indexOf(cur));
                for (int k = 0; k < order.size(); k++) {
                    int idx = order.get((from + k) % order.size());
                    if (!te.fileComplete(hash, idx)) {
                        te.prepare(hash, idx);
                        break;
                    }
                }
            }
            int at = order.indexOf(te.activeFile());
            boolean allDone = true;
            for (int idx : order) if (!te.fileComplete(hash, idx)) allDone = false;
            String line;
            try {
                JSONObject s = te.status();
                String ep = at >= 0 ? items.get(at)[1] : "";
                line = (allDone ? T.t("All episodes are on the phone") + "  ·  " : (at >= 0 ? (at + 1) + "/" + order.size() + "  " + ep + "  ·  " : ""))
                        + s.optInt("peers") + " " + T.t("peers") + "  ·  "
                        + String.format(Locale.US, "%.1f MB/s", s.optLong("speed") / 1048576f);
            } catch (Exception e) {
                line = te.shortStatus();
            }
            note(app, "📱→📺 " + title, line);
        }
        cancelNote(app);
    }

    static void stop(Context c) {
        runToken++;
        try {
            TorrentEngine.get(c.getApplicationContext()).stopAsync();
        } catch (Throwable ignored) {
        }
        cancelNote(c.getApplicationContext());
    }

    // ------------------------------------------------------------------ notification

    private static void registerStop(Context app) {
        synchronized (PhoneTorrent.class) {
            if (stopRegistered) return;
            stopRegistered = true;
        }
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context cx, Intent i) {
                    stop(cx);
                }
            };
            IntentFilter f = new IntentFilter(ACTION_STOP);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(r, f);
        } catch (Throwable ignored) {
        }
    }

    private static void note(Context app, String t, String text) {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH, "Phone downloads for the TV", NotificationManager.IMPORTANCE_LOW));
                b = new Notification.Builder(app, CH);
            } else {
                //noinspection deprecation
                b = new Notification.Builder(app);
            }
            int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent stop = PendingIntent.getBroadcast(app, NOTE, new Intent(ACTION_STOP).setPackage(app.getPackageName()), fl);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(UiKit.noEmoji(t))
                    .setContentText(UiKit.noEmoji(text))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true);
            //noinspection deprecation
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, T.t("Stop"), stop);
            nm.notify(NOTE, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static void cancelNote(Context app) {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTE);
        } catch (Throwable ignored) {
        }
    }

    private static void toast(Handler main, Context app, String msg) {
        main.post(() -> {
            try {
                UiKit.makeToast(app, msg, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        });
    }
}
