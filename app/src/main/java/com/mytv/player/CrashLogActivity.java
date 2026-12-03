package com.mytv.player;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 🐞 Crash logs: every time ZH Play closed by itself — when, what it was doing, and the error / log.
 * Copy or share one (or all) to send them for fixing. On the phone remote the same screen shows the TV's logs.
 */
public class CrashLogActivity extends Activity {
    private static final String EXTRA_IP = "crash_ip";

    static void open(Context c) {
        Intent i = new Intent(c, CrashLogActivity.class);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** The TV's crash logs, on the phone. */
    static void openTv(Context c, String ip) {
        c.startActivity(new Intent(c, CrashLogActivity.class).putExtra(EXTRA_IP, ip));
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private String ip;
    private LinearLayout list;
    private ScrollView scroll;
    private JSONArray data = new JSONArray();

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

    private TextView pill(String icon, String s, boolean on, View.OnClickListener l) {
        TextView b = text(15, on ? 0xFFFFFFFF : Ui.TEXT, true);
        b.setText(s);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(16), dp(11), dp(16), dp(11));
        b.setBackground(on ? Ui.gradient(this, 22) : Ui.focusCard(this, 22));
        b.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, icon, 18, on ? 0xFFFFFFFF : Ui.TEXT), null, null, null);
        b.setCompoundDrawablePadding(dp(8));
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, 0, dp(10), 0);
        b.setLayoutParams(lp);
        return b;
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        ip = getIntent().getStringExtra(EXTRA_IP);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(40));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.darkButton(this, "arrow-left", 42, false, v -> finish()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView t = text(21, Ui.TEXT, true);
        t.setText(T.t(ip == null ? "Crash logs" : "TV crash logs"));
        t.setPadding(dp(12), 0, 0, 0);
        head.addView(t);
        body.addView(head);
        TextView n = text(13, Ui.DIM, false);
        n.setText(T.t("Each time ZH Play closed by itself it's written here: when, what was on screen, and the error. Share or copy one and send it — that's what's needed to fix it. If something went wrong without closing, press \"Save log now\" right after."));
        n.setPadding(dp(2), dp(10), 0, dp(6));
        body.addView(n);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout acts = new LinearLayout(this);
        acts.setPadding(0, dp(6), 0, dp(6));
        acts.addView(pill("save", T.t("Save log now"), true, v -> act("save")));
        acts.addView(pill("share-2", T.t("Share all"), false, v -> share(all())));
        acts.addView(pill("copy", T.t("Copy all"), false, v -> copy(all())));
        acts.addView(pill("trash", T.t("Clear"), false, v -> new UiDialog(this).setTitle(T.t("Delete all crash logs?"))
                .setPositiveButton(T.t("Delete"), (d, w) -> act("clear")).setNegativeButton(T.t("Cancel"), null).show()));
        hs.addView(acts);
        body.addView(hs);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        body.addView(list);
        scroll.addView(body);
        setContentView(scroll);
        load();
    }

    // ------------------------------------------------------------------ data (here, or the TV's)

    private void load() {
        if (ip == null) {
            data = CrashLog.list();
            draw();
            return;
        }
        list.removeAllViews();
        TextView w = text(14, Ui.DIM, false);
        w.setText(T.t("Loading the TV's logs…"));
        list.addView(w);
        tv(new HashMap<>(), r -> {
            JSONArray a = r == null ? null : r.optJSONArray("list");
            data = a == null ? new JSONArray() : a;
            if (r == null) {
                w.setText(T.t("Couldn't reach the TV (or its ZH Play is too old for crash logs)"));
                return;
            }
            draw();
        });
    }

    private interface Got {
        void on(JSONObject r);
    }

    private void tv(Map<String, String> q, Got cb) {
        new Thread(() -> {
            JSONObject r;
            try {
                r = TvClient.postDirect(ip, "/crashlog", q);
            } catch (Exception e) {
                r = null;
            }
            final JSONObject res = r;
            main.post(() -> {
                if (!isFinishing()) cb.on(res);
            });
        }).start();
    }

    private void act(String what) {
        if (ip == null) {
            if ("save".equals(what)) {
                UiKit.makeToast(this, T.t("Saving…"), Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    CrashLog.saveNow();
                    main.post(this::load);
                }).start();
            } else {
                CrashLog.clear();
                load();
            }
            return;
        }
        Map<String, String> q = new HashMap<>();
        q.put("act", what);
        tv(q, r -> load());
    }

    private String all() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length(); i++) {
            JSONObject e = data.optJSONObject(i);
            if (e == null) continue;
            if (sb.length() > 0) sb.append("\n\n==========\n\n");
            sb.append(CrashLog.asText(e));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ the list

    private void draw() {
        list.removeAllViews();
        if (data.length() == 0) {
            TextView e = text(15, Ui.TEXT, false);
            e.setText(T.t("No crashes recorded. 🎉"));
            e.setPadding(dp(4), dp(20), 0, 0);
            list.addView(e);
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("d MMM yyyy, h:mm:ss a", Locale.getDefault());
        for (int i = 0; i < data.length(); i++) {
            final JSONObject e = data.optJSONObject(i);
            if (e == null) continue;
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setBackground(Ui.focusCard(this, 18));
            c.setPadding(dp(14), dp(12), dp(14), dp(12));
            c.setFocusable(true);
            c.setClickable(true);
            c.setOnClickListener(v -> detail(e));
            TextView h = text(16, Ui.TEXT, true);
            h.setText(T.t(e.optString("type")) + "  ·  " + f.format(new Date(e.optLong("t"))));
            c.addView(h);
            TextView s = text(12, Ui.DIM, false);
            s.setText(e.optString("ver") + "  ·  " + e.optString("dev"));
            c.addView(s);
            TextView p = text(12, Ui.TEXT, false);
            p.setTypeface(Typeface.MONOSPACE);
            p.setMaxLines(4);
            p.setText(firstLines(e.optString("text"), 4));
            p.setPadding(0, dp(6), 0, 0);
            c.addView(p);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(10), 0, 0);
            list.addView(c, lp);
        }
    }

    private static String firstLines(String s, int n) {
        StringBuilder sb = new StringBuilder();
        int k = 0;
        for (String l : s.split("\n")) {
            if (l.trim().isEmpty()) continue;
            if (k++ >= n) break;
            sb.append(l.trim()).append('\n');
        }
        return sb.toString().trim();
    }

    /** One log in full, with Copy / Share. */
    private void detail(JSONObject e) {
        final String txt = CrashLog.asText(e);
        ScrollView sv = new ScrollView(this);
        TextView v = text(12, Ui.TEXT, false);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextIsSelectable(true);
        v.setText(txt);
        v.setPadding(dp(16), dp(8), dp(16), dp(8));
        sv.addView(v);
        new UiDialog(this).setTitle(T.t(e.optString("type")))
                .setView(sv)
                .setPositiveButton(T.t("Share"), (d, w) -> share(txt))
                .setNeutralButton(T.t("Copy"), (d, w) -> copy(txt))
                .setNegativeButton(T.t("Close"), null).show();
    }

    private void copy(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ZH Play log", s));
            UiKit.makeToast(this, T.t("Copied"), Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            UiKit.makeToast(this, T.t("Too long to copy — use Share"), Toast.LENGTH_LONG).show();
        }
    }

    private void share(String s) {
        if (s.isEmpty()) {
            UiKit.makeToast(this, T.t("Nothing to share"), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "ZH Play crash log")
                    .putExtra(Intent.EXTRA_TEXT, s.length() > 90000 ? s.substring(0, 90000) : s);
            startActivity(Intent.createChooser(i, T.t("Share log")));
        } catch (Throwable t) {
            UiKit.makeToast(this, T.t("No app to share with here — open Crash logs from the phone remote, or use Copy"), Toast.LENGTH_LONG).show();
        }
    }
}
