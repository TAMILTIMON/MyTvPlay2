package com.mytv.player;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 🎮 This phone as a BLUETOOTH game controller (Android 9+ "HID device" mode): pair it like any Bluetooth pad with
 * an Android TV / Google TV / Fire TV, a Windows / Mac / Linux PC (Steam too), a tablet or another phone — no app
 * needed on the other side. Uses the same controls as the Wi-Fi pad; only the report differs slightly:
 * here the other device sees a plain "gamepad" (Android's Generic layout), so the right stick is Z / Rz and the
 * triggers are Brake (LT) / Accelerator (RT), which is how Android and Windows read generic pads.
 */
@TargetApi(28)
@SuppressLint("MissingPermission")
final class BtGamepad {
    interface Listener {
        /** connected: the device playing now (null when none). */
        void changed(String text, BluetoothDevice connected);
    }

    /** Report ID 1 · 16 buttons · hat · X Y Z Rz (sticks) · Brake Accelerator (LT RT). 1 + 9 bytes. */
    static final byte[] DESCRIPTOR = GamepadHid.bytes(
            0x05, 0x01, 0x09, 0x05, 0xA1, 0x01, 0x85, 0x01,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x10, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02,
            0x05, 0x01, 0x09, 0x39, 0x15, 0x00, 0x25, 0x07, 0x35, 0x00, 0x46, 0x3B, 0x01, 0x65, 0x14,
            0x75, 0x04, 0x95, 0x01, 0x81, 0x42,
            0x65, 0x00, 0x75, 0x04, 0x95, 0x01, 0x81, 0x03,
            0x09, 0x30, 0x09, 0x31, 0x09, 0x32, 0x09, 0x35,
            0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x04, 0x81, 0x02,
            0x05, 0x02, 0x09, 0xC5, 0x09, 0xC4,
            0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x02, 0x81, 0x02,
            0xC0);

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private final byte[] last = {0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0};   // Wi-Fi order
    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private volatile BluetoothDevice host;
    private boolean registered, closed;
    private BluetoothDevice wanted;
    private volatile boolean pending;

    BtGamepad(Context c, Listener l) {
        app = c.getApplicationContext();
        listener = l;
    }

    /** Phone can do it at all (Android 9+, Bluetooth present). */
    static boolean possible() {
        return android.os.Build.VERSION.SDK_INT >= 28 && BluetoothAdapter.getDefaultAdapter() != null;
    }

    BluetoothAdapter adapter() {
        return adapter;
    }

    BluetoothDevice host() {
        return host;
    }

    /** Becomes a Bluetooth controller. false: this phone has no controller mode. */
    boolean start() {
        adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return false;
        if (hid != null) return true;
        try {
            boolean ok = adapter.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (closed) {
                        adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy);
                        return;
                    }
                    hid = (BluetoothHidDevice) proxy;
                    register();
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    hid = null;
                    registered = false;
                    host = null;
                    say(T.t("Bluetooth controller mode stopped"), null);
                }
            }, BluetoothProfile.HID_DEVICE);
            if (!ok) return false;
        } catch (Throwable e) {
            return false;
        }
        say(T.t("Starting Bluetooth controller…"), null);
        main.postDelayed(() -> {
            if (hid == null && !closed) say(T.t("This phone doesn't offer Bluetooth controller mode"), null);
        }, 4000);
        return true;
    }

    private void register() {
        try {
            BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings("ZH Play Gamepad",
                    "Phone game controller", "ZH Play", BluetoothHidDevice.SUBCLASS2_GAMEPAD, DESCRIPTOR);
            hid.registerApp(sdp, null, null, out, new BluetoothHidDevice.Callback() {
                @Override
                public void onAppStatusChanged(BluetoothDevice plugged, boolean reg) {
                    registered = reg;
                    if (!reg) {
                        host = null;
                        say(T.t("Bluetooth controller is off (another app may be using it)"), null);
                        return;
                    }
                    BluetoothDevice d = wanted != null ? wanted : plugged;
                    if (d != null) hid.connect(d);
                    say(T.t("Ready: pair from the TV / PC, or pick a paired device"), null);
                }

                @Override
                public void onConnectionStateChanged(BluetoothDevice d, int state) {
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        host = d;
                        say(T.t("Playing on") + " " + name(d), d);
                        sent[2] = 15;                                  // force one fresh report
                        send(last);
                    } else if (state == BluetoothProfile.STATE_CONNECTING) {
                        say(T.t("Connecting to") + " " + name(d) + "…", null);
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED && d.equals(host)) {
                        host = null;
                        say(T.t("Disconnected from") + " " + name(d), null);
                    }
                }

                @Override
                public void onGetReport(BluetoothDevice d, byte type, byte id, int size) {
                    try {
                        hid.replyReport(d, type, (byte) 1, convert(last));
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onSetReport(BluetoothDevice d, byte type, byte id, byte[] data) {
                    try {
                        hid.reportError(d, BluetoothHidDevice.ERROR_RSP_SUCCESS);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable e) {
            say(T.t("This phone doesn't offer Bluetooth controller mode"), null);
        }
    }

    /** Plays on an already paired device (TV, PC…). */
    void connect(final BluetoothDevice d) {
        wanted = d;
        say(T.t("Connecting to") + " " + name(d) + "…", null);
        if (hid == null || !registered) {                          // done once registered
            watch(d);
            return;
        }
        try {
            if (host != null && !host.equals(d)) hid.disconnect(host);
            if (!hid.connect(d)) {
                say(T.t("The phone couldn't start a controller connection to") + " " + name(d) + ". " + HINT, null);
                return;
            }
        } catch (Throwable e) {
            say(String.valueOf(e.getMessage()), null);
            return;
        }
        watch(d);
    }

    /** What to do when a device paired before as a "phone" won't take the controller (Batocera, Linux, Windows). */
    static final String HINT = "Forget this phone on that device and pair again from it while this Bluetooth screen is open — it must see the phone as a controller.";

    /** No answer within 12 s: say so with the fix, instead of "Connecting…" for ever. */
    private void watch(final BluetoothDevice d) {
        main.postDelayed(() -> {
            if (closed || d.equals(host) || !d.equals(wanted)) return;
            say(T.t("No answer from") + " " + name(d) + ". " + T.t(HINT), null);
        }, 12000);
    }

    /** Removes the pairing on this phone (hidden Android call; most phones allow it). */
    static boolean forget(BluetoothDevice d) {
        try {
            Object r = d.getClass().getMethod("removeBond").invoke(d);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * The Wi-Fi pad's 9-byte state. Gentle on the other side: at most one report every 12 ms (~80 a second),
     * nothing when it didn't change, and stick moves under 3/255 are ignored (finger jitter). A flood of tiny
     * stick reports can freeze slow front-ends (EmulationStation on Batocera) — this keeps it calm.
     */
    void send(byte[] wifiReport) {
        synchronized (last) {
            System.arraycopy(wifiReport, 0, last, 0, 9);
        }
        if (host == null || hid == null || pending) return;
        pending = true;
        long wait = Math.max(0, lastSentAt + MIN_GAP_MS - android.os.SystemClock.uptimeMillis());
        main.postDelayed(() -> out.execute(this::flush), wait);
    }

    private static final long MIN_GAP_MS = 12;
    private final byte[] sent = {0, 0, 8, (byte) 128, (byte) 128, (byte) 128, (byte) 128, 0, 0};   // Bluetooth order
    private volatile long lastSentAt;

    private void flush() {
        pending = false;
        BluetoothDevice h = host;
        BluetoothHidDevice x = hid;
        if (h == null || x == null) return;
        byte[] r;
        synchronized (last) {
            r = convert(last);
        }
        if (!differs(r, sent)) return;
        try {
            if (x.sendReport(h, 1, r)) {
                System.arraycopy(r, 0, sent, 0, 9);
                lastSentAt = android.os.SystemClock.uptimeMillis();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Buttons / hat / triggers: any change. Sticks: 3+ steps, or back to the exact centre / an edge. */
    private static boolean differs(byte[] a, byte[] b) {
        if (a[0] != b[0] || a[1] != b[1] || a[2] != b[2] || a[7] != b[7] || a[8] != b[8]) return true;
        for (int i = 3; i <= 6; i++) {
            int va = a[i] & 255, vb = b[i] & 255;
            if (va == vb) continue;
            if (Math.abs(va - vb) >= 3 || va == 128 || va == 0 || va == 255) return true;
        }
        return false;
    }

    /** Wi-Fi order (X Y LT Rx Ry RT) → Bluetooth order (X Y Z Rz Brake Accel). */
    static byte[] convert(byte[] w) {
        return new byte[]{w[0], w[1], w[2], w[3], w[4], w[6], w[7], w[5], w[8]};
    }

    void stop() {
        closed = true;
        try {
            if (hid != null) {
                if (host != null) {
                    send(new byte[]{0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0});
                    Thread.sleep(40);
                    hid.disconnect(host);
                }
                hid.unregisterApp();
                adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
            }
        } catch (Throwable ignored) {
        }
        hid = null;
        host = null;
        out.shutdown();
    }

    static String name(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null || n.isEmpty() ? d.getAddress() : n;
        } catch (Throwable e) {
            return "?";
        }
    }

    private void say(final String s, final BluetoothDevice d) {
        main.post(() -> listener.changed(s, d));
    }
}
