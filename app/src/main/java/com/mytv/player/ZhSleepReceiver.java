package com.mytv.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** ZH Home's sleep timer went off: pause, then the TV sleeps (see ZhHomeExtras.sleepNow). */
public class ZhSleepReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context c, Intent i) {
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                ZhHomeExtras.sleepNow(app);
            } catch (Throwable ignored) {
            }
            try {
                pr.finish();
            } catch (Throwable ignored) {
            }
        }).start();
    }
}
