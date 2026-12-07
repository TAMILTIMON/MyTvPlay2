package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import java.util.List;
import java.util.Locale;

/** ZH Torrent's notification: "2 downloading · ↓ 3.1 MB/s", Pause all / Resume all; and "Downloaded ✓". */
final class TorrentNotify {
    private TorrentNotify() {
    }

    private static final String CH = "zh_torrent", CH_DONE = "zh_torrent_done";
    private static final int ID = 4961;
    private static final String PAUSE = "com.tamil.castplay.TORRENT_PAUSE_ALL", RESUME = "com.tamil.castplay.TORRENT_RESUME_ALL";
    private static boolean registered, shown;
    private static String last = "";

    static void update(Context app, List<TorrentDownloads.Dl> all, long down, long up) {
        if (app == null) return;
        int dl = 0, paused = 0, queued = 0, seeding = 0;
        float prog = 0;
        for (TorrentDownloads.Dl d : all) {
            String k = d.kind();
            if (k.equals("Downloading")) {
                dl++;
                prog += d.progress;
            } else if (k.equals("Paused")) paused++;
            else if (k.equals("Queued")) queued++;
            else if (k.equals("Seeding")) seeding++;
        }
        boolean show = dl > 0 || queued > 0 || seeding > 0 || paused > 0;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (!show) {
                if (shown) nm.cancel(ID);
                shown = false;
                return;
            }
            String title = "ZH Torrent  ·  " + (dl > 0 ? dl + " " + T.t("downloading") : paused > 0 && dl == 0 && queued == 0 ? T.t("paused") : T.t("waiting"));
            String text = String.format(Locale.US, "↓ %s/s   ↑ %s/s", SeedrApi.fmtBytes(down), SeedrApi.fmtBytes(up))
                    + (queued > 0 ? "  ·  " + queued + " " + T.t("queued") : "")
                    + (paused > 0 ? "  ·  " + paused + " " + T.t("paused") : "")
                    + (seeding > 0 ? "  ·  " + seeding + " " + T.t("sharing") : "");
            if ((title + text).equals(last) && shown) return;
            last = title + text;
            register(app);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH, "ZH Torrent", NotificationManager.IMPORTANCE_LOW));
                b = new Notification.Builder(app, CH);
            } else {
                //noinspection deprecation
                b = new Notification.Builder(app);
            }
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent open = PendingIntent.getActivity(app, ID, new Intent(app, TorrentManagerActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), fl);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(UiKit.noEmoji(title))
                    .setContentText(UiKit.noEmoji(text))
                    .setContentIntent(open)
                    .setOngoing(dl > 0)
                    .setOnlyAlertOnce(true);
            if (dl > 0) b.setProgress(100, (int) (prog / dl * 100), false);
            //noinspection deprecation
            if (dl > 0 || queued > 0 || seeding > 0)
                b.addAction(android.R.drawable.ic_media_pause, T.t("Pause all"),
                        PendingIntent.getBroadcast(app, ID + 1, new Intent(PAUSE).setPackage(app.getPackageName()), fl));
            //noinspection deprecation
            if (paused > 0)
                b.addAction(android.R.drawable.ic_media_play, T.t("Resume all"),
                        PendingIntent.getBroadcast(app, ID + 2, new Intent(RESUME).setPackage(app.getPackageName()), fl));
            nm.notify(ID, b.build());
            shown = true;
        } catch (Throwable ignored) {
        }
    }

    static void finished(Context app, String name) {
        if (app == null) return;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH_DONE, "ZH Torrent finished", NotificationManager.IMPORTANCE_DEFAULT));
                b = new Notification.Builder(app, CH_DONE);
            } else {
                //noinspection deprecation
                b = new Notification.Builder(app);
            }
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent open = PendingIntent.getActivity(app, ID + 3, new Intent(app, TorrentManagerActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), fl);
            nm.notify(ID + 10 + Math.abs(name.hashCode() % 1000), b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(UiKit.noEmoji("✅ " + T.t("Downloaded")))
                    .setContentText(UiKit.noEmoji(name))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build());
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void register(Context app) {
        if (registered) return;
        registered = true;
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    if (PAUSE.equals(i.getAction())) TorrentDownloads.pauseAll();
                    else TorrentDownloads.resumeAllPaused();
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(PAUSE);
            f.addAction(RESUME);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(r, f);
        } catch (Throwable ignored) {
        }
    }
}
