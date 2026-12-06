package com.mytv.player;

import android.app.Activity;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;

/**
 * 📷 Android opens this (invisibly) when a USB camera is plugged in — even while ZH Play isn't running.
 * It hands the camera to LedUsbWatch (notification + LED camera start) and closes at once.
 * Android also asks "Open ZH Play when this camera is connected?"; ticking "Always" lets ZH Play
 * use the camera without asking again.
 */
public class UsbCameraActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            Intent i = getIntent();
            UsbDevice d = i == null ? null : i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            LedUsbWatch.start(this);
            if (d != null && LedCamera.isVideo(d)) {
                LedUsbWatch.plugged(LedUsbWatch.name(d));
                if (LedCamera.wanted()) LedSync.settingsChanged(getApplicationContext());   // lights running → camera on
            }
        } catch (Throwable ignored) {
        }
        finish();
    }
}
