package com.mytv.player;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;

/**
 * TV: asks once for Android's "microphone" permission, which Android requires before an app may read the sound
 * it plays — here only to send the film's live bars to the phone's Equalizer Pro. See-through, so the film
 * keeps playing behind Android's question; closes itself right after.
 */
public class MicPermActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT < 23
                || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            finish();
            return;
        }
        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 7);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        finish();
        overridePendingTransition(0, 0);
    }
}
