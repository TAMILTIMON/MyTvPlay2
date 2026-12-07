package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** 💡 Keeps the LED strip following the TV (also while other apps play, for 🎵 sound mode). */
public class LedService extends Service {
    private static final String CH = "zh_led";
    private static final int ID = 4901;
    static final String EXTRA_CODE = "cap_code", EXTRA_DATA = "cap_data";
    private Notification note;

    /** 📺 Screen follow: hands Android's screen permission to the service (which must be in front first). */
    static void startCapture(Context c, int code, Intent data) {
        Intent i = new Intent(c, LedService.class).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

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
        Notification n = note = b.setSmallIcon(android.R.drawable.star_on)
                .setContentTitle(UiKit.noEmoji(T.t("LED strip sync is on")))
                .setContentText(UiKit.noEmoji(T.t("Tap to change or switch it off")))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, types(false));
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
        LedUsbWatch.start(this);                           // a camera plugged in later starts by itself
        Intent data = intent == null ? null : intent.getParcelableExtra(EXTRA_DATA);
        if (data != null) {
            try {                                          // Android 10+: in front as a screen-capture service first
                if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note, types(true));
                LedCapture.start(this, intent.getIntExtra(EXTRA_CODE, 0), data);
            } catch (Throwable ignored) {
                // not allowed on this TV: colours keep following ZH Play's player
            }
        }
        return START_STICKY;
    }

    /** What the service does in the background: Bluetooth, + screen capture, + the camera (when used). */
    private int types(boolean capture) {
        int t = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (capture || LedCapture.active()) t |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        if (Build.VERSION.SDK_INT >= 30 && LedCamera.wanted() && LedCamera.cameraAllowed(this))
            t |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        return t;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        LedCapture.stop();
        LedCamera.stop();
        LedSync.stop();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}
