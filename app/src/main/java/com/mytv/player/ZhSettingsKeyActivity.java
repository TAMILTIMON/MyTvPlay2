package com.mytv.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;

/**
 * The remote's gear (Settings) button when Google TV's own home app is switched off.
 * On KTC "elliniko" boards the gear sends KEY_CALENDAR (scancode 397); Android opens the app that owns
 * CATEGORY_APP_CALENDAR, and Google TV's home used to catch it. This screen only forwards to the TV's Settings.
 * Off by default (manifest enabled=false): zh-home-ktc.bat switches it on together with removing Google TV's
 * home, and the undo script / ZH Home "Undo" switch it off again, so it never doubles up with Google TV.
 */
public class ZhSettingsKeyActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
