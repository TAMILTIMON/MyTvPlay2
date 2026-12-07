package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import fi.iki.elonen.NanoHTTPD;

/** Keeps the phone web page / remote control running, even while a video plays. */
public class RemoteService extends Service {
    public static final int PORT = 8080;
    public static volatile String error = null;
    public static volatile boolean running = false;

    private WebServer server;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, RemoteService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            error = "Could not start the phone remote: " + e;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        goForeground();
        Store.init(this);
        try {
            server = new WebServer(this, PORT);
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
            running = true;
            error = null;
            PairCode.generate();   // fresh pairing code on service start
            Discovery.register(this);
            if (Ui.isTv(this)) Cloud.startTv(getApplicationContext());     // commands from the account's phones, anywhere
            if (Ui.isTv(this) || !Store.getStr("dl_list", "[]").equals("[]")) TorrentDownloads.resumeAll(this);
            if (Ui.isTv(this)) FastKeys.ensure(this);   // fast keys ready before the first press
            KeyLine.start(this);                        // always-open key line for phones
        } catch (Exception e) {
            server = null;
            running = false;
            error = "Could not start the phone page. Is another app using port " + PORT + "?";
        }
    }

    private void goForeground() {
        try {
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                NotificationChannel ch = new NotificationChannel("remote", "Phone remote",
                        NotificationManager.IMPORTANCE_MIN);
                if (nm != null) nm.createNotificationChannel(ch);
                b = new Notification.Builder(this, "remote");
            } else {
                b = new Notification.Builder(this);
            }
            Notification n = b.setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle(UiKit.noEmoji("ZH Play"))
                    .setContentText(UiKit.noEmoji("Phone remote: http://" + Net.ip() + ":" + PORT))
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(1, n);
            }
        } catch (Exception ignored) {
            // Still works as a normal service while the app is open.
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Store.getBool("exited", false) && !Ui.isTv(this)) {      // ZH Play was exited: don't come back by itself
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        running = false;
        Discovery.unregister(this);
        LocalShare.releaseLocks();
        if (server != null) server.stop();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
