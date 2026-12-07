package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.IBinder;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 📱 This phone helps the TV's AI (phone side). While on, the phone asks the TV for movie pictures over home Wi-Fi,
 * recognises them with the AI (Google ML Kit, on the phone) and sends back what it saw. Any number of phones can help
 * the same TV — each one makes the TV's AI faster, and the TV's own memory stays free for the movie.
 *
 * Switch: phone remote → "Use this phone for the TV's AI". Stops by itself when the TV can't be reached for a minute.
 */
public class AiHelperService extends Service {
    private static final String CH = "zh_ai_helper";
    private static final int ID = 7341;
    private static volatile boolean running;
    private static volatile int done;
    private static volatile String status = "";
    private Thread worker;

    static boolean on() {
        return Store.getBool("ai_helper", false);
    }

    static boolean running() {
        return running;
    }

    static int done() {
        return done;
    }

    static String status() {
        return status;
    }

    /** The phone remote's switch. ip = the TV. */
    static void set(Context c, boolean on, String ip) {
        Store.putBool("ai_helper", on);
        if (ip != null && !ip.isEmpty()) Store.putStr("ai_helper_tv", ip);
        Intent i = new Intent(c, AiHelperService.class);
        if (!on) {
            if (starting) stopAsked = true;                        // stop after startForeground (else Android crashes the app)
            else c.stopService(i);
            return;
        }
        try {
            starting = true;
            stopAsked = false;
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            starting = false;
            status = T.t("Couldn't start") + ": " + t.getMessage();
        }
    }

    private static volatile boolean starting, stopAsked;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification note(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm != null) nm.createNotificationChannel(new NotificationChannel(CH, "TV AI helper", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CH);
        } else b = new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.star_on).setContentTitle(UiKit.noEmoji(T.t("Helping the TV's AI")))
                .setContentText(UiKit.noEmoji(text)).setOngoing(true).build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = note(T.t("Waiting for a movie on the TV…"));
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
        } catch (Throwable t) {
            starting = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        starting = false;
        if (stopAsked || !on()) {
            stopAsked = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker == null || !worker.isAlive()) {
            running = true;
            worker = new Thread(this::loop, "zh-ai-helper");
            worker.setPriority(Thread.NORM_PRIORITY - 1);
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        status = T.t("Off");
        super.onDestroy();
    }

    private void loop() {
        ImageLabeler labeler = null;
        long lastOk = System.currentTimeMillis(), lastNote = 0;
        HashMap<String, String> q = new HashMap<>();
        try {
            labeler = ImageLabeling.getClient(new ImageLabelerOptions.Builder().setConfidenceThreshold(0.35f).build());
            while (running && on()) {
                String ip = Store.getStr("ai_helper_tv", "");
                if (ip.isEmpty()) break;
                try {
                    q.clear();
                    q.put("id", Cloud.deviceId());
                    q.put("name", Build.MODEL);
                    q.put("wait", "1500");
                    JSONObject j = TvClient.postDirect(ip, "/aijob", q);
                    lastOk = System.currentTimeMillis();
                    if (j.optBoolean("off")) {
                        status = T.t("The TV has phone help switched off");
                        Thread.sleep(5000);
                        continue;
                    }
                    String b64 = j.optString("jpeg", "");
                    if (b64.isEmpty()) {                                     // nothing to do now (no movie / LEDs off)
                        status = T.t("Connected — waiting for a movie on the TV");
                        continue;
                    }
                    byte[] d = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                    Bitmap bmp = BitmapFactory.decodeByteArray(d, 0, d.length);
                    if (bmp == null) continue;
                    long t0 = System.currentTimeMillis();
                    List<ImageLabel> labels = Tasks.await(labeler.process(InputImage.fromBitmap(bmp, 0)), 4, TimeUnit.SECONDS);
                    int ms = (int) (System.currentTimeMillis() - t0);
                    bmp.recycle();
                    JSONArray a = new JSONArray();
                    for (ImageLabel l : labels) a.put(new JSONArray().put(l.getText()).put(Math.round(l.getConfidence() * 1000) / 1000.0));
                    q.clear();
                    q.put("id", Cloud.deviceId());
                    q.put("job", String.valueOf(j.optLong("job")));
                    q.put("ms", String.valueOf(ms));
                    q.put("labels", a.toString());
                    TvClient.postDirect(ip, "/airesult", q);
                    done++;
                    status = T.t("Helping") + " · " + done + " " + T.t("pictures") + " · " + ms + " ms";
                    long now = System.currentTimeMillis();
                    if (now - lastNote > 15000) {                             // the notification, now and then
                        lastNote = now;
                        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                        if (nm != null) nm.notify(ID, note(status));
                    }
                } catch (TvClient.AuthNeeded e) {
                    status = T.t("The TV asks for its PIN — open the remote and connect again");
                    break;
                } catch (InterruptedException e) {
                    break;
                } catch (Exception e) {
                    status = T.t("Can't reach the TV — trying again");
                    if (System.currentTimeMillis() - lastOk > 60_000) break;   // a minute without the TV: stop
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            status = T.t("The AI couldn't start on this phone");
        } finally {
            try {
                if (labeler != null) labeler.close();
            } catch (Throwable ignored) {
            }
            running = false;
            stopSelf();
        }
    }
}
