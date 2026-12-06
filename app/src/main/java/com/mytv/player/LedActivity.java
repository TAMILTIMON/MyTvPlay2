package com.mytv.player;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 💡 LED strip — one screen, laid out like the light makers' apps: the device card with a live picture
 * of the TV and its glow, the feature list (screen follow, effects lab, moving light, brightness,
 * smoothness), the mode tiles (Video · Music · Both · Colour) and, at the bottom, the controller
 * (find / test). Works with a TV remote (every part can be focused) and with touch.
 */
public class LedActivity extends Activity {
    private static final int REQ_BT = 4911, REQ_MIC = 4912, REQ_CAP = 4913, REQ_CAP_MIC = 4914, REQ_CAM = 4915;

    static void open(Context c) {
        Intent i = new Intent(c, LedActivity.class);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    static final String EXTRA_IP = "led_ip";

    /** The same screen on the phone: everything is read from / sent to the TV at ip. */
    static void openRemote(Context c, String ip) {
        c.startActivity(new Intent(c, LedActivity.class).putExtra(EXTRA_IP, ip));
    }

    private LedCtl C;
    private LedCtl.Remote R;
    private boolean loaded;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScrollView scroll;
    private TextView nameLine, addrLine, statusLine, connLine, deviceLine, modeInfo;
    private TextView screenVal, labVal, motionVal, scenesVal, moodVal, moodNow;
    private LinearLayout scenesPanel, moodPanel, camPanel;
    private TextView camVal, camStatus;
    private ImageView camPreview, seenView;
    private LedCamEditor camDraw;                              // the camera picture with the TV's 4 corners (small)
    private TextView seenLabel, areaVal, styleVal;
    private LinearLayout orderRow;
    private LinearLayout stylePanel;
    private LinearLayout areaPanel;
    private AreaView areaView;
    private ImageView powerBtn;
    private FrameLayout powerHolder;
    private GlowView glow;
    private LinearLayout found, tiles, modePanel, labPanel, lenRow, controllerCard;
    private View findBtn;
    private TextView fxNumber, fxSaved;
    private String pendingMode;
    private LinearLayout switches;                               // quick on/off tiles
    private LinearLayout aiBox;                                  // 🧠 AI scene engine tile (top of the screen)
    private TextView aiLine;
    private int sceneCat = -1;                                   // scene modes: category shown (-1 = all)
    static final int ON_GREEN = 0xFF22C55E, OFF_RED = 0xFFEF4444;
    private boolean screenShown;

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
        return pill(null, s, on, l);
    }

    /** A rounded button with a plain line icon (Lucide) in front of the text. */
    private TextView pill(String icon, String s, boolean on, View.OnClickListener l) {
        TextView b = text(15, on ? Color.WHITE : Ui.TEXT, true);
        b.setText(s);
        if (icon != null) {
            b.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, icon, 18, on ? Color.WHITE : Ui.TEXT), null, null, null);
            b.setCompoundDrawablePadding(dp(8));
        }
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(11), dp(16), dp(11));
        b.setBackground(on ? Ui.gradient(this, 22) : Ui.focusCard(this, 22));
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnClickListener(l);
        return b;
    }

    /** A test-colour button: a small round colour sample + the name. */
    private TextView dotPill(int color, String s, View.OnClickListener l) {
        TextView b = pill(s, false, l);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(dp(1), 0x55FFFFFF);
        d.setSize(dp(14), dp(14));
        b.setCompoundDrawablesWithIntrinsicBounds(d, null, null, null);
        b.setCompoundDrawablePadding(dp(8));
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

    private View wrap(View v) {
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(v);
        return hs;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.card(this, Ui.CARD, Ui.STROKE, 22));
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        return c;
    }

    private void addCard(LinearLayout body, View c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(14), 0, 0);
        body.addView(c, lp);
    }

    /** A coloured round badge with a white icon (like the light makers' apps). */
    private View badge(String icon, int color, int size) {
        ImageView iv = UiKit.icon(this, icon, Math.round(size * 0.55f), Color.WHITE);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        iv.setBackground(g);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return iv;
    }

    /** One line of the feature list: badge · title · value · ›  (focusable). */
    private TextView listRow(LinearLayout parent, String icon, int color, String title, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(10), dp(8), dp(10));
        r.setBackground(Ui.listSelector(this));
        r.setFocusable(true);
        r.setClickable(true);
        r.setOnClickListener(l);
        r.addView(badge(icon, color, 30));
        TextView t = text(16, Ui.TEXT, false);
        t.setText(title);
        t.setPadding(dp(12), 0, dp(8), 0);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView val = text(14, Ui.DIM, false);
        val.setSingleLine(true);
        val.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(val);
        r.addView(UiKit.icon(this, "chevron-right", 18, Ui.DIM), new LinearLayout.LayoutParams(dp(24), dp(24)));
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return val;
    }

    private void sliderRow(LinearLayout parent, String icon, int color, String title, String sliderIcon, int min, int max,
                           int value, UiKit.PillSlider.Listener l) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(6), dp(8), dp(6));
        r.addView(badge(icon, color, 30));
        TextView t = text(16, Ui.TEXT, false);
        t.setText(title);
        t.setPadding(dp(12), 0, dp(10), 0);
        t.setMinWidth(dp(120));
        r.addView(t);
        Glide s = new Glide(this, min, max, value, l);
        r.addView(s, new LinearLayout.LayoutParams(0, dp(48), 1));
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    // ================================================================== tiles (instead of on / off buttons)

    /** Tile background: green glow when on, plain when off; the TV remote's focus shows as a bright ring. */
    private android.graphics.drawable.Drawable tileBg(boolean on) {
        GradientDrawable n = new GradientDrawable();
        n.setCornerRadius(dp(18));
        n.setColor(on ? 0x2622C55E : Ui.CARD);
        n.setStroke(dp(on ? 2 : 1), on ? ON_GREEN : Ui.STROKE);
        GradientDrawable f = new GradientDrawable();
        f.setCornerRadius(dp(18));
        f.setColor(on ? 0x3A22C55E : Ui.FIELD);
        f.setStroke(dp(3), on ? 0xFF86EFAC : Ui.ACCENT);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, f);
        sl.addState(new int[]{android.R.attr.state_pressed}, f);
        sl.addState(new int[]{}, n);
        return sl;
    }

    /**
     * A square tile. on = green glow + green icon. Off: a switch shows a red icon and "Off";
     * a choice (mode, scene, mood) just shows an empty ring.
     */
    private LinearLayout tile(String icon, String label, String sub, boolean on, boolean choice, View.OnClickListener l) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(10), dp(6), dp(8));
        t.setBackground(tileBg(on));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(l);
        if (on) {
            t.setElevation(dp(8));
            if (Build.VERSION.SDK_INT >= 28) {                     // the glow around an active tile
                t.setOutlineAmbientShadowColor(ON_GREEN);
                t.setOutlineSpotShadowColor(ON_GREEN);
            }
        }
        int ic = on ? Color.WHITE : choice ? Ui.TEXT : OFF_RED;
        ImageView iv = UiKit.icon(this, icon, 22, ic);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(on ? ON_GREEN : Color.TRANSPARENT);
        if (!on) ring.setStroke(dp(2), choice ? 0x66888888 : 0x99EF4444);
        iv.setBackground(ring);
        t.addView(iv, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView lb = text(13, Ui.TEXT, on);
        lb.setText(label);
        lb.setGravity(Gravity.CENTER);
        lb.setMaxLines(2);
        lb.setEllipsize(TextUtils.TruncateAt.END);
        lb.setPadding(0, dp(6), 0, 0);
        t.addView(lb);
        String sb = sub != null ? sub : choice ? null : T.t(on ? "On" : "Off");
        if (sb != null && !sb.isEmpty()) {
            TextView st = text(11, on ? ON_GREEN : choice ? Ui.DIM : OFF_RED, true);
            st.setText(sb);
            st.setGravity(Gravity.CENTER);
            st.setSingleLine(true);
            st.setEllipsize(TextUtils.TruncateAt.END);
            t.addView(st);
        }
        t.setContentDescription(label + ", " + T.t(on ? "On" : "Off"));
        return t;
    }

    /** Lays tiles out in rows that fit the screen (3 on a phone, more on a TV). */
    private LinearLayout grid(List<View> items, int indentDp) {
        int avail = getResources().getDisplayMetrics().widthPixels - dp(32 + 28 + indentDp);
        if (Ui.isTv(this)) avail = Math.min(avail, dp(900));
        int cols = Math.max(3, Math.min(7, avail / dp(108)));
        int size = Math.min(dp(132), (avail - dp(8) * (cols - 1)) / cols);
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % cols == 0) {
                r = new LinearLayout(this);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
                rl.setMargins(0, dp(8), 0, 0);
                g.addView(r, rl);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, Math.round(size * 1.02f));
            lp.setMargins(0, 0, i % cols == cols - 1 ? 0 : dp(8), 0);
            r.addView(items.get(i), lp);
        }
        return g;
    }

    // ================================================================== the screen

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        String rip = getIntent().getStringExtra(EXTRA_IP);
        C = rip != null ? (R = new LedCtl.Remote(rip)) : new LedCtl.Local(this);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(40));

        // ── header:  ←   LED strip   ⚙
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.darkButton(this, "arrow-left", 42, false, v -> finish()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView t = text(21, Ui.TEXT, true);
        t.setText(T.t("LED strip"));
        t.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "lightbulb", 22, Ui.TEXT), null, null, null);
        t.setCompoundDrawablePadding(dp(8));
        t.setGravity(Gravity.CENTER);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(UiKit.darkButton(this, "settings", 42, false, v -> goController()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        body.addView(head);

        // ── 🧠 AI scene engine: its own switch, right at the top
        LinearLayout aic = card();
        LinearLayout aih = new LinearLayout(this);
        aih.setGravity(Gravity.CENTER_VERTICAL);
        aih.addView(badge("sparkles", 0xFF8B5CF6, 26));
        TextView ait = text(16, Ui.TEXT, true);
        ait.setText(T.t("AI scene engine"));
        ait.setPadding(dp(10), 0, 0, 0);
        aih.addView(ait);
        aic.addView(aih);
        TextView aid = text(12, Ui.DIM, false);
        aid.setText(T.t("Recognises the movie's scene — rain, sea, snow, forest, fire, fireworks, sports, party, fight, space — and plays the matching scene light. Runs on this TV, no internet."));
        aid.setPadding(0, dp(6), 0, 0);
        aic.addView(aid);
        aiBox = new LinearLayout(this);
        aiBox.setOrientation(LinearLayout.VERTICAL);
        aic.addView(aiBox);
        aiLine = text(13, Ui.TEXT, false);
        aiLine.setPadding(dp(2), dp(10), 0, 0);
        aic.addView(aiLine);
        addCard(body, aic);

        // ── device card: name · power, live TV picture, connected
        LinearLayout dev = card();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        nameLine = text(16, Ui.TEXT, true);
        nameLine.setSingleLine(true);
        nameLine.setEllipsize(TextUtils.TruncateAt.END);
        addrLine = text(12, Ui.DIM, false);
        names.addView(nameLine);
        names.addView(addrLine);
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        powerHolder = new FrameLayout(this);
        top.addView(powerHolder, new LinearLayout.LayoutParams(dp(46), dp(46)));
        dev.addView(top);

        FrameLayout pic = new FrameLayout(this);
        glow = new GlowView(this);
        glow.ctl = C;
        pic.addView(glow, new FrameLayout.LayoutParams(-1, -1));
        View scr = UiKit.roundButton(this, "screen-share", 44, true, v -> toggleScreen());
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.END);
        sp.setMargins(0, 0, dp(10), dp(30));
        pic.addView(scr, sp);
        connLine = text(12, Ui.DIM, false);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        cp.setMargins(0, 0, dp(12), dp(8));
        pic.addView(connLine, cp);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, dp(Ui.isTv(this) ? 200 : 180));
        pl.setMargins(0, dp(10), 0, 0);
        dev.addView(pic, pl);
        statusLine = text(13, Ui.DIM, false);
        statusLine.setPadding(dp(2), dp(8), 0, 0);
        dev.addView(statusLine);
        {                                                      // what the lights are looking at, with the bars marked
            seenLabel = text(12, Ui.DIM, false);
            seenLabel.setText(T.t("What the lights see (the frame = the movie, black bars left out):"));
            seenLabel.setPadding(dp(2), dp(8), 0, dp(4));
            seenLabel.setVisibility(View.GONE);
            dev.addView(seenLabel);
            seenView = new ImageView(this);
            seenView.setScaleType(ImageView.ScaleType.FIT_XY);
            seenView.setVisibility(View.GONE);
            dev.addView(seenView, new LinearLayout.LayoutParams(dp(176), dp(99)));
        }
        addCard(body, dev);

        // ── quick switches (tiles: green = on, red = off)
        LinearLayout sw = card();
        LinearLayout swh = new LinearLayout(this);
        swh.setGravity(Gravity.CENTER_VERTICAL);
        swh.addView(badge("toggle-right", 0xFF22C55E, 26));
        TextView swt = text(16, Ui.TEXT, true);
        swt.setText(T.t("Switches"));
        swt.setPadding(dp(10), 0, 0, 0);
        swh.addView(swt);
        sw.addView(swh);
        switches = new LinearLayout(this);
        switches.setOrientation(LinearLayout.VERTICAL);
        sw.addView(switches);
        addCard(body, sw);

        // ── feature list
        LinearLayout list = card();
        list.setPadding(dp(6), dp(6), dp(6), dp(6));
        styleVal = listRow(list, "zap", 0xFF6366F1, T.t("Sync style"), v -> {
            boolean show = stylePanel.getVisibility() != View.VISIBLE;
            stylePanel.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) drawStyle();
        });
        stylePanel = new LinearLayout(this);
        stylePanel.setOrientation(LinearLayout.VERTICAL);
        stylePanel.setPadding(dp(10), 0, dp(6), dp(8));
        stylePanel.setVisibility(View.GONE);
        list.addView(stylePanel);
        screenVal = text(14, Ui.DIM, false);                         // (shown on the Screen follow tile)
        labVal = listRow(list, "wand-sparkles", 0xFFEC4899, T.t("Effects lab"), v -> toggleLab());
        labPanel = new LinearLayout(this);
        labPanel.setOrientation(LinearLayout.VERTICAL);
        labPanel.setPadding(dp(10), 0, dp(6), dp(8));
        labPanel.setVisibility(View.GONE);
        buildLab(labPanel);
        list.addView(labPanel);
        motionVal = text(14, Ui.DIM, false);                         // (shown on the Moving light tile)
        scenesVal = listRow(list, "sparkles", 0xFF8B5CF6, T.t("Movie effects"), v -> {
            boolean show = scenesPanel.getVisibility() != View.VISIBLE;
            scenesPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show && scenesPanel.getChildCount() > 1) scenesPanel.post(() -> scenesPanel.getChildAt(1).requestFocus());
        });
        scenesPanel = new LinearLayout(this);
        scenesPanel.setOrientation(LinearLayout.VERTICAL);
        scenesPanel.setPadding(dp(10), 0, dp(6), dp(8));
        scenesPanel.setVisibility(View.GONE);
        list.addView(scenesPanel);
        moodVal = listRow(list, "smile", 0xFFF43F5E, T.t("Movie mood"), v -> {
            boolean show = moodPanel.getVisibility() != View.VISIBLE;
            moodPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show && moodPanel.getChildCount() > 1) moodPanel.post(() -> moodPanel.getChildAt(1).requestFocus());
        });
        moodPanel = new LinearLayout(this);
        moodPanel.setOrientation(LinearLayout.VERTICAL);
        moodPanel.setPadding(dp(10), 0, dp(6), dp(8));
        moodPanel.setVisibility(View.GONE);
        list.addView(moodPanel);
        areaVal = listRow(list, "crop", 0xFF14B8A6, T.t("Picture area (black bars)"), v -> {
            boolean show = areaPanel.getVisibility() != View.VISIBLE;
            areaPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) drawArea();
        });
        areaPanel = new LinearLayout(this);
        areaPanel.setOrientation(LinearLayout.VERTICAL);
        areaPanel.setPadding(dp(10), 0, dp(6), dp(8));
        areaPanel.setVisibility(View.GONE);
        list.addView(areaPanel);
        camVal = listRow(list, "camera", 0xFF0EA5E9, T.t("Camera (optional)"), v -> {
            boolean show = camPanel.getVisibility() != View.VISIBLE;
            camPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) drawCamera();
        });
        camPanel = new LinearLayout(this);
        camPanel.setOrientation(LinearLayout.VERTICAL);
        camPanel.setPadding(dp(10), 0, dp(6), dp(8));
        camPanel.setVisibility(View.GONE);
        list.addView(camPanel);
        sliderRow(list, "sun", 0xFFF59E0B, T.t("Brightness"), "sun", 5, 100, C.brightness(),
                (val, done) -> {
                    if (done || !C.remote()) C.set("led_bright", val);       // phone: sent when you let go
                });
        sliderRow(list, "sliders-horizontal", 0xFF3B82F6, T.t("Smoothness"), "sliders-horizontal", 0, 100, C.smoothness(),
                (val, done) -> {
                    if (done || !C.remote()) C.set("led_smooth", val);       // phone: sent when you let go
                });
        addCard(body, list);

        // ── mode
        LinearLayout mh = new LinearLayout(this);
        mh.setGravity(Gravity.CENTER_VERTICAL);
        mh.setPadding(dp(4), dp(20), 0, dp(4));
        mh.addView(badge("layout-grid", 0xFF0EA5E9, 26));
        TextView mt = text(16, Ui.TEXT, true);
        mt.setText(T.t("Mode"));
        mt.setPadding(dp(10), 0, 0, 0);
        mh.addView(mt);
        body.addView(mh);
        tiles = new LinearLayout(this);
        tiles.setPadding(0, dp(6), 0, 0);
        body.addView(wrap(tiles));
        modeInfo = text(13, Ui.DIM, false);
        modeInfo.setPadding(dp(4), dp(10), 0, 0);
        body.addView(modeInfo);
        modePanel = card();
        addCard(body, modePanel);

        // ── controller
        controllerCard = card();
        LinearLayout ch = new LinearLayout(this);
        ch.setGravity(Gravity.CENTER_VERTICAL);
        ch.addView(badge("settings", 0xFF64748B, 26));
        TextView ct = text(16, Ui.TEXT, true);
        ct.setText(T.t("Controller"));
        ct.setPadding(dp(10), 0, 0, 0);
        ch.addView(ct);
        controllerCard.addView(ch);
        deviceLine = text(14, Ui.TEXT, false);
        deviceLine.setPadding(dp(2), dp(10), 0, 0);
        controllerCard.addView(deviceLine);
        TextView note = text(13, Ui.DIM, false);
        note.setText(T.t("Close the BanlanX app first — the controller takes one connection at a time."));
        note.setPadding(dp(2), dp(6), 0, 0);
        controllerCard.addView(note);
        LinearLayout r0 = row();
        findBtn = pill("search", T.t("Find my LED controller"), false, v -> find());
        add(r0, findBtn);
        controllerCard.addView(r0);
        found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        controllerCard.addView(found);
        TextView tl = text(13, Ui.DIM, true);
        tl.setText(T.t("Test").toUpperCase(java.util.Locale.getDefault()));
        tl.setPadding(dp(2), dp(16), 0, 0);
        controllerCard.addView(tl);
        LinearLayout r1 = row();
        add(r1, dotPill(0xFFFF2020, T.t("Red"), v -> test(255, 0, 0)));
        add(r1, dotPill(0xFF22C55E, T.t("Green"), v -> test(0, 255, 0)));
        add(r1, dotPill(0xFF2563EB, T.t("Blue"), v -> test(0, 0, 255)));
        add(r1, dotPill(0xFFFFFFFF, T.t("White"), v -> test(255, 255, 255)));
        add(r1, pill("power", T.t("Off"), false, v -> {
            if (ensureConnected()) C.test(-1, 0, 0);
        }));
        controllerCard.addView(wrap(r1));
        // the strip's colour order (pink showing green = red and green swapped)
        TextView ol = text(13, Ui.DIM, true);
        ol.setText(T.t("Colour order").toUpperCase(java.util.Locale.getDefault()));
        ol.setPadding(dp(2), dp(16), 0, 0);
        controllerCard.addView(ol);
        TextView on = text(13, Ui.DIM, false);
        on.setText(T.t("If the strip shows different colours than the TV (e.g. pink shows green), press Check colours and answer two questions."));
        on.setPadding(dp(2), dp(4), 0, 0);
        controllerCard.addView(on);
        orderRow = row();
        controllerCard.addView(wrap(orderRow));
        drawOrder();
        addCard(body, controllerCard);

        scroll.addView(body);
        setContentView(scroll);
        redraw();
        if (R != null) {                                       // phone: the TV's state, every second
            R.start(() -> {
                if (!loaded && R.known()) {
                    loaded = true;
                    redraw();
                } else refresh();
            });
            main.postDelayed(() -> {
                if (!loaded) UiKit.makeToast(this, T.t("No answer about the LED strip — update ZH Play on the TV"), Toast.LENGTH_LONG).show();
            }, 5000);
        } else {
            LedStrip.onStatus((text, ok) -> refresh());
            main.postDelayed(ticker, 1000);
            if (C.address().isEmpty()) main.postDelayed(this::goController, 400);   // first time: find it first
        }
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
        if (glow != null) glow.stop();
        C.endFx();                                             // effects tried here: back to colours
        if (R != null) {
            R.stop();
            return;
        }
        LedStrip.onStatus(null);
        LedStrip.stopScan(this);
        if (LedSync.OFF.equals(C.mode())) {
            LedStrip.disconnect();                             // only kept for testing while here
            LedCamera.stop();
        }
    }

    private void goController() {
        scroll.post(() -> {
            scroll.smoothScrollTo(0, controllerCard.getTop());
            findBtn.requestFocus();
        });
    }

    /** Everything that depends on the settings. */
    private void redraw() {
        boolean on = !LedSync.OFF.equals(C.mode());
        powerHolder.removeAllViews();
        powerBtn = UiKit.roundButton(this, "power", 46, on, v -> power());
        powerHolder.addView(powerBtn, new FrameLayout.LayoutParams(dp(46), dp(46)));
        drawTiles();
        drawModePanel();
        drawSwitches();
        drawAi();
        drawLab();
        motionVal.setText(T.t(C.motionOn() ? "On" : "Off"));
        drawScenes();
        drawMood();
        areaVal.setText(areaName(C.areaMode()));
        styleVal.setText(C.cinematic() ? T.t("Cinematic") : T.t("Pure (exact colours)"));
        if (stylePanel.getVisibility() == View.VISIBLE) drawStyle();
        camVal.setText(C.cameraActive() ? T.t("On") : C.cameraWanted() ? T.t("Waiting") : T.t("Off"));
        refresh();
    }

    private void refresh() {
        String addr = C.address();
        nameLine.setText(addr.isEmpty() ? T.t("No controller yet") : C.name());
        addrLine.setText(addr.isEmpty() ? T.t("Tap the settings button to find it") : addr + "  ·  " + C.modeLabel());
        deviceLine.setText(addr.isEmpty() ? T.t("No controller chosen yet")
                : C.name() + "  ·  " + addr);
        boolean c = C.connected();
        connLine.setText((c ? "● " : "○ ") + T.t(c ? "Connected" : "Not connected"));
        connLine.setTextColor(c ? 0xFF34D399 : 0xFF94A3B8);
        String st = LedSync.OFF.equals(C.mode()) ? T.t("Off — press ⏻ to switch the lights on") : C.status();
        statusLine.setText(st);
        showSeen();
        showMoodNow();
        if (aiLine != null) aiLine.setText(C.aiStatus());
        showCamera();
        if (C.screenActive() != screenShown) drawScreen();
        else if (screenVal.getText().length() == 0) drawScreen();
    }

    /** The picture the lights used last, with a frame around the part counted as the movie. */
    private void showSeen() {
        if (seenView == null) return;
        android.graphics.Bitmap small = C.seen();
        float[] a = C.seenAreaPct();
        boolean show = small != null && a != null && !LedSync.OFF.equals(C.mode());
        seenView.setVisibility(show ? View.VISIBLE : View.GONE);
        seenLabel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (areaView != null && small != null) areaView.picture(small, a);
        if (!show) return;
        try {
            int W = 256, H = 144;                               // bigger, so the frame line is sharp
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(W, H, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint fp = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(small, null, new android.graphics.Rect(0, 0, W, H), fp);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3);
            p.setColor(0xFF34D399);
            c.drawRect(a[0] * W / 100f + 1.5f, a[1] * H / 100f + 1.5f, a[2] * W / 100f - 1.5f, a[3] * H / 100f - 1.5f, p);
            seenView.setImageBitmap(b);
        } catch (Throwable ignored) {
        }
    }

    // ================================================================== colour order

    private void drawOrder() {
        if (orderRow == null) return;
        orderRow.removeAllViews();
        add(orderRow, pill("palette", T.t("Check colours"), true, v -> checkColours()));
        for (final String o : new String[]{"RGB", "GRB", "BRG", "RBG", "GBR", "BGR"})
            add(orderRow, pill(null, o, o.equals(C.order()), v -> {
                C.set("led_order", o);
                drawOrder();
                if (C.connected()) C.test(255, 40, 150);         // pink: should look pink now
            }));
    }

    /** Lights red, then green (raw), asks what the strip shows, and works out the order. */
    private void checkColours() {
        if (!ensureConnected()) return;
        C.set("led_order", "RGB");                              // raw for the test
        main.postDelayed(() -> C.test(255, 0, 0), 250);
        final String[] names = {T.t("Red"), T.t("Green"), T.t("Blue")};
        final String letters = "RGB";
        main.postDelayed(() -> new UiDialog(this).setTitle(T.t("Which colour is the strip now?"))
                .setItems(names, (d, first) -> {
                    C.test(0, 255, 0);
                    main.postDelayed(() -> new UiDialog(this).setTitle(T.t("And now?"))
                            .setItems(names, (d2, second) -> {
                                if (second == first) {
                                    UiKit.makeToast(this, T.t("The two answers must differ — try again"), Toast.LENGTH_LONG).show();
                                    return;
                                }
                                int third = 3 - first - second;
                                String order = "" + letters.charAt(first) + letters.charAt(second) + letters.charAt(third);
                                C.set("led_order", order);
                                drawOrder();
                                main.postDelayed(() -> C.test(255, 40, 150), 250);
                                UiKit.makeToast(this, T.t("Colour order") + ": " + order + " — " + T.t("the strip should now be pink"), Toast.LENGTH_LONG).show();
                            }).show(), 400);
                }).show(), 600);
    }

    // ================================================================== sync style

    /** Movie effects / mood / moving light switched on: they need the cinematic style. */
    private void cinema() {
        if (!C.cinematic()) {
            C.set("led_style", "cinema");
            UiKit.makeToast(this, T.t("Sync style: Cinematic (colours + effects)"), Toast.LENGTH_SHORT).show();
        }
    }

    private void drawStyle() {
        stylePanel.removeAllViews();
        boolean cin = C.cinematic();
        List<View> st = new ArrayList<>();
        st.add(tile("zap", T.t("Pure (exact colours)"), null, !cin, true, v -> {
            C.set("led_style", "pure");
            redraw();
        }));
        st.add(tile("clapperboard", T.t("Cinematic"), null, cin, true, v -> {
            C.set("led_style", "cinema");
            redraw();
        }));
        stylePanel.addView(grid(st, 16));
        TextView n = text(13, Ui.DIM, false);
        n.setText(cin ? T.t("Cinematic: the movie's colours plus movie effects, mood and moving light (as switched on below). A little more work for the TV.")
                : T.t("Pure: the strip shows exactly the movie's colours, instantly — no mood, no effects, nothing in between. Best colour match and the quickest reaction."));
        n.setPadding(dp(2), dp(6), 0, dp(4));
        stylePanel.addView(n);
    }

    // ================================================================== picture area (black bars)

    private static final String[][] AREAS = {{"auto", "Auto (find the bars)"}, {"16:9", "Full screen 16:9"},
            {"1.85", "1.85 : 1"}, {"2.0", "2 : 1"}, {"2.39", "Cinema 2.39 : 1"}, {"4:3", "4 : 3"}, {"custom", "Draw my own"}};

    private String areaName(String m) {
        for (String[] x : AREAS) if (x[0].equals(m)) return T.t(x[1]);
        return m;
    }

    private void drawArea() {
        areaVal.setText(areaName(C.areaMode()));
        areaPanel.removeAllViews();
        TextView n = text(13, Ui.DIM, false);
        n.setText(T.t("Which part of the screen is the movie. Auto finds black bars by itself; or pick the movie's shape; or draw the frame yourself — drag its edges (on the TV: OK picks an edge, arrows move it)."));
        n.setPadding(dp(2), dp(4), 0, dp(6));
        areaPanel.addView(n);
        LinearLayout r = row();
        for (final String[] x : AREAS) {
            boolean on = x[0].equals(C.areaMode());
            add(r, pill(x[0].equals("custom") ? "crop" : x[0].equals("auto") ? "sparkles" : "maximize", T.t(x[1]), on, v -> {
                C.set("led_area", x[0]);
                drawArea();
            }));
        }
        areaPanel.addView(wrap(r));
        areaView = new AreaView(this, (l, t, rr, b) -> {
            C.set("led_area_custom", Math.round(l) + "," + Math.round(t) + "," + Math.round(rr) + "," + Math.round(b));
            if (!LedSync.CUSTOM_AREA.equals(C.areaMode())) {
                C.set("led_area", LedSync.CUSTOM_AREA);              // drawing = your own frame
                areaVal.setText(areaName(LedSync.CUSTOM_AREA));
            }
        });
        float[] cur = LedSync.CUSTOM_AREA.equals(C.areaMode()) ? LedSync.parseArea(C.areaCustom()) : C.seenAreaPct();
        areaView.frame(cur != null ? cur : LedSync.parseArea(C.areaCustom()));
        android.graphics.Bitmap pic = C.seen();
        if (pic != null) areaView.picture(pic, null);
        int w = Math.min(getResources().getDisplayMetrics().widthPixels - dp(70), dp(480));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, w * 9 / 16);
        lp.setMargins(0, dp(10), 0, dp(4));
        areaPanel.addView(areaView, lp);
    }

    // ================================================================== ⏻ power

    private void power() {
        if (LedSync.OFF.equals(C.mode())) {
            if (C.remote()) {
                C.power(true);
                redraw();
            } else setMode(C.lastMode());
        } else {
            C.power(false);                                    // dark first, then stop
            if (C.remote()) redraw();
            else main.postDelayed(this::redraw, 450);
        }
    }

    // ================================================================== mode tiles

    private void drawTiles() {
        tiles.removeAllViews();
        String[][] m = {{LedSync.MOVIE, "film", T.t("Video")}, {LedSync.SOUND, "audio-lines", T.t("Music")},
                {LedSync.BOTH, "clapperboard", T.t("Video + Music")}, {LedSync.SCENE, "party-popper", T.t("Scenes")},
                {LedSync.COLOR, "palette", T.t("Colour")}};
        for (final String[] x : m) {
            boolean on = x[0].equals(C.mode());
            String sub = on && LedSync.SCENE.equals(x[0]) ? LedSceneModes.name(C.sceneId()) : on ? T.t("Active") : null;
            LinearLayout t = tile(x[1], x[2], sub, on, true, v -> setMode(x[0]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(100), dp(104));
            lp.setMargins(0, dp(4), dp(10), dp(8));
            tiles.addView(t, lp);
        }
    }

    // ================================================================== 🧠 AI scene engine switch

    private void drawAi() {
        if (aiBox == null) return;
        View f = aiBox.findFocus();
        Object focusTag = f != null ? f.getTag() : null;
        aiBox.removeAllViews();
        final boolean on = C.aiOn();
        final int mode = C.aiMode();
        List<View> l = new ArrayList<>();
        LinearLayout pw = tile("power", T.t("AI engine"), null, on, false, v -> {
            boolean turnOn = !C.aiOn();
            C.set("led_ai", turnOn);
            if (turnOn) aiModeChosen(C.aiMode());
            redraw();
        });
        pw.setTag("ai_power");
        l.add(pw);
        Object[][] modes = {{LedSync.AI_MIX, "sparkles", "AI mode", "AI + effects"},
                {LedSync.AI_CAM, "camera", "AI with Cam", "Camera helps"},
                {LedSync.AI_ONLY, "scan-line", "AI only", "Nothing else"}};
        for (final Object[] m : modes) {
            final int id = (Integer) m[0];
            boolean sel = on && mode == id;
            LinearLayout t = tile((String) m[1], T.t((String) m[2]), sel ? T.t("Active") : T.t((String) m[3]), sel, true, v -> {
                C.set("led_ai_mode", id);
                if (!C.aiOn()) C.set("led_ai", true);
                aiModeChosen(id);
                redraw();
            });
            t.setTag("ai_mode" + id);
            l.add(t);
        }
        final boolean ph = C.aiPhones();
        LinearLayout pt = tile("smartphone", T.t("Phones help"), null, ph, false, v -> {   // 📱 phones do the AI work
            C.set("led_ai_phones", !ph);
            if (!ph) UiKit.makeToast(this, T.t("On each phone: ZH Play remote → \"Use this phone for the TV's AI\""), Toast.LENGTH_LONG).show();
            drawAi();
        });
        pt.setTag("ai_phones");
        l.add(pt);
        aiBox.addView(grid(l, 0));
        if (focusTag != null) {
            View again = aiBox.findViewWithTag(focusTag);
            if (again != null) again.requestFocus();
        }
        aiLine.setText(C.aiStatus());
        aiLine.setTextColor(on ? Ui.TEXT : Ui.DIM);
    }

    /** What each AI choice needs switched on. */
    private void aiModeChosen(int id) {
        if (id == LedSync.AI_ONLY) {
            UiKit.makeToast(this, T.t("AI only: movie effects, mood and moving light are off — the AI alone picks the scene lights. Screen follow and the camera still work."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (!C.scenesOn()) {                                         // AI mode plays through Movie effects
            cinema();
            C.set("led_scenes", true);
        }
        if (id == LedSync.AI_CAM && !C.cameraWanted()) {             // AI with Cam: the camera must be on
            if (C.remote()) C.camera(true);
            else {
                camPanel.setVisibility(View.VISIBLE);
                drawCamera();
                UiKit.makeToast(this, T.t("AI with Cam: switch the camera on below (Use the camera)"), Toast.LENGTH_LONG).show();
                camPanel.post(() -> scroll.smoothScrollTo(0, Math.max(0, ((View) camPanel.getParent()).getTop() + camPanel.getTop())));
            }
        }
    }

    /** AI only switches the other effects off: say so instead of changing them. */
    private boolean blockedByAi() {
        if (!C.aiOnly()) return false;
        UiKit.makeToast(this, T.t("AI only is on — choose \"AI mode\" at the top to use this"), Toast.LENGTH_LONG).show();
        return true;
    }

    // ================================================================== switches (tiles)

    private void drawSwitches() {
        if (switches == null) return;
        View had = switches.findFocus();
        Object focusTag = had != null ? had.getTag() : null;
        switches.removeAllViews();
        List<View> l = new ArrayList<>();
        boolean scr = C.screenActive();
        LinearLayout a = tile("screen-share", T.t("Screen follow"), scr ? T.t("On") : C.screenWanted() ? T.t("Allow again") : T.t("Off"),
                scr, false, v -> toggleScreen());
        a.setTag("sw_screen");
        l.add(a);
        final boolean yo = C.yieldOn();
        LinearLayout ay = tile("shield", T.t("Protected videos"), !yo ? T.t("Off")
                        : C.screenPaused() ? T.t("Paused for the video") : T.t("Screen follow steps aside"), yo, false, v -> {
            C.set("led_yield", !C.yieldOn());
            UiKit.makeToast(this, C.yieldOn() ? T.t("Screen follow will pause while YouTube / Netflix play, so their video isn't blacked out")
                    : T.t("Screen follow stays on all the time (YouTube may show black)"), Toast.LENGTH_LONG).show();
            redraw();
        });
        ay.setTag("sw_yield");
        l.add(ay);
        final boolean ao = C.aiOnly();
        LinearLayout b = tile("move", T.t("Moving light"), ao ? T.t("Off · AI only") : null, C.motionOn(), false, v -> {
            if (!blockedByAi()) toggleMotion();
        });
        b.setTag("sw_motion");
        l.add(b);
        LinearLayout c = tile("sparkles", T.t("Movie effects"), ao ? T.t("Off · AI only") : null, C.scenesOn(), false, v -> {
            if (blockedByAi()) return;
            boolean turnOn = !C.scenesOn();
            if (turnOn) cinema();
            C.set("led_scenes", turnOn);
            redraw();
        });
        c.setTag("sw_fx");
        l.add(c);
        int mp = C.moodPick();
        LinearLayout d = tile("smile", T.t("Movie mood"), ao ? T.t("Off · AI only") : mp == LedSync.MOOD_OFF ? T.t("Off")
                : mp == LedMood.AUTO ? T.t("Auto") : LedMood.name(mp), mp != LedSync.MOOD_OFF && !ao, false, v -> {
            if (blockedByAi()) return;
            if (C.moodPick() == LedSync.MOOD_OFF) {
                cinema();
                C.moodPick(LedMood.AUTO);
            } else C.moodPick(LedSync.MOOD_OFF);
            redraw();
        });
        d.setTag("sw_mood");
        l.add(d);
        LinearLayout e = tile("clapperboard", T.t("Cinematic"), ao ? T.t("Off · AI only") : C.cinematic() ? T.t("On") : T.t("Pure colours"),
                C.cinematic() && !ao, false, v -> {
            if (blockedByAi()) return;
            C.set("led_style", C.cinematic() ? "pure" : "cinema");
            redraw();
        });
        e.setTag("sw_style");
        l.add(e);
        final boolean camOn = C.cameraWanted();
        String camErr = C.cameraError();
        LinearLayout f = tile("camera", T.t("Camera"), C.cameraActive() ? T.t("On")
                : camOn ? (camErr.isEmpty() ? T.t("Waiting") : camErr) : T.t("Off"), camOn, false, v -> {
            if (C.remote() || camOn) {
                C.camera(!camOn);
                redraw();
            } else {                                               // first time on this TV: find & allow it
                camPanel.setVisibility(View.VISIBLE);
                drawCamera();
                camPanel.post(() -> scroll.smoothScrollTo(0, Math.max(0, ((View) camPanel.getParent()).getTop() + camPanel.getTop())));
            }
        });
        f.setTag("sw_cam");
        l.add(f);
        switches.addView(grid(l, 0));
        if (focusTag != null) {
            View again = switches.findViewWithTag(focusTag);
            if (again != null) again.requestFocus();
        }
    }

    // ================================================================== 🎆 scene modes (64)

    private void drawScenesModes() {
        final int cur = C.sceneId();
        TextView now = text(15, Ui.TEXT, true);
        now.setText(T.t("Playing") + ": " + LedSceneModes.name(cur) + "  ·  " + T.t(LedSceneModes.CATEGORIES[LedSceneModes.get(cur).cat]));
        modePanel.addView(now);
        LinearLayout cats = row();
        for (int i = -1; i < LedSceneModes.CATEGORIES.length; i++) {
            final int k = i;
            boolean on = sceneCat == k;
            TextView p = pill(k < 0 ? "layout-grid" : LedSceneModes.CATEGORY_ICONS[k],
                    k < 0 ? T.t("All") + " " + LedSceneModes.count() : T.t(LedSceneModes.CATEGORIES[k]), on, v -> {
                        sceneCat = k;
                        drawModePanel();
                        View again = modePanel.findViewWithTag("cat" + k);
                        if (again != null) again.requestFocus();
                    });
            p.setTag("cat" + k);
            add(cats, p);
        }
        modePanel.addView(wrap(cats));
        List<View> l = new ArrayList<>();
        for (int i = 0; i < LedSceneModes.count(); i++) {
            final LedSceneModes.Scene sc = LedSceneModes.ALL[i];
            if (sceneCat >= 0 && sc.cat != sceneCat) continue;
            final int id = i;
            LinearLayout t = tile(sc.icon, T.t(sc.name), null, id == cur, true, v -> {
                C.set("led_scene_id", id);
                if (!LedSync.SCENE.equals(C.mode())) setMode(LedSync.SCENE);
                drawTiles();
                drawModePanel();
                View again = modePanel.findViewWithTag("scene" + id);
                if (again != null) again.requestFocus();
            });
            t.setTag("scene" + id);
            LinearLayout dots = new LinearLayout(this);              // the scene's colours
            dots.setGravity(Gravity.CENTER);
            dots.setPadding(0, dp(4), 0, 0);
            int[] cols = sc.anim == LedSceneModes.RAINBOW ? new int[]{0xFF0000, 0xFFFF00, 0x00FF00, 0x00FFFF, 0x0000FF, 0xFF00FF} : sc.colors;
            for (int c : cols) {
                View d = new View(this);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(0xFF000000 | c);
                d.setBackground(g);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(7), dp(7));
                dl.setMargins(dp(1), 0, dp(1), 0);
                dots.addView(d, dl);
            }
            t.addView(dots);
            l.add(t);
        }
        modePanel.addView(grid(l, 0));
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(12), 0, 0);
        TextView st = text(14, Ui.TEXT, false);
        st.setText(T.t("Speed"));
        st.setPadding(dp(2), 0, dp(10), 0);
        st.setMinWidth(dp(70));
        r.addView(st);
        Glide sp = new Glide(this, 25, 300, C.sceneSpeed(), (val, done) -> {
            if (done || !C.remote()) C.set("led_scene_speed", val);
        });
        r.addView(sp, new LinearLayout.LayoutParams(0, dp(48), 1));
        modePanel.addView(r);
        TextView w = text(12, 0xFFF59E0B, false);
        w.setText(T.t("Some scenes flash (Goal!, Club, New Year, Alert, storms). Pick a calm one if anyone watching is sensitive to flashing light."));
        w.setPadding(dp(2), dp(8), 0, 0);
        modePanel.addView(w);
    }

    private void drawModePanel() {
        modePanel.removeAllViews();
        String m = C.mode();
        boolean video = LedSync.MOVIE.equals(m) || LedSync.BOTH.equals(m);
        boolean music = LedSync.SOUND.equals(m) || LedSync.BOTH.equals(m);
        modeInfo.setText(LedSync.OFF.equals(m) ? T.t("Choose how the lights follow the TV")
                : LedSync.MOVIE.equals(m) ? T.t("Change colour with the picture")
                : LedSync.SOUND.equals(m) ? T.t("Change brightness with the sound rhythm")
                : LedSync.BOTH.equals(m) ? T.t("Colour from the picture, pulsing with the sound")
                : LedSync.SCENE.equals(m) ? T.t("64 ready-made light scenes — pick one")
                : T.t("One steady colour"));
        if (LedSync.OFF.equals(m)) {
            modePanel.setVisibility(View.GONE);
            return;
        }
        modePanel.setVisibility(View.VISIBLE);
        if (LedSync.SCENE.equals(m)) {
            drawScenesModes();
            return;
        }
        if (video) {
            TextView v = text(14, Ui.TEXT, false);
            v.setText(C.screenActive() ? T.t("Following the whole screen — every app")
                    : T.t("Following videos in ZH Play. Turn on Screen follow for every other app."));
            modePanel.addView(v);
            if (!C.screenActive()) {
                TextView h = text(12, Ui.DIM, false);
                h.setText(T.t("Screen follow is in Switches above."));
                h.setPadding(0, dp(4), 0, 0);
                modePanel.addView(h);
            }
        }
        if (music || LedSync.COLOR.equals(m)) {
            TextView v = text(14, Ui.TEXT, false);
            v.setText(LedSync.COLOR.equals(m) ? T.t("Colour") : T.t("Colour while music plays"));
            v.setPadding(0, video ? dp(14) : 0, 0, 0);
            modePanel.addView(v);
            LinearLayout sw = row();
            int cur = C.soundColor();
            int[] cols = {0xFFFF0000, 0xFFFF6A00, 0xFFFFC400, 0xFF22FF44, 0xFF00E5FF, 0xFF1E40FF, 0xFF8B5CF6, 0xFFFF2DAA, 0xFFFFFFFF};
            for (final int col : cols) {
                View dot = new View(this);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(col);
                g.setStroke(dp((col | 0xFF000000) == (cur | 0xFF000000) ? 3 : 1), (col | 0xFF000000) == (cur | 0xFF000000) ? Ui.TEXT : 0x33FFFFFF);
                android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
                GradientDrawable f = new GradientDrawable();
                f.setShape(GradientDrawable.OVAL);
                f.setColor(col);
                f.setStroke(dp(3), Ui.ACCENT);
                sl.addState(new int[]{android.R.attr.state_focused}, f);
                sl.addState(new int[]{}, g);
                dot.setBackground(sl);
                dot.setFocusable(true);
                dot.setClickable(true);
                dot.setOnClickListener(x -> setColor(col));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(36), dp(36));
                lp.setMargins(0, 0, dp(10), 0);
                sw.addView(dot, lp);
            }
            add(sw, pill("palette", T.t("Custom"), false, x -> ColorPick.pick(this, C.soundColor(), this::setColor)));
            modePanel.addView(wrap(sw));
        }
        if (music) {
            TextView n = text(13, Ui.DIM, false);
            n.setText(T.t("Hears the TV's sound (on TVs that share it, or with Screen follow on)."));
            n.setPadding(0, dp(10), 0, 0);
            modePanel.addView(n);
        }
    }

    private void setColor(int c) {
        C.set("led_color", c);
        drawModePanel();
    }

    private void setMode(String m) {
        if (!LedSync.OFF.equals(m) && C.address().isEmpty()) {
            UiKit.makeToast(this, T.t("First find your LED controller"), Toast.LENGTH_LONG).show();
            goController();
            return;
        }
        if (C.remote()) {                                      // the TV already has its permissions
            C.mode(m);
            redraw();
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
        C.mode(m);
        redraw();
    }

    // ================================================================== 📺 screen follow

    private void drawScreen() {
        boolean on = screenShown = C.screenActive();
        screenVal.setText(on ? "✓ " + T.t("On") : C.screenWanted() ? T.t("Allow again") : T.t("Off"));
        screenVal.setTextColor(on ? 0xFF34D399 : C.screenWanted() ? 0xFFF59E0B : Ui.DIM);
        if (modePanel != null) drawModePanel();
        if (switches != null) drawSwitches();
    }

    private void toggleScreen() {
        if (C.screenActive()) {
            C.set("led_screen", false);
            if (!C.remote()) LedCapture.stop();
            drawScreen();
            UiKit.makeToast(this, T.t("Screen follow is off"), Toast.LENGTH_SHORT).show();
        } else askScreen();
    }

    private void askScreen() {
        if (C.remote()) {
            onTv(T.t("Screen follow needs Android's permission on the TV itself"));
            return;
        }
        if (Build.VERSION.SDK_INT < 21) {
            UiKit.makeToast(this, T.t("This Android is too old for screen follow"), Toast.LENGTH_LONG).show();
            return;
        }
        if (C.address().isEmpty()) {
            UiKit.makeToast(this, T.t("First find your LED controller"), Toast.LENGTH_LONG).show();
            goController();
            return;
        }
        if (!btAllowed()) {
            askBt();
            return;
        }
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_CAP_MIC);   // for the stereo sound
            return;
        }
        launchCapture();
    }

    private void launchCapture() {
        try {
            android.media.projection.MediaProjectionManager mpm =
                    (android.media.projection.MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAP);
        } catch (Throwable t) {
            UiKit.makeToast(this, T.t("This TV doesn't allow screen capture"), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int code, int res, Intent data) {
        super.onActivityResult(code, res, data);
        if (code != REQ_CAP) return;
        if (res != RESULT_OK || data == null) {
            UiKit.makeToast(this, T.t("Screen follow needs that permission"), Toast.LENGTH_LONG).show();
            return;
        }
        C.set("led_screen", true);
        if (LedSync.OFF.equals(C.mode())) C.set("led_mode", LedSync.MOVIE);   // following the screen = video colours
        LedService.startCapture(this, res, data);
        UiKit.makeToast(this, T.t("The lights now follow the whole screen"), Toast.LENGTH_LONG).show();
        main.postDelayed(this::redraw, 800);
    }

    // ================================================================== 🧪 effects lab / ↔ moving light

    private void toggleLab() {
        boolean show = labPanel.getVisibility() != View.VISIBLE;
        labPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) labPanel.post(() -> {
            View first = labPanel.findFocus();
            if (first == null && labPanel.getChildCount() > 1) labPanel.getChildAt(1).requestFocus();
        });
    }

    private void buildLab(LinearLayout p) {
        TextView mn = text(13, Ui.DIM, false);
        mn.setText(T.t("Your controller has built-in running effects. Step through them, watch the wall, and mark one that runs to the RIGHT and one that runs to the LEFT. Then, when a sword, a car or a sound moves across the screen, the light runs the same way."));
        mn.setPadding(dp(2), dp(4), 0, dp(4));
        p.addView(mn);
        LinearLayout ex = row();
        ex.setGravity(Gravity.CENTER_VERTICAL);
        add(ex, pill("chevrons-left", "10", false, v -> tryFx(fxTry() - 10)));
        add(ex, pill("chevron-left", "", false, v -> tryFx(fxTry() - 1)));
        fxNumber = text(19, Ui.TEXT, true);
        fxNumber.setPadding(dp(6), 0, dp(6), 0);
        add(ex, fxNumber);
        add(ex, pill("chevron-right", "", false, v -> tryFx(fxTry() + 1)));
        add(ex, pill("chevrons-right", "10", false, v -> tryFx(fxTry() + 10)));
        add(ex, pill("repeat", T.t("Play again"), false, v -> tryFx(fxTry())));
        p.addView(wrap(ex));
        LinearLayout mk = row();
        add(mk, pill("arrow-right", T.t("This one runs RIGHT"), false, v -> mark("led_fx_right")));
        add(mk, pill("arrow-left", T.t("This one runs LEFT"), false, v -> mark("led_fx_left")));
        p.addView(wrap(mk));
        fxSaved = text(14, Ui.TEXT, false);
        fxSaved.setPadding(dp(2), dp(10), 0, 0);
        p.addView(fxSaved);
        LinearLayout ts = row();
        add(ts, pill("flask-conical", T.t("Test") + " →", false, v -> testFx(C.fxRight())));
        add(ts, pill("flask-conical", T.t("Test") + " ←", false, v -> testFx(C.fxLeft())));
        p.addView(wrap(ts));
        TextView ll = text(13, Ui.DIM, true);
        ll.setText(T.t("How long the light runs"));
        ll.setPadding(dp(2), dp(12), 0, 0);
        p.addView(ll);
        lenRow = row();
        p.addView(wrap(lenRow));
    }

    private void drawLab() {
        fxNumber.setText(T.t("Effect") + " " + fxTry());
        int r = C.fxRight(), l = C.fxLeft();
        fxSaved.setText("→ " + T.t("Right") + ": " + (r > 0 ? T.t("effect") + " " + r : "—")
                + "     ← " + T.t("Left") + ": " + (l > 0 ? T.t("effect") + " " + l : "—"));
        labVal.setText(r > 0 || l > 0 ? "→ " + (r > 0 ? r : "—") + "  ← " + (l > 0 ? l : "—") : T.t("Set up"));
        lenRow.removeAllViews();
        int[][] lens = {{900, 0}, {1500, 1}, {2500, 2}};
        String[] names = {T.t("Short"), T.t("Medium"), T.t("Long")};
        for (final int[] x : lens)
            add(lenRow, pill("timer", names[x[1]], C.fxMs() == x[0], v -> {
                C.set("led_fx_ms", x[0]);
                drawLab();
            }));
    }

    // ================================================================== 🎬 movie effects

    private static final String[][] SCENES = {
            {"look", "party-popper", "Scene lights", "Detected scenes play the matching one of the 64 scenes: rain → rain glow (thunder → Rainstorm), sunset → Sunset, sea → Ocean, snow → Snowfall, forest → Forest, fire → Fireplace, fight → Fight, party → Neon night", "1"},
            {"lightning", "zap", "Lightning & explosions", "Sudden bright flash or a boom → white / fire-orange flash", "1"},
            {"fire", "flame", "Fire", "Flickering orange / red in the picture → fire flicker", "1"},
            {"police", "siren", "Police lights", "Red and blue lights taking turns → red ↔ blue blink", "1"},
            {"heart", "heart-pulse", "Heartbeat", "Dark, still, quiet scene → slow lub-dub pulse", "1"},
            {"breath", "wind", "Breathing", "Colour mode / no video → the colour slowly fades in and out", "0"},
            {"strobe", "activity", "Strobe on loud beats", "Music modes: a short white flash on each loud beat", "0"},
            {"horror", "ghost", "Horror sting", "A sudden loud sound in a dark scene → sharp red flash", "1"},
            {"gunfire", "crosshair", "Gunfire", "Several sharp sounds close together → quick white-yellow pops", "0"},
            {"underwater", "waves", "Underwater", "Mostly blue-green, calm picture → slow blue-cyan waves", "1"},
            {"sunset", "sunset", "Sunrise / sunset", "Warm golden scene → slow warm amber glow", "1"},
            {"night", "moon", "Night / moonlight", "Dark blue scene → dim cool moonlight", "1"},
            {"snow", "snowflake", "Snow / ice", "Mostly white-blue scene → cool white shimmer", "1"},
            {"space", "orbit", "Space", "Black sky with small bright stars → deep purple with twinkles", "1"},
            {"rain", "cloud-rain", "Rain / storm", "Grey-blue scene with movement everywhere → rain glow; with thunder or loud storm sound → Rainstorm", "1"},
            {"neon", "disc-3", "Neon / party", "Many bright colours → follows them fast, pulsing", "1"},
            {"credits", "film", "End credits", "Black screen with text at the end of a video → dim warm white", "1"},
            {"forest", "trees", "Forest / green", "Mostly green picture (jungle, fields, trees) → Forest greens", "1"},
            {"fight", "swords", "Fight", "Hits and clashes in the sound with lots of movement → Fight (red-white flicker). The AI engine also spots fights without sound", "1"},
            {"stadium", "trophy", "Sports / stadium", "AI engine: a match, a stadium, a race → Stadium (green-white waves)", "1"},
            {"fireworks", "party-popper", "Fireworks", "AI engine: fireworks → Diwali sparkle", "1"}};

    private void drawScenes() {
        int count = 0;
        for (String[] x : SCENES) if (C.sceneOn(x[0], "1".equals(x[4]))) count++;
        scenesVal.setText(C.scenesOn() ? T.t("On") + " · " + count : T.t("Off"));
        scenesPanel.removeAllViews();
        if (C.aiOnly()) {
            TextView ao = text(13, 0xFFF59E0B, false);
            ao.setText(T.t("Off — AI only is on (top of the screen). Choose \"AI mode\" there to use movie effects together with the AI."));
            scenesPanel.addView(ao);
            return;
        }
        TextView n = text(13, Ui.DIM, false);
        n.setText(T.t("ZH Play watches the picture and hears the sound, and plays a light effect that fits the scene. Fire, police lights, lightning and heartbeat need a video (ZH Play's player, or Screen follow). Explosion sounds and strobe need the TV's sound."));
        n.setPadding(dp(2), dp(4), 0, dp(4));
        scenesPanel.addView(n);
        List<View> master = new ArrayList<>();
        master.add(tile("clapperboard", T.t("Movie effects"), null, C.scenesOn(), false, v -> {
            boolean turnOn = !C.scenesOn();
            if (turnOn) cinema();
            C.set("led_scenes", turnOn);
            drawScenes();
            drawSwitches();
        }));
        scenesPanel.addView(grid(master, 16));
        if (!C.scenesOn()) return;
        TextView hint = text(12, Ui.DIM, false);
        hint.setText(T.t("Tap a tile to switch that effect on (green) or off (red). Hold it to see what it does."));
        hint.setPadding(dp(2), dp(10), 0, 0);
        scenesPanel.addView(hint);
        List<View> fx = new ArrayList<>();
        for (final String[] x : SCENES) {
            final boolean on = C.sceneOn(x[0], "1".equals(x[4]));
            LinearLayout t = tile(x[1], T.t(x[2]), null, on, false, v -> {
                C.set("led_sc_" + x[0], !on);
                drawScenes();
                View again = scenesPanel.findViewWithTag("fx_" + x[0]);
                if (again != null) again.requestFocus();
            });
            t.setTag("fx_" + x[0]);
            t.setOnLongClickListener(v -> {
                UiKit.makeToast(this, T.t(x[2]) + ": " + T.t(x[3]), Toast.LENGTH_LONG).show();
                return true;
            });
            fx.add(t);
        }
        scenesPanel.addView(grid(fx, 16));
        TextView w = text(12, 0xFFF59E0B, false);
        w.setText(T.t("Flashing lights: switch off Lightning and Strobe if anyone watching is sensitive to flashing light."));
        w.setPadding(dp(2), dp(10), 0, 0);
        scenesPanel.addView(w);
    }

    // ================================================================== movie mood

    private static final Object[][] MOODS = {
            {LedSync.MOOD_OFF, "power-off", "Off", "No mood colour — only the picture's own colours"},
            {LedMood.AUTO, "sparkles", "Auto", "ZH Play feels the mood by itself (changes with the scenes)"},
            {LedMood.ACTION, "zap", "Action", "Brighter, punchier colours"},
            {LedMood.MYSTERY, "eye-off", "Thriller / mystery", "Purple-teal, slowly drifting"},
            {LedMood.HORROR, "ghost", "Horror", "Dim, deep red, small shudders"},
            {LedMood.ROMANTIC, "heart", "Romantic", "Soft pink-warm glow, gently breathing"},
            {LedMood.HAPPY, "smile", "Comedy / happy", "Sunny and lively"},
            {LedMood.SAD, "cloud-rain", "Sad / drama", "Dim, cool blue"},
            {LedMood.SCIFI, "orbit", "Sci-fi", "Electric cyan-blue with a soft shimmer"},
            {LedMood.ANIMATION, "wand-sparkles", "Animation / fantasy", "Rich, colourful glow that slowly drifts through colours"},
            {LedMood.CALM, "sun-dim", "Calm", "Warm and steady"}};

    private void drawMood() {
        int pick = C.moodPick();
        moodVal.setText(pick == LedSync.MOOD_OFF ? T.t("Off") : pick == LedMood.AUTO
                ? T.t("Auto") + (C.moodLabel().isEmpty() ? "" : " · " + C.moodLabel()) : LedMood.name(pick));
        moodPanel.removeAllViews();
        moodNow = null;
        final int pick2 = C.moodPick2();
        if (C.aiOnly()) {
            TextView ao = text(13, 0xFFF59E0B, false);
            ao.setText(T.t("Mood colour is off in AI only — but what you choose here still tells the AI the movie's genre."));
            moodPanel.addView(ao);
        }
        TextView n = text(13, Ui.DIM, false);
        n.setText(T.t("Choose the movie's mood / genre before you watch — one or two (e.g. Sci-fi + Thriller). The lights keep that mood for the whole movie, and the AI gets ready for the scenes such a movie has: sword fights, car chases, machines, magic… Auto lets ZH Play feel it, and find the genre from the movie's name."));
        n.setPadding(dp(2), dp(4), 0, dp(6));
        moodPanel.addView(n);
        List<View> mt = new ArrayList<>();
        StringBuilder chosen = new StringBuilder();
        for (final Object[] x : MOODS) {
            final int id = (Integer) x[0];
            boolean first = id == pick, second = id >= 0 && pick >= 0 && id == pick2;
            boolean on = first || second;
            if (on) chosen.append(chosen.length() > 0 ? "\n" : "").append(T.t((String) x[2])).append(": ").append(T.t((String) x[3]));
            LinearLayout b = tile((String) x[1], T.t((String) x[2]), second ? T.t("2nd") : first && pick2 >= 0 && pick >= 0 ? T.t("1st") : null,
                    on, id != LedSync.MOOD_OFF, v -> {
                        int p1 = C.moodPick(), p2 = C.moodPick2();
                        if (id < 0) {                                  // Off / Auto: alone
                            C.moodPick(id);
                            C.set("led_mood_pick2", LedMood.NONE2);
                        } else {
                            cinema();
                            if (p1 < 0) {
                                C.moodPick(id);
                                C.set("led_mood_pick2", LedMood.NONE2);
                            } else if (id == p1) {                     // tap the 1st again: the 2nd moves up (or Auto)
                                C.moodPick(p2 >= 0 ? p2 : LedMood.AUTO);
                                C.set("led_mood_pick2", LedMood.NONE2);
                            } else if (id == p2) {
                                C.set("led_mood_pick2", LedMood.NONE2);
                            } else {
                                C.set("led_mood_pick2", id);           // a second genre (Sci-fi + Thriller)
                            }
                        }
                        drawMood();
                        drawSwitches();
                        View again = moodPanel.findViewWithTag("mood" + id);
                        if (again != null) again.requestFocus();
                    });
            b.setTag("mood" + id);
            mt.add(b);
        }
        moodPanel.addView(grid(mt, 16));
        TextView dsc = text(13, Ui.TEXT, false);
        dsc.setText(chosen.toString());
        dsc.setPadding(dp(2), dp(10), 0, 0);
        moodPanel.addView(dsc);
        // the genre for the AI: found from the movie's name when you leave it on Auto
        List<View> gt = new ArrayList<>();
        final boolean net = C.genreNet();
        gt.add(tile("search", T.t("Find genre online"), null, net, false, v -> {
            C.set("led_genre_net", !net);
            drawMood();
        }));
        moodPanel.addView(grid(gt, 16));
        TextView gl = text(13, Ui.TEXT, false);
        gl.setText(T.t("AI expects") + ": " + C.genreLabel());
        gl.setPadding(dp(2), dp(8), 0, 0);
        moodPanel.addView(gl);
        TextView gh = text(12, Ui.DIM, false);
        gh.setText(T.t("With Auto, ZH Play looks the movie's name up once (TMDB if you set a TMDB key, otherwise Wikipedia) when it starts in ZH Play's player, and remembers it."));
        gh.setPadding(dp(2), dp(4), 0, 0);
        moodPanel.addView(gh);
        if (pick == LedSync.MOOD_OFF || C.aiOnly()) return;
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(10), 0, 0);
        TextView t = text(14, Ui.TEXT, false);
        t.setText(T.t("Mood strength"));
        t.setPadding(dp(2), 0, dp(10), 0);
        r.addView(t);
        Glide s = new Glide(this, 0, 100, C.moodStrength(), (val, done) -> {
                    if (done || !C.remote()) C.set("led_mood_str", val);       // phone: sent when you let go
                });
        r.addView(s, new LinearLayout.LayoutParams(0, dp(48), 1));
        moodPanel.addView(r);
        moodNow = text(14, Ui.TEXT, true);
        moodNow.setPadding(dp(2), dp(8), 0, 0);
        moodPanel.addView(moodNow);
        showMoodNow();
    }

    private void showMoodNow() {
        if (moodNow == null || moodVal == null) return;
        int pick = C.moodPick();
        if (pick == LedSync.MOOD_OFF) return;
        String m = C.moodLabel();
        moodNow.setText(pick == LedMood.AUTO
                ? T.t("Mood right now") + ": " + (m.isEmpty() ? T.t("watching… (needs about 20 seconds of video)") : m)
                : T.t("Lights set for") + ": " + LedMood.name(pick) + " · " + T.t("for the whole movie"));
        moodVal.setText(pick == LedMood.AUTO ? T.t("Auto") + (m.isEmpty() ? "" : " · " + m) : LedMood.name(pick));
    }

    // ================================================================== camera (optional)

    private void drawCamera() {
        camPanel.removeAllViews();
        camStatus = null;
        camPreview = null;
        camDraw = null;
        if (C.remote()) {                                      // the camera is plugged into the TV
            TextView n = text(13, Ui.DIM, false);
            n.setText(T.t("The camera is plugged into the TV. Switch it on or off here; finding it, allowing it and aiming it are done on the TV."));
            n.setPadding(dp(2), dp(4), 0, dp(6));
            camPanel.addView(n);
            LinearLayout r = row();
            final boolean on = C.cameraWanted();
            List<View> ct = new ArrayList<>();
            ct.add(tile("camera", T.t("Use the camera"), null, on, false, v -> {
                C.camera(!on);
                drawCamera();
                drawSwitches();
            }));
            camPanel.addView(grid(ct, 16));
            addCamDraw();
            add(r, pill("tv", T.t("Camera setup on the TV"), false, v -> ((LedCtl.Remote) C).openOnTv()));
            camPanel.addView(wrap(r));
            camStatus = text(13, Ui.DIM, false);
            camStatus.setPadding(dp(2), dp(8), 0, 0);
            camPanel.addView(camStatus);
            showCamera();
            return;
        }
        TextView n = text(13, Ui.DIM, false);
        n.setText(T.t("Not needed for videos in ZH Play — ZH Play sees those itself. A camera pointed at the TV lets the lights follow what ZH Play can't see: Netflix, Prime, Hotstar, a set-top box or HDMI input. Point it so the TV fills most of its view."));
        n.setPadding(dp(2), dp(4), 0, dp(6));
        camPanel.addView(n);
        List<LedCamera.Found> all = LedCamera.scan(this);
        boolean android = false;
        for (LedCamera.Found f : all) if (f.id != null) android = true;
        TextView found = text(14, Ui.TEXT, false);
        StringBuilder sb = new StringBuilder();
        if (all.isEmpty()) sb.append(T.t("No camera found. Plug a USB webcam into the TV, then press Check again."));
        for (LedCamera.Found f : all) {
            sb.append("•  ").append(f.name).append("  —  ");
            if (f.id != null) sb.append(T.t("ready to use"));
            else sb.append(f.usbAllowed ? T.t("USB access allowed · needs the USB camera driver (coming)") : T.t("needs USB access"));
            sb.append('\n');
        }
        found.setText(sb.toString().trim());
        found.setPadding(dp(4), dp(2), 0, dp(4));
        camPanel.addView(found);
        LinearLayout r = row();
        add(r, pill("refresh-cw", T.t("Check again"), false, v -> drawCamera()));
        if (!LedCamera.cameraAllowed(this))
            add(r, pill("lock", T.t("Allow camera"), true, v -> {
                if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
            }));
        for (final LedCamera.Found f : all)
            if (f.usb != null && !f.usbAllowed)
                add(r, pill("usb", T.t("Allow USB access"), true, v -> LedCamera.askUsb(this, f.usb, () -> main.post(this::drawCamera))));
        camPanel.addView(wrap(r));
        if (android) {
            LinearLayout cr = row();
            String cur = LedCamera.chosenId(this);
            for (final LedCamera.Found f : all)
                if (f.id != null)
                    add(cr, pill("camera", f.name, f.id.equals(cur), v -> {
                        Store.putStr("led_camera_id", f.id);
                        LedCamera.stop();
                        if (C.cameraWanted()) LedCamera.start(getApplicationContext());
                        drawCamera();
                    }));
            camPanel.addView(wrap(cr));
            boolean on = C.cameraWanted();
            List<View> ut = new ArrayList<>();
            ut.add(tile("camera", T.t("Use the camera"), null, on, false, v -> {
                if (!LedCamera.cameraAllowed(this)) {
                    if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
                    return;
                }
                boolean now = !C.cameraWanted();
                C.set("led_camera", now);
                if (now) LedCamera.start(getApplicationContext());
                else LedCamera.stop();
                LedSync.settingsChanged(this);
                drawCamera();
                drawSwitches();
            }));
            camPanel.addView(grid(ut, 16));
            addCamDraw();
            // aiming preview + how much of the middle is the TV
            camPreview = new ImageView(this);
            camPreview.setScaleType(ImageView.ScaleType.FIT_XY);
            camPreview.setBackground(Ui.card(this, 0xFF000000, Ui.STROKE, 10));
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(dp(192), dp(108));
            pl.setMargins(0, dp(10), 0, 0);
            camPanel.addView(camPreview, pl);
            LinearLayout ar = new LinearLayout(this);
            ar.setGravity(Gravity.CENTER_VERTICAL);
            ar.setPadding(0, dp(6), 0, 0);
            TextView at = text(14, Ui.TEXT, false);
            at.setText(T.t("Middle used (when the TV isn't drawn)"));
            at.setPadding(dp(2), 0, dp(10), 0);
            ar.addView(at);
            ar.addView(new Glide(this, 50, 100, LedCamera.cropPercent(), (val, done) -> Store.putInt("led_camera_crop", val)),
                    new LinearLayout.LayoutParams(0, dp(48), 1));
            camPanel.addView(ar);
        }
        camStatus = text(13, Ui.DIM, false);
        camStatus.setPadding(dp(2), dp(8), 0, 0);
        camPanel.addView(camStatus);
        showCamera();
    }

    // ---- camera: zoom + draw the TV's 4 corners (tap the picture to make it big)

    private void addCamDraw() {
        TextView h = text(14, Ui.TEXT, true);
        h.setText(T.t("Draw the TV") + (C.camQuad().isEmpty() ? "" : "  ✓"));
        h.setPadding(dp(2), dp(12), 0, dp(2));
        camPanel.addView(h);
        TextView d = text(12, Ui.DIM, false);
        d.setText(T.t("Camera at an angle? Put the 4 corners on the TV's 4 corners — only the TV picture is used (straightened), not the wall or the room. Tap the picture to make it big."));
        d.setPadding(dp(2), 0, 0, dp(6));
        camPanel.addView(d);
        camDraw = new LedCamEditor(this);
        camDraw.editable = false;
        camDraw.set(C.camQuad());
        camDraw.setOnClickListener(v -> openCamDraw());
        camDraw.setClickable(true);
        camDraw.setFocusable(true);
        camDraw.setBackground(Ui.focusCard(this, 10));
        camDraw.setPadding(dp(3), dp(3), dp(3), dp(3));
        camPanel.addView(camDraw, new LinearLayout.LayoutParams(-1, -2));
        camPanel.addView(zoomRow(null));
        LinearLayout r = row();
        add(r, pill("scan-line", T.t("Draw the TV (big)"), true, v -> openCamDraw()));
        if (!C.camQuad().isEmpty())
            add(r, pill("refresh-cw", T.t("Use the middle instead"), false, v -> {
                C.set("led_cam_quad", "");
                drawCamera();
            }));
        camPanel.addView(wrap(r));
    }

    private LinearLayout zoomRow(final Runnable after) {
        LinearLayout zr = new LinearLayout(this);
        zr.setGravity(Gravity.CENTER_VERTICAL);
        zr.setPadding(0, dp(6), 0, 0);
        TextView zt = text(14, Ui.TEXT, false);
        zt.setText(T.t("Zoom"));
        zt.setPadding(dp(2), 0, dp(10), 0);
        zt.setMinWidth(dp(60));
        zr.addView(zt);
        zr.addView(new Glide(this, 100, 400, C.camZoom(), (val, done) -> {
            if (done || !C.remote()) C.set("led_cam_zoom", val);
            if (done) {
                if (!C.remote()) LedCamera.zoomChanged(getApplicationContext());
                if (after != null) after.run();
            }
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        return zr;
    }

    /** The corner editor, full screen: big enough to place the corners exactly (finger or TV remote). */
    private void openCamDraw() {
        final android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Ui.BG);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView t = text(17, Ui.TEXT, true);
        t.setText(T.t("Draw the TV"));
        box.addView(t);
        TextView hint = text(12, Ui.DIM, false);
        hint.setText(Ui.isTv(this) ? T.t("← → choose a corner · OK picks it up · arrows move it · OK puts it down. Zoom first if the TV is small in the picture.")
                : T.t("Drag each green corner onto a corner of the TV. Zoom first if the TV is small in the picture."));
        hint.setPadding(0, dp(4), 0, dp(8));
        box.addView(hint);
        final LedCamEditor ed = new LedCamEditor(this);
        ed.set(C.camQuad());
        ed.onChange = qq -> {
            C.set("led_cam_quad", ed.text());
            if (camDraw != null) camDraw.set(ed.text());
        };
        box.addView(ed, new LinearLayout.LayoutParams(-1, 0, 1));
        box.addView(zoomRow(null));
        LinearLayout r = row();
        add(r, pill("refresh-cw", T.t("Reset corners"), false, v -> {
            ed.set("");
            C.set("led_cam_quad", ed.text());
        }));
        add(r, pill(null, T.t("Use the middle instead"), false, v -> {
            C.set("led_cam_quad", "");
            dlg.dismiss();
        }));
        add(r, pill("check", T.t("Done"), true, v -> {
            C.set("led_cam_quad", ed.text());
            dlg.dismiss();
        }));
        box.addView(wrap(r));
        dlg.setContentView(box);
        final Runnable feed = new Runnable() {                      // the camera picture, ~3 times a second
            @Override
            public void run() {
                if (!dlg.isShowing()) return;
                ed.picture(C.camView());
                main.postDelayed(this, 330);
            }
        };
        dlg.setOnDismissListener(x -> {
            main.removeCallbacks(feed);
            drawCamera();
        });
        dlg.show();
        main.post(feed);
        ed.requestFocus();
    }

    private void showCamera() {
        if (camDraw != null && camPanel.getVisibility() == View.VISIBLE) camDraw.picture(C.camView());
        if (camVal != null)
            camVal.setText(C.cameraActive() ? T.t("On") : C.cameraWanted() ? T.t("Waiting") : T.t("Off"));
        if (camStatus == null || camPanel.getVisibility() != View.VISIBLE) return;
        camStatus.setText(C.cameraActive() ? T.t("Camera on — the lights follow what it sees")
                : !C.cameraError().isEmpty() ? C.cameraError()
                : C.cameraWanted() ? T.t("Starting the camera…") : T.t("Camera not in use"));
        int[] f = LedCamera.lastFrame();
        if (camPreview != null && f != null && C.cameraActive()) {
            try {
                camPreview.setImageBitmap(android.graphics.Bitmap.createBitmap(f, LedCamera.lastW(), LedCamera.lastH(),
                        android.graphics.Bitmap.Config.ARGB_8888));
            } catch (Throwable ignored) {
            }
        }
    }

    private void toggleMotion() {
        if (!C.motionOn()) {
            if (C.fxRight() <= 0 && C.fxLeft() <= 0) {
                UiKit.makeToast(this, T.t("First mark a RIGHT and a LEFT effect in Effects lab"), Toast.LENGTH_LONG).show();
                if (labPanel.getVisibility() != View.VISIBLE) toggleLab();
                return;
            }
            if (LedSync.OFF.equals(C.mode())) {
                setMode(LedSync.MOVIE);
                if (LedSync.OFF.equals(C.mode())) return;   // waiting for a permission
            }
            cinema();
            C.set("led_motion", true);
        } else C.set("led_motion", false);
        redraw();
    }

    private int fxTry() {
        return C.fxTry();
    }

    private void tryFx(int n) {
        if (n < 1) n = 250;
        if (n > 250) n = 1;
        C.set("led_fx_try", n);
        fxNumber.setText(T.t("Effect") + " " + n);
        if (!ensureConnected()) return;
        C.tryFx(n);
    }

    private void mark(String key) {
        C.set(key, fxTry());
        UiKit.makeToast(this, T.t("Saved effect") + " " + fxTry(), Toast.LENGTH_SHORT).show();
        drawLab();
    }

    private void testFx(int fx) {
        if (fx <= 0) {
            UiKit.makeToast(this, T.t("Mark an effect for that side first"), Toast.LENGTH_LONG).show();
            return;
        }
        if (!ensureConnected()) return;
        C.testFx(fx);
    }

    // ================================================================== permissions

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
        if (code == REQ_CAP_MIC) {                              // no microphone permission: picture only
            launchCapture();
            return;
        }
        if (code == REQ_CAM) {
            if (camPanel != null && camPanel.getVisibility() == View.VISIBLE) drawCamera();
            return;
        }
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

    // ================================================================== finding / testing

    /** Something only the TV can do (Android asks there): offer to open the LED strip screen on the TV. */
    private void onTv(String why) {
        new UiDialog(this).setTitle(T.t("Do this on the TV"))
                .setMessage(why + ". " + T.t("Open the LED strip screen on the TV now?"))
                .setPositiveButton(T.t("Open on TV"), (d, w) -> ((LedCtl.Remote) C).openOnTv())
                .setNegativeButton(T.t("Cancel"), null).show();
    }

    private void find() {
        if (C.remote()) {
            onTv(T.t("The TV looks for the controller with its own Bluetooth"));
            return;
        }
        if (!btAllowed()) {
            askBt();
            return;
        }
        found.removeAllViews();
        final List<String> seen = new ArrayList<>();
        final TextView searching = text(14, Ui.DIM, false);
        searching.setText(T.t("Looking for BanlanX controllers…"));
        searching.setPadding(dp(2), dp(10), 0, 0);
        found.addView(searching);
        boolean started = LedStrip.scan(this, (name, addr, rssi) -> main.post(() -> {
            if (seen.contains(addr)) return;
            seen.add(addr);
            searching.setText(T.t("Choose your controller:"));
            LinearLayout r = row();
            add(r, pill("lightbulb", name + "   " + addr, addr.equals(C.address()), v -> choose(name, addr)));
            found.addView(r);
        }), 9000);
        if (!started) {
            searching.setText(T.t("Bluetooth is off or missing on this device"));
            return;
        }
        main.postDelayed(() -> {
            if (seen.isEmpty()) searching.setText(T.t("None found. Is the controller powered, nearby, and the BanlanX app closed?")
                    + (Build.VERSION.SDK_INT < 31 ? " " + T.t("(This Android also needs Location turned on to find Bluetooth devices.)") : ""));
        }, 9500);
    }

    private void choose(String name, String addr) {
        LedStrip.stopScan(this);
        Store.putStr("led_addr", addr);
        Store.putStr("led_name", name);
        LedStrip.connect(this, addr);
        UiKit.makeToast(this, T.t("Connecting… then try the test colours"), Toast.LENGTH_LONG).show();
        found.removeAllViews();
        LedSync.settingsChanged(this);
        redraw();
    }

    private boolean ensureConnected() {
        if (C.address().isEmpty()) {
            UiKit.makeToast(this, T.t("First find your LED controller"), Toast.LENGTH_LONG).show();
            goController();
            return false;
        }
        if (!C.connected()) {
            if (C.remote()) C.test(-2, 0, 0);                  // the TV connects
            else LedStrip.connect(this, C.address());
            UiKit.makeToast(this, T.t("Connecting… try again in a moment"), Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void test(int r, int g, int b) {
        if (!ensureConnected()) return;
        C.test(r, g, b);
    }

    // ================================================================== draw the movie's frame

    /**
     * The picture the lights see, with the movie's frame on it. Drag an edge or a corner (touch), or on the
     * TV: OK picks top → bottom → left → right, ◀ ▶ ▲ ▼ move it. Calls back when you let go.
     */
    static final class AreaView extends View {
        interface Done {
            void area(float l, float t, float r, float b);
        }

        private final Done done;
        private final float[] f = {0, 12, 100, 88};               // l, t, r, b in %
        private android.graphics.Bitmap pic;
        private final Paint dim = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG), knob = new Paint(Paint.ANTI_ALIAS_FLAG),
                hint = new Paint(Paint.ANTI_ALIAS_FLAG), img = new Paint(Paint.FILTER_BITMAP_FLAG);
        private int dragL = -1, dragT = -1;                       // which edges move (0 = l/t, 2 = r/b)
        private int edge;                                         // TV: 0 top, 1 bottom, 2 left, 3 right
        private final float d;

        AreaView(Context c, Done done) {
            super(c);
            this.done = done;
            d = c.getResources().getDisplayMetrics().density;
            dim.setColor(0x99000000);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(2.5f * d);
            line.setColor(0xFF34D399);
            knob.setColor(0xFF34D399);
            hint.setColor(0xCCFFFFFF);
            hint.setTextSize(12 * d);
            hint.setTextAlign(Paint.Align.CENTER);
            setBackground(Ui.card(c, 0xFF000000, Ui.STROKE, 8));
            setFocusable(true);
            setClickable(true);
        }

        void frame(float[] a) {
            System.arraycopy(a, 0, f, 0, 4);
            invalidate();
        }

        /** New picture (and, while not being dragged, the frame the TV is using). */
        void picture(android.graphics.Bitmap b, float[] area) {
            pic = b;
            if (area != null && dragL < 0 && dragT < 0 && !isFocused()) System.arraycopy(area, 0, f, 0, 4);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (pic != null) c.drawBitmap(pic, null, new RectF(0, 0, w, h), img);
            else c.drawText(T.t("Play a video — its picture shows here"), w / 2, h / 2, hint);
            float l = f[0] * w / 100, t = f[1] * h / 100, r = f[2] * w / 100, b = f[3] * h / 100;
            c.drawRect(0, 0, w, t, dim);                          // outside the frame: darker
            c.drawRect(0, b, w, h, dim);
            c.drawRect(0, t, l, b, dim);
            c.drawRect(r, t, w, b, dim);
            c.drawRect(l, t, r, b, line);
            float k = 5 * d;
            for (float[] p : new float[][]{{l, t}, {r, t}, {l, b}, {r, b}, {(l + r) / 2, t}, {(l + r) / 2, b}, {l, (t + b) / 2}, {r, (t + b) / 2}})
                c.drawCircle(p[0], p[1], k, knob);
            if (isFocused()) {                                    // TV: the edge being moved
                Paint sel = new Paint(line);
                sel.setColor(Ui.ACCENT);
                sel.setStrokeWidth(5 * d);
                if (edge == 0) c.drawLine(l, t, r, t, sel);
                else if (edge == 1) c.drawLine(l, b, r, b, sel);
                else if (edge == 2) c.drawLine(l, t, l, b, sel);
                else c.drawLine(r, t, r, b, sel);
            }
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            float w = getWidth(), h = getHeight();
            float x = e.getX() * 100 / w, y = e.getY() * 100 / h;
            float grab = 24 * d * 100 / Math.max(1, Math.min(w, h));
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragL = Math.abs(x - f[0]) < grab ? 0 : Math.abs(x - f[2]) < grab ? 2 : -1;
                    dragT = Math.abs(y - f[1]) < grab ? 1 : Math.abs(y - f[3]) < grab ? 3 : -1;
                    if (dragL < 0 && dragT < 0) {                // inside: the nearest edge
                        float[] dist = {Math.abs(x - f[0]), Math.abs(y - f[1]), Math.abs(x - f[2]), Math.abs(y - f[3])};
                        int m = 0;
                        for (int i = 1; i < 4; i++) if (dist[i] < dist[m]) m = i;
                        if (m == 0 || m == 2) dragL = m;
                        else dragT = m;
                    }
                    move(x, y);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    move(x, y);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    move(x, y);
                    dragL = dragT = -1;
                    if (done != null) done.area(f[0], f[1], f[2], f[3]);
                    return true;
                default:
                    return true;
            }
        }

        private void move(float x, float y) {
            x = Math.max(0, Math.min(100, x));
            y = Math.max(0, Math.min(100, y));
            if (dragL == 0) f[0] = Math.min(x, f[2] - 5);
            if (dragL == 2) f[2] = Math.max(x, f[0] + 5);
            if (dragT == 1) f[1] = Math.min(y, f[3] - 5);
            if (dragT == 3) f[3] = Math.max(y, f[1] + 5);
            invalidate();
        }

        @Override
        public boolean onKeyDown(int code, android.view.KeyEvent e) {
            int dx = 0, dy = 0;
            switch (code) {
                case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                case android.view.KeyEvent.KEYCODE_ENTER:
                    edge = (edge + 1) % 4;
                    invalidate();
                    return true;
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                    dx = -1;
                    break;
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                    dx = 1;
                    break;
                case android.view.KeyEvent.KEYCODE_DPAD_UP:
                    dy = -1;
                    break;
                case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                    dy = 1;
                    break;
                default:
                    return super.onKeyDown(code, e);
            }
            // top / bottom edges move with ▲ ▼; left / right with ◀ ▶ — the other keys leave the frame
            if ((edge < 2 && dy == 0) || (edge >= 2 && dx == 0)) return super.onKeyDown(code, e);
            if (edge == 0) f[1] = Math.max(0, Math.min(f[3] - 5, f[1] + dy));
            else if (edge == 1) f[3] = Math.min(100, Math.max(f[1] + 5, f[3] + dy));
            else if (edge == 2) f[0] = Math.max(0, Math.min(f[2] - 5, f[0] + dx));
            else f[2] = Math.min(100, Math.max(f[0] + 5, f[2] + dx));
            invalidate();
            if (done != null) done.area(f[0], f[1], f[2], f[3]);
            return true;
        }

        @Override
        protected void onFocusChanged(boolean g, int dir, android.graphics.Rect prev) {
            super.onFocusChanged(g, dir, prev);
            invalidate();
        }
    }

    // ================================================================== left ↔ right slider

    /**
     * A horizontal slider: drag (or tap) left / right, or ◀ ▶ on the TV remote. The filled part changes
     * colour with the value — green (low) → yellow → red (high) — and the number shows beside it.
     */
    static final class Glide extends View {
        private final int min, max;
        private int value;
        private final UiKit.PillSlider.Listener l;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                knob = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG), txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rr = new RectF();
        private final float d;

        Glide(Context c, int min, int max, int value, UiKit.PillSlider.Listener l) {
            super(c);
            this.min = min;
            this.max = max;
            this.value = Math.max(min, Math.min(max, value));
            this.l = l;
            d = c.getResources().getDisplayMetrics().density;
            track.setColor(Ui.dark() ? 0x26FFFFFF : 0x1A1B1530);
            knob.setColor(Color.WHITE);
            knob.setShadowLayer(4 * d, 0, 1 * d, 0x55000000);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(3 * d);
            txt.setColor(Ui.TEXT);
            txt.setTextSize(14 * d);
            txt.setFakeBoldText(true);
            txt.setTextAlign(Paint.Align.RIGHT);
            setLayerType(LAYER_TYPE_SOFTWARE, null);               // the knob's shadow
            setFocusable(true);
            setClickable(true);
        }

        private float f() {
            return (value - min) / (float) Math.max(1, max - min);
        }

        private float left() {
            return 14 * d;
        }

        private float right() {
            return getWidth() - 58 * d;                             // room for "100%"
        }

        @Override
        protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f, th = 10 * d, x0 = left(), x1 = right();
            float x = x0 + (x1 - x0) * f();
            int col = UiKit.levelColor(f());
            rr.set(x0, cy - th / 2, x1, cy + th / 2);
            c.drawRoundRect(rr, th / 2, th / 2, track);
            fill.setShader(new LinearGradient(x0, 0, Math.max(x0 + 1, x), 0, UiKit.levelColor(0), col, Shader.TileMode.CLAMP));
            rr.set(x0, cy - th / 2, Math.max(x0 + th, x), cy + th / 2);
            c.drawRoundRect(rr, th / 2, th / 2, fill);
            float kr = (isFocused() ? 13 : 11) * d;
            c.drawCircle(x, cy, kr, knob);
            ring.setColor(isFocused() ? Ui.ACCENT : col);
            c.drawCircle(x, cy, kr - 1.5f * d, ring);
            txt.setColor(col);
            c.drawText(value + "%", getWidth() - 4 * d, cy + 5 * d, txt);
        }

        private void setFromX(float ex, boolean done) {
            float x0 = left(), x1 = right();
            float fr = Math.max(0, Math.min(1, (ex - x0) / Math.max(1, x1 - x0)));
            int nv = Math.round(min + fr * (max - min));
            nv = Math.max(min, Math.min(max, Math.round(nv / 5f) * 5));
            if (nv != value) {
                value = nv;
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                invalidate();
                if (l != null) l.onChange(value, false);
            }
            if (done && l != null) l.onChange(value, true);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    setFromX(e.getX(), false);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    setFromX(e.getX(), false);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    setFromX(e.getX(), true);
                    return true;
                default:
                    return true;
            }
        }

        @Override
        public boolean onKeyDown(int code, android.view.KeyEvent e) {
            if (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT || code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                int nv = Math.max(min, Math.min(max, value + (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ? 5 : -5)));
                if (nv != value) {
                    value = nv;
                    invalidate();
                    if (l != null) l.onChange(value, true);
                }
                return true;
            }
            return super.onKeyDown(code, e);
        }

        @Override
        protected void onFocusChanged(boolean f, int dir, android.graphics.Rect prev) {
            super.onFocusChanged(f, dir, prev);
            invalidate();
        }
    }

    // ================================================================== the live picture

    /**
     * A dark wall with the TV on it and the strip's glow behind — in the colour the strip shows right now
     * (updated ~12 times a second; a soft wave runs along when the moving light plays).
     */
    static final class GlowView extends View {
        private final Paint glowP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tvP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint screenP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ledP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wallP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float cr, cg, cb, ca;                         // shown colour, eased
        private boolean live = true;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!live) return;
                invalidate();
                postDelayed(this, 80);
            }
        };

        LedCtl ctl;

        GlowView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);             // the blur needs it
            tvP.setColor(0xFF0B0B10);
            tvP.setStyle(Paint.Style.STROKE);
            ledP.setStyle(Paint.Style.FILL);
            post(tick);
        }

        void stop() {
            live = false;
            removeCallbacks(tick);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            if (w <= 0 || h <= 0) return;
            int s = ctl == null ? 0 : ctl.shown();
            float tr = (s >> 16) & 255, tg = (s >> 8) & 255, tb = s & 255, ta = ((s >>> 24) & 255) / 255f;
            cr += (tr - cr) * 0.35f;
            cg += (tg - cg) * 0.35f;
            cb += (tb - cb) * 0.35f;
            ca += (ta - ca) * 0.35f;
            int col = Color.rgb(Math.round(cr), Math.round(cg), Math.round(cb));
            // wall
            r.set(0, 0, w, h);
            wallP.setShader(new LinearGradient(0, 0, 0, h, 0xFF15131C, 0xFF0A090F, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, 16 * d, 16 * d, wallP);
            // the TV
            float tw = Math.min(w * 0.56f, h * 0.62f * 16 / 9f), th = tw * 9 / 16f;
            float l = (w - tw) / 2, t = (h - th) / 2 - 6 * d;
            r.set(l, t, l + tw, t + th);
            // glow behind it
            if (ca > 0.02f) {
                glowP.setColor(col);
                glowP.setAlpha(Math.round(200 * Math.min(1f, 0.25f + ca)));
                glowP.setMaskFilter(new BlurMaskFilter(26 * d, BlurMaskFilter.Blur.NORMAL));
                c.drawRoundRect(new RectF(l - 14 * d, t - 14 * d, l + tw + 14 * d, t + th + 14 * d), 18 * d, 18 * d, glowP);
            }
            // screen
            screenP.setShader(new LinearGradient(l, t, l + tw, t + th, 0xFF1B1830, 0xFF06060A, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, 5 * d, 5 * d, screenP);
            tvP.setStrokeWidth(3 * d);
            c.drawRoundRect(r, 5 * d, 5 * d, tvP);
            // the LEDs along the back edge (a soft wave while the moving light plays)
            int dir = ctl == null ? 0 : ctl.runningDir();
            long now = System.currentTimeMillis();
            int n = 22;
            for (int i = 0; i < n; i++) {
                float f = i / (float) (n - 1);
                float a = ca > 0.02f ? Math.min(1f, 0.35f + ca) : 0.12f;
                if (dir != 0) {
                    float wave = (float) ((Math.sin((f * 6 - dir * now / 160.0)) + 1) / 2);
                    a *= 0.25f + 0.75f * wave;
                }
                ledP.setColor(ca > 0.02f ? col : 0xFF3A3A48);
                ledP.setAlpha(Math.round(255 * a));
                float x = l + 6 * d + f * (tw - 12 * d);
                c.drawCircle(x, t - 5 * d, 2.2f * d, ledP);
                c.drawCircle(x, t + th + 5 * d, 2.2f * d, ledP);
            }
            for (int i = 0; i < 9; i++) {
                float f = i / 8f;
                float y = t + 6 * d + f * (th - 12 * d);
                ledP.setColor(ca > 0.02f ? col : 0xFF3A3A48);
                float a = ca > 0.02f ? Math.min(1f, 0.35f + ca) : 0.12f;
                if (dir != 0) {
                    float wl = (float) ((Math.sin((0 - dir * now / 160.0)) + 1) / 2), wr = (float) ((Math.sin((6 - dir * now / 160.0)) + 1) / 2);
                    ledP.setAlpha(Math.round(255 * a * (0.25f + 0.75f * wl)));
                    c.drawCircle(l - 5 * d, y, 2.2f * d, ledP);
                    ledP.setAlpha(Math.round(255 * a * (0.25f + 0.75f * wr)));
                    c.drawCircle(l + tw + 5 * d, y, 2.2f * d, ledP);
                } else {
                    ledP.setAlpha(Math.round(255 * a));
                    c.drawCircle(l - 5 * d, y, 2.2f * d, ledP);
                    c.drawCircle(l + tw + 5 * d, y, 2.2f * d, ledP);
                }
            }
        }
    }
}
