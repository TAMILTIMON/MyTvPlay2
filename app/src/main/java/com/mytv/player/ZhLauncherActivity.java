package com.mytv.player;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ZH Home — a calm home screen for the TV (idea from TV Detox): the clock, your favourite apps,
 * Continue watching, ZH Play, HDMI inputs, every app and the TV's settings. Nothing else: no ads, no rows
 * of suggestions. Remote-first (D-pad focus, Menu / hold OK for options).
 *
 * Becomes the TV's home screen when chosen as the default Home app, or — on TVs whose own home screen
 * can't be replaced (Google TV, PatchWall…) — with the "Home button helper" (ZH Play's accessibility
 * service opens ZH Home whenever the TV's own home screen comes up).
 */
public class ZhLauncherActivity extends Activity {

    // ------------------------------------------------------------------ settings (Store keys)
    static final String K_FAVS = "zh_home_favs";          // pkg|pkg|…  (order = row order)
    static final String K_HIDDEN = "zh_home_hidden";      // pkg|pkg|…
    static final String K_REDIRECT = "zh_home_redirect";  // Home button helper on/off
    static final String K_LAYOUT = "zh_home_layout";      // "wall" (Theme 1) · "cinema" (Theme 2) · "full"

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Map<String, Drawable> art = new HashMap<>();

    private ScrollView scroll;
    private FrameLayout root, wallView;
    private boolean fullView;                             // Wallpaper layout: "All apps" shows the full screen
    private Bitmap bgBmp, fgBmp;
    private String loadedVer = "";
    private static java.lang.ref.WeakReference<ZhLauncherActivity> live;
    private LinearLayout column;
    private TextView clock, date, net;
    private View firstTile;
    private boolean showHidden;

    /** An app the home screen can open. */
    static final class AppEntry {
        String pkg, label;
        ComponentName comp;
        boolean tvApp;                                    // has a TV (leanback) entry
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.apply(this, true);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        live = new java.lang.ref.WeakReference<>(this);
        root = new FrameLayout(this);
        GradientDrawable bgd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF0B1020, 0xFF0A0D16, 0xFF120B1E});
        root.setBackground(bgd);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setSmoothScrollingEnabled(true);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(48), dp(28), dp(48), dp(40));
        scroll.addView(column);
        root.addView(scroll);
        wallView = new FrameLayout(this);
        root.addView(wallView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        fromSetup(getIntent());
        render();
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(pkgs, pf);
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        tf.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        registerReceiver(tick, tf);
    }

    @Override
    protected void onResume() {
        super.onResume();
        HomeHelper.launched();
        updateClock();
        render();                                          // Continue watching / favourites may have changed
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        HomeHelper.launched();
        if (fromSetup(i)) render();
        if (fullView) {                                   // Home while in All apps: back to the wallpaper
            fullView = false;
            render();
        }
        // Home pressed while already here: back to the top, first favourite
        scroll.smoothScrollTo(0, 0);
        if (firstTile != null) firstTile.requestFocus();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(pkgs);
            unregisterReceiver(tick);
        } catch (Throwable ignored) {
        }
        bg.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (panel != null) {                              // control panel open: Back closes it
            closePanel();
            return;
        }
        if (fullView) {                                   // All apps → back to the wallpaper
            fullView = false;
            render();
            return;
        }
        // this IS home: Back only goes to the top
        scroll.smoothScrollTo(0, 0);
        if (firstTile != null) firstTile.requestFocus();
    }

    /**
     * Setup from a computer (the TV Detox .bat), e.g.
     *   am start -n com.tamil.castplay/com.mytv.player.ZhLauncherActivity --es apps a.b,c.d --ez helper true
     * apps = favourites in this order · helper = Home button helper on / off.
     */
    private boolean fromSetup(Intent i) {
        if (i == null) return false;
        boolean changed = false;
        String apps = i.getStringExtra("apps");
        if (apps != null) {
            List<String> l = new ArrayList<>();
            for (String p : apps.split("[,|\\s]+")) if (!p.trim().isEmpty() && !l.contains(p.trim())) l.add(p.trim());
            saveList(K_FAVS, l);
            i.removeExtra("apps");
            changed = true;
        }
        if (i.hasExtra("helper")) {
            Store.putBool(K_REDIRECT, i.getBooleanExtra("helper", false));
            i.removeExtra("helper");
            changed = true;
        }
        return changed;
    }

    private final BroadcastReceiver pkgs = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String p = i.getData() == null ? null : i.getData().getSchemeSpecificPart();
            if (p != null) art.remove(p);
            main.postDelayed(ZhLauncherActivity.this::render, 600);
        }
    };

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateClock();
        }
    };

    // ================================================================== building the screen

    static boolean wallLayout() {
        return !"full".equals(Store.getStr(K_LAYOUT, "wall"));
    }

    /** The Wallpaper layout (default) or the full scrolling screen. */
    void render() {
        if (wallLayout() && !fullView) {
            scroll.setVisibility(View.GONE);
            wallView.setVisibility(View.VISIBLE);
            if (cinema()) buildCinema();
            else buildWall();
        } else {
            wallView.setVisibility(View.GONE);
            wallView.removeAllViews();
            scroll.setVisibility(View.VISIBLE);
            build();
        }
    }

    /** Your photo full-screen, the clock centred at the top (iPhone-like), apps on a frosted bar at the bottom. */
    private void buildWall() {
        View had = getCurrentFocus();
        Object hadTag = had == null ? null : had.getTag();
        wallView.removeAllViews();
        firstTile = null;

        // ---- the photo (or a calm sky when none is set yet)
        String ver = Store.getStr(Wall.K_VER, "0");
        if (!ver.equals(loadedVer)) {
            loadedVer = ver;
            int maxW = Math.max(1280, getResources().getDisplayMetrics().widthPixels);
            bgBmp = Wall.load(Wall.file(this, false), maxW);
            fgBmp = Store.getBool(Wall.K_DEPTH, false) ? Wall.load(Wall.file(this, true), maxW) : null;
        }
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (bgBmp != null) bg.setImageBitmap(bgBmp);
        else bg.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF3B4D74, 0xFF6B5A7E, 0xFFC98A6B, 0xFF2B2A35}));
        wallView.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        int dim = Store.getInt(Wall.K_DIM, 20);
        if (dim > 0) {
            View d = new View(this);
            d.setBackgroundColor(Color.argb(Math.min(204, dim * 255 / 100), 0, 0, 0));
            wallView.addView(d, new FrameLayout.LayoutParams(-1, -1));
        }
        View topFade = new View(this);                    // keeps the clock readable on bright photos
        topFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x61000000, 0x00000000}));
        wallView.addView(topFade, new FrameLayout.LayoutParams(-1, dp(220), Gravity.TOP));
        View botFade = new View(this);
        botFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0x8C000000, 0x00000000}));
        wallView.addView(botFade, new FrameLayout.LayoutParams(-1, dp(240), Gravity.BOTTOM));

        // ---- network, top right
        net = Ui.text(this, 13, 0xD9FFFFFF, false);
        net.setCompoundDrawablePadding(dp(6));
        FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        nl.setMargins(0, dp(22), dp(32), 0);
        wallView.addView(net, nl);

        // ---- the clock, centred
        LinearLayout ck = new LinearLayout(this);
        ck.setOrientation(LinearLayout.VERTICAL);
        ck.setGravity(Gravity.CENTER_HORIZONTAL);
        int col = Wall.color();
        date = Ui.text(this, 20, col, false);
        date.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        date.setShadowLayer(dp(9), 0, dp(1), 0x59000000);
        clock = Ui.text(this, 128, col, false);
        clock.setIncludeFontPadding(false);
        clock.setTypeface(Wall.typeface());
        if (!"thin".equals(Store.getStr(Wall.K_STYLE, "bold"))) clock.setLetterSpacing(-0.03f);
        clock.setShadowLayer(dp(14), 0, dp(2), 0x59000000);
        ck.addView(date);
        ck.addView(clock);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        cl.topMargin = dp(36);
        wallView.addView(ck, cl);

        // ---- depth effect: the person drawn again, in front of the clock
        if (fgBmp != null) {
            ImageView fg = new ImageView(this);
            fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fg.setImageBitmap(fgBmp);
            wallView.addView(fg, new FrameLayout.LayoutParams(-1, -1));
        }

        // ---- frosted bar: favourites
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setGravity(Gravity.CENTER_HORIZONTAL);
        dock.setClipChildren(false);
        LinearLayout bar = new LinearLayout(this);
        bar.setClipChildren(false);
        bar.setPadding(dp(12), dp(12), dp(12), dp(12));
        bar.setBackground(Ui.card(this, 0x7012141C, 0x24FFFFFF, 22));
        List<AppEntry> apps = apps(this);
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();
        for (AppEntry a : apps) if (!byPkg.containsKey(a.pkg)) byPkg.put(a.pkg, a);
        int n = 0;
        for (String pk : favs(byPkg)) {
            AppEntry a = byPkg.get(pk);
            if (a == null) continue;
            if (n >= 7) break;
            n++;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(117), dp(66));
            lp.setMargins(n == 1 ? 0 : dp(12), 0, 0, 0);
            bar.addView(appTile(a, true), lp);
        }
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(n == 0 ? 117 : 66), dp(66));
        al.setMargins(n == 0 ? 0 : dp(12), 0, 0, 0);
        bar.addView(addTile(), al);
        dock.addView(bar);

        // ---- small pills: continue · inputs · all apps · settings
        LinearLayout chips = new LinearLayout(this);
        chips.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams chl = new LinearLayout.LayoutParams(-2, -2);
        chl.topMargin = dp(12);
        Store.Watch w0 = null;
        try {
            for (Store.Watch w : Store.history()) {
                if (Broadcast.fromBroadcast(w.t) || w.len <= 0 || w.pos <= 0 || w.pos > w.len - 60000) continue;
                w0 = w;
                break;
            }
        } catch (Throwable ignored) {
        }
        if (w0 != null) {
            final Store.Watch cw = w0;
            long left = Math.max(0, cw.len - cw.pos) / 60000;
            TextView c = chip(T.t("Continue") + ": " + cw.t + " · " + left + " " + T.t("min left"), "play", v -> {
                try {
                    startActivity(new Intent(this, LiveActivity.class).putExtra("url", cw.u).putExtra("open", "player").putExtra("title", cw.t));
                } catch (Throwable e) {
                    toast(T.t("Couldn't open it"));
                }
            });
            c.setMaxWidth(dp(330));
            c.setTag("chip:cw");
            chips.addView(c);
        }
        final List<Object[]> ins = inputs();
        if (!ins.isEmpty()) {
            TextView c = chip(ins.size() == 1 ? (String) ins.get(0)[1] : T.t("Inputs"), "cable", v -> {
                if (ins.size() == 1) {
                    openInput((String) ins.get(0)[0]);
                    return;
                }
                String[] names = new String[ins.size()];
                for (int i = 0; i < names.length; i++) names[i] = (String) ins.get(i)[1];
                new UiDialog(this).setTitle(T.t("Inputs")).setItems(names, (d, i) -> openInput((String) ins.get(i)[0])).show();
            });
            c.setTag("chip:in");
            chips.addView(c);
        }
        TextView all = chip(T.t("All apps"), "layout-grid", v -> {
            fullView = true;
            render();
            scroll.scrollTo(0, 0);
        });
        all.setTag("chip:all");
        chips.addView(all);
        TextView set = chip(T.t("Settings"), "settings", v -> settingsMenu());
        set.setTag("chip:set");
        chips.addView(set);
        dock.addView(chips, chl);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dl.bottomMargin = dp(26);
        wallView.addView(dock, dl);

        updateClock();
        final Object want = hadTag;
        main.post(() -> {
            View f = want == null ? null : wallView.findViewWithTag(want);
            if (f != null) f.requestFocus();
            else if (firstTile != null) firstTile.requestFocus();
        });
    }

    // ================================================================== 🎬 Theme 2: Cinema

    static boolean cinema() {
        return "cinema".equals(Store.getStr(K_LAYOUT, "wall"));
    }

    private View panel;                                   // the control panel (open)
    private View glowView, pill;
    private TextView tagline, wxText;

    /** Brand colours for the glow; other apps get the average colour of their icon. */
    private static final Map<String, Integer> BRAND = new HashMap<>();
    /** One-liners above the focused logo (changeable later). */
    private static final Map<String, String> TAGS = new HashMap<>();

    static {
        BRAND.put("com.netflix.ninja", 0xFFE50914);
        BRAND.put("com.amazon.amazonvideo.livingroom", 0xFF1A98FF);
        BRAND.put("in.startv.hotstartvonly", 0xFF1F6FE0);
        BRAND.put("com.google.android.youtube.tv", 0xFFFF0033);
        BRAND.put("com.spotify.tv.android", 0xFF1DB954);
        BRAND.put("org.videolan.vlc", 0xFFFF8800);
        BRAND.put("com.mxtech.videoplayer.television", 0xFF2E7CF6);
        BRAND.put("com.mxtech.videoplayer.ad", 0xFF2E7CF6);
        BRAND.put("com.sonyliv", 0xFFE6B422);
        BRAND.put("com.graymatrix.did", 0xFF8230C6);
        TAGS.put("com.netflix.ninja", "Stories worth staying up for.");
        TAGS.put("com.amazon.amazonvideo.livingroom", "Movies, originals and more.");
        TAGS.put("in.startv.hotstartvonly", "Cricket, shows and movies.");
        TAGS.put("com.google.android.youtube.tv", "Watch anything, any time.");
        TAGS.put("com.spotify.tv.android", "Music for every mood.");
        TAGS.put("org.videolan.vlc", "Plays every file you have.");
        TAGS.put("com.mxtech.videoplayer.television", "Your videos, smooth.");
        TAGS.put("com.mxtech.videoplayer.ad", "Your videos, smooth.");
    }

    /**
     * Cinema: your photo, the time and weather top-left, a pill top-right (opens the control panel), and app logos
     * floating at the bottom with no boxes — the focused one grows, its name appears, a line of text above and a
     * soft glow in the app's colour slides behind it. Down: Continue watching / All apps.
     */
    private void buildCinema() {
        View had = getCurrentFocus();
        Object hadTag = had == null ? null : had.getTag();
        wallView.removeAllViews();
        firstTile = null;
        panel = null;

        String ver = Store.getStr(Wall.K_VER, "0");
        if (!ver.equals(loadedVer)) {
            loadedVer = ver;
            int maxW = Math.max(1280, getResources().getDisplayMetrics().widthPixels);
            bgBmp = Wall.load(Wall.file(this, false), maxW);
            fgBmp = Store.getBool(Wall.K_DEPTH, false) ? Wall.load(Wall.file(this, true), maxW) : null;
        }
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (bgBmp != null) bg.setImageBitmap(bgBmp);
        else bg.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF141A2B, 0xFF0B0D14, 0xFF1D1030}));
        wallView.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        int dim = Store.getInt(Wall.K_DIM, 20);
        if (dim > 0) {
            View d = new View(this);
            d.setBackgroundColor(Color.argb(Math.min(204, dim * 255 / 100), 0, 0, 0));
            wallView.addView(d, new FrameLayout.LayoutParams(-1, -1));
        }
        View topFade = new View(this);
        topFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x80000000, 0x00000000}));
        wallView.addView(topFade, new FrameLayout.LayoutParams(-1, dp(170), Gravity.TOP));
        View botFade = new View(this);
        botFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xE6000000, 0x99000000, 0x00000000}));
        wallView.addView(botFade, new FrameLayout.LayoutParams(-1, dp(300), Gravity.BOTTOM));
        if (fgBmp != null) {                              // depth layer works here too (the person over the fades)
            ImageView fg = new ImageView(this);
            fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fg.setImageBitmap(fgBmp);
            wallView.addView(fg, new FrameLayout.LayoutParams(-1, -1));
        }

        // ---- top-left: time + weather
        LinearLayout tl = new LinearLayout(this);
        tl.setGravity(Gravity.CENTER_VERTICAL);
        clock = Ui.text(this, 46, Color.WHITE, false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clock.setIncludeFontPadding(false);
        clock.setShadowLayer(dp(8), 0, dp(1), 0x66000000);
        tl.addView(clock);
        wxText = Ui.text(this, 17, 0xE6FFFFFF, false);
        wxText.setCompoundDrawablePadding(dp(6));
        wxText.setPadding(dp(18), dp(4), 0, 0);
        wxText.setShadowLayer(dp(6), 0, dp(1), 0x66000000);
        tl.addView(wxText);
        date = Ui.text(this, 1, 0, false);                // (no date on this theme)
        date.setVisibility(View.GONE);
        net = Ui.text(this, 1, 0, false);
        net.setVisibility(View.GONE);
        FrameLayout.LayoutParams tll = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        tll.setMargins(dp(44), dp(30), 0, 0);
        wallView.addView(tl, tll);
        showWeather();
        ZhWeather.refresh(this::showWeather);

        // ---- top-right: the pill
        LinearLayout pl = new LinearLayout(this);
        pl.setGravity(Gravity.CENTER_VERTICAL);
        pl.setPadding(dp(5), dp(5), dp(16), dp(5));
        pl.setFocusable(true);
        pl.setClickable(true);
        pl.setTag("pill");
        pl.setBackground(Ui.card(this, 0x8C1A1D26, 0x33FFFFFF, 22));
        TextView av = Ui.text(this, 14, Color.WHITE, true);
        String who = "";
        try {
            who = Auth.name();
        } catch (Throwable ignored) {
        }
        if (who == null || who.trim().isEmpty()) who = "ZH Home";
        av.setText(who.trim().substring(0, 1).toUpperCase(Locale.getDefault()));
        av.setGravity(Gravity.CENTER);
        av.setBackground(Ui.card(this, 0xFF7C3AED, 0, 15));
        pl.addView(av, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView nm = Ui.text(this, 14, Color.WHITE, false);
        nm.setText(who.trim().split(" ")[0]);
        nm.setPadding(dp(9), 0, 0, 0);
        pl.addView(nm);
        pl.setOnFocusChangeListener((v, has) -> {
            v.setBackground(Ui.card(this, has ? 0xF2FFFFFF : 0x8C1A1D26, has ? Color.WHITE : 0x33FFFFFF, 22));
            nm.setTextColor(has ? 0xFF111111 : Color.WHITE);
        });
        pl.setOnClickListener(v -> openPanel());
        FrameLayout.LayoutParams pll = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        pll.setMargins(0, dp(32), dp(40), 0);
        wallView.addView(pl, pll);
        pill = pl;
        pill.setId(View.generateViewId());

        // ---- bottom: glow, tagline, floating logos, name, links
        FrameLayout bottom = new FrameLayout(this);
        bottom.setClipChildren(false);
        glowView = new View(this);
        GradientDrawable gd = new GradientDrawable();
        gd.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        gd.setGradientRadius(dp(150));
        gd.setColors(new int[]{0x667C3AED, 0x00000000});
        glowView.setBackground(gd);
        bottom.addView(glowView, new FrameLayout.LayoutParams(dp(320), dp(200), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        tagline = Ui.text(this, 18, 0xE6FFFFFF, false);
        tagline.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        tagline.setShadowLayer(dp(6), 0, dp(1), 0x99000000);
        tagline.setGravity(Gravity.CENTER);
        col.addView(tagline, new LinearLayout.LayoutParams(-2, -2));
        final LinearLayout dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setClipChildren(false);
        dock.setPadding(dp(10), dp(14), dp(10), dp(4));
        col.addView(dock);
        final TextView appName = Ui.text(this, 12, 0xCCFFFFFF, false);
        appName.setLetterSpacing(0.12f);
        appName.setGravity(Gravity.CENTER);
        col.addView(appName, new LinearLayout.LayoutParams(-2, dp(20)));

        List<AppEntry> apps = apps(this);
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();
        for (AppEntry a : apps) if (!byPkg.containsKey(a.pkg)) byPkg.put(a.pkg, a);
        final List<View> logos = new ArrayList<>();
        int n = 0;
        for (String pk : favs(byPkg)) {
            final AppEntry a = byPkg.get(pk);
            if (a == null) continue;
            if (n >= 8) break;
            n++;
            final ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setFocusable(true);
            iv.setClickable(true);
            iv.setTag("logo:" + a.pkg);
            iv.setContentDescription(a.label);
            iv.setId(View.generateViewId());
            Drawable d = art.get("icon:" + a.pkg);
            if (d != null) iv.setImageDrawable(d);
            else bg.post(() -> bgLoadIcon(a, iv));
            iv.setOnClickListener(v -> openApp(a));
            iv.setOnLongClickListener(v -> {
                appMenu(a);
                return true;
            });
            iv.setOnKeyListener((v, code, e) -> {
                if (code == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP) {
                    appMenu(a);
                    return true;
                }
                return false;
            });
            iv.setOnFocusChangeListener((v, has) -> {
                v.animate().scaleX(has ? 1.32f : 1f).scaleY(has ? 1.32f : 1f).alpha(has ? 1f : 0.72f).setDuration(160).start();
                if (!has) return;
                appName.setText(a.label.toUpperCase(Locale.getDefault()));
                appName.setAlpha(0f);
                appName.animate().alpha(1f).setDuration(220).start();
                String tg = Store.getStr("zh_tag_" + a.pkg, TAGS.containsKey(a.pkg) ? T.t(TAGS.get(a.pkg)) : "");
                tagline.setText(tg);
                tagline.setAlpha(0f);
                tagline.animate().alpha(1f).setDuration(260).start();
                int[] loc = new int[2], bl = new int[2];
                v.getLocationOnScreen(loc);
                bottom.getLocationOnScreen(bl);
                float target = loc[0] - bl[0] + v.getWidth() / 2f - bottom.getWidth() / 2f;
                glowView.animate().translationX(target).setDuration(260).start();
                int col0 = brand(a);
                ((GradientDrawable) glowView.getBackground()).setColors(new int[]{(col0 & 0x00FFFFFF) | 0x73000000, 0x00000000});
            });
            iv.setAlpha(0.72f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(58), dp(58));
            lp.setMargins(n == 1 ? 0 : dp(34), 0, 0, 0);
            dock.addView(iv, lp);
            logos.add(iv);
            if (firstTile == null) firstTile = iv;
        }
        // Left / Right loop around the dock; Up goes to the pill
        for (int i = 0; i < logos.size(); i++) {
            View v = logos.get(i);
            v.setNextFocusLeftId(logos.get((i - 1 + logos.size()) % logos.size()).getId());
            v.setNextFocusRightId(logos.get((i + 1) % logos.size()).getId());
            v.setNextFocusUpId(pill.getId());
        }

        LinearLayout links = new LinearLayout(this);
        links.setGravity(Gravity.CENTER);
        links.setPadding(0, dp(8), 0, 0);
        Store.Watch w0 = null;
        try {
            for (Store.Watch w : Store.history()) {
                if (Broadcast.fromBroadcast(w.t) || w.len <= 0 || w.pos <= 0 || w.pos > w.len - 60000) continue;
                w0 = w;
                break;
            }
        } catch (Throwable ignored) {
        }
        if (w0 != null) {
            final Store.Watch cw = w0;
            long left = Math.max(0, cw.len - cw.pos) / 60000;
            TextView c = link(T.t("Continue") + " " + cw.t + " · " + left + " " + T.t("min left"), v -> {
                try {
                    startActivity(new Intent(this, LiveActivity.class).putExtra("url", cw.u).putExtra("open", "player").putExtra("title", cw.t));
                } catch (Throwable e) {
                    toast(T.t("Couldn't open it"));
                }
            });
            c.setMaxWidth(dp(380));
            c.setTag("link:cw");
            links.addView(c);
        }
        TextView all = link(T.t("All apps"), v -> {
            fullView = true;
            render();
            scroll.scrollTo(0, 0);
        });
        all.setTag("link:all");
        links.addView(all);
        if (logos.isEmpty()) {
            TextView add = link(T.t("Add favourite apps"), v -> pickFavourite());
            links.addView(add);
            firstTile = add;
        }
        col.addView(links);
        bottom.addView(col, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        FrameLayout.LayoutParams bll = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bll.bottomMargin = dp(22);
        wallView.addView(bottom, bll);

        updateClock();
        final Object want = hadTag;
        main.post(() -> {
            View f = want == null ? null : wallView.findViewWithTag(want);
            if (f != null) f.requestFocus();
            else if (firstTile != null) firstTile.requestFocus();
        });
    }

    private TextView link(String label, View.OnClickListener l) {
        TextView t = Ui.text(this, 14, 0xB3FFFFFF, false);
        t.setText(label);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnFocusChangeListener((v, has) -> {
            ((TextView) v).setTextColor(has ? 0xFF111111 : 0xB3FFFFFF);
            v.setBackground(has ? Ui.card(this, 0xF2FFFFFF, 0, 16) : null);
        });
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(6), 0, dp(6), 0);
        t.setLayoutParams(lp);
        return t;
    }

    private void showWeather() {
        if (wxText == null) return;
        if (!ZhWeather.have) {
            wxText.setText("");
            wxText.setCompoundDrawables(null, null, null, null);
            return;
        }
        wxText.setText(ZhWeather.temp + "°C");
        wxText.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, ZhWeather.icon(), 20, 0xE6FFFFFF), null, null, null);
    }

    private void bgLoadIcon(final AppEntry a, final ImageView iv) {
        bg.execute(() -> {
            Drawable d = null;
            try {
                PackageManager pm = getPackageManager();
                d = a.comp != null ? pm.getActivityIcon(a.comp) : pm.getApplicationIcon(a.pkg);
            } catch (Throwable ignored) {
            }
            final Drawable dd = d;
            main.post(() -> {
                if (dd == null) return;
                art.put("icon:" + a.pkg, dd);
                iv.setImageDrawable(dd);
            });
        });
    }

    /** The app's colour: its brand colour, else the average colour of its icon. */
    private int brand(AppEntry a) {
        Integer b = BRAND.get(a.pkg);
        if (b != null) return b;
        if (a.pkg.equals(getPackageName())) return 0xFF7C3AED;
        try {
            Drawable d = art.get("icon:" + a.pkg);
            if (d == null) return 0xFF7C3AED;
            Bitmap bm = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(bm);
            d.setBounds(0, 0, 16, 16);
            d.draw(c);
            long r = 0, g = 0, bl = 0, n = 0;
            for (int y = 0; y < 16; y++)
                for (int x = 0; x < 16; x++) {
                    int p = bm.getPixel(x, y);
                    if (Color.alpha(p) < 128) continue;
                    int mx = Math.max(Color.red(p), Math.max(Color.green(p), Color.blue(p)));
                    int mn = Math.min(Color.red(p), Math.min(Color.green(p), Color.blue(p)));
                    if (mx - mn < 40) continue;                  // greys / white / black say nothing about the colour
                    r += Color.red(p);
                    g += Color.green(p);
                    bl += Color.blue(p);
                    n++;
                }
            return n == 0 ? 0xFF7C3AED : Color.rgb((int) (r / n), (int) (g / n), (int) (bl / n));
        } catch (Throwable e) {
            return 0xFF7C3AED;
        }
    }

    // ---------------------------------------------------------------- the control panel (from the pill)

    private void openPanel() {
        if (panel != null) return;
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> closePanel());
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(18));
        card.setBackground(Ui.card(this, 0xFF1E2128, 0x22FFFFFF, 26));
        card.setClickable(true);

        // header: time · setup · StandBy faces
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, 18, Color.WHITE, true);
        t.setText(new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm a", Locale.getDefault()).format(new Date()));
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(round("sliders-horizontal", T.t("ZH Home setup"), v -> {
            closePanel();
            HomeHelper.setupDialog(this);
        }));
        card.addView(head);

        // grid: StandBy (tall) | Wi-Fi / Bluetooth ; Inputs · Settings · All apps
        LinearLayout r1 = new LinearLayout(this);
        r1.setPadding(0, dp(12), 0, 0);
        View sb = ptile("clock", "StandBy", null, true, v -> {
            closePanel();
            startActivity(new Intent(this, StandByActivity.class));
        });
        r1.addView(sb, new LinearLayout.LayoutParams(dp(124), dp(124)));
        LinearLayout rc = new LinearLayout(this);
        rc.setOrientation(LinearLayout.VERTICAL);
        rc.setPadding(dp(10), 0, 0, 0);
        String[] ns = netState();
        rc.addView(ptile(ns[0], "Wi-Fi", ns[1], false, v -> settings(Settings.ACTION_WIFI_SETTINGS)), new LinearLayout.LayoutParams(dp(196), dp(57)));
        View bt = ptile("bluetooth", "Bluetooth", btState(), false, v -> settings(Settings.ACTION_BLUETOOTH_SETTINGS));
        LinearLayout.LayoutParams btl = new LinearLayout.LayoutParams(dp(196), dp(57));
        btl.topMargin = dp(10);
        rc.addView(bt, btl);
        r1.addView(rc);
        card.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.setPadding(0, dp(10), 0, 0);
        final List<Object[]> ins = inputs();
        r2.addView(ptile("cable", T.t("Inputs"), null, false, v -> {
            closePanel();
            if (ins.isEmpty()) {
                settings(Settings.ACTION_SETTINGS);
                return;
            }
            String[] names = new String[ins.size()];
            for (int i = 0; i < names.length; i++) names[i] = (String) ins.get(i)[1];
            new UiDialog(this).setTitle(T.t("Inputs")).setItems(names, (d, i) -> openInput((String) ins.get(i)[0])).show();
        }), new LinearLayout.LayoutParams(dp(103), dp(78)));
        View st = ptile("settings", T.t("Settings"), null, false, v -> settings(Settings.ACTION_SETTINGS));
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(dp(103), dp(78));
        stl.leftMargin = dp(10);
        r2.addView(st, stl);
        View ap = ptile("layout-grid", T.t("All apps"), ram(), false, v -> {
            closePanel();
            fullView = true;
            render();
            scroll.scrollTo(0, 0);
        });
        LinearLayout.LayoutParams apl = new LinearLayout.LayoutParams(dp(104), dp(78));
        apl.leftMargin = dp(10);
        r2.addView(ap, apl);
        card.addView(r2);

        // round shortcuts, equal cells
        LinearLayout r3 = new LinearLayout(this);
        r3.setPadding(0, dp(14), 0, 0);
        String[][] sc = {{"mic", "Voice"}, {"cast", "Cast"}, {"moon", "Screensaver"}, {"monitor", "Display"}};
        for (final String[] s : sc) {
            FrameLayout cell = new FrameLayout(this);
            cell.addView(round(s[0], T.t(s[1]), v -> {
                closePanel();
                switch (s[1]) {
                    case "Voice":
                        try {
                            startActivity(new Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } catch (Throwable e) {
                            toast(T.t("No voice assistant on this TV"));
                        }
                        break;
                    case "Cast":
                        settings("android.settings.CAST_SETTINGS");
                        break;
                    case "Screensaver":
                        settings("android.settings.DREAM_SETTINGS");
                        break;
                    default:
                        settings(Settings.ACTION_DISPLAY_SETTINGS);
                }
            }), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            r3.addView(cell, new LinearLayout.LayoutParams(0, dp(52), 1));
        }
        card.addView(r3);

        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        cl.setMargins(0, dp(80), dp(40), 0);
        scrim.addView(card, cl);
        wallView.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        panel = scrim;
        sb.requestFocus();
    }

    private void closePanel() {
        if (panel == null) return;
        wallView.removeView(panel);
        panel = null;
        if (pill != null) pill.requestFocus();
    }

    /** A panel tile: icon, title, small second line; focused = solid white with dark text (no zoom). */
    private View ptile(String icon, String title, String sub, boolean big, View.OnClickListener l) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(big ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        t.setGravity(big ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        t.setPadding(dp(12), dp(8), dp(10), dp(8));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(Ui.card(this, 0xFF2C3039, 0, 18));
        final ImageView ic = new ImageView(this);
        ic.setImageDrawable(new UiKit.Icon(this, icon, big ? 34 : 20, Color.WHITE));
        t.addView(ic, new LinearLayout.LayoutParams(dp(big ? 40 : 24), dp(big ? 40 : 24)));
        final TextView tx = Ui.text(this, big ? 15 : 13, Color.WHITE, false);
        tx.setText(sub == null || sub.isEmpty() ? title : title + "\n" + sub);
        tx.setGravity(big ? Gravity.CENTER : Gravity.START);
        tx.setPadding(big ? 0 : dp(9), big ? dp(8) : 0, 0, 0);
        tx.setLineSpacing(0, 0.95f);
        if (sub != null && !sub.isEmpty()) {
            android.text.SpannableString ss = new android.text.SpannableString(title + "\n" + sub);
            ss.setSpan(new android.text.style.RelativeSizeSpan(0.8f), title.length() + 1, ss.length(), 0);
            ss.setSpan(new android.text.style.ForegroundColorSpan(0x99FFFFFF), title.length() + 1, ss.length(), 0);
            tx.setText(ss);
        }
        t.addView(tx);
        t.setOnFocusChangeListener((v, has) -> {
            v.setBackground(Ui.card(this, has ? 0xFFFFFFFF : 0xFF2C3039, 0, 18));
            ic.setImageDrawable(new UiKit.Icon(this, icon, big ? 34 : 20, has ? 0xFF111111 : Color.WHITE));
            tx.setTextColor(has ? 0xFF111111 : Color.WHITE);
        });
        t.setOnClickListener(l);
        return t;
    }

    private View round(String icon, String label, View.OnClickListener l) {
        final ImageView b = new ImageView(this);
        b.setImageDrawable(new UiKit.Icon(this, icon, 20, Color.WHITE));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        b.setContentDescription(label);
        b.setBackground(Ui.card(this, 0xFF2C3039, 0, 22));
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(Ui.card(this, has ? 0xFFFFFFFF : 0xFF2C3039, 0, 22));
            b.setImageDrawable(new UiKit.Icon(this, icon, 20, has ? 0xFF111111 : Color.WHITE));
        });
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return b;
    }

    private void settings(String action) {
        try {
            startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable e2) {
                toast(T.t("This TV has no such settings screen"));
            }
        }
    }

    private String btState() {
        try {
            android.bluetooth.BluetoothAdapter b = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (b == null) return T.t("Not on this TV");
            return T.t(b.isEnabled() ? "On" : "Off");
        } catch (Throwable e) {
            return "";
        }
    }

    /** "used / total GB" of the TV's memory. */
    private String ram() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return String.format(Locale.US, "%.1f / %.1f GB", (mi.totalMem - mi.availMem) / 1073741824f, mi.totalMem / 1073741824f);
        } catch (Throwable e) {
            return "";
        }
    }

    /** A small frosted pill (Wallpaper layout). */
    private TextView chip(String label, String icon, View.OnClickListener l) {
        TextView b = Ui.text(this, 13, Color.WHITE, false);
        b.setText(label);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, icon, 14, Color.WHITE), null, null, null);
        b.setCompoundDrawablePadding(dp(7));
        b.setPadding(dp(14), 0, dp(16), 0);
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(Ui.card(this, 0x8012141C, 0x24FFFFFF, 17));
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(Ui.card(this, has ? 0xCC2A2E3A : 0x8012141C, has ? Color.WHITE : 0x24FFFFFF, 17));
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(120).start();
        });
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
        lp.setMargins(dp(5), 0, dp(5), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** Settings pill: the TV's settings screens and ZH Home setup. */
    private void settingsMenu() {
        final String[] acts = {Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS,
                Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS};
        String[] names = {T.t("Network"), "Bluetooth", T.t("Picture"), T.t("Sound"), T.t("All settings"), T.t("ZH Home setup")};
        new UiDialog(this).setTitle(T.t("Settings")).setItems(names, (d, i) -> {
            if (i == acts.length) {
                HomeHelper.setupDialog(this);
                return;
            }
            try {
                startActivity(new Intent(acts[i]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable e) {
                try {
                    startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable e2) {
                    toast(T.t("This TV has no such settings screen"));
                }
            }
        }).show();
    }

    private void build() {
        View had = getCurrentFocus();
        Object hadTag = had == null ? null : had.getTag();
        column.removeAllViews();
        firstTile = null;
        header();

        List<AppEntry> apps = apps(this);
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();
        for (AppEntry a : apps) if (!byPkg.containsKey(a.pkg)) byPkg.put(a.pkg, a);

        // ---- Favourites
        List<String> favs = favs(byPkg);
        LinearLayout favRow = row(T.t("Favourites"));
        for (String p : favs) {
            AppEntry a = byPkg.get(p);
            if (a != null) favRow.addView(appTile(a, true), tileLp(dp(208), dp(117)));
        }
        favRow.addView(addTile(), tileLp(dp(117), dp(117)));

        // ---- Continue watching (ZH Play)
        List<Store.Watch> cw = new ArrayList<>();
        try {
            for (Store.Watch w : Store.history()) {
                if (cw.size() >= 10) break;
                if (Broadcast.fromBroadcast(w.t) || w.len <= 0 || w.pos <= 0 || w.pos > w.len - 60000) continue;
                cw.add(w);
            }
        } catch (Throwable ignored) {
        }
        if (!cw.isEmpty()) {
            LinearLayout r = row(T.t("Continue watching"));
            for (Store.Watch w : cw) r.addView(watchTile(w), tileLp(dp(240), dp(117)));
        }

        // ---- ZH Play
        LinearLayout zr = row("ZH Play");
        zr.addView(featureTile("home", "ZH Play", "tv", 0xFF8B5CF6), tileLp(dp(150), dp(96)));
        for (String id : new String[]{"player", "browser", "torrent", "seedr", "videos", "music", "files", "library"}) {
            Shortcuts.Item it = Shortcuts.find(id);
            if (it != null) zr.addView(featureTile(it.id, it.label, it.icon, it.color), tileLp(dp(150), dp(96)));
        }

        // ---- Inputs (HDMI)
        List<Object[]> ins = inputs();
        if (!ins.isEmpty()) {
            LinearLayout r = row(T.t("Inputs"));
            for (Object[] in : ins) r.addView(inputTile((String) in[0], (String) in[1]), tileLp(dp(150), dp(96)));
        }

        // ---- All apps (grid)
        Set<String> hidden = hidden();
        List<AppEntry> grid = new ArrayList<>();
        for (AppEntry a : byPkg.values()) {
            if (a.pkg.equals(getPackageName())) continue;
            if (!showHidden && hidden.contains(a.pkg)) continue;
            grid.add(a);
        }
        section(T.t("All apps") + " · " + grid.size() + (hidden.isEmpty() ? "" : "   (" + hidden.size() + " " + T.t("hidden") + ")"));
        int cols = 6;
        LinearLayout line = null;
        for (int i = 0; i < grid.size(); i++) {
            if (i % cols == 0) {
                line = new LinearLayout(this);
                line.setPadding(0, 0, 0, dp(14));
                column.addView(line);
            }
            View t = appTile(grid.get(i), false);
            if (hidden.contains(grid.get(i).pkg)) t.setAlpha(0.45f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(96), 1);
            lp.setMargins(0, 0, i % cols == cols - 1 ? 0 : dp(14), 0);
            line.addView(t, lp);
        }
        if (line != null) while (line.getChildCount() < cols) {     // keep the last line's tiles the same width
            View sp = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1);
            lp.setMargins(0, 0, line.getChildCount() == cols - 1 ? 0 : dp(14), 0);
            line.addView(sp, lp);
        }
        if (!hidden.isEmpty()) {
            LinearLayout r = new LinearLayout(this);
            r.addView(smallButton(showHidden ? T.t("Hide hidden apps") : T.t("Show hidden apps"), "eye", v -> {
                showHidden = !showHidden;
                render();
            }));
            column.addView(r);
        }

        // ---- Settings
        LinearLayout sr = row(T.t("Settings"));
        sr.addView(settingTile(T.t("Network"), "wifi", Settings.ACTION_WIFI_SETTINGS), tileLp(dp(150), dp(96)));
        sr.addView(settingTile("Bluetooth", "bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS), tileLp(dp(150), dp(96)));
        sr.addView(settingTile(T.t("Picture"), "monitor", Settings.ACTION_DISPLAY_SETTINGS), tileLp(dp(150), dp(96)));
        sr.addView(settingTile(T.t("Sound"), "volume-2", Settings.ACTION_SOUND_SETTINGS), tileLp(dp(150), dp(96)));
        sr.addView(settingTile(T.t("All settings"), "settings", Settings.ACTION_SETTINGS), tileLp(dp(150), dp(96)));
        View setup = tile(T.t("ZH Home setup"), "home", 0xFF8B5CF6, null, v -> HomeHelper.setupDialog(this));
        setup.setTag("setup");
        sr.addView(setup, tileLp(dp(150), dp(96)));

        updateClock();
        // keep the focus where it was (after an app was added / removed), else the first favourite
        final Object want = hadTag;
        main.post(() -> {
            View f = want == null ? null : column.findViewWithTag(want);
            if (f != null) f.requestFocus();
            else if (firstTile != null) firstTile.requestFocus();
        });
    }

    private void header() {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.BOTTOM);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        clock = Ui.text(this, 54, Color.WHITE, false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clock.setIncludeFontPadding(false);
        date = Ui.text(this, 16, 0xB3FFFFFF, false);
        left.addView(clock);
        left.addView(date);
        h.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        net = Ui.text(this, 14, 0xB3FFFFFF, false);
        net.setCompoundDrawablePadding(dp(6));
        h.addView(net);
        column.addView(h);
    }

    private void updateClock() {
        if (clock == null) return;
        Date now = new Date();
        boolean h24 = android.text.format.DateFormat.is24HourFormat(this);
        clock.setText(new SimpleDateFormat(h24 ? "HH:mm" : "h:mm", Locale.getDefault()).format(now));
        date.setText(new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now));
        String[] n = netState();
        net.setText(n[1]);
        net.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, n[0], 18, 0xB3FFFFFF), null, null, null);
    }

    /** {icon, words}: Wi-Fi / Ethernet / offline. */
    private String[] netState() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (Build.VERSION.SDK_INT >= 23) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
                if (nc == null) return new String[]{"wifi-off", T.t("Offline")};
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return new String[]{"cable", "Ethernet"};
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return new String[]{"wifi", "Wi-Fi"};
                return new String[]{"globe", T.t("Online")};
            }
            //noinspection deprecation
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            //noinspection deprecation
            if (ni == null || !ni.isConnected()) return new String[]{"wifi-off", T.t("Offline")};
            //noinspection deprecation
            return ni.getType() == ConnectivityManager.TYPE_ETHERNET ? new String[]{"cable", "Ethernet"} : new String[]{"wifi", "Wi-Fi"};
        } catch (Throwable e) {
            return new String[]{"globe", ""};
        }
    }

    // ================================================================== rows & tiles

    private void section(String title) {
        TextView t = Ui.text(this, 15, 0x99FFFFFF, true);
        t.setText(title.toUpperCase(Locale.getDefault()));
        t.setLetterSpacing(0.08f);
        t.setPadding(dp(2), dp(26), 0, dp(10));
        column.addView(t);
    }

    /** A titled row that scrolls sideways. */
    private LinearLayout row(String title) {
        section(title);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.setPadding(dp(4), dp(6), dp(4), dp(6));
        LinearLayout r = new LinearLayout(this);
        r.setClipChildren(false);
        hs.addView(r);
        column.addView(hs);
        return r;
    }

    private LinearLayout.LayoutParams tileLp(int w, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMargins(0, 0, dp(16), 0);
        return lp;
    }

    /** The base tile: rounded card, grows and lights up when focused. */
    private FrameLayout tile(String label, String icon, int color, Drawable picture, View.OnClickListener click) {
        FrameLayout f = new FrameLayout(this);
        f.setFocusable(true);
        f.setClickable(true);
        f.setBackground(Ui.card(this, 0x1AFFFFFF, 0x14FFFFFF, 16));
        f.setClipToOutline(true);
        if (picture != null) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(picture);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER);
            c.setPadding(dp(8), dp(8), dp(8), dp(8));
            if (icon != null) {
                ImageView iv = new ImageView(this);
                iv.setImageDrawable(new UiKit.Icon(this, icon, 30, color));
                c.addView(iv, new LinearLayout.LayoutParams(dp(36), dp(36)));
            }
            TextView t = Ui.text(this, 14, Color.WHITE, false);
            t.setText(label);
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(0, dp(6), 0, 0);
            c.addView(t);
            f.addView(c, new FrameLayout.LayoutParams(-1, -1));
        }
        f.setContentDescription(label);
        f.setOnClickListener(click);
        f.setOnFocusChangeListener((v, has) -> {
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).translationZ(has ? dp(10) : 0).setDuration(140).start();
            v.setBackground(Ui.card(this, has ? 0x33FFFFFF : 0x1AFFFFFF, has ? Color.WHITE : 0x14FFFFFF, 16));
            if (picture != null) v.setForeground(has ? Ui.card(this, 0, Color.WHITE, 16) : null);
        });
        if (firstTile == null) firstTile = f;
        return f;
    }

    /** An app: its TV banner (or icon on a card), name underneath when there is no banner. */
    private View appTile(final AppEntry a, boolean fav) {
        final FrameLayout f = tile(a.label, null, 0, null, v -> openApp(a));
        f.setTag((fav ? "fav:" : "app:") + a.pkg);
        f.removeAllViews();
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        final TextView name = Ui.text(this, 13, Color.WHITE, false);
        name.setText(a.label);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(6), 0, dp(6), dp(8));
        f.addView(name, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        Drawable cached = art.get(a.pkg);
        if (cached != null) showArt(iv, name, cached, a);
        else bg.execute(() -> {
            Drawable d = loadArt(a);
            main.post(() -> {
                if (d != null) art.put(a.pkg, d);
                showArt(iv, name, d, a);
            });
        });
        f.setOnLongClickListener(v -> {
            appMenu(a);
            return true;
        });
        f.setOnKeyListener((v, code, e) -> {
            if (code == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP) {
                appMenu(a);
                return true;
            }
            return false;
        });
        return f;
    }

    private void showArt(ImageView iv, TextView name, Drawable d, AppEntry a) {
        if (d == null) return;
        boolean banner = d.getIntrinsicWidth() > d.getIntrinsicHeight() * 1.4f;
        iv.setImageDrawable(d);
        if (banner) {                                     // a real TV banner fills the tile
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            name.setVisibility(View.GONE);
        } else {                                          // an icon: smaller, name underneath
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setPadding(dp(14), dp(10), dp(14), dp(30));
            name.setVisibility(View.VISIBLE);
        }
    }

    /** The TV banner of an app, else its icon. (background thread) */
    private Drawable loadArt(AppEntry a) {
        PackageManager pm = getPackageManager();
        try {
            if (a.comp != null) {
                ActivityInfo ai = pm.getActivityInfo(a.comp, 0);
                Drawable d = ai.loadBanner(pm);
                if (d != null) return d;
            }
        } catch (Throwable ignored) {
        }
        try {
            Drawable d = pm.getApplicationBanner(a.pkg);
            if (d != null) return d;
        } catch (Throwable ignored) {
        }
        try {
            return a.comp != null ? pm.getActivityIcon(a.comp) : pm.getApplicationIcon(a.pkg);
        } catch (Throwable e) {
            return null;
        }
    }

    private View addTile() {
        FrameLayout f = tile(T.t("Add"), "plus", 0xCCFFFFFF, null, v -> pickFavourite());
        f.setTag("fav:+");
        return f;
    }

    private View watchTile(final Store.Watch w) {
        FrameLayout f = tile("", null, 0, null, v -> {
            try {
                startActivity(new Intent(this, LiveActivity.class).putExtra("url", w.u).putExtra("open", "player").putExtra("title", w.t));
            } catch (Throwable e) {
                toast(T.t("Couldn't open it"));
            }
        });
        f.setTag("cw:" + w.u);
        f.removeAllViews();
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.BOTTOM);
        c.setPadding(dp(14), dp(10), dp(14), dp(12));
        ImageView ic = new ImageView(this);
        ic.setImageDrawable(new UiKit.Icon(this, "play", 22, Ui.ACCENT));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(26), dp(26));
        il.weight = 1;
        il.gravity = Gravity.TOP;
        c.addView(ic, il);
        TextView t = Ui.text(this, 14, Color.WHITE, true);
        t.setText(w.t);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t);
        TextView s = Ui.text(this, 12, 0x99FFFFFF, false);
        long left = Math.max(0, w.len - w.pos) / 60000;
        s.setText(left + " " + T.t("min left"));
        c.addView(s);
        // progress line
        FrameLayout bar = new FrameLayout(this);
        bar.setBackground(Ui.card(this, 0x33FFFFFF, 0, 2));
        View fill = new View(this);
        fill.setBackground(Ui.card(this, Ui.ACCENT, 0, 2));
        bar.addView(fill, new FrameLayout.LayoutParams((int) (dp(212) * Math.min(1f, (float) w.pos / w.len)), dp(4)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(4));
        bl.topMargin = dp(8);
        c.addView(bar, bl);
        f.addView(c, new FrameLayout.LayoutParams(-1, -1));
        return f;
    }

    private View featureTile(final String id, String label, String icon, int color) {
        FrameLayout f = tile(label, icon, color, null, v -> {
            try {
                if ("home".equals(id)) startActivity(new Intent(this, MainActivity.class));
                else Shortcuts.launch(this, id);
            } catch (Throwable e) {
                toast(T.t("Couldn't open it"));
            }
        });
        f.setTag("zh:" + id);
        return f;
    }

    private View settingTile(String label, String icon, final String action) {
        FrameLayout f = tile(label, icon, 0xCCFFFFFF, null, v -> {
            try {
                startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable e) {
                try {
                    startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable e2) {
                    toast(T.t("This TV has no such settings screen"));
                }
            }
        });
        f.setTag("set:" + action);
        return f;
    }

    private View inputTile(final String id, String label) {
        FrameLayout f = tile(label, "cable", 0xFF22D3EE, null, v -> openInput(id));
        f.setTag("in:" + id);
        return f;
    }

    private TextView smallButton(String label, String icon, View.OnClickListener l) {
        TextView b = Ui.text(this, 13, Color.WHITE, false);
        b.setText(label);
        b.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, icon, 16, Color.WHITE), null, null, null);
        b.setCompoundDrawablePadding(dp(6));
        b.setPadding(dp(14), dp(8), dp(16), dp(8));
        b.setFocusable(true);
        b.setBackground(Ui.card(this, 0x1AFFFFFF, 0x14FFFFFF, 18));
        b.setOnFocusChangeListener((v, has) -> v.setBackground(Ui.card(this, has ? 0x33FFFFFF : 0x1AFFFFFF, has ? Color.WHITE : 0x14FFFFFF, 18)));
        b.setOnClickListener(l);
        return b;
    }

    // ================================================================== opening things

    private void openApp(AppEntry a) {
        try {
            Intent i;
            if (a.comp != null) {
                i = new Intent(Intent.ACTION_MAIN).setComponent(a.comp)
                        .addCategory(a.tvApp ? "android.intent.category.LEANBACK_LAUNCHER" : Intent.CATEGORY_LAUNCHER);
            } else i = AppsHub.launchIntent(this, a.pkg);
            if (i == null) throw new IllegalStateException();
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(i);
        } catch (Throwable e) {
            toast(T.t("Couldn't open") + " " + a.label);
        }
    }

    /** HDMI etc.: Android's TV inputs (the TV's own input app shows the picture). */
    private List<Object[]> inputs() {
        List<Object[]> out = new ArrayList<>();
        if (Build.VERSION.SDK_INT < 21) return out;
        try {
            android.media.tv.TvInputManager tim = (android.media.tv.TvInputManager) getSystemService(TV_INPUT_SERVICE);
            if (tim == null) return out;
            for (android.media.tv.TvInputInfo ti : tim.getTvInputList()) {
                if (!ti.isPassthroughInput() || ti.getParentId() != null) continue;
                if (Build.VERSION.SDK_INT >= 21 && ti.isHidden(this)) continue;
                CharSequence custom = Build.VERSION.SDK_INT >= 21 ? ti.loadCustomLabel(this) : null;
                CharSequence name = custom != null && custom.length() > 0 ? custom : ti.loadLabel(this);
                out.add(new Object[]{ti.getId(), String.valueOf(name)});
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void openInput(String id) {
        try {
            Uri u = android.media.tv.TvContract.buildChannelUriForPassthroughInput(id);
            startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable e) {
            toast(T.t("The TV's input app is off or missing — use the remote's Input button"));
        }
    }

    // ================================================================== menus

    private void appMenu(final AppEntry a) {
        final boolean fav = favList().contains(a.pkg);
        final boolean hid = hidden().contains(a.pkg);
        List<String> items = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        items.add(T.t("Open"));
        acts.add(() -> openApp(a));
        items.add(fav ? T.t("Remove from favourites") : T.t("Add to favourites"));
        acts.add(() -> {
            List<String> f = favList();
            if (fav) f.remove(a.pkg);
            else f.add(a.pkg);
            saveList(K_FAVS, f);
            render();
        });
        if (fav) {
            items.add(T.t("Move left"));
            acts.add(() -> moveFav(a.pkg, -1));
            items.add(T.t("Move right"));
            acts.add(() -> moveFav(a.pkg, 1));
        }
        items.add(hid ? T.t("Show in All apps") : T.t("Hide from All apps"));
        acts.add(() -> {
            List<String> h = new ArrayList<>(hidden());
            if (hid) h.remove(a.pkg);
            else h.add(a.pkg);
            saveList(K_HIDDEN, h);
            render();
        });
        items.add(T.t("App info"));
        acts.add(() -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg)));
            } catch (Throwable e) {
                toast(T.t("Not available on this TV"));
            }
        });
        items.add(T.t("Uninstall"));
        acts.add(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)));
            } catch (Throwable e) {
                toast(T.t("This app can't be uninstalled"));
            }
        });
        new UiDialog(this).setTitle(a.label).setItems(items.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
    }

    private void moveFav(String pkg, int dir) {
        List<String> f = favList();
        int i = f.indexOf(pkg), j = i + dir;
        if (i < 0 || j < 0 || j >= f.size()) return;
        Collections.swap(f, i, j);
        saveList(K_FAVS, f);
        render();
        main.post(() -> {
            View v = column.findViewWithTag("fav:" + pkg);
            if (v != null) v.requestFocus();
        });
    }

    private void pickFavourite() {
        final List<AppEntry> all = new ArrayList<>();
        List<String> f = favList();
        for (AppEntry a : apps(this)) if (!f.contains(a.pkg) && !a.pkg.equals(getPackageName())) all.add(a);
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) names[i] = all.get(i).label;
        new UiDialog(this).setTitle(T.t("Add to favourites")).setItems(names, (d, w) -> {
            List<String> l = favList();
            l.add(all.get(w).pkg);
            saveList(K_FAVS, l);
            render();
        }).show();
    }

    // ================================================================== data

    /** Every app that can be opened: TV apps first-class, phone apps too (deduplicated by package). */
    static List<AppEntry> apps(Context c) {
        PackageManager pm = c.getPackageManager();
        Map<String, AppEntry> out = new HashMap<>();
        for (String cat : new String[]{"android.intent.category.LEANBACK_LAUNCHER", Intent.CATEGORY_LAUNCHER}) {
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(cat);
            List<ResolveInfo> rs;
            try {
                rs = pm.queryIntentActivities(q, 0);
            } catch (Throwable e) {
                continue;
            }
            for (ResolveInfo ri : rs) {
                String p = ri.activityInfo.packageName;
                if (out.containsKey(p)) continue;
                AppEntry a = new AppEntry();
                a.pkg = p;
                a.comp = new ComponentName(p, ri.activityInfo.name);
                a.tvApp = cat.startsWith("android.intent.category.LEANBACK");
                CharSequence l = ri.loadLabel(pm);
                a.label = l == null ? p : l.toString();
                out.put(p, a);
            }
        }
        List<AppEntry> l = new ArrayList<>(out.values());
        Collections.sort(l, (x, y) -> x.label.compareToIgnoreCase(y.label));
        return l;
    }

    private List<String> favList() {
        List<String> l = new ArrayList<>();
        for (String s : Store.getStr(K_FAVS, "").split("\\|")) if (!s.isEmpty()) l.add(s);
        return l;
    }

    /** Favourites; the first time: the known video apps that are installed, then ZH Play. */
    private List<String> favs(Map<String, AppEntry> byPkg) {
        if (Store.getStr(K_FAVS, null) == null) {
            List<String> l = new ArrayList<>();
            for (String p : new String[]{"com.google.android.youtube.tv", "com.netflix.ninja", "com.amazon.amazonvideo.livingroom",
                    "in.startv.hotstartvonly", "com.sonyliv", "com.graymatrix.did", "com.spotify.tv.android",
                    "com.google.android.youtube.tvmusic", "org.videolan.vlc"})
                if (byPkg.containsKey(p)) l.add(p);
            saveList(K_FAVS, l);
            return l;
        }
        List<String> l = favList();
        l.retainAll(byPkg.keySet());
        return l;
    }

    private Set<String> hidden() {
        return new HashSet<>(Arrays.asList(Store.getStr(K_HIDDEN, "").split("\\|")));
    }

    private static void saveList(String key, List<String> l) {
        Store.putStr(key, TextUtils.join("|", l));
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void toast(String s) {
        UiKit.makeToast(this, s, Toast.LENGTH_SHORT).show();
    }

    // ================================================================== 🖼 wallpaper (sent from the phone)

    /** The wallpaper files and settings. The phone sends them to the TV's /wallpaper and /wallcfg. */
    static final class Wall {
        private Wall() {
        }

        static final String K_STYLE = "zh_wall_style";    // bold · thin · classic
        static final String K_COLOR = "zh_wall_color";    // #RRGGBB
        static final String K_DIM = "zh_wall_dim";        // 0..80 %
        static final String K_DEPTH = "zh_wall_depth";    // person in front of the clock
        static final String K_VER = "zh_wall_ver";        // changes → ZH Home reloads the pictures

        static java.io.File file(Context c, boolean fg) {
            return new java.io.File(c.getFilesDir(), fg ? "zh_wall_fg.png" : "zh_wall.jpg");
        }

        static boolean isImage(java.io.File f) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
            return o.outWidth > 0 && o.outHeight > 0;
        }

        /** Decoded no wider than about maxW (memory: 1 GB TVs). Null when there is none. */
        static Bitmap load(java.io.File f, int maxW) {
            try {
                if (!f.exists()) return null;
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                int s = 1;
                while (o.outWidth / (s * 2) >= maxW) s *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = s;
                return android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
            } catch (Throwable e) {
                return null;
            }
        }

        static int color() {
            try {
                return Color.parseColor(Store.getStr(K_COLOR, "#FFFFFF"));
            } catch (Throwable e) {
                return Color.WHITE;
            }
        }

        static Typeface typeface() {
            String st = Store.getStr(K_STYLE, "bold");
            if ("thin".equals(st)) return Typeface.create("sans-serif-thin", Typeface.NORMAL);
            if ("classic".equals(st)) return Typeface.create(Typeface.SERIF, Typeface.NORMAL);
            return Typeface.create("sans-serif", Typeface.BOLD);
        }

        /** New pictures / settings: ZH Home redraws (if it is open). */
        static void changed() {
            Store.putStr(K_VER, String.valueOf(System.currentTimeMillis()));
            Remote.MAIN.post(() -> {
                ZhLauncherActivity a = live == null ? null : live.get();
                if (a != null && !a.isFinishing()) a.render();
            });
        }

        static void dropFg(Context c) {
            //noinspection ResultOfMethodCallIgnored
            file(c, true).delete();
        }

        static void clear(Context c) {
            //noinspection ResultOfMethodCallIgnored
            file(c, false).delete();
            dropFg(c);
            Store.putBool(K_DEPTH, false);
            changed();
        }

        /** What the phone shows: current settings, and whether a picture is set. */
        static org.json.JSONObject info(Context c) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("style", Store.getStr(K_STYLE, "bold")).put("color", Store.getStr(K_COLOR, "#FFFFFF"))
                        .put("dim", Store.getInt(K_DIM, 20)).put("depth", Store.getBool(K_DEPTH, false))
                        .put("hasWall", file(c, false).exists()).put("hasDepth", file(c, true).exists())
                        .put("layout", Store.getStr(K_LAYOUT, "wall")).put("model", Build.MODEL)
                        .put("city", Store.getStr(ZhWeather.K_CITY, "")).put("face", Store.getInt(StandByView.K_FACE, 0));
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    // ================================================================== Home button helper + setup

    /**
     * Makes Home open ZH Home on TVs whose own home screen stays (Google TV, PatchWall…): ZH Play's
     * accessibility service reports when that home screen comes up and ZH Home opens over it.
     * Only the TV's real home screens count (the apps that answer "Home"), never their other pages.
     * Safety: during first setup nothing happens; 3 failed opens in a row → stops (no loop).
     */
    static final class HomeHelper {
        private HomeHelper() {
        }

        private static long lastOpen, bypassUntil, pendingAt = -1;
        private static int failures;
        private static Set<String> homes;
        private static long homesAt;

        static boolean on() {
            return Store.getBool(K_REDIRECT, false);
        }

        /** ZH Home came up: the last open worked. */
        static void launched() {
            pendingAt = -1;
            failures = 0;
        }

        /** The TV's own home screens ("pkg/class"), not ours. */
        static Set<String> stockHomes(Context c) {
            long now = SystemClock.elapsedRealtime();
            if (homes != null && now - homesAt < 5 * 60 * 1000L) return homes;
            Set<String> s = new HashSet<>();
            try {
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                for (ResolveInfo ri : c.getPackageManager().queryIntentActivities(q, PackageManager.MATCH_DEFAULT_ONLY)) {
                    String p = ri.activityInfo.packageName;
                    if (p.equals(c.getPackageName()) || p.equals("com.android.settings") || p.contains("setupwizard")
                            || p.equals("com.android.tv.settings") || p.contains("provision")) continue;
                    s.add(p + "/" + ri.activityInfo.name);
                }
            } catch (Throwable ignored) {
            }
            s.add("com.google.android.apps.tv.launcherx/com.google.android.apps.tv.launcherx.home.HomeActivity");
            homes = s;
            homesAt = now;
            return s;
        }

        /** From the accessibility service: a window came up. */
        static void onWindow(Context c, CharSequence pkg, CharSequence cls) {
            if (!on() || pkg == null || cls == null) return;
            long now = SystemClock.elapsedRealtime();
            if (now < bypassUntil || now - lastOpen < 800) return;
            try {
                if (Settings.Secure.getInt(c.getContentResolver(), "user_setup_complete", 1) != 1) return;
            } catch (Throwable ignored) {
            }
            String k = pkg + "/" + cls;
            String k2 = pkg + "/" + (cls.toString().startsWith(".") ? pkg + cls.toString() : cls);
            Set<String> h = stockHomes(c);
            if (!h.contains(k) && !h.contains(k2)) return;
            if (pendingAt >= 0 && now - pendingAt < 4000) {          // the last open never showed up
                if (++failures >= 3) {
                    Store.putBool(K_REDIRECT, false);                    // give up: no endless loop
                    return;
                }
            }
            lastOpen = now;
            pendingAt = now;
            try {
                c.startActivity(new Intent(c, ZhLauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } catch (Throwable ignored) {
            }
        }

        /** Is ZH Home already Android's default Home app? */
        static boolean isDefault(Context c) {
            try {
                ResolveInfo ri = c.getPackageManager().resolveActivity(
                        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
                return ri != null && ri.activityInfo != null && c.getPackageName().equals(ri.activityInfo.packageName);
            } catch (Throwable e) {
                return false;
            }
        }

        /** Opens the TV's own home screen once (the helper stays quiet for a minute). */
        static void openStock(Activity a) {
            bypassUntil = SystemClock.elapsedRealtime() + 60000;
            for (String k : stockHomes(a)) {
                try {
                    String[] pc = k.split("/", 2);
                    a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                            .setComponent(new ComponentName(pc[0], pc[1])).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                } catch (Throwable ignored) {
                }
            }
            UiKit.makeToast(a, T.t("The TV's own home screen is turned off"), Toast.LENGTH_SHORT).show();
        }

        static void setupDialog(final Activity a) {
            boolean def = isDefault(a);
            boolean acc = TvAccess.on();
            String status = def ? "✓ " + T.t("ZH Home is the TV's home screen.")
                    : on() && acc ? "✓ " + T.t("Home button helper is on: Home opens ZH Home.")
                    : T.t("ZH Home is not the home screen yet.");
            String[] items = {
                    T.t("Theme") + ": " + T.t(cinema() ? "2 · Cinema (floating logos, weather)" : wallLayout() ? "1 · Wallpaper (photo + centred clock)" : "Full (all rows, scrolls)") + "  — " + T.t("change"),
                    Wall.file(a, false).exists() ? T.t("Remove the wallpaper photo")
                            : T.t("Wallpaper: set it from your phone — ZH Play → Remote → TV wallpaper"),
                    T.t("1. Make ZH Home the default home app (if this TV allows it)"),
                    (on() ? "✓ " : "") + T.t("2. Home button helper (works on every TV)") + (on() && !acc ? "  — " + T.t("turn on ZH Play in Accessibility") : ""),
                    T.t("3. Remove the TV's own home screen (computer + ADB, for experts)"),
                    T.t("Open the TV's own home screen")};
            new UiDialog(a).setTitle(T.t("ZH Home setup") + "\n" + status).setItems(items, (d, w0) -> {
                if (w0 == 0) {                                    // Wallpaper → Cinema → Full → …
                    Store.putStr(K_LAYOUT, cinema() ? "full" : wallLayout() ? "cinema" : "wall");
                    Wall.changed();
                    return;
                }
                if (w0 == 1) {
                    if (Wall.file(a, false).exists()) Wall.clear(a);
                    else UiKit.makeToast(a, T.t("On your phone: ZH Play → Remote → TV wallpaper → choose a photo → Set on TV"), Toast.LENGTH_LONG).show();
                    return;
                }
                int w = w0 - 2;
                if (w == 0) {
                    try {
                        a.startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
                    } catch (Throwable e) {
                        try {
                            Intent pick = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                            a.startActivity(Intent.createChooser(pick, T.t("Choose the home screen")));
                        } catch (Throwable e2) {
                            UiKit.makeToast(a, T.t("This TV has no home-app choice — use 2 or 3"), Toast.LENGTH_LONG).show();
                        }
                    }
                } else if (w == 1) helperDialog(a);
                else if (w == 2) adbDialog(a);
                else openStock(a);
            }).setNegativeButton(T.t("Close"), null).show();
        }

        private static void helperDialog(final Activity a) {
            boolean acc = TvAccess.on();
            new UiDialog(a).setTitle(T.t("Home button helper"))
                    .setMessage(T.t("When the TV's own home screen comes up (Home button, or after the TV starts), ZH Home opens over it. "
                            + "Nothing on the TV is turned off — switching this off brings everything back at once.") + "\n\n"
                            + (acc ? "✓ " + T.t("ZH Play's accessibility service is on.")
                            : T.t("Needs: Settings → Accessibility → ZH Play → On (the same switch the phone remote uses)."))
                            + "\n\n" + T.t("The TV's own home screen may show for a split second first."))
                    .setPositiveButton(on() ? T.t("Turn off") : T.t("Turn on"), (d, w) -> {
                        Store.putBool(K_REDIRECT, !on());
                        failures = 0;
                        if (on() && !TvAccess.on()) {
                            try {
                                a.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                            } catch (Throwable ignored) {
                            }
                        }
                        UiKit.makeToast(a, T.t(on() ? "Home now opens ZH Home" : "Home opens the TV's own home screen again"), Toast.LENGTH_LONG).show();
                    }).setNegativeButton(T.t("Close"), null).show();
        }

        private static void adbDialog(final Activity a) {
            String me = a.getPackageName();
            StringBuilder cmds = new StringBuilder();
            for (String k : stockHomes(a)) {
                String p = k.split("/", 2)[0];
                if (p.equals("com.google.android.apps.tv.launcherx")) continue;     // Google TV: never (can stop it from starting)
                if (cmds.indexOf(p) >= 0) continue;
                cmds.append("adb shell pm disable-user --user 0 ").append(p).append('\n');
            }
            String undo = cmds.toString().replace("pm disable-user --user 0", "pm enable");
            new UiDialog(a).setTitle(T.t("Remove the TV's own home screen (ADB)"))
                    .setMessage(T.t("For experts, at your own risk. Turn on Developer options and USB / network debugging, then from a computer on the same Wi-Fi:")
                            + "\n\nadb connect <TV IP>\nadb shell cmd role add-role-holder --user 0 android.app.role.HOME " + me + "\n"
                            + (cmds.length() == 0 ? "" : cmds.toString())
                            + "\n" + T.t("Undo (brings the TV's home screen back):") + "\n" + (undo.isEmpty() ? "—" : undo)
                            + "\n" + T.t("Google TV / Chromecast: never turn off its home screen (com.google.android.apps.tv.launcherx) — use the Home button helper instead.")
                            + "\n" + T.t("Turn debugging off again afterwards."))
                    .setPositiveButton(T.t("OK"), null).show();
        }
    }
}
