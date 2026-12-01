package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** 💡 Keeps the LED strip following the TV (also while other apps play, for 🎵 sound mode). */
public class LedService extends Service {
    private static final String CH = "zh_led";
    private static final int ID = 4901;

    @Override
    public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(new NotificationChannel(CH, "LED strip", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CH);
        } else {
            //noinspection deprecation
            b = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 4902, new Intent(this, LedActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification n = b.setSmallIcon(android.R.drawable.star_on)
                .setContentTitle("💡 " + T.t("LED strip sync is on"))
                .setContentText(T.t("Tap to change or switch it off"))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(ID, n);
        } catch (Throwable t) {
            stopSelf();                                    // e.g. Bluetooth permission not given yet
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (LedSync.OFF.equals(LedSync.mode()) || LedSync.address().isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        LedSync.start(this);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        LedSync.stop();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}
