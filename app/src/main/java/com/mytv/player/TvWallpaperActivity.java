package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Phone: "TV wallpaper" for ZH Home on the TV. Choose a photo, drag / pinch it into the 16:9 TV frame,
 * pick the clock style, colour, depth effect (the person in front of the clock, cut out on this phone with
 * ML Kit) and dim, then "Set on TV": the picture goes to the TV over the paired connection (/wallpaper,
 * /wallcfg). The TV keeps only the finished 1920×1080 picture (and the person layer).
 */
public class TvWallpaperActivity extends Activity {
    static final String EXTRA_IP = "ip";
    private static final int PICK = 41;
    private static final String[] STYLES = {"bold", "thin", "classic"};
    private static final String[] COLORS = {"#FFFFFF", "#FDE68A", "#A5F3FC", "#F9A8D4"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private String ip;
    private Bitmap src;                                  // the chosen photo (max 3000 px)
    private float cx = 0.5f, cy = 0.5f, zoom = 1f;       // the TV frame on the photo: centre (0..1) and zoom
    private String style = "bold", color = "#FFFFFF";
    private String theme = "wall";                       // wall (Theme 1) · cinema (Theme 2) · full
    private int face;                                    // StandBy clock face
    private String city = "", lat = "", lon = "";
    private LinearLayout themeRow, faceRow, cityBox;
    private android.widget.EditText cityIn;
    private TextView cityState;
    private View centreClock, cinemaTop, cinemaDock, wallDock;
    private boolean depth;
    private int dim = 20;
    private Bitmap fgPreview;
    private int fgToken;

    private FrameLayout preview;
    private ImageView photo, fgView;
    private TextView pDate, pClock, status, hint;
    private LinearLayout styleRow, colorRow;
    private Switch depthSw;
    private SeekBar dimBar;
    private TextView dimVal;
    private Button send;

    static void open(Activity a, String ip) {
        a.startActivity(new Intent(a, TvWallpaperActivity.class).putExtra(EXTRA_IP, ip));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.apply(this);
        ip = getIntent().getStringExtra(EXTRA_IP);
        if (ip == null || ip.isEmpty()) ip = Store.getStr("last_tv", "");
        style = Store.getStr("tvw_style", "bold");
        color = Store.getStr("tvw_color", "#FFFFFF");
        depth = Store.getBool("tvw_depth", false);
        dim = Store.getInt("tvw_dim", 20);
        theme = Store.getStr("tvw_theme", "wall");
        face = Store.getInt("tvw_face", 0);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(20), dp(20), dp(24));
        sv.addView(col);
        setContentView(sv);

        // ---- header
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.roundButton(this, "arrow-left", 44, false, v -> finish()));
        LinearLayout ht = new LinearLayout(this);
        ht.setOrientation(LinearLayout.VERTICAL);
        ht.setPadding(dp(12), 0, 0, 0);
        TextView title = Ui.text(this, 22, Ui.TEXT, true);
        title.setText(T.t("TV wallpaper"));
        TextView sub = Ui.text(this, 13, Ui.DIM, false);
        String tvName = Store.getStr("last_tv_name", "");
        sub.setText(T.t("ZH Home on") + " " + (tvName.isEmpty() ? (ip.isEmpty() ? T.t("your TV") : ip) : tvName));
        ht.addView(title);
        ht.addView(sub);
        head.addView(ht);
        col.addView(head);

        // ---- which picture: the home screen's, or the idle (after 5 min, only the clock) one
        LinearLayout tg = new LinearLayout(this);
        tg.setGravity(Gravity.CENTER_VERTICAL);
        tg.setPadding(0, dp(16), 0, 0);
        TextView tgl = Ui.text(this, 13, Ui.DIM, false);
        tgl.setText(T.t("Picture for") + "  ");
        tg.addView(tgl);
        targetRow = new LinearLayout(this);
        tg.addView(targetRow);
        col.addView(tg);
        drawTarget();

        // ---- the 16:9 TV preview (drag to move, pinch to zoom)
        preview = new FrameLayout(this);
        preview.setBackground(Ui.card(this, 0xFF1A1D26, Ui.STROKE, 16));
        preview.setClipToOutline(true);
        photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.MATRIX);
        preview.addView(photo, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout ck = new LinearLayout(this);
        ck.setOrientation(LinearLayout.VERTICAL);
        ck.setGravity(Gravity.CENTER_HORIZONTAL);
        pDate = Ui.text(this, 9, Color.WHITE, false);
        pDate.setText(new java.text.SimpleDateFormat("EEEE, d MMMM", java.util.Locale.getDefault()).format(new java.util.Date()));
        pClock = Ui.text(this, 40, Color.WHITE, false);
        pClock.setIncludeFontPadding(false);
        pClock.setText(new java.text.SimpleDateFormat("H:mm", java.util.Locale.getDefault()).format(new java.util.Date()));
        pClock.setShadowLayer(dp(6), 0, dp(1), 0x59000000);
        pDate.setShadowLayer(dp(4), 0, dp(1), 0x59000000);
        ck.addView(pDate, new LinearLayout.LayoutParams(-2, -2));   // wrap: centre / left / right really moves them
        ck.addView(pClock, new LinearLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        cl.topMargin = dp(12);
        preview.addView(ck, cl);
        centreClock = ck;
        // Cinema preview: small clock + weather top-left, floating logo dots at the bottom
        TextView cTop = Ui.text(this, 16, Color.WHITE, false);
        cTop.setText(new java.text.SimpleDateFormat("H:mm", java.util.Locale.getDefault()).format(new java.util.Date()) + "   ☀ 29°");
        cTop.setShadowLayer(dp(4), 0, dp(1), 0x66000000);
        FrameLayout.LayoutParams ctl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        ctl.setMargins(dp(12), dp(10), 0, 0);
        preview.addView(cTop, ctl);
        cinemaTop = cTop;
        fgView = new ImageView(this);                     // the person, in front of the clock
        fgView.setScaleType(ImageView.ScaleType.FIT_XY);
        preview.addView(fgView, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout dock = new LinearLayout(this);       // the app bar, as on the TV
        dock.setPadding(dp(4), dp(4), dp(4), dp(4));
        dock.setBackground(Ui.card(this, 0x7012141C, 0x24FFFFFF, 8));
        for (int c : new int[]{0xFF7C3AED, 0xFFB91C1C, 0xFF1E3A8A, 0xFFC2410C, 0xFF1D4ED8}) {
            View t = new View(this);
            t.setBackground(Ui.card(this, c, 0, 4));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(34), dp(19));
            tl.setMargins(dp(2), 0, dp(2), 0);
            dock.addView(t, tl);
        }
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dl.bottomMargin = dp(8);
        preview.addView(dock, dl);
        wallDock = dock;
        LinearLayout cd = new LinearLayout(this);        // floating logos, no boxes
        cd.setGravity(Gravity.CENTER_VERTICAL);
        for (int c : new int[]{0xFFE50914, 0xFF1A98FF, 0xFF1F6FE0, 0xFFFF0033, 0xFF1DB954}) {
            View t = new View(this);
            t.setBackground(Ui.card(this, c, 0, 9));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(c == 0xFFE50914 ? 22 : 17), dp(c == 0xFFE50914 ? 22 : 17));
            tl.setMargins(dp(7), 0, dp(7), 0);
            cd.addView(t, tl);
        }
        FrameLayout.LayoutParams cdl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cdl.bottomMargin = dp(14);
        preview.addView(cd, cdl);
        cinemaDock = cd;
        hint = Ui.text(this, 13, 0xD9FFFFFF, false);
        hint.setText(T.t("Choose a photo"));
        preview.addView(hint, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        int pw = getResources().getDisplayMetrics().widthPixels - dp(40);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, pw * 9 / 16);
        pl.topMargin = dp(18);
        col.addView(preview, pl);
        touch();
        preview.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            if (r - l != or - ol) placePhoto();
        });

        TextView how = Ui.text(this, 12, Ui.DIM, false);
        how.setText(T.t("Drag the photo to move it · pinch to zoom · this is how the TV shows it"));
        how.setPadding(dp(2), dp(8), 0, 0);
        col.addView(how);

        Button pick = Ui.button(this, T.t("Choose photo"), false);
        pick.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "image", 18, Ui.TEXT), null, null, null);
        pick.setCompoundDrawablePadding(dp(8));
        pick.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
            try {
                startActivityForResult(Intent.createChooser(i, T.t("Choose photo")), PICK);
            } catch (Throwable e) {
                toast(T.t("No gallery app found"));
            }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(48));
        bl.topMargin = dp(14);
        col.addView(pick, bl);

        // ---- options
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.card(this, 0xFF1A1D26, Ui.STROKE, 16));
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(-1, -2);
        xl.topMargin = dp(16);
        col.addView(box, xl);

        themeRow = new LinearLayout(this);
        box.addView(optRow(T.t("Theme"), null, themeRow));
        styleRow = new LinearLayout(this);
        box.addView(optRow(T.t("Clock style"), null, styleRow));
        colorRow = new LinearLayout(this);
        colorRow.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(optRow(T.t("Clock colour"), null, colorRow));
        depthSw = new Switch(this);
        depthSw.setChecked(depth);
        depthSw.setOnCheckedChangeListener((v, on) -> {
            depth = on;
            refreshFg();
        });
        box.addView(optRow(T.t("Depth effect"), T.t("The person in front of the clock, like iPhone"), depthSw));
        LinearLayout dimBox = new LinearLayout(this);
        dimBox.setGravity(Gravity.CENTER_VERTICAL);
        dimBar = new SeekBar(this);
        dimBar.setMax(70);
        dimBar.setProgress(dim);
        dimVal = Ui.text(this, 13, Ui.DIM, false);
        dimVal.setText(dim + "%");
        dimBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean u) {
                dim = v;
                dimVal.setText(v + "%");
                applyLook();
            }

            public void onStartTrackingTouch(SeekBar s) {
            }

            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        dimBox.addView(dimBar, new LinearLayout.LayoutParams(dp(130), -2));
        dimBox.addView(dimVal);
        box.addView(optRow(T.t("Dim photo"), null, dimBox));

        // weather place (Cinema theme): found by name on this phone, only the coordinates go to the TV
        cityBox = new LinearLayout(this);
        cityBox.setOrientation(LinearLayout.VERTICAL);
        cityBox.setPadding(dp(16), dp(10), dp(12), dp(12));
        TextView cl0 = Ui.text(this, 15, Ui.TEXT, false);
        cl0.setText(T.t("Weather city"));
        cityBox.addView(cl0);
        LinearLayout cr = new LinearLayout(this);
        cr.setGravity(Gravity.CENTER_VERTICAL);
        cityIn = new android.widget.EditText(this);
        cityIn.setSingleLine(true);
        cityIn.setHint(T.t("e.g. Chennai"));
        cityIn.setTextColor(Ui.TEXT);
        cityIn.setHintTextColor(Ui.DIM);
        cr.addView(cityIn, new LinearLayout.LayoutParams(0, -2, 1));
        Button find = Ui.button(this, T.t("Find"), false);
        find.setOnClickListener(v -> findCity());
        cr.addView(find, new LinearLayout.LayoutParams(-2, dp(44)));
        cityBox.addView(cr);
        cityState = Ui.text(this, 12, Ui.DIM, false);
        cityBox.addView(cityState);
        box.addView(cityBox);

        faceRow = new LinearLayout(this);
        android.widget.HorizontalScrollView fs = new android.widget.HorizontalScrollView(this);
        fs.setHorizontalScrollBarEnabled(false);
        fs.addView(faceRow);
        LinearLayout fb = new LinearLayout(this);
        fb.setOrientation(LinearLayout.VERTICAL);
        fb.setPadding(dp(16), dp(10), dp(12), dp(12));
        TextView fl = Ui.text(this, 15, Ui.TEXT, false);
        fl.setText(T.t("StandBy clock"));
        fb.addView(fl);
        TextView fsub = Ui.text(this, 12, Ui.DIM, false);
        fsub.setText(T.t("Also as the TV's screensaver: TV Settings → Screen saver → ZH StandBy"));
        fb.addView(fsub);
        LinearLayout.LayoutParams fsl = new LinearLayout.LayoutParams(-1, -2);
        fsl.topMargin = dp(8);
        fb.addView(fs, fsl);
        box.addView(fb);

        // ---- send
        send = Ui.button(this, T.t("Set on TV"), true);
        send.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "tv", 20, Color.WHITE), null, null, null);
        send.setCompoundDrawablePadding(dp(10));
        send.setOnClickListener(v -> sendToTv());
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, dp(54));
        sl.topMargin = dp(22);
        col.addView(send, sl);
        status = Ui.text(this, 12, Ui.DIM, false);
        status.setGravity(Gravity.CENTER);
        status.setText(T.t("Sent over your Wi-Fi to the TV running ZH Play"));
        status.setPadding(0, dp(8), 0, 0);
        col.addView(status);
        TextView remove = Ui.text(this, 14, Ui.ACCENT, true);
        remove.setText(T.t("Remove the wallpaper from the TV"));
        remove.setGravity(Gravity.CENTER);
        remove.setPadding(0, dp(18), 0, dp(6));
        remove.setOnClickListener(v -> removeFromTv());
        col.addView(remove);

        // ---- ✨ Home extras (changed on the TV at once)
        TextView xh = Ui.text(this, 13, Ui.DIM, true);
        xh.setText(T.t("HOME EXTRAS — change at once on the TV"));
        xh.setPadding(dp(4), dp(22), 0, dp(8));
        col.addView(xh);
        extrasBox = new LinearLayout(this);
        extrasBox.setOrientation(LinearLayout.VERTICAL);
        extrasBox.setBackground(Ui.card(this, Ui.CARD, 0, 16));
        col.addView(extrasBox);

        // ---- 📐 Layout on the TV: sizes and places, changed at once on the TV
        TextView lh = Ui.text(this, 13, Ui.DIM, true);
        lh.setText(T.t("LAYOUT ON THE TV — sizes and places"));
        lh.setPadding(dp(4), dp(22), 0, dp(4));
        col.addView(lh);
        TextView lt = Ui.text(this, 12, Ui.DIM, false);
        lt.setText(T.t("Tip: in the preview at the top you can also drag the clock (left · centre · right, up · down) and the app bar (up · down)."));
        lt.setPadding(dp(4), 0, dp(4), dp(8));
        col.addView(lt);
        layoutBox = new LinearLayout(this);
        layoutBox.setOrientation(LinearLayout.VERTICAL);
        layoutBox.setBackground(Ui.card(this, Ui.CARD, 0, 16));
        col.addView(layoutBox);
        dragSetup();

        drawOptions();
        drawExtras();
        drawLayout();
        applyLook();
        loadFromTv();
    }

    // ---------------------------------------------------------------- ✨ Home extras

    private LinearLayout extrasBox;
    private boolean xKw = true, xNp = true, xTint = true, xKids;
    private String xLite = "auto", xStart = "apps", xClick = "tv", xSleep = "";
    private int xIdle = 5;

    private void drawExtras() {
        extrasBox.removeAllViews();
        extrasBox.addView(chipRow(T.t("Keep watching"), T.t("Shows from Netflix, Prime, YouTube… and ZH Play"),
                new String[]{T.t("On"), T.t("Off")}, xKw ? 0 : 1, i -> {
                    xKw = i == 0;
                    sendX("x_kw", xKw ? "1" : "0");
                }));
        extrasBox.addView(chipRow(T.t("Now playing"), T.t("The song playing behind the home, with play / pause"),
                new String[]{T.t("On"), T.t("Off")}, xNp ? 0 : 1, i -> {
                    xNp = i == 0;
                    sendX("x_np", xNp ? "1" : "0");
                }));
        String[] lv = {"auto", "on", "off"};
        extrasBox.addView(chipRow(T.t("Light mode"), T.t("Auto: on by itself for small or slow TVs (no glow, no zoom, less memory)"),
                new String[]{T.t("Auto"), T.t("On"), T.t("Off")}, Arrays.asList(lv).indexOf(xLite), i -> {
                    xLite = lv[i];
                    sendX("x_lite", xLite);
                }));
        extrasBox.addView(chipRow(T.t("Day & night colours"), T.t("Follow the sun and the weather"),
                new String[]{T.t("On"), T.t("Off")}, xTint ? 0 : 1, i -> {
                    xTint = i == 0;
                    sendX("x_tint", xTint ? "1" : "0");
                }));
        final int[] iv = {0, 2, 5, 10, 20};
        int ii = 2;
        for (int k = 0; k < iv.length; k++) if (iv[k] == xIdle) ii = k;
        extrasBox.addView(chipRow(T.t("Fade when idle"), T.t("Only the photo and clock stay — kind to OLED"),
                new String[]{T.t("Never"), "2 " + T.t("min"), "5 " + T.t("min"), "10 " + T.t("min"), "20 " + T.t("min")}, ii, i -> {
                    xIdle = iv[i];
                    sendX("x_idle", String.valueOf(xIdle));
                }));
        String[] sv = {"apps", "watch", "top"};
        extrasBox.addView(chipRow(T.t("Home starts on"), null,
                new String[]{T.t("Apps"), T.t("Keep watching"), T.t("Top")}, Arrays.asList(sv).indexOf(xStart), i -> {
                    xStart = sv[i];
                    sendX("x_start", xStart);
                }));
        String[] cv = {"tv", "soft", "none"};
        extrasBox.addView(chipRow(T.t("Click sound"), null,
                new String[]{T.t("TV's own"), T.t("Soft tap"), T.t("None")}, Arrays.asList(cv).indexOf(xClick), i -> {
                    xClick = cv[i];
                    sendX("x_click", xClick);
                }));
        final int[] sm = {0, 15, 30, 60, 90};
        extrasBox.addView(chipRow(T.t("Sleep timer") + (xSleep.isEmpty() ? "" : " · " + xSleep + " " + T.t("left")),
                T.t("The TV pauses and sleeps"),
                new String[]{T.t("Off"), "15", "30", "60", "90"}, -1, i -> {
                    xSleep = sm[i] == 0 ? "" : sm[i] + " " + T.t("min");
                    sendX("x_sleep", String.valueOf(sm[i]));
                }));
        if (xKids) {
            View k = optRow("🧒 " + T.t("Kids mode is on"), T.t("Set up on the TV: ZH Home setup → Kids mode"),
                    Ui.button(this, T.t("Turn off"), false));
            ((LinearLayout) k).getChildAt(1).setOnClickListener(v -> kidsOff());
            extrasBox.addView(k);
        }
    }

    // ---------------------------------------------------------------- 📐 layout on the TV

    private LinearLayout layoutBox;
    private int lClock = 100, lClockY = 0, lTiles = 100, lCards = 100, lDockY = 0;
    private String lClockX = "center", lHero = "clock";

    private void drawLayout() {
        layoutBox.removeAllViews();
        layoutBox.addView(stepRow(T.t("Clock size"), lClock + "%", -10, 10, d -> {
            lClock = Math.max(50, Math.min(160, lClock + d));
            sendX("x_lay_clock", String.valueOf(lClock));
        }));
        String[] xv = {"left", "center", "right"};
        layoutBox.addView(chipRow(T.t("Clock place"), T.t("Theme 1 (centred clock); Cinema keeps it at the top left"),
                new String[]{T.t("Left"), T.t("Centre"), T.t("Right")}, java.util.Arrays.asList(xv).indexOf(lClockX), i -> {
                    lClockX = xv[i];
                    sendX("x_lay_clock_x", lClockX);
                    applyLayoutPreview();
                }));
        layoutBox.addView(stepRow(T.t("Clock up / down"), (lClockY > 0 ? "↓ " : lClockY < 0 ? "↑ " : "") + Math.abs(lClockY), -10, 10, d -> {
            lClockY = Math.max(-60, Math.min(260, lClockY + d));
            sendX("x_lay_clock_y", String.valueOf(lClockY));
        }));
        layoutBox.addView(stepRow(T.t("App icons size"), lTiles + "%", -10, 10, d -> {
            lTiles = Math.max(50, Math.min(160, lTiles + d));
            sendX("x_lay_tiles", String.valueOf(lTiles));
        }));
        layoutBox.addView(stepRow(T.t("Keep watching cards size"), lCards + "%", -10, 10, d -> {
            lCards = Math.max(50, Math.min(160, lCards + d));
            sendX("x_lay_cards", String.valueOf(lCards));
        }));
        layoutBox.addView(stepRow(T.t("Bottom bar up / down"), (lDockY > 0 ? "↑ " : lDockY < 0 ? "↓ " : "") + Math.abs(lDockY), 10, -10, d -> {
            lDockY = Math.max(-60, Math.min(260, lDockY + d));
            sendX("x_lay_dock_y", String.valueOf(lDockY));
        }));
        String[] hv = {"clock", "big", "small", "off"};
        layoutBox.addView(chipRow(T.t("Title of the selected show"), T.t("When a Keep watching card is selected. Under the clock: the big clock stays."),
                new String[]{T.t("Under the clock"), T.t("Big"), T.t("Small"), T.t("Off")}, java.util.Arrays.asList(hv).indexOf(lHero), i -> {
                    lHero = hv[i];
                    sendX("x_lay_hero", lHero);
                }));
        android.widget.Button reset = Ui.button(this, T.t("Reset layout"), false);
        reset.setOnClickListener(v -> {
            lClock = lTiles = lCards = 100;
            lClockY = lDockY = 0;
            lClockX = "center";
            lHero = "clock";
            sendX("x_lay_reset", "1");
            drawLayout();
        });
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, dp(46));
        rl.setMargins(dp(14), dp(6), dp(14), dp(12));
        layoutBox.addView(reset, rl);
        applyLayoutPreview();
    }

    private interface Step {
        void by(int d);
    }

    /** "Clock size   [−]  110%  [+]" */
    private View stepRow(String label, String value, final int minus, final int plus, final Step step) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(8), dp(10), dp(8));
        TextView a = Ui.text(this, 15, Ui.TEXT, false);
        a.setText(label);
        r.addView(a, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(chip("  −  ", false, v -> {
            step.by(minus);
            drawLayout();
        }));
        TextView val = Ui.text(this, 14, Ui.TEXT, true);
        val.setText(value);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(56));
        r.addView(val);
        r.addView(chip("  +  ", false, v -> {
            step.by(plus);
            drawLayout();
        }));
        return r;
    }

    /** The preview at the top follows the layout (roughly: the phone is much smaller than the TV). */
    private void applyLayoutPreview() {
        if (pClock == null || preview == null) return;
        float f = preview.getWidth() > 0 ? preview.getWidth() / (float) dp(960) : 0.36f;
        pClock.setTextSize(40 * lClock / 100f);
        pDate.setTextSize(9 * lClock / 100f);
        ((LinearLayout) centreClock).setGravity("left".equals(lClockX) ? Gravity.START : "right".equals(lClockX) ? Gravity.END : Gravity.CENTER_HORIZONTAL);
        centreClock.setPadding(dp(14), 0, dp(14), 0);
        centreClock.setTranslationY(dp(lClockY) * f);
        wallDock.setPivotY(wallDock.getHeight());
        wallDock.setPivotX(wallDock.getWidth() / 2f);
        wallDock.setScaleX(lTiles / 100f);
        wallDock.setScaleY(lTiles / 100f);
        wallDock.setTranslationY(-dp(lDockY) * f);
    }

    /** Drag the clock (left · centre · right, up · down) and the app bar (up · down) in the preview. */
    private void dragSetup() {
        final float[] start = new float[3];
        centreClock.setOnTouchListener((v, e) -> {
            float f = preview.getWidth() > 0 ? preview.getWidth() / (float) dp(960) : 0.36f;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawY();
                    start[1] = v.getTranslationY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    v.setTranslationY(start[1] + e.getRawY() - start[0]);
                    float x = e.getRawX();
                    int[] p = new int[2];
                    preview.getLocationOnScreen(p);
                    float rel = (x - p[0]) / Math.max(1, preview.getWidth());
                    String nx = rel < 0.33f ? "left" : rel > 0.67f ? "right" : "center";
                    if (!nx.equals(lClockX)) {
                        lClockX = nx;
                        ((LinearLayout) v).setGravity("left".equals(nx) ? Gravity.START : "right".equals(nx) ? Gravity.END : Gravity.CENTER_HORIZONTAL);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    lClockY = Math.max(-60, Math.min(260, Math.round(v.getTranslationY() / Math.max(0.01f, f) / getResources().getDisplayMetrics().density / 5f) * 5));
                    sendX("x_lay_clock_x", lClockX);
                    sendX("x_lay_clock_y", String.valueOf(lClockY));
                    drawLayout();
                    return true;
                default:
                    return true;
            }
        });
        wallDock.setOnTouchListener((v, e) -> {
            float f = preview.getWidth() > 0 ? preview.getWidth() / (float) dp(960) : 0.36f;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawY();
                    start[2] = v.getTranslationY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    v.setTranslationY(Math.min(0, start[2] + e.getRawY() - start[0]));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    lDockY = Math.max(-60, Math.min(260, Math.round(-v.getTranslationY() / Math.max(0.01f, f) / getResources().getDisplayMetrics().density / 5f) * 5));
                    sendX("x_lay_dock_y", String.valueOf(lDockY));
                    drawLayout();
                    return true;
                default:
                    return true;
            }
        });
    }

    private interface Pick {
        void at(int i);
    }

    private View chipRow(String label, String sub, String[] names, int sel, final Pick pick) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(16), dp(10), dp(12), dp(10));
        TextView a = Ui.text(this, 15, Ui.TEXT, false);
        a.setText(label);
        b.addView(a);
        if (sub != null) {
            TextView s2 = Ui.text(this, 12, Ui.DIM, false);
            s2.setText(sub);
            b.addView(s2);
        }
        LinearLayout r = new LinearLayout(this);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(r);
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            r.addView(chip(names[i], i == sel, v -> {
                pick.at(k);
                drawExtras();
            }));
        }
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = dp(8);
        b.addView(hs, hl);
        return b;
    }

    private void sendX(final String key, final String val) {
        if (ip == null || ip.isEmpty()) {
            toast(T.t("Connect to your TV first (ZH Remote)"));
            return;
        }
        new Thread(() -> {
            String m;
            try {
                Map<String, String> p = new HashMap<>();
                p.put(key, val);
                JSONObject o = TvClient.post(ip, "/wallcfg", p);
                m = o.has("x_kw") ? T.t("Done on the TV") : T.t("Update ZH Play on the TV to use Home extras");
                if (o.has("msg") && !"ZH Home updated".equals(o.optString("msg"))) m = T.t(o.optString("msg"));
            } catch (TvClient.AuthNeeded e) {
                m = T.t("Pair this phone with the TV first: ZH Remote → enter the PIN shown on the TV");
            } catch (Throwable e) {
                m = T.t("Couldn't reach the TV");
            }
            final String mm = m;
            main.post(() -> status.setText(mm));
        }).start();
    }

    private void kidsOff() {
        final android.widget.EditText pin = new android.widget.EditText(this);
        pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setHint(T.t("Parent PIN"));
        pin.setTextColor(Ui.TEXT);
        new UiDialog(this).setTitle(T.t("Turn kids mode off")).setView(pin)
                .setPositiveButton(T.t("Turn off"), (d, w) -> {
                    xKids = false;
                    sendX("x_kids_off", pin.getText().toString().trim());
                    main.postDelayed(this::loadFromTv, 900);
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    // ---------------------------------------------------------------- home picture · idle picture

    private boolean forIdle;
    private LinearLayout targetRow;

    private void drawTarget() {
        targetRow.removeAllViews();
        targetRow.addView(chip(T.t("Home"), !forIdle, v -> {
            forIdle = false;
            drawTarget();
            if (wallDock != null) applyLook();
        }));
        targetRow.addView(chip(T.t("Idle clock"), forIdle, v -> {
            forIdle = true;
            drawTarget();
            if (wallDock != null) applyLook();
            toast(T.t("Shown after a few minutes with no key pressed: your photo, the big clock, the person in front of it"));
        }));
        if (send != null) send.setText(forIdle ? T.t("Set as idle picture on TV") : T.t("Set on TV"));
    }

    private View optRow(String label, String sub, View control) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(12), dp(12), dp(12));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView a = Ui.text(this, 15, Ui.TEXT, false);
        a.setText(label);
        t.addView(a);
        if (sub != null) {
            TextView s = Ui.text(this, 12, Ui.DIM, false);
            s.setText(sub);
            t.addView(s);
        }
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(control);
        return r;
    }

    /** Style chips and colour dots (selected one marked). */
    private void drawOptions() {
        themeRow.removeAllViews();
        String[] tIds = {"wall", "cinema", "full"};
        String[] tNames = {T.t("1 · Wallpaper"), T.t("2 · Cinema"), T.t("Full")};
        for (int i = 0; i < tIds.length; i++) {
            final String id = tIds[i];
            themeRow.addView(chip(tNames[i], id.equals(theme), v -> {
                theme = id;
                drawOptions();
                applyLook();
            }));
        }
        faceRow.removeAllViews();
        for (int i = 0; i < StandByView.FACES.length; i++) {
            final int k = i;
            faceRow.addView(chip(T.t(StandByView.FACES[i]), i == face, v -> {
                face = k;
                drawOptions();
            }));
        }
        cityBox.setVisibility("cinema".equals(theme) ? View.VISIBLE : View.GONE);
        cityState.setText(city.isEmpty() ? T.t("No place set — the weather stays hidden") : "✓ " + city);
        styleRow.removeAllViews();
        String[] names = {T.t("Bold"), T.t("Thin"), T.t("Classic")};
        for (int i = 0; i < STYLES.length; i++) {
            final String st = STYLES[i];
            boolean on = st.equals(style);
            TextView c = Ui.text(this, 13, on ? Color.WHITE : Ui.TEXT, on);
            c.setText(names[i]);
            c.setPadding(dp(11), dp(6), dp(11), dp(6));
            c.setBackground(on ? Ui.card(this, 0xFF7C3AED, 0, 14) : Ui.card(this, 0xFF262A35, 0, 14));
            c.setOnClickListener(v -> {
                style = st;
                drawOptions();
                applyLook();
            });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2);
            l.setMargins(dp(5), 0, 0, 0);
            styleRow.addView(c, l);
        }
        colorRow.removeAllViews();
        for (final String hex : COLORS) {
            boolean on = hex.equalsIgnoreCase(color);
            View d = new View(this);
            d.setBackground(Ui.card(this, Color.parseColor(hex), on ? 0xFF7C3AED : 0x33FFFFFF, 14));
            d.setContentDescription(hex);
            d.setOnClickListener(v -> {
                color = hex;
                drawOptions();
                applyLook();
            });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(on ? 30 : 26), dp(on ? 30 : 26));
            l.setMargins(dp(8), 0, 0, 0);
            colorRow.addView(d, l);
        }
    }

    private TextView chip(String label, boolean on, View.OnClickListener l) {
        TextView c = Ui.text(this, 13, on ? Color.WHITE : Ui.TEXT, on);
        c.setText(label);
        c.setPadding(dp(11), dp(6), dp(11), dp(6));
        c.setBackground(on ? Ui.card(this, 0xFF7C3AED, 0, 14) : Ui.card(this, 0xFF262A35, 0, 14));
        c.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(5), 0, 0, 0);
        c.setLayoutParams(lp);
        return c;
    }

    /** Weather place by name (Open-Meteo geocoding, on this phone). */
    private void findCity() {
        final String q = cityIn.getText().toString().trim();
        if (q.isEmpty()) return;
        cityState.setText(T.t("Looking for") + " " + q + "…");
        new Thread(() -> {
            String msg;
            try {
                JSONObject o = new JSONObject(new String(Net.fetch("https://geocoding-api.open-meteo.com/v1/search?count=1&name="
                        + Uri.encode(q), 200_000).data, "UTF-8"));
                org.json.JSONArray r = o.optJSONArray("results");
                if (r == null || r.length() == 0) msg = T.t("Not found — try the nearest big city");
                else {
                    JSONObject c = r.getJSONObject(0);
                    lat = String.valueOf(c.getDouble("latitude"));
                    lon = String.valueOf(c.getDouble("longitude"));
                    city = c.optString("name") + (c.optString("admin1").isEmpty() ? "" : ", " + c.optString("admin1"));
                    msg = "✓ " + city + " — " + T.t("sent with Set on TV");
                }
            } catch (Throwable e) {
                msg = T.t("No internet on the phone?");
            }
            final String m = msg;
            main.post(() -> cityState.setText(m));
        }).start();
    }

    /** The preview follows the choices: clock font / colour, dim. */
    private void applyLook() {
        boolean cin = "cinema".equals(theme) && !forIdle;      // the idle picture always has the big clock
        centreClock.setVisibility(cin ? View.GONE : View.VISIBLE);
        wallDock.setVisibility(cin ? View.GONE : View.VISIBLE);
        cinemaTop.setVisibility(cin ? View.VISIBLE : View.GONE);
        cinemaDock.setVisibility(cin ? View.VISIBLE : View.GONE);
        if (forIdle) wallDock.setVisibility(View.GONE);       // idle: no apps, only the clock
        int c = Color.parseColor(color);
        pClock.setTextColor(c);
        pDate.setTextColor(c);
        pClock.setTypeface("thin".equals(style) ? Typeface.create("sans-serif-thin", Typeface.NORMAL)
                : "classic".equals(style) ? Typeface.SERIF : Typeface.create("sans-serif", Typeface.BOLD));
        photo.setColorFilter(dim <= 0 ? null : new android.graphics.PorterDuffColorFilter(
                Color.argb(dim * 255 / 100, 0, 0, 0), android.graphics.PorterDuff.Mode.SRC_ATOP));
        fgView.setColorFilter(photo.getColorFilter());
    }

    // ================================================================== the photo

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri u = data.getData();
        status.setText(T.t("Opening the photo…"));
        new Thread(() -> {
            Bitmap b = decode(this, u, 3000);
            main.post(() -> {
                if (b == null) {
                    status.setText(T.t("Couldn't open that photo"));
                    return;
                }
                src = b;
                cx = cy = 0.5f;
                zoom = 1f;
                hint.setVisibility(View.GONE);
                placePhoto();
                status.setText(T.t("Drag and pinch until it looks right, then Set on TV"));
                refreshFg();
            });
        }).start();
    }

    /** Decoded, no bigger than max px, turned upright (camera EXIF). */
    static Bitmap decode(Context c, Uri u, int max) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = c.getContentResolver().openInputStream(u)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            int s = 1;
            while (Math.max(o.outWidth, o.outHeight) / s > max) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b;
            try (InputStream in = c.getContentResolver().openInputStream(u)) {
                b = BitmapFactory.decodeStream(in, null, o);
            }
            if (b == null) return null;
            int rot = 0;
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                try (InputStream in = c.getContentResolver().openInputStream(u)) {
                    android.media.ExifInterface ex = new android.media.ExifInterface(in);
                    int or = ex.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
                    rot = or == 6 ? 90 : or == 3 ? 180 : or == 8 ? 270 : 0;
                } catch (Throwable ignored) {
                }
            }
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                if (r != b) b.recycle();
                b = r;
            }
            return b;
        } catch (Throwable e) {
            return null;
        }
    }

    /** The part of the photo the TV shows (16:9), in photo pixels. */
    private RectF frame() {
        float w = src.getWidth(), h = src.getHeight();
        float bw, bh;
        if (w / h > 16f / 9f) {
            bh = h;
            bw = h * 16f / 9f;
        } else {
            bw = w;
            bh = w * 9f / 16f;
        }
        bw /= zoom;
        bh /= zoom;
        float x = cx * w - bw / 2, y = cy * h - bh / 2;
        x = Math.max(0, Math.min(w - bw, x));
        y = Math.max(0, Math.min(h - bh, y));
        cx = (x + bw / 2) / w;
        cy = (y + bh / 2) / h;
        return new RectF(x, y, x + bw, y + bh);
    }

    private void placePhoto() {
        if (src == null || preview.getWidth() == 0) return;
        RectF f = frame();
        float s = preview.getWidth() / f.width();
        Matrix m = new Matrix();
        m.postTranslate(-f.left, -f.top);
        m.postScale(s, s);
        photo.setImageBitmap(src);
        photo.setImageMatrix(m);
    }

    private void touch() {
        final ScaleGestureDetector sg = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoom = Math.max(1f, Math.min(4f, zoom * d.getScaleFactor()));
                placePhoto();
                return true;
            }
        });
        final float[] last = new float[2];
        preview.setOnTouchListener((v, e) -> {
            if (src == null) return false;
            v.getParent().requestDisallowInterceptTouchEvent(true);   // the page doesn't scroll while moving the photo
            sg.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    last[0] = e.getX();
                    last[1] = e.getY();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!sg.isInProgress() && e.getPointerCount() == 1) {
                        RectF f = frame();
                        float s = f.width() / preview.getWidth();
                        cx -= (e.getX() - last[0]) * s / src.getWidth();
                        cy -= (e.getY() - last[1]) * s / src.getHeight();
                        placePhoto();
                    }
                    last[0] = e.getX();
                    last[1] = e.getY();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    refreshFg();
                    break;
            }
            return true;
        });
    }

    /** The TV picture: the 16:9 frame at w×h. */
    private Bitmap render(int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        RectF f = frame();
        new Canvas(out).drawBitmap(src, new Rect(Math.round(f.left), Math.round(f.top), Math.round(f.right), Math.round(f.bottom)),
                new Rect(0, 0, w, h), new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /**
     * The person cut out of the TV picture (null: nobody found / no AI). Background thread.
     * The AI runs on a ≤960-wide copy; DepthMatte then snaps its rough mask to the photo's real edges at full
     * size and gives the rim the person's own colours (no halo of the old background over the clock).
     */
    private static Bitmap personLayer(Bitmap pic) {
        int w = pic.getWidth(), h = pic.getHeight();
        int lw = Math.min(w, 960), lh = Math.max(1, Math.round(h * (float) lw / w));
        Bitmap low = lw == w ? pic : Bitmap.createScaledBitmap(pic, lw, lh, true);
        float[] conf = StickerCut.aiConfidence(low);
        if (conf == null) return null;
        int[] lpx = new int[lw * lh];
        low.getPixels(lpx, 0, lw, 0, 0, lw, lh);
        int[] px = new int[w * h];
        pic.getPixels(px, 0, w, 0, 0, w, h);
        int[] cut;
        try {
            cut = DepthMatte.cutout(conf, lpx, lw, lh, px, w, h);
        } catch (OutOfMemoryError oom) {                          // very old phone: the simple soft edge
            int[] a = StickerCut.aiMask(pic);
            if (a == null) return null;
            a = StickerCut.soften(a, w, h);
            for (int i = 0; i < px.length; i++) px[i] = (px[i] & 0x00FFFFFF) | (a[i] << 24);
            cut = px;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(cut, 0, w, 0, 0, w, h);
        return out;
    }

    /** Depth effect preview: cut the person out of the framed photo (small, quick). */
    private void refreshFg() {
        final int tok = ++fgToken;
        if (!depth || src == null) {
            fgView.setImageDrawable(null);
            return;
        }
        final Bitmap small = render(640, 360);
        new Thread(() -> {
            Bitmap fg = personLayer(small);
            main.post(() -> {
                if (tok != fgToken) return;
                fgPreview = fg;
                fgView.setImageBitmap(fg);
                if (fg == null) status.setText(T.t("No person found in this photo — the depth effect needs a person"));
            });
        }).start();
    }

    // ================================================================== to the TV

    private void sendToTv() {
        if (ip == null || ip.isEmpty()) {
            toast(T.t("Connect to your TV first (ZH Remote)"));
            return;
        }
        Store.putStr("tvw_style", style);
        Store.putStr("tvw_color", color);
        Store.putBool("tvw_depth", depth);
        Store.putInt("tvw_dim", dim);
        Store.putStr("tvw_theme", theme);
        Store.putInt("tvw_face", face);
        send.setEnabled(false);
        status.setText(T.t("Sending to the TV…"));
        new Thread(() -> {
            String msg;
            try {
                boolean depthSent = false;
                if (src != null) {                            // no new photo: only the theme / settings change
                    Bitmap pic = render(1920, 1080);
                    ByteArrayOutputStream jpg = new ByteArrayOutputStream();
                    pic.compress(Bitmap.CompressFormat.JPEG, 88, jpg);
                    JSONObject r = TvClient.upload(ip, "/wallpaper?part=" + (forIdle ? "idle_bg" : "bg"), "wall.jpg", jpg.toByteArray());
                    if (!r.optBoolean("ok", true) && r.has("error")) throw new Exception(r.optString("error"));
                }
                if (depth && src != null) {
                    Bitmap full = render(1920, 1080);             // same size as the picture: edges line up exactly
                    Bitmap fg = personLayer(full);
                    if (fg != null) {
                        ByteArrayOutputStream png = new ByteArrayOutputStream();
                        fg.compress(Bitmap.CompressFormat.PNG, 100, png);
                        TvClient.upload(ip, "/wallpaper?part=" + (forIdle ? "idle_fg" : "fg"), "wall_fg.png", png.toByteArray());
                        depthSent = true;
                    }
                }
                Map<String, String> p = new HashMap<>();
                p.put("style", style);
                p.put("color", color);
                p.put("dim", String.valueOf(dim));
                if (src != null || !depth) p.put(forIdle ? "idle_depth" : "depth", depthSent ? "1" : "0");
                p.put("layout", theme);
                p.put("face", String.valueOf(face));
                if (!lat.isEmpty()) {
                    p.put("lat", lat);
                    p.put("lon", lon);
                    p.put("city", city);
                }
                TvClient.post(ip, "/wallcfg", p);
                msg = T.t(forIdle ? "Done — the idle clock on the TV has your picture" : "Done — ZH Home on the TV is updated")
                        + (depth && src != null && !depthSent ? " (" + T.t("no person found, so no depth effect") + ")" : "");
            } catch (TvClient.AuthNeeded e) {
                msg = T.t("Pair this phone with the TV first: ZH Remote → enter the PIN shown on the TV");
            } catch (Throwable e) {
                msg = T.t("Couldn't reach the TV — same Wi-Fi? Is ZH Play running on it?") + " (" + e.getMessage() + ")";
            }
            final String m = msg;
            main.post(() -> {
                send.setEnabled(true);
                status.setText(m);
                toast(m);
            });
        }).start();
    }

    private void removeFromTv() {
        if (ip == null || ip.isEmpty()) {
            toast(T.t("Connect to your TV first (ZH Remote)"));
            return;
        }
        final boolean idle = forIdle;
        new UiDialog(this).setTitle(T.t(idle ? "Remove the idle picture from the TV?" : "Remove the wallpaper from the TV?"))
                .setPositiveButton(T.t("Remove"), (d, w) -> new Thread(() -> {
                    String m;
                    try {
                        Map<String, String> p = new HashMap<>();
                        p.put(idle ? "idle_clear" : "clear", "1");
                        TvClient.post(ip, "/wallcfg", p);
                        m = T.t("Wallpaper removed");
                    } catch (Throwable e) {
                        m = T.t("Couldn't reach the TV");
                    }
                    final String mm = m;
                    main.post(() -> toast(mm));
                }).start()).setNegativeButton(T.t("Cancel"), null).show();
    }

    /** The TV's current choices (style, colour, dim, depth), so the screen starts where the TV is. */
    private void loadFromTv() {
        if (ip == null || ip.isEmpty()) {
            status.setText(T.t("Connect to your TV first (ZH Remote), then come back here"));
            return;
        }
        new Thread(() -> {
            try {
                JSONObject o = TvClient.post(ip, "/wallcfg", new HashMap<>());
                if (!o.has("style")) return;
                main.post(() -> {
                    style = o.optString("style", style);
                    color = o.optString("color", color);
                    dim = o.optInt("dim", dim);
                    depth = o.optBoolean("depth", depth);
                    theme = o.optString("layout", theme);
                    face = o.optInt("face", face);
                    if (!o.optString("city").isEmpty()) city = o.optString("city");
                    if (o.has("x_kw")) {
                        xKw = o.optBoolean("x_kw", true);
                        xNp = o.optBoolean("x_np", true);
                        xTint = o.optBoolean("x_tint", true);
                        xKids = o.optBoolean("x_kids", false);
                        xLite = o.optString("x_lite", "auto");
                        xStart = o.optString("x_start", "apps");
                        xClick = o.optString("x_click", "tv");
                        xIdle = o.optInt("x_idle", 5);
                        xSleep = o.optString("x_sleep", "");
                        drawExtras();
                        lClock = o.optInt("x_lay_clock", 100);
                        lClockX = o.optString("x_lay_clock_x", "center");
                        lClockY = o.optInt("x_lay_clock_y", 0);
                        lTiles = o.optInt("x_lay_tiles", 100);
                        lCards = o.optInt("x_lay_cards", 100);
                        lDockY = o.optInt("x_lay_dock_y", 0);
                        lHero = o.optString("x_lay_hero", "clock");
                        drawLayout();
                    }
                    depthSw.setChecked(depth);
                    dimBar.setProgress(dim);
                    drawOptions();
                    applyLook();
                });
            } catch (Throwable ignored) {
                // older ZH Play on the TV: the defaults stay
            }
        }).start();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void toast(String s) {
        UiKit.makeToast(this, s, Toast.LENGTH_LONG).show();
    }
}
