package com.mytv.player;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 💡 BanlanX SP621E (and its SP611E / SP617E / SP620E family) over Bluetooth LE.
 * Protocol, as used by three independent projects (monty68/uniled "banlanx2", xevrion/wallglow,
 * spencerhartland/SwiftSP621E): service FFE0, write characteristic FFE1, unencrypted frames
 *   A0 &lt;command&gt; &lt;byte count&gt; &lt;bytes…&gt;   — power 62, effect 63, brightness 66, colour 69.
 * The controller takes one Bluetooth connection at a time: the BanlanX app must be closed meanwhile.
 */
@SuppressLint("MissingPermission")
final class LedStrip {
    private LedStrip() {
    }

    static final UUID SERVICE = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    static final UUID WRITE = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final int[] MAKER_IDS = {20563, 5053};        // 0x5053 = "SP"
    static final int EFFECT_SOLID = 0xBE;

    // ------------------------------------------------------------------ the command frames

    static byte[] power(boolean on) {
        return frame(0x62, on ? 1 : 0);
    }

    static byte[] effect(int code) {
        return frame(0x63, code);
    }

    static byte[] brightness(int level) {
        return frame(0x66, clamp(level));
    }

    static byte[] color(int r, int g, int b, int level) {
        int[] o = ordered(r, g, b, order());
        return frame(0x69, clamp(o[0]), clamp(o[1]), clamp(o[2]), clamp(level));
    }

    /**
     * The strip's colour order: which colour each of the controller's three channels really lights.
     * "RGB" normally; many WS2812 strips are "GRB" (then pink would show green). Set in LED strip → Controller.
     */
    static String order() {
        String o = Store.getStr("led_order", "RGB");
        return o.length() == 3 && o.indexOf('R') >= 0 && o.indexOf('G') >= 0 && o.indexOf('B') >= 0 ? o : "RGB";
    }

    /** The bytes to send so the strip shows (r, g, b) with this colour order. Pure Java. */
    static int[] ordered(int r, int g, int b, String order) {
        int[] out = new int[3];
        for (int j = 0; j < 3; j++) {
            char c = order.charAt(j);
            out[j] = c == 'R' ? r : c == 'G' ? g : b;
        }
        return out;
    }

    private static byte[] frame(int cmd, int... data) {
        byte[] f = new byte[3 + data.length];
        f[0] = (byte) 0xA0;
        f[1] = (byte) cmd;
        f[2] = (byte) data.length;
        for (int i = 0; i < data.length; i++) f[3 + i] = (byte) data[i];
        return f;
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    // ------------------------------------------------------------------ finding the controller

    interface Found {
        void on(String name, String address, int rssi);
    }

    private static ScanCallback scanCb;

    /** Looks for BanlanX controllers for ms milliseconds. Returns false if Bluetooth is off / missing. */
    static boolean scan(Context c, final Found found, long ms) {
        BluetoothAdapter ad = adapter(c);
        if (ad == null || !ad.isEnabled()) return false;
        final BluetoothLeScanner sc = ad.getBluetoothLeScanner();
        if (sc == null) return false;
        stopScan(c);
        final Set<String> seen = new HashSet<>();
        scanCb = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                BluetoothDevice d = r.getDevice();
                if (d == null || seen.contains(d.getAddress())) return;
                if (!looksLikeBanlanx(r)) return;
                seen.add(d.getAddress());
                String name = r.getScanRecord() != null ? r.getScanRecord().getDeviceName() : null;
                if (name == null) {
                    try {
                        name = d.getName();
                    } catch (Throwable ignored) {
                    }
                }
                found.on(name == null || name.isEmpty() ? "LED controller" : name, d.getAddress(), r.getRssi());
            }
        };
        try {
            sc.startScan(scanCb);
        } catch (Throwable t) {
            return false;
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> stopScan(c), ms);
        return true;
    }

    static void stopScan(Context c) {
        if (scanCb == null) return;
        try {
            BluetoothAdapter ad = adapter(c);
            if (ad != null && ad.getBluetoothLeScanner() != null) ad.getBluetoothLeScanner().stopScan(scanCb);
        } catch (Throwable ignored) {
        }
        scanCb = null;
    }

    private static boolean looksLikeBanlanx(ScanResult r) {
        ScanRecord sr = r.getScanRecord();
        if (sr == null) return false;
        for (int id : MAKER_IDS) if (sr.getManufacturerSpecificData(id) != null) return true;
        List<ParcelUuid> u = sr.getServiceUuids();
        if (u != null) for (ParcelUuid p : u) {
            String s = p.getUuid().toString().toLowerCase(java.util.Locale.ROOT);
            if (s.startsWith("0000ffe0") || s.startsWith("0000e0ff")) return true;
        }
        String n = sr.getDeviceName();
        return n != null && n.toUpperCase(java.util.Locale.ROOT).matches(".*\\bSP6\\d\\dE.*|^SP\\d{3}E.*");
    }

    private static BluetoothAdapter adapter(Context c) {
        BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    // ------------------------------------------------------------------ the connection

    interface Status {
        void on(String text, boolean connected);
    }

    private static Context app;
    private static BluetoothGatt gatt;
    private static BluetoothGattCharacteristic chr;
    private static volatile boolean ready, wanted;
    private static volatile boolean writing;
    private static volatile long writeAt;
    private static byte[] pendingColor;                         // only the newest colour waits
    private static final Object lock = new Object();
    private static String address = "";
    private static Status status;
    private static Handler mainH;

    private static Handler main() {                              // made on first use
        if (mainH == null) mainH = new Handler(Looper.getMainLooper());
        return mainH;
    }
    private static int retry;

    static boolean connected() {
        return ready;
    }

    static void onStatus(Status s) {
        status = s;
    }

    private static void say(String text) {
        Status s = status;
        if (s != null) main().post(() -> s.on(text, ready));
    }

    /** Connects to the saved controller (and keeps reconnecting while wanted). */
    static void connect(Context c, String addr) {
        app = c.getApplicationContext();
        if (addr == null || addr.isEmpty()) return;
        if (addr.equals(address) && (ready || gatt != null) && wanted) return;
        disconnect();
        address = addr;
        wanted = true;
        retry = 0;
        open();
    }

    private static void open() {
        if (!wanted || app == null) return;
        try {
            BluetoothAdapter ad = adapter(app);
            if (ad == null || !ad.isEnabled()) {
                say(T.t("Bluetooth is off"));
                return;
            }
            BluetoothDevice d = ad.getRemoteDevice(address);
            say(T.t("Connecting to the LED strip…"));
            gatt = Build.VERSION.SDK_INT >= 23 ? d.connectGatt(app, false, CB.I, BluetoothDevice.TRANSPORT_LE) : d.connectGatt(app, false, CB.I);
        } catch (Throwable t) {
            say(T.t("Can't connect") + ": " + t.getMessage());
            later();
        }
    }

    private static void later() {
        if (!wanted) return;
        long wait = Math.min(30000, 2000L * (1 + retry++));        // 2 s, 4 s … up to 30 s
        main().postDelayed(LedStrip::open, wait);
    }

    static void disconnect() {
        wanted = false;
        ready = false;
        main().removeCallbacksAndMessages(null);
        BluetoothGatt g = gatt;
        gatt = null;
        chr = null;
        if (g != null) {
            try {
                g.disconnect();
                g.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Made on first connection (lazy holder). */
    private static final class CB {
        static final BluetoothGattCallback I = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int st, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                say(T.t("Connected — getting ready…"));
                try {
                    g.discoverServices();
                } catch (Throwable ignored) {
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                ready = false;
                chr = null;
                try {
                    g.close();
                } catch (Throwable ignored) {
                }
                if (g == gatt) gatt = null;
                say(T.t("LED strip disconnected") + (wanted ? " — " + T.t("reconnecting…") : ""));
                later();
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int st) {
            BluetoothGattService s = g.getService(SERVICE);
            BluetoothGattCharacteristic c = s == null ? null : s.getCharacteristic(WRITE);
            if (c == null) {
                say(T.t("This doesn't look like a BanlanX controller (no FFE0/FFE1)"));
                return;
            }
            c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            chr = c;
            ready = true;
            retry = 0;
            say(T.t("LED strip connected"));
            write(power(true));
            main().postDelayed(() -> write(effect(EFFECT_SOLID)), 120);      // solid colour: we set the colours
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            synchronized (lock) {
                writing = false;
            }
            flushPending();
        }
    };
    }

    /** Sends a command (power / effect / brightness) right away, or as soon as the previous one has gone. */
    static void write(byte[] f) {
        main().post(() -> writeNow(f));
    }

    /** A colour: only the newest is kept while the previous is still on its way (no backlog). */
    static void sendColor(int r, int g, int b, int level) {
        synchronized (lock) {
            pendingColor = color(r, g, b, level);
        }
        main().post(LedStrip::flushPending);
    }

    private static void flushPending() {
        byte[] f;
        synchronized (lock) {
            if (writing && System.currentTimeMillis() - writeAt < 250) return;   // still sending (250 ms safety net)
            f = pendingColor;
            pendingColor = null;
        }
        if (f != null) writeNow(f);
    }

    @SuppressWarnings("deprecation")
    private static void writeNow(byte[] f) {
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic c = chr;
        if (!ready || g == null || c == null) return;
        try {
            synchronized (lock) {
                writing = true;
                writeAt = System.currentTimeMillis();
            }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, f, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            } else {
                c.setValue(f);
                g.writeCharacteristic(c);
            }
        } catch (Throwable t) {
            synchronized (lock) {
                writing = false;
            }
        }
    }
}
