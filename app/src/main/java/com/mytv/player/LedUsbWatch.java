package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * 📷 Plug in a USB camera (Logitech B525…) → ZH Play notices it right away:
 * a notification, and the LED camera starts by itself when Camera is switched on.
 * Unplugging stops it cleanly. Before this, a camera that wasn't there when the lights started
 * (e.g. right after the TV switched on) stayed "No camera found" until the LED screen was opened.
 *
 * Two ways in: a USB plug-in broadcast while ZH Play runs, and Android's camera list
 * (a USB camera appears there a moment after it's plugged). UsbCameraActivity handles a plug-in
 * while ZH Play isn't running at all.
 */
final class LedUsbWatch {
    private LedUsbWatch() {
    }

    private static final String CH = "zh_camera";
    private static final int NOTE_ID = 4941;
    private static boolean started;
    private static long lastNote;
    private static Context app;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Camera ids already known: Android also says "available" when ZH Play itself lets a camera go. */
    private static final java.util.Set<String> KNOWN = new java.util.HashSet<>();
    private static long watchSince;

    /** Start watching (once per app start). */
    static synchronized void start(Context c) {
        if (started || c == null) return;
        started = true;
        app = c.getApplicationContext();
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context cx, Intent i) {
                    UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (d == null || !LedCamera.isVideo(d)) return;
                    if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) plugged(name(d));
                    else unplugged();
                }
            };
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);   // system broadcasts
            else app.registerReceiver(r, f);
        } catch (Throwable ignored) {
        }
        watchSince = System.currentTimeMillis();
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                CameraManager cm = (CameraManager) app.getSystemService(Context.CAMERA_SERVICE);
                if (cm != null) cm.registerAvailabilityCallback(new CameraManager.AvailabilityCallback() {
                    @Override
                    public void onCameraAvailable(String id) {
                        // the first calls right after starting just list what's already there
                        boolean fresh = KNOWN.add(id) && System.currentTimeMillis() - watchSince > 2500;
                        if (fresh && isExternal(cm, id)) plugged(T.t("USB camera"));
                    }

                    @Override
                    public void onCameraUnavailable(String id) {
                        // also called while ZH Play itself uses the camera: nothing to do
                    }
                }, MAIN);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isExternal(CameraManager cm, String id) {
        try {
            Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            return f != null && Build.VERSION.SDK_INT >= 23 && f == CameraCharacteristics.LENS_FACING_EXTERNAL;
        } catch (Throwable t) {
            return false;
        }
    }

    static String name(UsbDevice d) {
        String n = Build.VERSION.SDK_INT >= 21 ? d.getProductName() : null;
        return n == null || n.trim().isEmpty() ? T.t("USB camera") : n.trim();
    }

    /** A camera was plugged in (or Android just made it available). */
    static void plugged(String name) {
        if (app == null) return;
        long now = System.currentTimeMillis();
        boolean wanted = LedCamera.wanted();
        // the camera needs a moment after plugging before Android can open it
        MAIN.postDelayed(() -> {
            if (LedCamera.wanted() && !LedCamera.active()) {
                LedCamera.stop();
                LedCamera.start(app);
            }
        }, 1500);
        MAIN.postDelayed(() -> {                                 // some cameras need longer: one more try
            if (LedCamera.wanted() && !LedCamera.active()) {
                LedCamera.stop();
                LedCamera.start(app);
            }
        }, 5000);
        if (now - lastNote < 15000) return;                      // the USB + camera-list signals come together: one note
        lastNote = now;
        notify("📷 " + name + " " + T.t("connected"),
                wanted ? T.t("The LED lights now follow the camera") : T.t("Tap to use it for the LED lights (LED strip → Camera)"));
    }

    static void unplugged() {
        if (app == null) return;
        MAIN.postDelayed(() -> {                                 // its camera id may come back on the next plug-in
            try {
                CameraManager cm = (CameraManager) app.getSystemService(Context.CAMERA_SERVICE);
                java.util.Set<String> now = new java.util.HashSet<>(java.util.Arrays.asList(cm.getCameraIdList()));
                KNOWN.retainAll(now);
            } catch (Throwable t) {
                KNOWN.clear();
            }
        }, 2500);
        MAIN.post(() -> {
            if (LedCamera.active()) LedCamera.stop();
        });
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTE_ID);
        } catch (Throwable ignored) {
        }
    }

    private static void notify(String title, String text) {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH, "Camera plugged in", NotificationManager.IMPORTANCE_DEFAULT));
                b = new Notification.Builder(app, CH);
            } else {
                //noinspection deprecation
                b = new Notification.Builder(app);
            }
            PendingIntent open = PendingIntent.getActivity(app, NOTE_ID, new Intent(app, LedActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            nm.notify(NOTE_ID, b.setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle(UiKit.noEmoji(title))
                    .setContentText(UiKit.noEmoji(text))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build());
        } catch (Throwable ignored) {
        }
        MAIN.post(() -> {                                        // a toast too (TV notifications are easy to miss)
            try {
                UiKit.makeToast(app, title, android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        });
    }
}
