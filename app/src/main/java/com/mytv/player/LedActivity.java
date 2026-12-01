package com.mytv.player;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** 💡 LED strip: find the BanlanX controller, test it, and choose how it follows the TV. */
public class LedActivity extends Activity {
    private static final int REQ_BT = 4911, REQ_MIC = 4912;

    static void open(Context c) {
        Intent i = new Intent(c, LedActivity.class);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView statusLine, deviceLine;
    private LinearLayout found, modes;
    private String pendingMode;

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView pill(String s, boolean on, View.OnClickListener l) {
        TextView b = text(15, on ? Color.WHITE : Ui.TEXT, true);
        b.setText(s);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setBackground(on ? Ui.gradient(this, 22) : Ui.focusCard(this, 22));
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setPadding(0, dp(8), 0, 0);
        return r;
    }

    private void add(LinearLayout r, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, 0, dp(10), 0);
        r.addView(v, lp);
    }

    private TextView label(String s) {
        TextView t = text(13, Ui.DIM, true);
        t.setText(s.toUpperCase(java.util.Locale.getDefault()));
        t.setPadding(dp(2), dp(22), 0, dp(2));
        return t;
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(16), dp(20), dp(40));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.darkButton(this, "arrow-left", 44, false, v -> finish()), new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView t = text(24, Ui.TEXT, true);
        t.setText("💡  " + T.t("LED strip"));
        t.setPadding(dp(14), 0, 0, 0);
        head.addView(t);
        body.addView(head);

        deviceLine = text(15, Ui.TEXT, true);
        deviceLine.setPadding(dp(2), dp(16), 0, 0);
        body.addView(deviceLine);
        statusLine = text(14, Ui.DIM, false);
        statusLine.setPadding(dp(2), dp(4), 0, 0);
        body.addView(statusLine);
        TextView note = text(13, Ui.DIM, false);
        note.setText(T.t("Close the BanlanX app first — the controller takes one connection at a time."));
        note.setPadding(dp(2), dp(8), 0, 0);
        body.addView(note);

        body.addView(label(T.t("Controller")));
        LinearLayout r0 = row();
        add(r0, pill("🔍  " + T.t("Find my LED controller"), false, v -> find()));
        body.addView(r0);
        found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        body.addView(found);

        body.addView(label(T.t("Test")));
        LinearLayout r1 = row();
        add(r1, pill("🔴 " + T.t("Red"), false, v -> test(255, 0, 0)));
        add(r1, pill("🟢 " + T.t("Green"), false, v -> test(0, 255, 0)));
        add(r1, pill("🔵 " + T.t("Blue"), false, v -> test(0, 0, 255)));
        add(r1, pill("⚪ " + T.t("White"), false, v -> test(255, 255, 255)));
        add(r1, pill("⏻ " + T.t("Off"), false, v -> {
            if (ensureConnected()) LedStrip.write(LedStrip.power(false));
        }));
        body.addView(wrap(r1));

        body.addView(label(T.t("Follow the TV")));
        modes = row();
        body.addView(wrap(modes));
        drawModes();

        body.addView(label(T.t("Brightness")));
        UiKit.PillSlider br = new UiKit.PillSlider(this, "sun", 5, 100, false);
        br.setValue(LedSync.brightness());
        br.setListener((val, done) -> Store.putInt("led_bright", val));
        body.addView(br, new LinearLayout.LayoutParams(-1, dp(50)));
        body.addView(label(T.t("Smoothness (low = snappy, high = calm)")));
        UiKit.PillSlider sm = new UiKit.PillSlider(this, "sliders-horizontal", 0, 100, false);
        sm.setValue(LedSync.smoothness());
        sm.setListener((val, done) -> Store.putInt("led_smooth", val));
        body.addView(sm, new LinearLayout.LayoutParams(-1, dp(50)));
        body.addView(label(T.t("Colour for sound mode")));
        LinearLayout r2 = row();
        add(r2, pill("🎨  " + T.t("Choose colour"), false, v -> ColorPick.pick(this, LedSync.soundColor(), c -> Store.putInt("led_color", c))));
        body.addView(r2);

        TextView how = text(13, Ui.DIM, false);
        how.setText(T.t("🎬 Movie colours follow videos playing in ZH Play. 🎵 Sound works with any app on TVs that share their sound with apps."));
        how.setPadding(dp(2), dp(20), 0, 0);
        body.addView(how);

        sv.addView(body);
        setContentView(sv);
        LedStrip.onStatus((text, ok) -> refresh());
        refresh();
        main.postDelayed(ticker, 1000);
    }

    private View wrap(View v) {
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(v);
        return hs;
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        LedStrip.onStatus(null);
        LedStrip.stopScan(this);
        if (LedSync.OFF.equals(LedSync.mode())) LedStrip.disconnect();   // only kept for testing while here
    }

    private void refresh() {
        String addr = LedSync.address();
        deviceLine.setText(addr.isEmpty() ? T.t("No controller chosen yet")
                : "💡 " + Store.getStr("led_name", "LED controller") + "  ·  " + addr);
        String st = LedStrip.connected() ? "✓ " + T.t("Connected") : T.t("Not connected");
        if (!LedSync.OFF.equals(LedSync.mode()) && !LedSync.status().isEmpty()) st += "  ·  " + LedSync.status();
        statusLine.setText(st);
    }

    private void drawModes() {
        modes.removeAllViews();
        String[][] m = {{LedSync.OFF, "⏻ " + T.t("Off")}, {LedSync.MOVIE, "🎬 " + T.t("Movie colours")},
                {LedSync.SOUND, "🎵 " + T.t("Sound")}, {LedSync.BOTH, "🎬 + 🎵 " + T.t("Both")}};
        for (final String[] x : m) add(modes, pill(x[1], x[0].equals(LedSync.mode()), v -> setMode(x[0])));
    }

    private void setMode(String m) {
        if (!LedSync.OFF.equals(m) && LedSync.address().isEmpty()) {
            UiKit.makeToast(this, T.t("First find your LED controller"), Toast.LENGTH_LONG).show();
            return;
        }
        boolean sound = LedSync.SOUND.equals(m) || LedSync.BOTH.equals(m);
        if (sound && Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingMode = m;                                  // Android asks for the microphone to hear the TV's sound levels
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (!btAllowed()) {
            pendingMode = m;
            askBt();
            return;
        }
        Store.putStr("led_mode", m);
        LedSync.settingsChanged(this);
        drawModes();
        refresh();
    }

    // ------------------------------------------------------------------ finding / testing

    private boolean btAllowed() {
        if (Build.VERSION.SDK_INT >= 31)
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= 23)
            return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        return true;
    }

    private void askBt() {
        if (Build.VERSION.SDK_INT >= 31)
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
        else if (Build.VERSION.SDK_INT >= 23)
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_BT);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean ok = res.length > 0;
        for (int r : res) ok &= r == PackageManager.PERMISSION_GRANTED;
        if (!ok) {
            UiKit.makeToast(this, T.t(code == REQ_MIC ? "Sound mode needs that permission" : "Bluetooth permission is needed"), Toast.LENGTH_LONG).show();
            return;
        }
        if (pendingMode != null) {
            String m = pendingMode;
            pendingMode = null;
            setMode(m);
        } else if (code == REQ_BT) {
            find();
        }
    }

    private void find() {
        if (!btAllowed()) {
            askBt();
            return;
        }
        found.removeAllViews();
        final List<String> seen = new ArrayList<>();
        final TextView searching = text(14, Ui.DIM, false);
        searching.setText("🔍 " + T.t("Looking for BanlanX controllers…"));
        searching.setPadding(dp(2), dp(10), 0, 0);
        found.addView(searching);
        boolean started = LedStrip.scan(this, (name, addr, rssi) -> main.post(() -> {
            if (seen.contains(addr)) return;
            seen.add(addr);
            searching.setText(T.t("Choose your controller:"));
            LinearLayout r = row();
            add(r, pill("💡  " + name + "   " + addr, addr.equals(LedSync.address()), v -> choose(name, addr)));
            found.addView(r);
        }), 9000);
        if (!started) {
            searching.setText("⚠ " + T.t("Bluetooth is off or missing on this device"));
            return;
        }
        main.postDelayed(() -> {
            if (seen.isEmpty()) searching.setText("⚠ " + T.t("None found. Is the controller powered, nearby, and the BanlanX app closed?")
                    + (Build.VERSION.SDK_INT < 31 ? " " + T.t("(This Android also needs Location turned on to find Bluetooth devices.)") : ""));
        }, 9500);
    }

    private void choose(String name, String addr) {
        LedStrip.stopScan(this);
        Store.putStr("led_addr", addr);
        Store.putStr("led_name", name);
        LedStrip.connect(this, addr);
        UiKit.makeToast(this, "💡 " + T.t("Connecting… then try the test colours"), Toast.LENGTH_LONG).show();
        found.removeAllViews();
        LedSync.settingsChanged(this);
        refresh();
    }

    private boolean ensureConnected() {
        if (LedSync.address().isEmpty()) {
            UiKit.makeToast(this, T.t("First find your LED controller"), Toast.LENGTH_LONG).show();
            return false;
        }
        if (!LedStrip.connected()) {
            LedStrip.connect(this, LedSync.address());
            UiKit.makeToast(this, T.t("Connecting… try again in a moment"), Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void test(int r, int g, int b) {
        if (!ensureConnected()) return;
        LedStrip.write(LedStrip.power(true));
        LedStrip.write(LedStrip.effect(LedStrip.EFFECT_SOLID));
        LedStrip.sendColor(r, g, b, Math.round(255 * LedSync.brightness() / 100f));
    }
}
