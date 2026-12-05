package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.HashMap;

/**
 * 🚀 Phone boost screen (on the phone): what's playing on the TV through this phone, seek / pause / stop, and a switch
 * for every part: enhance, crispness, colour style, LED pictures to the TV, quality, LED timing.
 */
public class PhoneBoostActivity extends Activity {
    static final String EXTRA_URL = "pb_url", EXTRA_TITLE = "pb_title";

    /** Opens the screen; with a link it starts playing it on the TV through this phone at once. */
    static void open(Context c, String url, String title) {
        Intent i = new Intent(c, PhoneBoostActivity.class);
        if (url != null) i.putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView nowT, statusT;
    private SeekBar bar;
    private boolean dragging;
    private LinearLayout settings;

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

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.card(this, Ui.CARD, Ui.STROKE, 16));
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        if (title != null) {
            TextView t = text(16, Ui.TEXT, true);
            t.setText(title);
            t.setPadding(0, 0, 0, dp(6));
            c.addView(t);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(12));
        parent.addView(c, lp);
        return c;
    }

    private Button btn(LinearLayout parent, String label, boolean primary, View.OnClickListener l) {
        Button b = Ui.button(this, label, primary);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
        lp.setMargins(0, dp(4), 0, dp(4));
        parent.addView(b, lp);
        return b;
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        sv.addView(root);
        setContentView(sv);

        TextView h = text(21, Ui.TEXT, true);
        h.setText("🚀 " + T.t("Phone boost"));
        root.addView(h);
        TextView d = text(13, Ui.DIM, false);
        d.setText(T.t("This phone plays the movie for the TV: it reads it, enhances it and sends the TV an easy stream. The TV only shows it — smooth, little memory. The LED strip still follows the picture exactly."));
        d.setPadding(0, dp(4), 0, dp(12));
        root.addView(d);

        // ── now playing
        LinearLayout now = card(root, T.t("Now"));
        nowT = text(15, Ui.TEXT, true);
        now.addView(nowT);
        statusT = text(13, Ui.DIM, false);
        statusT.setPadding(0, dp(2), 0, dp(6));
        now.addView(statusT);
        bar = new SeekBar(this);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) statusT.setText(T.t("Go to") + " " + Net.fmtTime(p * 1000L));
            }

            public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
            }

            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                PhoneBoostService.seek(PhoneBoostActivity.this, s.getProgress() * 1000L);
            }
        });
        now.addView(bar, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout ctl = new LinearLayout(this);
        ctl.setGravity(Gravity.CENTER);
        String[][] cs = {{"⏪ 10", "-10"}, {"⏯", "toggle"}, {"30 ⏩", "30"}, {"⏹", "stop"}};
        for (final String[] c : cs) {
            Button bt = Ui.button(this, c[0], "toggle".equals(c[1]));
            bt.setOnClickListener(v -> control(c[1]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1);
            lp.setMargins(dp(3), 0, dp(3), 0);
            ctl.addView(bt, lp);
        }
        now.addView(ctl);

        // ── play a link
        LinearLayout link = card(root, T.t("Play a link on the TV through this phone"));
        final EditText e = new EditText(this);
        e.setHint(T.t("Seedr / video link, magnet:, or a file path"));
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        e.setSingleLine(true);
        link.addView(e);
        btn(link, "🚀 " + T.t("Play on TV through this phone"), true, v -> {
            String u = e.getText().toString().trim();
            if (u.isEmpty()) return;
            start(u, u.replaceAll("^.*/", ""));
        });
        TextView tip = text(12, Ui.DIM, false);
        tip.setText(T.t("Tip: in Seedr, tap a video → \"Play on TV through this phone\"."));
        link.addView(tip);

        // ── a switch for every part
        settings = card(root, T.t("Settings (each part on / off)"));
        drawSettings();

        String u = getIntent().getStringExtra(EXTRA_URL);
        if (u != null && !u.isEmpty()) start(u, getIntent().getStringExtra(EXTRA_TITLE));
        main.post(tick);
    }

    private void start(String u, String t) {
        if (Store.getStr("last_tv", "").isEmpty()) {
            UiKit.makeToast(this, T.t("Connect to the TV first (ZH Play home → pick the TV)"), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        PhoneBoostService.play(this, u, t, 0);
        UiKit.makeToast(this, "🚀 " + T.t("Starting… the TV begins in a few seconds"), android.widget.Toast.LENGTH_LONG).show();
    }

    private void control(String c) {
        if ("stop".equals(c)) {
            PhoneBoostService.stop(this);
            return;
        }
        if ("toggle".equals(c)) {
            final String ip = Store.getStr("last_tv", "");
            if (ip.isEmpty()) return;
            new Thread(() -> {
                try {
                    HashMap<String, String> q = new HashMap<>();
                    q.put("c", "toggle");
                    q.put("v", "");
                    TvClient.post(ip, "/cmd", q);
                } catch (Exception ignored) {
                }
            }).start();
            return;
        }
        long step = Long.parseLong(c) * 1000L;
        PhoneBoostService.seek(this, Math.max(0, tvNow() + step));
    }

    /** Where the TV is in the movie (ms). */
    private long tvNow() {
        long p = PhoneBoostService.tvPosMs;
        return PhoneBoostService.startMs + Math.max(0, p);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (isFinishing()) return;
            boolean on = PhoneBoostService.running;
            nowT.setText(on || !PhoneBoostService.title.isEmpty() ? PhoneBoostService.title : T.t("Nothing playing through this phone"));
            String st = PhoneBoostService.error.isEmpty() ? PhoneBoostService.status : PhoneBoostService.error;
            if (!dragging) {
                statusT.setText(st + (PhoneBoostService.durationMs > 0 ? "\n" + Net.fmtTime(tvNow()) + " / " + Net.fmtTime(PhoneBoostService.durationMs) : ""));
                bar.setMax((int) Math.max(1, PhoneBoostService.durationMs / 1000));
                bar.setProgress((int) (tvNow() / 1000));
            }
            main.postDelayed(this, 1000);
        }
    };

    private void drawSettings() {
        while (settings.getChildCount() > 1) settings.removeViewAt(1);
        btn(settings, T.t("Enhance on the phone") + ": " + T.t(PhoneBoostService.enhanceOn() ? "On" : "Off"), false, v -> {
            Store.putBool("pb_enh", !PhoneBoostService.enhanceOn());
            changed();
        });
        btn(settings, T.t("Crispness") + ": " + T.t(new String[]{"Off", "Low", "Medium", "High"}[Math.max(0, Math.min(3, PhoneBoostService.sharp()))]), false, v -> {
            String[] n = {T.t("Off"), T.t("Low"), T.t("Medium"), T.t("High")};
            new UiDialog(this).setTitle(T.t("Crispness")).setSingleChoiceItems(n, PhoneBoostService.sharp(), (dd, w) -> {
                dd.dismiss();
                Store.putInt("pb_sharp", w);
                changed();
            }).show();
        });
        btn(settings, T.t("Colour style") + ": " + T.t(PhoneBoostService.style() == 0 ? "Gentle" : VideoEnhance.STYLES[Math.min(VideoEnhance.STYLES.length - 1, PhoneBoostService.style())]), false, v -> {
            String[] n = new String[VideoEnhance.STYLES.length];
            for (int i = 0; i < n.length; i++) n[i] = i == 0 ? T.t("Gentle") : T.t(VideoEnhance.STYLES[i]);
            new UiDialog(this).setTitle(T.t("Colour style")).setSingleChoiceItems(n, PhoneBoostService.style(), (dd, w) -> {
                dd.dismiss();
                Store.putInt("pb_style", w);
                changed();
            }).show();
        });
        btn(settings, T.t("Send LED pictures to the TV") + ": " + T.t(PhoneBoostService.ledOn() ? "On" : "Off"), false, v -> {
            Store.putBool("pb_led", !PhoneBoostService.ledOn());
            drawSettings();
        });
        int q = PhoneBoostService.quality();
        btn(settings, T.t("Quality for the TV") + ": " + (q == 720 ? "720p" : q == 1080 ? "1080p" : T.t("By the TV's profile")), false, v -> {
            final int[] qv = {0, 720, 1080};
            String[] n = {T.t("By the TV's profile"), "720p (HD)", "1080p (Full HD)"};
            new UiDialog(this).setTitle(T.t("Quality for the TV")).setItems(n, (dd, w) -> {
                Store.putInt("pb_q", qv[w]);
                changed();
            }).show();
        });
        btn(settings, T.t("LED timing (if the lights are early / late)"), false, v -> {
            final int[] dv = {-1000, -500, -250, 0, 250, 500, 1000};
            String[] n = {"−1 s", "−0.5 s", "−0.25 s", T.t("Exact"), "+0.25 s", "+0.5 s", "+1 s"};
            new UiDialog(this).setTitle(T.t("LED timing")).setItems(n, (dd, w) -> {
                final String ip = Store.getStr("last_tv", "");
                new Thread(() -> {
                    try {
                        HashMap<String, String> qq = new HashMap<>();
                        qq.put("c", "ledset");
                        qq.put("v", "led_boost_delay=" + dv[w]);
                        TvClient.post(ip, "/cmd", qq);
                    } catch (Exception ignored) {
                    }
                }).start();
            }).show();
        });
    }

    /** A setting changed while playing: continue from where the TV is, with the new setting. */
    private void changed() {
        drawSettings();
        if (PhoneBoostService.running) PhoneBoostService.seek(this, tvNow());
    }
}
