package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 🎮 This phone as a game controller for the TV (Xbox layout: 2 sticks, D-pad, A B X Y, LB RB LT RT, View / Menu,
 * Guide, L3 R3). The TV sees a real controller (see {@link GamepadHid}), so Play Store games and emulators work
 * without setup. Extras: tilt steering (left stick), vibration on press, your own button positions (3 layouts).
 * State goes to the TV by UDP on every change + 10 times a second, so a lost packet never sticks a button.
 */
public class GamepadActivity extends Activity implements SensorEventListener {
    static final String EXTRA_IP = "ip";

    static void open(Context c, String ip) {
        c.startActivity(new Intent(c, GamepadActivity.class).putExtra(EXTRA_IP, ip));
    }

    // buttons → bit in the report (kernel: HID button n → BTN_A + n-1 → Xbox key layout)
    static final int B_A = 0, B_B = 1, B_X = 3, B_Y = 4, B_LB = 6, B_RB = 7, B_VIEW = 10, B_MENU = 11, B_GUIDE = 12,
            B_L3 = 13, B_R3 = 14;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private String ip;
    private PadView pad;
    private TextView status, slotBtn;
    private LinearLayout editBar;
    private ImageView tiltBtn, vibBtn;
    private SharedPreferences prefs;
    private Sender sender;
    private SensorManager sm;
    private boolean tilt, vib, editing;
    private float tiltZero, tiltX;
    private int slot, theme;
    private Vibrator vibrator;
    private TextView styleChip, dpadChip;
    private LinearLayout topBar;
    /** D-pad as a round glide pad (thumb slides around, like a stick) instead of the 4-arrow cross. Per layout. */
    private boolean dpadCircle;
    /** Key looks: Vivid (coloured), Neon (glowing outline), Solid (filled), Glass (the old grey). */
    static final String[] THEMES = {"Vivid", "Neon", "Solid", "Glass"};
    /** 0 = each key's own colour. */
    static final int[] SWATCHES = {0, 0xFF8B5CF6, 0xFF3B82F6, 0xFF06B6D4, 0xFF22C55E, 0xFFEAB308, 0xFFF97316,
            0xFFEF4444, 0xFFEC4899, 0xFFFFFFFF};

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ip = getIntent().getStringExtra(EXTRA_IP);
        prefs = getSharedPreferences("gamepad", MODE_PRIVATE);
        tilt = false;
        vib = prefs.getBoolean("vib", true);
        slot = prefs.getInt("slot", 1);
        theme = Math.max(0, Math.min(THEMES.length - 1, prefs.getInt("theme", 0)));
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        immersive();
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        sm = (SensorManager) getSystemService(SENSOR_SERVICE);

        FrameLayout root = new FrameLayout(this);
        pad = new PadView(this);
        root.addView(pad, new FrameLayout.LayoutParams(-1, -1));

        // top bar: ✕ · layout · edit · tilt · vibration · status
        LinearLayout bar = topBar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x66000000);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x22FFFFFF);
        bar.setBackground(bg);
        bar.addView(small("x", v -> finish()));
        slotBtn = Ui.text(this, 12, Color.WHITE, true);
        slotBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        slotBtn.setOnClickListener(v -> {
            if (editing) return;
            slot = slot % 3 + 1;
            prefs.edit().putInt("slot", slot).apply();
            pad.load();
            slotBtn.setText(T.t("Layout") + " " + slot);
        });
        slotBtn.setText(T.t("Layout") + " " + slot);
        bar.addView(slotBtn);
        bar.addView(small("pencil", v -> setEditing(!editing)));
        tiltBtn = small("rotate-cw", v -> setTilt(!tilt));
        bar.addView(tiltBtn);
        vibBtn = small("smartphone", v -> {
            vib = !vib;
            prefs.edit().putBoolean("vib", vib).apply();
            vibBtn.setAlpha(vib ? 1f : 0.35f);
            if (vib) buzz(30);
        });
        vibBtn.setAlpha(vib ? 1f : 0.35f);
        bar.addView(vibBtn);
        bar.addView(small("bluetooth", v -> btPanel()));
        tiltBtn.setAlpha(0.35f);
        status = Ui.text(this, 11, 0xCCFFFFFF, false);
        status.setPadding(dp(6), 0, 0, 0);
        status.setText(T.t("Connecting…"));
        bar.addView(status);
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        bl.topMargin = dp(6);
        root.addView(bar, bl);

        // edit bar: − size + · reset · done
        editBar = new LinearLayout(this);
        editBar.setOrientation(LinearLayout.VERTICAL);
        editBar.setGravity(Gravity.CENTER_HORIZONTAL);
        editBar.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable eb = new GradientDrawable();
        eb.setColor(0xCC111827);
        eb.setCornerRadius(dp(20));
        eb.setStroke(dp(1), Ui.ACCENT);
        editBar.setBackground(eb);
        TextView hint = Ui.text(this, 12, Color.WHITE, false);
        hint.setText(T.t("Drag a control · then size it"));
        hint.setPadding(dp(6), 0, dp(8), 0);
        LinearLayout row1 = new LinearLayout(this);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.addView(hint);
        row1.addView(small("chevron-down", v -> pad.resizeSelected(0.88f)));
        row1.addView(small("chevron-up", v -> pad.resizeSelected(1.14f)));
        row1.addView(chip(T.t("Reset"), v -> pad.reset()));
        row1.addView(chip(T.t("Done"), v -> setEditing(false)));
        editBar.addView(row1);
        // colours: a tapped control, or every key when none is picked · and the look of all keys
        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.setPadding(0, dp(4), 0, 0);
        styleChip = chip("", v -> {
            theme = (theme + 1) % THEMES.length;
            prefs.edit().putInt("theme", theme).apply();
            styleChip.setText(T.t("Look") + ": " + T.t(THEMES[theme]));
            pad.invalidate();
        });
        styleChip.setText(T.t("Look") + ": " + T.t(THEMES[theme]));
        row2.addView(styleChip);
        dpadChip = chip("", v -> {
            dpadCircle = !dpadCircle;
            prefs.edit().putBoolean("dpad_circle_" + slot, dpadCircle).apply();
            dpadText();
            pad.invalidate();
        });
        dpadText();
        row2.addView(dpadChip);
        for (final int col : SWATCHES) {
            View sw = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            if (col == 0) {                                       // "default colours"
                g.setColors(new int[]{0xFF22C55E, 0xFF3B82F6, 0xFFEAB308, 0xFFEF4444});
                g.setGradientType(GradientDrawable.SWEEP_GRADIENT);
            } else g.setColor(col);
            g.setStroke(dp(2), 0xAAFFFFFF);
            sw.setBackground(g);
            sw.setOnClickListener(v -> pad.colourSelected(col));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
            lp.leftMargin = dp(7);
            row2.addView(sw, lp);
        }
        editBar.addView(row2);
        editBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        el.bottomMargin = dp(10);
        root.addView(editBar, el);
        setContentView(root);
        if (ip == null || ip.isEmpty()) main.post(this::btPanel);      // no TV: straight to Bluetooth
        else connect();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) immersive();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private ImageView small(String icon, View.OnClickListener l) {
        ImageView b = UiKit.roundButton(this, icon, 34, false, l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
        lp.leftMargin = lp.rightMargin = dp(3);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView chip(String t, View.OnClickListener l) {
        TextView v = Ui.text(this, 13, Color.WHITE, true);
        v.setText(t);
        v.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x33FFFFFF);
        g.setCornerRadius(dp(16));
        v.setBackground(g);
        v.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(6);
        v.setLayoutParams(lp);
        return v;
    }

    /** The edit bar keeps out of the way: at the top while you move something in the lower half, else at the bottom. */
    void placeEditBar(boolean top) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) editBar.getLayoutParams();
        if (lp == null) return;
        int g = (top ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
        if (lp.gravity == g) return;
        lp.gravity = g;
        lp.topMargin = top ? dp(6) : 0;
        lp.bottomMargin = top ? 0 : dp(10);
        editBar.setLayoutParams(lp);
    }

    private void dpadText() {
        if (dpadChip != null) dpadChip.setText(T.t("D-pad") + ": " + T.t(dpadCircle ? "Circle" : "Cross"));
    }

    private void setEditing(boolean on) {
        editing = on;
        pad.releaseAll();
        editBar.setVisibility(on ? View.VISIBLE : View.GONE);
        topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        placeEditBar(false);
        if (!on) pad.save();
        pad.invalidate();
    }

    // ------------------------------------------------------------------ TV connection
    private void connect() {
        if (btMode || ip == null || ip.isEmpty()) return;
        status.setText(T.t("Connecting…"));
        io.execute(() -> {
            try {
                Map<String, String> p = new HashMap<>();
                p.put("op", "start");
                JSONObject o = TvClient.post(ip, "/gamepad", p);
                if (!o.optBoolean("ok", false)) throw new Exception(o.optString("error", o.optString("msg", "TV said no")));
                final int port = o.optInt("port", 5579);
                final int token = o.optInt("token", 0);
                final String mode = o.optString("mode", "uhid");
                main.post(() -> {
                    if (isFinishing()) return;
                    if (sender != null) sender.quit();
                    sender = new Sender(ip, port, token);
                    sender.start();
                    pad.push();
                    status.setText("uhid".equals(mode) ? "● " + T.t("Controller connected")
                            : "● " + T.t("Buttons only (this TV allows no virtual controller)"));
                    status.setTextColor("uhid".equals(mode) ? 0xFF4ADE80 : 0xFFFBBF24);
                });
            } catch (final Exception e) {
                main.post(() -> {
                    status.setText("⚠ " + T.t(String.valueOf(e.getMessage())) + " · " + T.t("tap to retry"));
                    status.setTextColor(0xFFF87171);
                    status.setOnClickListener(v -> {
                        status.setOnClickListener(null);
                        connect();
                    });
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tilt) startTilt();
    }

    @Override
    protected void onPause() {
        pad.releaseAll();                                          // never leave a button held on the TV
        stopTilt();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (bt != null) bt.stop();
        if (sender != null) sender.quit();
        final String to = ip;
        if (to != null && !to.isEmpty()) new Thread(() -> {
            try {
                Map<String, String> p = new HashMap<>();
                p.put("op", "stop");
                TvClient.post(to, "/gamepad", p);
            } catch (Exception ignored) {
            }
        }).start();
        io.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ Bluetooth: any console / TV / PC
    private BtGamepad bt;
    private boolean btMode;
    private TextView btStatus;
    private static final int REQ_BT = 71;

    /** Bluetooth panel: make the phone visible to pair, or pick a paired device; or go back to the TV over Wi-Fi. */
    private void btPanel() {
        if (!BtGamepad.possible()) {
            android.widget.Toast.makeText(this, T.t("Bluetooth controller needs Android 9 or newer"), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 31 && (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != 0
                || checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) != 0)) {
            requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT,
                    android.Manifest.permission.BLUETOOTH_ADVERTISE}, REQ_BT);
            return;
        }
        android.bluetooth.BluetoothAdapter ad = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
        try {
            if (ad != null && !ad.isEnabled()) {
                startActivity(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE));
                return;                                            // tap the Bluetooth button again once it's on
            }
        } catch (Throwable ignored) {
        }
        if (!btMode) {
            btMode = true;
            pad.releaseAll();
            if (sender != null) {                                  // the TV over Wi-Fi rests meanwhile
                sender.quit();
                sender = null;
            }
            bt = new BtGamepad(this, (text, dev) -> {
                status.setText("ᛒ " + text);
                status.setTextColor(dev != null ? 0xFF60A5FA : 0xCCFFFFFF);
                if (btStatus != null) btStatus.setText(text);
            });
            if (!bt.start()) {
                bt = null;
                btMode = false;
                android.widget.Toast.makeText(this, T.t("This phone doesn't offer Bluetooth controller mode"), android.widget.Toast.LENGTH_LONG).show();
                connect();
                return;
            }
            // Like the phone's own Bluetooth page: be visible at once, so a console / PC searching for
            // controllers finds this phone (now offering a gamepad) without an extra tap.
            main.postDelayed(this::makeVisible, 900);
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        btStatus = Ui.text(this, 13, 0xFF60A5FA, true);
        btStatus.setText(bt != null && bt.host() != null ? T.t("Playing on") + " " + BtGamepad.name(bt.host())
                : T.t("Ready: pair from the TV / PC, or pick a paired device"));
        box.addView(btStatus);
        TextView how = Ui.text(this, 12, 0xCCFFFFFF, false);
        how.setText(T.t("New device: tap 'Make phone visible', then on the TV / PC open Bluetooth → Add device / accessory and pick this phone. Works with Android TV, Google TV, Fire TV, Windows, Mac, Linux, Steam, tablets. PlayStation, Xbox and Switch accept only their own controllers."));
        how.setPadding(0, dp(6), 0, dp(8));
        box.addView(how);
        TextView vis = chip(T.t("Make phone visible (2 min)"), v -> makeVisible());
        box.addView(vis);
        TextView pt = Ui.text(this, 12, 0x99FFFFFF, true);
        pt.setText(T.t("Paired devices — tap to play on it · hold to forget it:"));
        pt.setPadding(0, dp(10), 0, dp(4));
        box.addView(pt);
        try {
            for (final android.bluetooth.BluetoothDevice d : ad.getBondedDevices()) {
                TextView row = chip("ᛒ  " + BtGamepad.name(d), v -> {
                    if (bt != null) bt.connect(d);
                });
                row.setOnLongClickListener(v -> {                    // hold: forget it on the phone (to pair again)
                    boolean ok = BtGamepad.forget(d);
                    android.widget.Toast.makeText(this, ok ? T.t("Forgotten on this phone. Now forget the phone on that device too, then pair from there.")
                            : T.t("Forget it in the phone's Bluetooth settings"), android.widget.Toast.LENGTH_LONG).show();
                    if (ok) v.setVisibility(View.GONE);
                    return true;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = dp(4);
                box.addView(row, lp);
            }
        } catch (Throwable ignored) {
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        GlassDialog g = new GlassDialog(this).setTitle("🎮 " + T.t("Bluetooth controller")).setView(sv)
                .setPositiveButton(T.t("Play"), null);
        if (ip != null && !ip.isEmpty()) g.setNegativeButton(T.t("Use Wi-Fi (this TV)"), (d, w) -> {
            if (bt != null) bt.stop();
            bt = null;
            btMode = false;
            connect();
        });
        g.show();
    }

    /** Visible to other devices for 2 minutes (Android asks once). Skipped when it already is. */
    private void makeVisible() {
        try {
            android.bluetooth.BluetoothAdapter ad = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (ad != null && ad.getScanMode() == android.bluetooth.BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE) return;
            startActivity(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_BT) return;
        for (int r : res)
            if (r != 0) {
                android.widget.Toast.makeText(this, T.t("Bluetooth permission is needed for the Bluetooth controller"), android.widget.Toast.LENGTH_LONG).show();
                return;
            }
        btPanel();
    }

    /** Sends the latest state at once when it changes, and again every 100 ms. */
    private static final class Sender extends Thread {
        private final String ip;
        private final int port, token;
        private final byte[] state = {0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0};
        private volatile boolean run = true, dirty = true;
        private int seq;

        Sender(String ip, int port, int token) {
            super("zh-pad-send");
            this.ip = ip;
            this.port = port;
            this.token = token;
            setPriority(MAX_PRIORITY);
        }

        synchronized void set(byte[] s) {
            System.arraycopy(s, 0, state, 0, 9);
            dirty = true;
            notifyAll();
        }

        void quit() {
            run = false;
            synchronized (this) {
                notifyAll();
            }
        }

        @Override
        public void run() {
            try (DatagramSocket u = new DatagramSocket()) {
                InetAddress to = InetAddress.getByName(ip);
                byte[] pkt = new byte[17];
                pkt[0] = 'Z';
                pkt[1] = 'G';
                pkt[2] = (byte) (token >> 24);
                pkt[3] = (byte) (token >> 16);
                pkt[4] = (byte) (token >> 8);
                pkt[5] = (byte) token;
                DatagramPacket dp = new DatagramPacket(pkt, pkt.length, to, port);
                while (run) {
                    synchronized (this) {
                        if (!dirty) wait(100);
                        dirty = false;
                        seq = (seq + 1) & 0xFFFF;
                        pkt[6] = (byte) (seq >> 8);
                        pkt[7] = (byte) seq;
                        System.arraycopy(state, 0, pkt, 8, 9);
                    }
                    if (!run) break;
                    try {
                        u.send(dp);
                    } catch (Exception ignored) {
                    }
                }
                // last word: let go of everything
                byte[] n = {0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0};
                seq = (seq + 1) & 0xFFFF;
                pkt[6] = (byte) (seq >> 8);
                pkt[7] = (byte) seq;
                System.arraycopy(n, 0, pkt, 8, 9);
                u.send(dp);
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ tilt steering
    private void setTilt(boolean on) {
        tilt = on;
        tiltBtn.setAlpha(on ? 1f : 0.35f);
        if (on) {
            tiltZero = Float.NaN;                                 // the way you hold it now = straight
            startTilt();
            android.widget.Toast.makeText(this, T.t("Tilt steering on: turn the phone like a wheel (left stick)"), android.widget.Toast.LENGTH_SHORT).show();
        } else {
            stopTilt();
            tiltX = 0;
            pad.push();
        }
    }

    private void startTilt() {
        Sensor s = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if (s == null && sm != null) s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (s != null) sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME);
    }

    private void stopTilt() {
        if (sm != null) sm.unregisterListener(this);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        float x = e.values[0], y = e.values[1], z = e.values[2];
        int rot = getWindowManager().getDefaultDisplay().getRotation();
        float sx = rot == Surface.ROTATION_90 ? -y : rot == Surface.ROTATION_270 ? y : rot == Surface.ROTATION_180 ? -x : x;
        float g = (float) Math.sqrt(x * x + y * y + z * z);
        if (g < 1f) return;
        float ang = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, -sx / g))));
        if (Float.isNaN(tiltZero)) tiltZero = ang;
        float a = ang - tiltZero;
        float v = Math.abs(a) < 3f ? 0f : Math.max(-1f, Math.min(1f, (a - Math.signum(a) * 3f) / 27f));
        if (Math.abs(v - tiltX) > 0.01f) {
            tiltX = v;
            pad.push();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor s, int a) {
    }

    private void buzz(int ms) {
        if (!vib || vibrator == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(ms, 140));
            else vibrator.vibrate(ms);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ the controller surface
    /** One control: kind, report bit, label, centre (0..1 of the screen), size (part of screen height). */
    static final class Ctl {
        static final int STICK = 0, DPAD = 1, ABXY = 2, BUTTON = 3, TRIGGER = 4;
        final String id, label;
        final int kind, bit;
        int colour;                             // 0 = default for its kind
        final float dx, dy, ds;                 // defaults
        float x, y, s;

        Ctl(String id, int kind, int bit, String label, float x, float y, float s) {
            this.id = id;
            this.kind = kind;
            this.bit = bit;
            this.label = label;
            dx = this.x = x;
            dy = this.y = y;
            ds = this.s = s;
        }
    }

    final class PadView extends View {
        final Ctl[] ctl = {
                new Ctl("ls", Ctl.STICK, B_L3, "L", 0.17f, 0.42f, 0.40f),
                new Ctl("dpad", Ctl.DPAD, -1, "", 0.32f, 0.76f, 0.36f),
                new Ctl("abxy", Ctl.ABXY, -1, "", 0.83f, 0.45f, 0.44f),
                new Ctl("rs", Ctl.STICK, B_R3, "R", 0.66f, 0.76f, 0.34f),
                new Ctl("lt", Ctl.TRIGGER, 0, "LT", 0.07f, 0.11f, 0.15f),
                new Ctl("lb", Ctl.BUTTON, B_LB, "LB", 0.20f, 0.11f, 0.15f),
                new Ctl("rb", Ctl.BUTTON, B_RB, "RB", 0.80f, 0.11f, 0.15f),
                new Ctl("rt", Ctl.TRIGGER, 1, "RT", 0.93f, 0.11f, 0.15f),
                new Ctl("view", Ctl.BUTTON, B_VIEW, "▣", 0.42f, 0.30f, 0.12f),
                new Ctl("guide", Ctl.BUTTON, B_GUIDE, "⌂", 0.50f, 0.30f, 0.12f),
                new Ctl("menu", Ctl.BUTTON, B_MENU, "≡", 0.58f, 0.30f, 0.12f),
                new Ctl("l3", Ctl.BUTTON, B_L3, "L3", 0.05f, 0.70f, 0.11f),
                new Ctl("r3", Ctl.BUTTON, B_R3, "R3", 0.95f, 0.72f, 0.11f)};
        // per finger: which control (index) and where it is now
        private final int[] owner = new int[16];
        private final float[] px = new float[16], py = new float[16];
        private final float[] sdx = new float[16], sdy = new float[16];     // where a finger started (edit drag)
        private final float[] stick = new float[4];                         // ls x,y · rs x,y (-1..1)
        private int buttons, hat = 8, abxyBits;
        private boolean lt, rt;
        private int selected = -1;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final byte[] rep = new byte[9];
        private final RectF r = new RectF();

        PadView(Context c) {
            super(c);
            for (int i = 0; i < owner.length; i++) owner[i] = -1;
            t.setTextAlign(Paint.Align.CENTER);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            load();
        }

        // ---------- layouts (3 slots)
        void load() {
            dpadCircle = prefs.getBoolean("dpad_circle_" + slot, false);
            dpadText();
            for (Ctl k : ctl) {
                k.x = k.dx;
                k.y = k.dy;
                k.s = k.ds;
                k.colour = 0;
            }
            try {
                JSONArray a = new JSONArray(prefs.getString("layout_" + slot, "[]"));
                for (int i = 0; i < a.length(); i++) {
                    JSONArray e = a.getJSONArray(i);
                    for (Ctl k : ctl)
                        if (k.id.equals(e.getString(0))) {
                            k.x = (float) e.getDouble(1);
                            k.y = (float) e.getDouble(2);
                            k.s = (float) e.getDouble(3);
                            k.colour = e.optInt(4, 0);
                        }
                }
            } catch (Exception ignored) {
            }
            invalidate();
        }

        void save() {
            try {
                JSONArray a = new JSONArray();
                for (Ctl k : ctl) a.put(new JSONArray().put(k.id).put(k.x).put(k.y).put(k.s).put(k.colour));
                prefs.edit().putString("layout_" + slot, a.toString()).apply();
            } catch (Exception ignored) {
            }
        }

        void reset() {
            for (Ctl k : ctl) {
                k.x = k.dx;
                k.y = k.dy;
                k.s = k.ds;
                k.colour = 0;
            }
            selected = -1;
            invalidate();
        }

        /** Colour for the picked control, or every control when none is picked. 0 = back to its own colour. */
        void colourSelected(int col) {
            if (selected >= 0) ctl[selected].colour = col;
            else for (Ctl k : ctl) k.colour = col;
            invalidate();
        }

        void resizeSelected(float f) {
            if (selected < 0) {
                android.widget.Toast.makeText(getContext(), T.t("Tap a control first"), android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            Ctl k = ctl[selected];
            k.s = Math.max(0.07f, Math.min(0.7f, k.s * f));
            invalidate();
        }

        // ---------- geometry
        private float cx(Ctl k) {
            return k.x * getWidth();
        }

        private float cy(Ctl k) {
            return k.y * getHeight();
        }

        private float rad(Ctl k) {
            return k.s * getHeight() / 2f;
        }

        /** Which control a touch at (x,y) belongs to (generous areas, nearest wins). */
        private int hit(float x, float y) {
            int best = -1;
            float bestD = Float.MAX_VALUE;
            for (int i = 0; i < ctl.length; i++) {
                Ctl k = ctl[i];
                float reach = rad(k) * (k.kind == Ctl.STICK ? 1.35f : k.kind == Ctl.BUTTON || k.kind == Ctl.TRIGGER ? 1.3f : 1.15f);
                float d = (float) Math.hypot(x - cx(k), y - cy(k));
                if (d <= reach && d / reach < bestD) {
                    bestD = d / reach;
                    best = i;
                }
            }
            return best;
        }

        // ---------- touch
        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            int idx = e.getActionIndex();
            switch (a) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int id = e.getPointerId(idx);
                    if (id >= owner.length) return true;
                    float x = e.getX(idx), y = e.getY(idx);
                    int c = hit(x, y);
                    owner[id] = c;
                    px[id] = sdx[id] = x;
                    py[id] = sdy[id] = y;
                    if (editing) {
                        selected = c;
                        if (c >= 0) placeEditBar(ctl[c].y > 0.55f);
                        invalidate();
                        return true;
                    }
                    update();
                    return true;
                }
                case MotionEvent.ACTION_MOVE:
                    for (int i = 0; i < e.getPointerCount(); i++) {
                        int id = e.getPointerId(i);
                        if (id >= owner.length || owner[id] < 0) continue;
                        float x = e.getX(i), y = e.getY(i);
                        if (editing) {
                            Ctl k = ctl[owner[id]];
                            k.x = Math.max(0.03f, Math.min(0.97f, k.x + (x - px[id]) / getWidth()));
                            k.y = Math.max(0.05f, Math.min(0.97f, k.y + (y - py[id]) / getHeight()));
                        }
                        px[id] = x;
                        py[id] = y;
                    }
                    if (editing) invalidate();
                    else update();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_UP) {
                        for (int i = 0; i < owner.length; i++) owner[i] = -1;
                    } else {
                        int id = e.getPointerId(idx);
                        if (id < owner.length) owner[id] = -1;
                    }
                    if (!editing) update();
                    return true;
                }
                default:
                    return true;
            }
        }

        void releaseAll() {
            for (int i = 0; i < owner.length; i++) owner[i] = -1;
            update();
        }

        /** Works out the whole controller from the fingers, redraws, and sends if anything changed. */
        private void update() {
            int btn = 0, h = 8, ab = 0;
            boolean l = false, rr = false;
            float[] st = {0, 0, 0, 0};
            for (int id = 0; id < owner.length; id++) {
                int c = owner[id];
                if (c < 0) continue;
                Ctl k = ctl[c];
                float dx = px[id] - cx(k), dy = py[id] - cy(k), R = rad(k);
                switch (k.kind) {
                    case Ctl.STICK: {
                        float vx = dx / (R * 0.75f), vy = dy / (R * 0.75f);
                        float m = (float) Math.hypot(vx, vy);
                        if (m > 1) {
                            vx /= m;
                            vy /= m;
                        }
                        if (m < 0.08f) vx = vy = 0;
                        int o = "ls".equals(k.id) ? 0 : 2;
                        st[o] = vx;
                        st[o + 1] = vy;
                        break;
                    }
                    case Ctl.DPAD: {
                        if (Math.hypot(dx, dy) < R * 0.22f) break;
                        double ang = Math.toDegrees(Math.atan2(dx, -dy));          // 0 = up, clockwise
                        h = (int) Math.round(((ang + 360) % 360) / 45.0) % 8;
                        break;
                    }
                    case Ctl.ABXY: {
                        // A bottom, B right, X left, Y top; between two buttons = both (combos)
                        float bd = R * 0.52f;
                        float[][] pos = {{0, bd}, {bd, 0}, {-bd, 0}, {0, -bd}};
                        int[] bits = {B_A, B_B, B_X, B_Y};
                        float best = Float.MAX_VALUE, second = Float.MAX_VALUE;
                        int bi = -1, si = -1;
                        for (int i = 0; i < 4; i++) {
                            float d = (float) Math.hypot(dx - pos[i][0], dy - pos[i][1]);
                            if (d < best) {
                                second = best;
                                si = bi;
                                best = d;
                                bi = i;
                            } else if (d < second) {
                                second = d;
                                si = i;
                            }
                        }
                        if (bi >= 0) ab |= 1 << bits[bi];
                        if (si >= 0 && second - best < R * 0.12f) ab |= 1 << bits[si];
                        break;
                    }
                    case Ctl.TRIGGER:
                        if (k.bit == 0) l = true;
                        else rr = true;
                        break;
                    default:
                        btn |= 1 << k.bit;
                        break;
                }
            }
            if (tilt && st[0] == 0 && st[1] == 0) st[0] = tiltX;           // steering when the left stick is free
            int newButtons = btn | ab;
            boolean pressedMore = (newButtons & ~buttons) != 0 || (l && !lt) || (rr && !rt) || (h != 8 && h != hat);
            if (pressedMore) buzz(12);
            buttons = newButtons;
            abxyBits = ab;
            hat = h;
            lt = l;
            rt = rr;
            System.arraycopy(st, 0, stick, 0, 4);
            push();
            invalidate();
        }

        /** Builds the 9-byte report and hands it to the sender. */
        void push() {
            float lx = stick[0], ly = stick[1];
            if (tilt && lx == 0 && ly == 0) lx = tiltX;
            rep[0] = (byte) buttons;
            rep[1] = (byte) (buttons >> 8);
            rep[2] = (byte) hat;
            rep[3] = axis(lx);
            rep[4] = axis(ly);
            rep[5] = (byte) (lt ? 255 : 0);
            rep[6] = axis(stick[2]);
            rep[7] = axis(stick[3]);
            rep[8] = (byte) (rt ? 255 : 0);
            if (btMode) {
                if (bt != null) bt.send(rep);
            } else if (sender != null) sender.set(rep);
        }

        private byte axis(float v) {
            return (byte) Math.max(0, Math.min(255, Math.round(128 + v * 127)));
        }

        // ---------- drawing
        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            p.setShader(new LinearGradient(0, 0, 0, h, 0xFF0B1020, 0xFF151B2E, Shader.TileMode.CLAMP));
            p.setStyle(Paint.Style.FILL);
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            for (int i = 0; i < ctl.length; i++) drawCtl(c, i);
        }

        /** The colour a control uses: yours, or its kind's default. */
        private int tint(Ctl k, int fallback) {
            return k.colour != 0 ? k.colour : fallback;
        }

        private int def(Ctl k) {
            switch (k.id) {
                case "ls":
                case "rs":
                case "l3":
                case "r3":
                    return 0xFF8B5CF6;
                case "dpad":
                    return 0xFF06B6D4;
                case "lb":
                case "rb":
                    return 0xFFF97316;
                case "lt":
                case "rt":
                    return 0xFFEC4899;
                default:
                    return 0xFF94A3B8;                            // view · guide · menu
            }
        }

        private int alpha(int c, int a) {
            return (c & 0x00FFFFFF) | (a << 24);
        }

        private int shade(int c, float f) {                       // f < 1 darker, > 1 lighter
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            if (f < 1) {
                r = (int) (r * f);
                g = (int) (g * f);
                b = (int) (b * f);
            } else {
                float t = f - 1;
                r += (int) ((255 - r) * t);
                g += (int) ((255 - g) * t);
                b += (int) ((255 - b) * t);
            }
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        /** Draws one key shape (circle, or rounded box when box != null) in the chosen look. */
        private void key(Canvas c, float x, float y, float rr, RectF box, float corner, boolean on, int col) {
            int fill, stroke;
            float sw = dp(1.5f);
            boolean glow = false;
            switch (theme) {
                case 0:                                           // Vivid
                    fill = on ? alpha(col, 0xF0) : alpha(col, 0x4D);
                    stroke = on ? 0xFFFFFFFF : alpha(shade(col, 1.25f), 0xD0);
                    sw = dp(on ? 2f : 1.6f);
                    break;
                case 1:                                           // Neon
                    fill = on ? alpha(col, 0xD8) : 0x55000000;
                    stroke = on ? 0xFFFFFFFF : col;
                    sw = dp(2.2f);
                    glow = true;
                    break;
                case 2:                                           // Solid
                    fill = on ? shade(col, 1.3f) : shade(col, 0.78f);
                    stroke = on ? 0xFFFFFFFF : alpha(shade(col, 1.2f), 0xFF);
                    break;
                default:                                          // Glass
                    fill = on ? alpha(col, 0xCC) : 0x26FFFFFF;
                    stroke = on ? 0xFFFFFFFF : 0x40FFFFFF;
                    break;
            }
            if (glow || (on && theme != 3)) {                     // soft halo
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(on ? 9 : 6));
                p.setColor(alpha(col, on ? 0x55 : 0x30));
                if (box != null) c.drawRoundRect(box, corner, corner, p);
                else c.drawCircle(x, y, rr, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            if (box != null) c.drawRoundRect(box, corner, corner, p);
            else c.drawCircle(x, y, rr, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(stroke);
            if (box != null) c.drawRoundRect(box, corner, corner, p);
            else c.drawCircle(x, y, rr, p);
        }

        /** Text colour on a key: white, or the key's colour on dark looks when not pressed. */
        private int ink(int col, boolean on, boolean ownColourText) {
            if (on) return 0xFFFFFFFF;
            if (ownColourText && (theme == 1 || theme == 3)) return col;
            return theme == 2 ? 0xFFFFFFFF : 0xF2FFFFFF;
        }

        private void drawCtl(Canvas c, int i) {
            Ctl k = ctl[i];
            float x = cx(k), y = cy(k), R = rad(k);
            if (editing) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(selected == i ? 2.5f : 1.2f));
                p.setColor(selected == i ? Ui.ACCENT : 0x66FFFFFF);
                p.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(5)}, 0));
                c.drawCircle(x, y, R * 1.08f, p);
                p.setPathEffect(null);
            }
            int col = tint(k, def(k));
            switch (k.kind) {
                case Ctl.STICK: {
                    int o = "ls".equals(k.id) ? 0 : 2;
                    float sx = stick[o], sy = stick[o + 1];
                    if (o == 0 && tilt && sx == 0 && sy == 0) sx = tiltX;
                    // the well
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(theme == 3 ? 0x1AFFFFFF : alpha(col, theme == 2 ? 0x40 : 0x22));
                    c.drawCircle(x, y, R, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(theme == 1 ? 2f : 1.5f));
                    p.setColor(theme == 3 ? 0x33FFFFFF : alpha(col, theme == 1 ? 0xFF : 0x88));
                    c.drawCircle(x, y, R, p);
                    boolean on = sx != 0 || sy != 0 || (buttons & (1 << k.bit)) != 0;
                    key(c, x + sx * R * 0.6f, y + sy * R * 0.6f, R * 0.42f, null, 0, on, col);
                    label(c, k.label, x + sx * R * 0.6f, y + sy * R * 0.6f, R * 0.3f, ink(col, on, false));
                    break;
                }
                case Ctl.DPAD: {
                    if (dpadCircle) {
                        drawDpadCircle(c, x, y, R, col);
                        break;
                    }
                    float arm = R * 0.36f;
                    String[] arrows = {"▲", "▶", "▼", "◀"};
                    float[][] d = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
                    for (int j = 0; j < 4; j++) {
                        boolean on = hat != 8 && dirHas(hat, j);
                        float bx = x + d[j][0] * R * 0.6f, by = y + d[j][1] * R * 0.6f;
                        r.set(bx - arm, by - arm, bx + arm, by + arm);
                        key(c, bx, by, arm, r, arm * 0.35f, on, col);
                        label(c, arrows[j], bx, by, arm * 0.8f, ink(col, on, true));
                    }
                    break;
                }
                case Ctl.ABXY: {
                    float bd = R * 0.52f, br = R * 0.27f;
                    float[][] pos = {{0, bd}, {bd, 0}, {-bd, 0}, {0, -bd}};
                    String[] names = {"A", "B", "X", "Y"};
                    int[] own = {0xFF22C55E, 0xFFEF4444, 0xFF3B82F6, 0xFFEAB308};
                    int[] bits = {B_A, B_B, B_X, B_Y};
                    for (int j = 0; j < 4; j++) {
                        boolean on = (buttons & (1 << bits[j])) != 0;
                        int cj = tint(k, own[j]);
                        key(c, x + pos[j][0], y + pos[j][1], br, null, 0, on, cj);
                        label(c, names[j], x + pos[j][0], y + pos[j][1], br * 0.95f, ink(cj, on, true));
                    }
                    break;
                }
                case Ctl.TRIGGER:
                case Ctl.BUTTON: {
                    boolean on = k.kind == Ctl.TRIGGER ? (k.bit == 0 ? lt : rt) : (buttons & (1 << k.bit)) != 0;
                    if (k.kind == Ctl.TRIGGER || k.id.equals("lb") || k.id.equals("rb")) {
                        r.set(x - R * 1.15f, y - R * 0.62f, x + R * 1.15f, y + R * 0.62f);
                        key(c, x, y, R, r, R * 0.6f, on, col);
                        label(c, k.label, x, y, R * 0.55f, ink(col, on, true));
                    } else {
                        key(c, x, y, R, null, 0, on, col);
                        label(c, k.label, x, y, R * 0.8f, ink(col, on, true));
                    }
                    break;
                }
                default:
                    break;
            }
        }

        /** Round D-pad: a well with the 4 arrows on its rim; the knob sits on the direction your thumb points. */
        private void drawDpadCircle(Canvas c, float x, float y, float R, int col) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(theme == 3 ? 0x1AFFFFFF : alpha(col, theme == 2 ? 0x40 : 0x22));
            c.drawCircle(x, y, R * 0.95f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(theme == 1 ? 2f : 1.5f));
            p.setColor(theme == 3 ? 0x33FFFFFF : alpha(col, theme == 1 ? 0xFF : 0x88));
            c.drawCircle(x, y, R * 0.95f, p);
            if (hat != 8) {                                        // the lit slice for the direction held
                float start = hat * 45f - 90f - 22.5f;
                r.set(x - R * 0.95f, y - R * 0.95f, x + R * 0.95f, y + R * 0.95f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(alpha(col, 0x66));
                c.drawArc(r, start, 45f, true, p);
            }
            // guide lines between the 8 directions
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            p.setColor(0x22FFFFFF);
            for (int j = 0; j < 8; j++) {
                double a = Math.toRadians(j * 45 + 22.5 - 90);
                c.drawLine(x + (float) Math.cos(a) * R * 0.3f, y + (float) Math.sin(a) * R * 0.3f,
                        x + (float) Math.cos(a) * R * 0.92f, y + (float) Math.sin(a) * R * 0.92f, p);
            }
            String[] arrows = {"▲", "▶", "▼", "◀"};
            for (int j = 0; j < 4; j++) {
                double a = Math.toRadians(j * 90 - 90);
                boolean on = hat != 8 && dirHas(hat, j);
                label(c, arrows[j], x + (float) Math.cos(a) * R * 0.74f, y + (float) Math.sin(a) * R * 0.74f, R * 0.2f,
                        on ? 0xFFFFFFFF : alpha(theme == 3 ? 0xFFFFFFFF : shade(col, 1.3f), 0xCC));
            }
            float kx = x, ky = y;
            if (hat != 8) {
                double a = Math.toRadians(hat * 45 - 90);
                kx += (float) Math.cos(a) * R * 0.45f;
                ky += (float) Math.sin(a) * R * 0.45f;
            }
            key(c, kx, ky, R * 0.3f, null, 0, hat != 8, col);
        }

        private boolean dirHas(int h, int j) {
            // j: 0 up, 1 right, 2 down, 3 left
            switch (j) {
                case 0:
                    return h == 7 || h == 0 || h == 1;
                case 1:
                    return h >= 1 && h <= 3;
                case 2:
                    return h >= 3 && h <= 5;
                default:
                    return h >= 5;
            }
        }

        private void label(Canvas c, String s, float x, float y, float size, int col) {
            t.setTextSize(size);
            t.setColor(col);
            c.drawText(s, x, y - (t.descent() + t.ascent()) / 2f, t);
        }
    }
}
