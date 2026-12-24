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

    // ---- extras (ZhHomeExtras): light mode, Keep watching, Now playing, idle fade, click sound, kids mode
    private boolean lite, resumed, faded;
    private ZhHomeExtras.Probe probe;
    private View tintView, clockBox, kwFirst;
    private final List<View> keepViews = new ArrayList<>();    // stay when the home fades (photo, clock)
    private LinearLayout npCard;
    private ImageView npArt, npPlay;
    private TextView npTitle, npSub;
    private int swallowUp = -1;
    private boolean startPending = true;                       // the next resume focuses where "Home starts on" says
    private final Runnable idleRun = this::fadeOut;
    private final Runnable npRun = new Runnable() {
        @Override
        public void run() {
            refreshNow();
            main.removeCallbacks(this);
            if (resumed) main.postDelayed(this, 5000);
        }
    };
    private final Runnable shiftRun = new Runnable() {         // OLED: the clock moves a little while faded
        @Override
        public void run() {
            View box = idleClock != null ? (View) idleClock.getParent() : clockBox;
            if (!faded || box == null) return;
            box.setTranslationX((float) ((Math.random() - 0.5) * dp(24)));
            box.setTranslationY((box == clockBox ? clockTy : 0f) + (float) ((Math.random() - 0.5) * dp(16)));   // around its fitted place
            main.postDelayed(this, 60000);
        }
    };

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
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((o, nw) -> carouselTo(nw));   // carousel rows
        wallView.addOnLayoutChangeListener((v, l0, t0, r0, b0, ol, ot, or, ob) -> v.post(this::fitLayout));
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
        resumed = true;
        HomeHelper.launched();
        updateClock();
        render();                                          // Continue watching / favourites may have changed
        if (probe == null) {
            probe = ZhHomeExtras.Probe.start(this);
            if (probe != null) probe.onSlow = () -> {
                if (!ZhHomeExtras.lite(this)) return;
                Store.putBool(ZhHomeExtras.K_LITE_TOLD, true);
                toast(T.t("This TV is a bit slow, so Light mode is on. ZH Home setup → Home extras to change it."));
                render();
            };
        }
        main.removeCallbacks(npRun);
        main.postDelayed(npRun, 5000);
        idleReset();
        if (startPending) {
            startPending = false;
            main.post(this::focusStart);
        }
        if (lite && !Store.getBool(ZhHomeExtras.K_LITE_TOLD, false) && !"on".equals(Store.getStr(ZhHomeExtras.K_LITE, "auto"))
                && !ZhHomeExtras.lowRam(this)) {
            Store.putBool(ZhHomeExtras.K_LITE_TOLD, true);
            toast(T.t("This TV is a bit slow, so Light mode is on. ZH Home setup → Home extras to change it."));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        main.removeCallbacks(npRun);
        main.removeCallbacks(idleRun);
        main.removeCallbacks(shiftRun);
        if (faded) fadeIn();
    }

    @Override
    protected void onStop() {
        super.onStop();
        ZhHomeExtras.trim();                               // posters go; the app in front gets the memory
        if (lite) releasePictures();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (!resumed && level >= TRIM_MEMORY_BACKGROUND) {
            ZhHomeExtras.trim();
            releasePictures();
        }
    }

    /** Lets go of the photo and pictures while another app is in front (they load again on Home). */
    private void releasePictures() {
        if (resumed) return;
        try {
            wallView.removeAllViews();
            column.removeAllViews();
        } catch (Throwable ignored) {
        }
        bgBmp = null;
        fgBmp = null;
        loadedVer = "";
        if (fullBg != null) fullBg.setImageDrawable(null);
        if (lite) art.clear();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        render();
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
        // Home pressed while already here: back to the top, where "Home starts on" says
        scroll.smoothScrollTo(0, 0);
        if (faded) fadeIn();
        startPending = true;
        focusStart();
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
        if (faded) {
            fadeIn();
            return;
        }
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
        if (i.getBooleanExtra("zh_off", false)) {         // zh-home-undo.bat: ZH Home off, the TV's own home again
            i.removeExtra("zh_off");
            ZhHomeUndo.setOff(this, true);
            main.post(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable ignored) {
                }
                finish();
            });
            return false;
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
        lite = ZhHomeExtras.lite(this);
        keepViews.clear();
        heroBox = null;
        heroImg = null;
        heroUp = false;
        heroUnderClock = false;
        heroRoom = 2;
        clockS = 1f;
        clockTy = 0f;
        heroBar = null;
        heroOk = null;
        kwAnchor = null;
        dockView = null;
        hiView = null;
        fgView = null;
        heroViews.clear();
        kidsHi = null;
        tintView = null;
        clockBox = null;
        kwFirst = null;
        npCard = null;
        if (faded) {
            faded = false;
            main.removeCallbacks(shiftRun);
        }
        idleLayer = null;
        idleClock = null;
        idleDate = null;
        if (ZhHomeExtras.kids()) {                        // 🧒 kids mode wins over every theme
            fullView = false;
            scroll.setVisibility(View.GONE);
            wallView.setVisibility(View.VISIBLE);
            buildKids();
            afterBuild();
            return;
        }
        renderTheme();
        afterBuild();
    }

    private void afterBuild() {
        if (!"tv".equals(ZhHomeExtras.click())) quiet(root);
        refreshNow();
        updateClock();
    }

    /** No built-in click sound on the home's own views (Click sound: soft / none). */
    private void quiet(View v) {
        v.setSoundEffectsEnabled(false);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) quiet(g.getChildAt(i));
        }
    }

    private void renderTheme() {
        if (wallLayout() && !fullView) {
            if (fullBg != null) {
                fullBg.setImageDrawable(null);
                fullBg.setVisibility(View.GONE);
            }
            scroll.setVisibility(View.GONE);
            wallView.setVisibility(View.VISIBLE);
            if (cinema()) buildCinema();
            else buildWall();
        } else {
            wallView.setVisibility(View.GONE);
            wallView.removeAllViews();
            scroll.setVisibility(View.VISIBLE);
            fullBackdrop();
            build();
        }
    }

    private ImageView fullBg;

    /** All apps / the full layout: your wallpaper behind it too (darker, so the glass tiles read well). */
    private void fullBackdrop() {
        loadPictures();
        if (fullBg == null) {
            fullBg = new ImageView(this);
            fullBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            root.addView(fullBg, 0, new FrameLayout.LayoutParams(-1, -1));
        }
        if (bgBmp != null) {
            fullBg.setImageBitmap(bgBmp);
            fullBg.setColorFilter(new android.graphics.PorterDuffColorFilter(0xA6060810, android.graphics.PorterDuff.Mode.SRC_ATOP));
            fullBg.setVisibility(View.VISIBLE);
        } else fullBg.setVisibility(View.GONE);
    }

    /** Your photo full-screen, the clock centred at the top (iPhone-like), apps on a frosted bar at the bottom. */
    private void buildWall() {
        View had = getCurrentFocus();
        Object hadTag = had == null ? null : had.getTag();
        wallView.removeAllViews();
        firstTile = null;
        pill = null;
        panel = null;

        // ---- the photo (or a calm sky when none is set yet)
        loadPictures();
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (bgBmp != null) bg.setImageBitmap(bgBmp);
        else bg.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF3B4D74, 0xFF6B5A7E, 0xFFC98A6B, 0xFF2B2A35}));
        keep(bg);
        wallView.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        int dim = Store.getInt(Wall.K_DIM, 20);
        if (dim > 0) {
            View d = new View(this);
            d.setBackgroundColor(Color.argb(Math.min(204, dim * 255 / 100), 0, 0, 0));
            keep(d);
            wallView.addView(d, new FrameLayout.LayoutParams(-1, -1));
        }
        addTint();
        addHeroBackdrop();
        View topFade = new View(this);                    // keeps the clock readable on bright photos
        topFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x61000000, 0x00000000}));
        keep(topFade);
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
        float cs = ZhHomeExtras.pct(ZhHomeExtras.L_CLOCK);   // set from the phone: size, place, height
        String cx = Store.getStr(ZhHomeExtras.L_CLOCK_X, "center");
        date = Ui.text(this, Math.round(20 * cs), col, false);
        date.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        date.setShadowLayer(dp(9), 0, dp(1), 0x59000000);
        clock = Ui.text(this, Math.round(128 * cs), col, false);
        clock.setIncludeFontPadding(false);
        clock.setTypeface(Wall.typeface());
        if (!"thin".equals(Store.getStr(Wall.K_STYLE, "bold"))) clock.setLetterSpacing(-0.03f);
        clock.setShadowLayer(dp(14), 0, dp(2), 0x59000000);
        ck.addView(date, new LinearLayout.LayoutParams(-2, -2));    // wrap: so centre / left / right really moves them
        ck.addView(clock, new LinearLayout.LayoutParams(-2, -2));
        ck.setGravity("left".equals(cx) ? Gravity.START : "right".equals(cx) ? Gravity.END : Gravity.CENTER_HORIZONTAL);
        ck.setPadding(dp(56), 0, dp(56), 0);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        cl.topMargin = dp(36 + ZhHomeExtras.off(ZhHomeExtras.L_CLOCK_Y) + ("right".equals(cx) ? 30 : 0));   // under Wi-Fi when on the right
        keep(ck);
        clockBox = ck;
        wallView.addView(ck, cl);

        // ---- depth effect: the person drawn again, in front of the clock
        if (fgBmp != null) {
            ImageView fg = new ImageView(this);
            fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fg.setImageBitmap(fgBmp);
            keep(fg);
            fgView = fg;
            wallView.addView(fg, new FrameLayout.LayoutParams(-1, -1));
        }

        // ---- Now playing, top left · the focused show's words
        if ("left".equals(cx)) nowCard(Gravity.TOP | Gravity.END, dp(40), dp(64));   // clock on the left: music card goes right
        else nowCard(Gravity.TOP | Gravity.START, dp(32), dp(22));
        addHeroText(dp(110));

        // ---- frosted bar: favourites
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setGravity(Gravity.CENTER_HORIZONTAL);
        dock.setClipChildren(false);
        LinearLayout bar = new LinearLayout(this);
        bar.setClipChildren(false);
        bar.setPadding(dp(12), dp(12), dp(12), dp(12));
        // the glass frame stays still; the apps slide inside it (carousel) when there are more than fit
        HorizontalScrollView barScroll = new HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setClipChildren(false);
        barScroll.setFillViewport(false);
        barScroll.setBackground(GlassDialog.glass(this, 22, 0x7012141C));
        barScroll.setClipToOutline(true);
        barScroll.addView(bar);
        List<AppEntry> apps = apps(this);
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();
        for (AppEntry a : apps) if (!byPkg.containsKey(a.pkg)) byPkg.put(a.pkg, a);
        int n = 0;
        float ts = ZhHomeExtras.pct(ZhHomeExtras.L_TILES), ks = ZhHomeExtras.pct(ZhHomeExtras.L_CARDS);
        int favCount = 0;
        for (String pk : favs(byPkg)) if (byPkg.get(pk) != null && favCount < MAX_DOCK) favCount++;
        float wdp = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        float hdp = getResources().getDisplayMetrics().heightPixels / getResources().getDisplayMetrics().density;
        // wider than the screen: the bar keeps the chosen size and slides (carousel) inside its frame
        // the bottom block never taller than ~62% of the screen: cards first, then the icons
        float dockNeed = (95 * ks + 26) + (66 * ts + 24) + 46 + 26 + ZhHomeExtras.off(ZhHomeExtras.L_DOCK_Y);
        if (dockNeed > hdp * 0.62f) {
            float over = dockNeed - hdp * 0.62f;
            float kCut = Math.min(over, 95 * ks * 0.5f);
            ks -= kCut / 95f;
            over -= kCut;
            if (over > 0) ts = Math.max(0.5f, ts - over / 66f);
        }
        int tw = Math.round(117 * ts), th = Math.round(66 * ts);
        for (String pk : favs(byPkg)) {
            AppEntry a = byPkg.get(pk);
            if (a == null) continue;
            if (n >= MAX_DOCK) break;
            n++;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(tw), dp(th));
            lp.setMargins(n == 1 ? 0 : dp(12), 0, 0, 0);
            bar.addView(appTile(a, true), lp);
        }
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(n == 0 ? tw : th), dp(th));
        al.setMargins(n == 0 ? 0 : dp(12), 0, 0, 0);
        bar.addView(addTile(), al);
        View kw = kwRow(dp(Math.round(168 * ks)), dp(Math.round(95 * ks)), 6, null);
        if (kw != null) {
            LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
            kl.bottomMargin = dp(14);
            dock.addView(kw, kl);
        }
        float barW = n * (tw + 12) + th + 24;
        float maxW = wdp - 64;
        dock.addView(barScroll, new LinearLayout.LayoutParams(barW > maxW ? dp(maxW) : -2, -2));
        carousel(barScroll, true);

        // ---- small pills: continue · inputs · all apps · settings
        LinearLayout chips = new LinearLayout(this);
        chips.setGravity(Gravity.CENTER);
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(this);   // never cut off at the edges
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setClipToPadding(false);
        chipScroll.setPadding(dp(8), dp(4), dp(8), dp(4));
        chipScroll.addView(chips);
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
        if (w0 != null && !kwHasZh) {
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
                new GlassDialog(this).setTitle(T.t("Inputs")).setItems(names, (d, i) -> openInput((String) ins.get(i)[0])).show();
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
        TextView quick = chip(T.t("Quick"), "zap", v -> openPanel());   // sleep timer, screen off, Wi-Fi…
        quick.setTag("chip:quick");
        chips.addView(quick);
        TextView set = chip(T.t("Settings"), "settings", v -> settingsMenu());
        set.setTag("chip:set");
        chips.addView(set);
        dock.addView(chipScroll, chl);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dl.bottomMargin = dp(26 + ZhHomeExtras.off(ZhHomeExtras.L_DOCK_Y));
        wallView.addView(dock, dl);
        kwAnchor = kw;
        dockView = dock;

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

        loadPictures();
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (bgBmp != null) bg.setImageBitmap(bgBmp);
        else bg.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF141A2B, 0xFF0B0D14, 0xFF1D1030}));
        keep(bg);
        wallView.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        int dim = Store.getInt(Wall.K_DIM, 20);
        if (dim > 0) {
            View d = new View(this);
            d.setBackgroundColor(Color.argb(Math.min(204, dim * 255 / 100), 0, 0, 0));
            keep(d);
            wallView.addView(d, new FrameLayout.LayoutParams(-1, -1));
        }
        addTint();
        addHeroBackdrop();
        View topFade = new View(this);
        topFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x80000000, 0x00000000}));
        keep(topFade);
        wallView.addView(topFade, new FrameLayout.LayoutParams(-1, dp(170), Gravity.TOP));
        View botFade = new View(this);
        botFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xE6000000, 0x99000000, 0x00000000}));
        wallView.addView(botFade, new FrameLayout.LayoutParams(-1, dp(300), Gravity.BOTTOM));
        if (fgBmp != null) {                              // depth layer works here too (the person over the fades)
            ImageView fg = new ImageView(this);
            fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fg.setImageBitmap(fgBmp);
            keep(fg);
            fgView = fg;
            wallView.addView(fg, new FrameLayout.LayoutParams(-1, -1));
        }

        // ---- top-left: time + weather
        LinearLayout tl = new LinearLayout(this);
        tl.setGravity(Gravity.CENTER_VERTICAL);
        float ccs = ZhHomeExtras.pct(ZhHomeExtras.L_CLOCK);
        int cyo = ZhHomeExtras.off(ZhHomeExtras.L_CLOCK_Y);
        clock = Ui.text(this, Math.round(46 * ccs), Color.WHITE, false);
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
        tll.setMargins(dp(44), dp(30 + cyo), 0, 0);
        keep(tl);
        clockBox = tl;
        wallView.addView(tl, tll);
        int npTop = 30 + cyo + Math.round(46 * ccs * 1.4f) + 8;
        nowCard(Gravity.TOP | Gravity.START, dp(44), dp(npTop));     // Now playing under the time
        addHeroText(dp(npTop + 62));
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
        if (lite) glowView.setVisibility(View.GONE);      // light mode: no glow

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        float cks = ZhHomeExtras.pct(ZhHomeExtras.L_CARDS);
        View kw = kwRow(dp(Math.round(150 * cks)), dp(Math.round(84 * cks)), 6, null);   // Keep watching, above the line of text
        kwAnchor = kw;
        if (kw != null) {
            LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
            kl.bottomMargin = dp(10);
            col.addView(kw, kl);
        }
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
        int logoCount = 0;
        for (String pk : favs(byPkg)) if (byPkg.get(pk) != null && logoCount < 8) logoCount++;
        float lsc = ZhHomeExtras.pct(ZhHomeExtras.L_TILES);
        float wdpc = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        float logoNeed = logoCount * (58 * lsc * 1.32f + 34) + 40;   // the focused one grows 1.32×
        if (logoNeed > wdpc - 48) lsc *= (wdpc - 48) / logoNeed;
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
                v.animate().scaleX(has ? 1.32f : 1f).scaleY(has ? 1.32f : 1f).alpha(has ? 1f : 0.72f).setDuration(lite ? 0 : 160).start();
                if (!has) return;
                appName.setText(a.label.toUpperCase(Locale.getDefault()));
                appName.setAlpha(lite ? 1f : 0f);
                if (!lite) appName.animate().alpha(1f).setDuration(220).start();
                String tg = Store.getStr("zh_tag_" + a.pkg, TAGS.containsKey(a.pkg) ? T.t(TAGS.get(a.pkg)) : "");
                tagline.setText(tg);
                tagline.setAlpha(lite ? 1f : 0f);
                if (!lite) tagline.animate().alpha(1f).setDuration(260).start();
                if (lite) return;
                int[] loc = new int[2], bl = new int[2];
                v.getLocationOnScreen(loc);
                bottom.getLocationOnScreen(bl);
                float target = loc[0] - bl[0] + v.getWidth() / 2f - bottom.getWidth() / 2f;
                glowView.animate().translationX(target).setDuration(260).start();
                int col0 = brand(a);
                ((GradientDrawable) glowView.getBackground()).setColors(new int[]{(col0 & 0x00FFFFFF) | 0x73000000, 0x00000000});
            });
            iv.setAlpha(0.72f);
            int ls = Math.round(58 * lsc);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ls), dp(ls));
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
            if (kwFirst == null) v.setNextFocusUpId(pill.getId());   // with Keep watching, Up goes to the shows first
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
        if (w0 != null && !kwHasZh) {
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
        bll.bottomMargin = dp(22 + ZhHomeExtras.off(ZhHomeExtras.L_DOCK_Y));
        wallView.addView(bottom, bll);
        dockView = bottom;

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
        card.setBackground(GlassDialog.glass(this, 30, 0xC71A1D26));   // see-through glass (no live blur: light on 1 GB TVs)
        card.setClickable(true);

        // header: time · setup · StandBy faces
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, 18, Color.WHITE, true);
        t.setText(new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm a", Locale.getDefault()).format(new Date()));
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(round("sparkles", T.t("Home extras"), v -> {
            closePanel();
            ZhHomeExtras.settingsDialog(this);
        }));
        View hsp = new View(this);
        head.addView(hsp, new LinearLayout.LayoutParams(dp(8), 1));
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
            new GlassDialog(this).setTitle(T.t("Inputs")).setItems(names, (d, i) -> openInput((String) ins.get(i)[0])).show();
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

        // quick buttons: sleep timer · screen off (sound on) · headphones
        LinearLayout r4 = new LinearLayout(this);
        r4.setPadding(0, dp(10), 0, 0);
        String sl = ZhHomeExtras.sleepLeft();
        r4.addView(ptile("timer", T.t("Sleep"), sl.isEmpty() ? T.t("Off") : sl, false, v -> {
            closePanel();
            ZhHomeExtras.sleepDialog(this, null);
        }), new LinearLayout.LayoutParams(dp(103), dp(64)));
        View so = ptile("eye-off", T.t("Screen off"), T.t("sound on"), false, v -> {
            closePanel();
            ZhHomeExtras.screenOff(this);
        });
        LinearLayout.LayoutParams sol = new LinearLayout.LayoutParams(dp(103), dp(64));
        sol.leftMargin = dp(10);
        r4.addView(so, sol);
        View hp = ptile("headphones", T.t("Audio"), "Bluetooth", false, v -> settings(Settings.ACTION_BLUETOOTH_SETTINGS));
        LinearLayout.LayoutParams hpl = new LinearLayout.LayoutParams(dp(104), dp(64));
        hpl.leftMargin = dp(10);
        r4.addView(hp, hpl);
        card.addView(r4);

        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        cl.setMargins(0, dp(70), dp(40), 0);
        scrim.addView(card, cl);
        wallView.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        panel = scrim;
        if (!"tv".equals(ZhHomeExtras.click())) quiet(scrim);
        sb.requestFocus();
    }

    private void closePanel() {
        if (panel == null) return;
        wallView.removeView(panel);
        panel = null;
        if (pill != null && pill.isAttachedToWindow()) pill.requestFocus();
        else if (firstTile != null) firstTile.requestFocus();
    }

    /** A panel tile: icon, title, small second line; focused = solid white with dark text (no zoom). */
    private View ptile(String icon, String title, String sub, boolean big, View.OnClickListener l) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(big ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        t.setGravity(big ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        t.setPadding(dp(12), dp(8), dp(10), dp(8));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(Ui.card(this, 0x17FFFFFF, 0, 20));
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
            v.setBackground(Ui.card(this, has ? 0xFFFFFFFF : 0x17FFFFFF, 0, 20));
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
        b.setBackground(Ui.card(this, 0x17FFFFFF, 0, 22));
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(Ui.card(this, has ? 0xFFFFFFFF : 0x17FFFFFF, 0, 22));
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
        b.setBackground(GlassDialog.glass(this, 17, 0x6612141C));
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? new android.graphics.drawable.LayerDrawable(new Drawable[]{GlassDialog.glass(this, 17, 0x59FFFFFF), ring(17)})
                    : GlassDialog.glass(this, 17, 0x6612141C));
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(lite ? 0 : 120).start();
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
        new GlassDialog(this).setTitle(T.t("Settings")).setItems(names, (d, i) -> {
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

        // ---- Keep watching in your other apps (Android's Watch Next: Netflix, Prime, YouTube…)
        if (ZhHomeExtras.kwOn()) {
            List<ZhHomeExtras.Card> other = new ArrayList<>();
            for (ZhHomeExtras.Card k : ZhHomeExtras.cards(this, null, lite ? 8 : 12)) if (k.w == null) other.add(k);
            if (!other.isEmpty()) {
                LinearLayout r = row(T.t("Keep watching in your apps"));
                for (ZhHomeExtras.Card k : other) r.addView(kwCard(k, dp(208), dp(117)), tileLp(dp(208), dp(117)));
            } else if (Build.VERSION.SDK_INT >= 26 && !ZhHomeExtras.kwCanRead(this)) {
                LinearLayout r = row(T.t("Keep watching in your apps"));
                View t = tile(T.t("Show what you were watching in Netflix, Prime, YouTube…"), "eye", Ui.ACCENT, null, v -> ZhHomeExtras.askListings(this));
                t.setTag("kw:allow");
                r.addView(t, tileLp(dp(300), dp(96)));
            }
        }

        // ---- Quick buttons
        LinearLayout qr = row(T.t("Quick buttons"));
        String sl = ZhHomeExtras.sleepLeft();
        View q1 = tile(T.t("Sleep timer") + (sl.isEmpty() ? "" : " · " + sl), "timer", 0xFF93C5FD, null, v -> ZhHomeExtras.sleepDialog(this, this::render));
        q1.setTag("q:sleep");
        qr.addView(q1, tileLp(dp(150), dp(96)));
        View q2 = tile(T.t("Screen off (sound on)"), "eye-off", 0xFFCBD5E1, null, v -> ZhHomeExtras.screenOff(this));
        q2.setTag("q:off");
        qr.addView(q2, tileLp(dp(150), dp(96)));
        View q3 = tile(T.t("Headphones"), "headphones", 0xFF86EFAC, null, v -> settings(Settings.ACTION_BLUETOOTH_SETTINGS));
        q3.setTag("q:bt");
        qr.addView(q3, tileLp(dp(150), dp(96)));
        View q4 = tile(T.t("Home extras"), "sparkles", 0xFFFDE68A, null, v -> ZhHomeExtras.settingsDialog(this));
        q4.setTag("q:extras");
        qr.addView(q4, tileLp(dp(150), dp(96)));
        View q5 = tile(T.t("Kids mode"), "smile", 0xFFF9A8D4, null, v -> ZhHomeExtras.kidsSetup(this, apps(this), this::render));
        q5.setTag("q:kids");
        qr.addView(q5, tileLp(dp(150), dp(96)));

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
        if (tintView != null) tintView.setBackgroundColor(ZhHomeExtras.tint());
        if (idleClock != null) {
            Date nw = new Date();
            idleClock.setText(new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm", Locale.getDefault()).format(nw));
            idleDate.setText(new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(nw));
        }
        String[] n = netState();
        net.setText(heroUp ? new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm",
                Locale.getDefault()).format(new Date()) + "   ·   " + n[1] : n[1]);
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
        carousel(hs, false);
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
        f.setBackground(GlassDialog.glass(this, 16, 0x1FFFFFFF));          // glossy glass tile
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
            v.setBackground(GlassDialog.glass(this, 16, has ? 0x38FFFFFF : 0x1FFFFFFF));
            lift(v, has, glowOf(v), 16);
        });
        if (firstTile == null) firstTile = f;
        return f;
    }

    /** An app: its TV banner (or icon on a card), name underneath when there is no banner. */
    private View appTile(final AppEntry a, boolean fav) {
        final FrameLayout f = tile(a.label, null, 0, null, v -> openApp(a));
        f.setTag((fav ? "fav:" : "app:") + a.pkg);
        Integer bc = BRAND.get(a.pkg);
        if (bc != null) glows.put(f, bc);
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
        String pic = Thumbs.uri(this, w.u);                // the frame where you stopped
        if (!pic.isEmpty()) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            ZhHomeExtras.poster(this, pic, dp(240), iv);
            View sc = new View(this);
            sc.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xE6000000, 0x00000000}));
            f.addView(sc, new FrameLayout.LayoutParams(-1, -1));
        }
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
            List<android.media.tv.TvInputInfo> all = tim.getTvInputList();
            Map<String, String> behind = new HashMap<>();             // HDMI port → what is plugged in (HDMI-CEC)
            for (android.media.tv.TvInputInfo ti : all) {
                if (ti.getParentId() == null) continue;
                try {
                    CharSequence c = ti.loadLabel(this);
                    if (c != null && c.length() > 0 && !behind.containsKey(ti.getParentId())) behind.put(ti.getParentId(), c.toString());
                } catch (Throwable ignored) {
                }
            }
            for (android.media.tv.TvInputInfo ti : all) {
                if (!ti.isPassthroughInput() || ti.getParentId() != null) continue;
                if (Build.VERSION.SDK_INT >= 21 && ti.isHidden(this)) continue;
                CharSequence custom = Build.VERSION.SDK_INT >= 21 ? ti.loadCustomLabel(this) : null;
                CharSequence name = custom != null && custom.length() > 0 ? custom : ti.loadLabel(this);
                String n = String.valueOf(name);
                String dev = behind.get(ti.getId());
                if (dev != null && !n.contains(dev)) n = n + " · " + dev;
                out.add(new Object[]{ti.getId(), n});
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

    // ---------------------------------------------------------------- modern focus: lift, thin ring, coloured glow

    private final java.util.WeakHashMap<View, Integer> glows = new java.util.WeakHashMap<>();

    private int glowOf(View v) {
        Integer g = glows.get(v);
        return g != null ? g : ZhHomeExtras.accent();
    }

    /** Focused: a little bigger and higher, a thin white ring, a soft glow in the tile's own colour. */
    private void lift(View v, boolean has, int glow, float radius) {
        v.animate().scaleX(has ? 1.07f : 1f).scaleY(has ? 1.07f : 1f)
                .translationY(has && !lite ? -dp(4) : 0).translationZ(has && !lite ? dp(18) : 0)
                .setDuration(lite ? 0 : 160).start();
        if (Build.VERSION.SDK_INT >= 28) {
            v.setOutlineSpotShadowColor(has ? glow : Color.BLACK);
            v.setOutlineAmbientShadowColor(has ? glow : Color.BLACK);
        }
        if (Build.VERSION.SDK_INT >= 23) {
            if (has) {
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(dp(radius));
                ring.setStroke(dp(2), 0xEBFFFFFF);
                v.setForeground(ring);
            } else v.setForeground(null);
        }
    }

    private Drawable ring(float r) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(r));
        g.setStroke(dp(2), 0xEBFFFFFF);
        return g;
    }

    /** The main colour of a picture (1 × 1 copy), for the glow. */
    private static int avgColour(Drawable d, int def) {
        try {
            if (d instanceof android.graphics.drawable.BitmapDrawable) {
                Bitmap b = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
                if (b != null) {
                    Bitmap one = Bitmap.createScaledBitmap(b, 1, 1, true);
                    int c = one.getPixel(0, 0) | 0xFF000000;
                    if (one != b) one.recycle();
                    float[] hsv = new float[3];
                    Color.colorToHSV(c, hsv);
                    hsv[1] = Math.min(1f, hsv[1] * 1.4f);
                    hsv[2] = Math.max(0.6f, hsv[2]);
                    return Color.HSVToColor(hsv);
                }
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    // ---------------------------------------------------------------- hero: the focused show, big (Google TV-like)

    private ImageView heroImg;
    private View fgView;                                  // the person in front of the clock (depth wallpaper)
    private View heroShade;
    private LinearLayout heroBox;
    private TextView heroApp, heroTitle, heroSub;
    private View heroFill;
    private ZhHomeExtras.Card heroCard;
    private final List<View> heroViews = new ArrayList<>();

    /** Behind everything but the photo: the show's picture and a shade for the words (not in light mode). */
    private void addHeroBackdrop() {
        heroImg = null;
        heroShade = null;
        heroCard = null;
        heroViews.clear();
        if (lite || !ZhHomeExtras.kwOn() || "off".equals(Store.getStr(ZhHomeExtras.L_HERO, "clock"))) return;
        heroImg = new ImageView(this);
        heroImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroImg.setAlpha(0f);
        wallView.addView(heroImg, new FrameLayout.LayoutParams(-1, -1));
        heroShade = new View(this);
        heroShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xEB05080C, 0x8C05080C, 0x0005080C}));
        heroShade.setAlpha(0f);
        wallView.addView(heroShade, new FrameLayout.LayoutParams(-1, -1));
        heroViews.add(heroImg);
        heroViews.add(heroShade);
    }

    /** The words: app, big title, episode / time left, progress. Left side, under the top bar. */
    private void addHeroText(int top) {
        String hm = Store.getStr(ZhHomeExtras.L_HERO, "clock");
        if ("off".equals(hm)) return;
        heroUnderClock = "clock".equals(hm) && !cinema() && !ZhHomeExtras.kids() && clockBox != null;
        boolean small = "small".equals(hm) || "clock".equals(hm);
        heroBox = new LinearLayout(this);
        heroBox.setOrientation(LinearLayout.VERTICAL);
        heroBox.setAlpha(0f);
        heroApp = Ui.text(this, 13, Color.WHITE, true);
        heroApp.setLetterSpacing(0.15f);
        heroBox.addView(heroApp);
        heroTitle = Ui.text(this, heroUnderClock ? 26 : small ? 30 : 40, Color.WHITE, true);
        heroTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        heroTitle.setLetterSpacing(-0.02f);
        heroTitle.setMaxLines(2);
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        heroTitle.setShadowLayer(dp(10), 0, dp(1), 0x80000000);
        heroTitle.setPadding(0, dp(6), 0, dp(6));
        heroBox.addView(heroTitle);
        heroSub = Ui.text(this, 16, 0xD9FFFFFF, false);
        heroBox.addView(heroSub);
        FrameLayout bar = new FrameLayout(this);
        bar.setBackground(Ui.card(this, 0x38FFFFFF, 0, 2));
        heroFill = new View(this);
        heroFill.setBackground(Ui.card(this, Color.WHITE, 0, 2));
        bar.addView(heroFill, new FrameLayout.LayoutParams(0, dp(4)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(300), dp(4));
        bl.topMargin = dp(12);
        heroBox.addView(bar, bl);
        heroBar = bar;
        TextView ok = Ui.text(this, 13, 0xB3FFFFFF, false);
        ok.setText("▶  " + T.t("OK to resume"));
        ok.setPadding(0, dp(12), 0, 0);
        heroBox.addView(ok);
        heroOk = ok;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(600), -2, Gravity.TOP | Gravity.START);
        lp.setMargins(dp(56), top, 0, 0);
        if (heroUnderClock) {                              // under the big clock, lined up with it
            String cx = Store.getStr(ZhHomeExtras.L_CLOCK_X, "center");
            int g = "left".equals(cx) ? Gravity.START : "right".equals(cx) ? Gravity.END : Gravity.CENTER_HORIZONTAL;
            heroBox.setGravity(g);
            for (int i = 0; i < heroBox.getChildCount(); i++)
                if (heroBox.getChildAt(i) instanceof TextView) ((TextView) heroBox.getChildAt(i)).setGravity(g);
            lp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
            lp.setMargins(dp(56), top, dp(56), 0);
        }
        wallView.addView(heroBox, lp);
        heroViews.add(heroBox);
    }

    private void showHero(ZhHomeExtras.Card k, int glow) {
        main.removeCallbacks(heroOff);
        if (heroBox == null) return;
        heroCard = k;
        heroCompact(heroUnderClock && heroRoom < 2);
        if (heroUnderClock && heroOk != null) heroOk.setVisibility(View.GONE);   // under the clock: keep it short
        String app = k.w != null ? "ZH PLAY" : String.valueOf(AppsHub.label(this, k.pkg)).toUpperCase(Locale.getDefault());
        boolean kid = ZhHomeExtras.kids();
        heroApp.setText(kid ? T.t("Hi! What shall we watch?") : app);
        heroApp.setLetterSpacing(kid ? 0f : 0.15f);
        heroApp.setTextColor(kid ? 0xFFFDE68A : glow);
        if (kid && kidsHi != null) kidsHi.animate().alpha(0f).setDuration(lite ? 0 : 200).start();
        heroTitle.setText(k.title);
        String sub = k.sub;
        int dot = sub.indexOf(" · ");
        heroSub.setText(dot > 0 && k.w == null ? sub.substring(dot + 3) : sub);
        if (k.dur > 0 && k.pos > 0) {
            heroFill.getLayoutParams().width = (int) (dp(300) * Math.min(1f, (float) k.pos / k.dur));
            heroFill.requestLayout();
            ((View) heroFill.getParent()).setVisibility(View.VISIBLE);
        } else ((View) heroFill.getParent()).setVisibility(View.GONE);
        long d = lite ? 0 : 260;
        heroTitle.setMaxLines(heroUnderClock ? 1 : 2);
        if (heroUnderClock) {                              // straight to its place under the clock: no jump
            heroBox.setTranslationY(clockRect().bottom + dp(6) - heroBox.getTop());
            heroBox.animate().alpha(heroRoom == 0 ? 0f : 1f).setDuration(d).start();
        } else {
            heroBox.setTranslationY(0);
            heroBox.animate().alpha(1f).setDuration(d).start();
        }
        heroBox.post(this::fitHero);
        if (!heroUnderClock) {                             // the big clock steps aside; the time shows small by Wi-Fi
            heroUp = true;
            updateClock();
            if (clockBox != null && !cinema() && !ZhHomeExtras.kids()) clockBox.animate().alpha(0f).setDuration(d).start();
        }
        if (heroImg != null && fgView != null) fgView.animate().alpha(0f).setDuration(d).start();   // the show's picture is in front now
        if (heroImg != null) {
            if (!k.poster.isEmpty()) {
                // keep the last picture until the new one is ready (no flash of the wallpaper between cards)
                ZhHomeExtras.poster(this, k.poster, Math.min(1280, getResources().getDisplayMetrics().widthPixels / 2 + 320), heroImg);
                heroImg.animate().alpha(1f).setDuration(d).start();
            } else heroImg.animate().alpha(0f).setDuration(d).start();
            heroShade.animate().alpha(1f).setDuration(d).start();
        }
    }

    private final Runnable heroOff = this::hideHero;
    private View kwAnchor;                                // the Keep watching row: the title stays above it
    private boolean heroUp;

    /** Never on top of the cards: the words sit just above the Keep watching row; long titles go to one line. */
    private boolean heroUnderClock;
    private View dockView, hiView;
    private boolean fitting;

    /** Lowest edge of what sits at the top (music card, a clock that is showing), in wallView pixels. */
    private float topBusy() {
        float b = 0;
        if (npCard != null && npCard.getVisibility() == View.VISIBLE)
            b = Math.max(b, npCard.getY() + npCard.getHeight() + dp(10));
        if (clockBox != null && clockBox.getAlpha() > 0.5f && (cinema() || ZhHomeExtras.kids()))
            b = Math.max(b, clockBox.getY() + clockBox.getHeight() * clockBox.getScaleY() + dp(10));
        return b;
    }

    private static boolean hit(android.graphics.RectF a, android.graphics.RectF b) {
        return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom;
    }

    private View heroBar, heroOk;
    private int heroRoom = 2;                             // under the clock: 2 full · 1 title only · 0 no words
    private float clockS = 1f, clockTy = 0f;              // how the clock is drawn after the fit (targets)

    /** Title only (no episode line / bar / hint) when there is little room. */
    private void heroCompact(boolean on) {
        int v = on ? View.GONE : View.VISIBLE;
        if (heroSub != null && heroSub.getVisibility() != v) heroSub.setVisibility(v);
        if (heroBar != null && heroBar.getVisibility() != v && (on || heroCard == null || heroCard.dur > 0)) heroBar.setVisibility(v);
        if (heroOk != null && heroOk.getVisibility() != v) heroOk.setVisibility(v);
    }

    /** The clock's date + time at its normal size and place (not the empty width of its row). */
    private android.graphics.RectF clockRect1() {
        LinearLayout ck = (LinearLayout) clockBox;
        float l = Float.MAX_VALUE, r = 0, b = 0;
        for (int i = 0; i < ck.getChildCount(); i++) {
            View c = ck.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            l = Math.min(l, c.getLeft());
            r = Math.max(r, c.getRight());
            b = Math.max(b, c.getBottom());
        }
        if (l == Float.MAX_VALUE) l = 0;
        return new android.graphics.RectF(ck.getLeft() + l, ck.getTop(), ck.getLeft() + r, ck.getTop() + b);
    }

    /** Where the clock is drawn after the fit. */
    private android.graphics.RectF clockRect() {
        android.graphics.RectF c = clockRect1();
        if (clockBox != null && !cinema() && !ZhHomeExtras.kids()) {
            float cx = c.centerX(), w = c.width() * clockS, top = c.top + clockTy;
            return new android.graphics.RectF(cx - w / 2f, top, cx + w / 2f, top + c.height() * clockS);
        }
        return c;
    }

    /**
     * After every layout: nothing may overlap, whatever sizes and places were chosen on the phone.
     * Only what is drawn is adjusted (scale / shift); the saved choices stay exactly as set, so a bigger TV
     * or a smaller title brings them back.
     */
    private void fitLayout() {
        if (fitting || fullView || wallView.getVisibility() != View.VISIBLE || wallView.getHeight() == 0) return;
        fitting = true;
        try {
            if (ZhHomeExtras.kids()) fitKids();
            else if (cinema()) fitCinema();
            else fitWall();
            if (heroCard != null) fitHero();
        } catch (Throwable ignored) {
        } finally {
            fitting = false;
        }
    }

    private void fitWall() {
        if (clockBox == null || dockView == null) return;
        LinearLayout ck = (LinearLayout) clockBox;
        if (npCard != null) npCard.setTranslationX(0);
        android.graphics.RectF c = clockRect1();
        ck.setPivotX(c.centerX() - ck.getLeft());
        ck.setPivotY(0);
        float dockTop = dockView.getY() - dp(14);
        float h = c.height(), top = c.top;
        // 1 · the music card: move it to the free side, else the clock goes under it
        if (npCard != null && npCard.getVisibility() == View.VISIBLE) {
            android.graphics.RectF np = new android.graphics.RectF(npCard.getX(), npCard.getY(), npCard.getX() + npCard.getWidth(), npCard.getY() + npCard.getHeight());
            if (hit(np, c)) {
                float W = wallView.getWidth();
                boolean onLeft = np.centerX() < W / 2f;
                float targetX = onLeft ? W - npCard.getWidth() - dp(32) : dp(32);
                android.graphics.RectF moved = new android.graphics.RectF(targetX, np.top, targetX + npCard.getWidth(), np.bottom);
                if (!hit(moved, c)) npCard.setTranslationX(targetX - npCard.getLeft());
                else top = Math.max(top, np.bottom + dp(8));
            }
        }
        // 2 · Wi-Fi / time at the top right
        if (net != null) {
            android.graphics.RectF nr = new android.graphics.RectF(net.getX() - dp(8), net.getY(), net.getX() + net.getWidth(), net.getY() + net.getHeight());
            android.graphics.RectF cc = new android.graphics.RectF(c.left, top, c.right, top + h);
            if (hit(nr, cc)) top = Math.max(top, nr.bottom + dp(6));
        }
        // 3 · the bottom block: the clock gets smaller (down to half), then moves up.
        //     With "title under the clock" a one-line title always has room (fixed — the same for every card,
        //     so nothing grows or shrinks while moving between cards).
        float reserve = heroUnderClock && kwAnchor != null ? dp(66) : 0;
        float s = Math.min(1f, (dockTop - reserve - top) / Math.max(1f, h));
        if (reserve > 0 && s < 0.6f) {                     // not below 60% for the title: then the title steps out instead
            s = Math.min(Math.min(1f, (dockTop - top) / Math.max(1f, h)), 0.6f);
        }
        if (s < 0.5f) {
            s = 0.5f;
            top = Math.max(dp(8), dockTop - h * s);
        }
        float ty = top - c.top;
        if (heroUnderClock) {                              // room under the clock, decided once — same for every card
            float room = dockTop + dp(2) - (top + h * s + dp(6));
            heroRoom = room >= dp(96) ? 2 : room >= dp(60) ? 1 : 0;
        }
        if (Math.abs(s - clockS) > 0.005f || Math.abs(ty - clockTy) > 0.5f) {
            clockS = s;
            clockTy = ty;
            ck.animate().scaleX(s).scaleY(s).translationY(ty).setDuration(lite ? 0 : 200).start();
        }
    }

    private void fitCinema() {
        if (dockView == null) return;
        dockView.setTranslationY(0);
        float busy = topBusy();
        if (dockView.getY() < busy) dockView.setTranslationY(busy - dockView.getY());   // bottom block never over the clock / music
    }

    private void fitKids() {
        if (dockView == null) return;
        dockView.setTranslationY(0);
        float busy = topBusy();
        if (hiView != null && hiView.getVisibility() == View.VISIBLE && hiView.getAlpha() > 0.1f) {
            float hiBottom = hiView.getY() + hiView.getHeight() + dp(10);
            if (dockView.getY() < hiBottom) hiView.setVisibility(View.INVISIBLE);       // no room: the greeting steps out
        }
        if (dockView.getY() < busy) dockView.setTranslationY(busy - dockView.getY());
    }

    private void fitHero() {
        if (heroBox == null || kwAnchor == null || !kwAnchor.isAttachedToWindow()) return;
        if (heroUnderClock && clockBox != null) {          // just under the clock (it moves with the layout settings)
            float want = clockRect().bottom + dp(6);               // the clock may be drawn smaller (fit)
            heroBox.setTranslationY(want - heroBox.getTop());
            if (heroRoom == 0) heroBox.setAlpha(0f);       // no room: the cards show the title anyway
            return;
        }
        int[] a = new int[2], w = new int[2];
        kwAnchor.getLocationInWindow(a);
        wallView.getLocationInWindow(w);
        float limit = a[1] - w[1] - dp(18);                // the words must end above this line
        float top = heroBox.getTop();
        if (top + heroBox.getHeight() <= limit) {
            heroBox.setTranslationY(0);
            return;
        }
        if (heroTitle.getMaxLines() > 1 && heroTitle.getLineCount() > 1) {
            heroTitle.setMaxLines(1);                      // first: one line, then measure again
            heroBox.post(this::fitHero);
            return;
        }
        if (heroSub != null && heroSub.getVisibility() == View.VISIBLE
                && limit - heroBox.getHeight() < Math.max(dp(56), topBusy())) {
            heroCompact(true);                             // then: the title alone
            heroBox.post(this::fitHero);
            return;
        }
        float minTop = Math.max(dp(56), topBusy());          // under the top bar, the music card, a visible clock
        heroBox.setTranslationY(Math.max(minTop - top, limit - heroBox.getHeight() - top));
    }

    private void hideHero() {
        heroCard = null;
        main.post(this::fitLayout);                        // the clock gets its room back
        if (heroUp) {
            heroUp = false;
            updateClock();
        }
        long d = lite ? 0 : 220;
        for (View v : heroViews) v.animate().alpha(0f).setDuration(d).start();
        if (clockBox != null && !faded) clockBox.animate().alpha(1f).setDuration(d).start();
        if (fgView != null) fgView.animate().alpha(1f).setDuration(d).start();     // the clock behind the person again
        if (kidsHi != null && kidsHi.isAttachedToWindow() && !faded) kidsHi.animate().alpha(1f).setDuration(d).start();
    }

    // ---------------------------------------------------------------- extras (ZhHomeExtras)

    // ================================================================== extras (ZhHomeExtras) — rows

    private boolean kwHasZh;                              // the Keep watching row already shows ZH Play's own

    // ---------------------------------------------------------------- carousel rows (focused tile slides to its place)

    static final int MAX_DOCK = 14;                       // favourites in the Theme 1 bar (slides when more than fit)
    private final java.util.WeakHashMap<HorizontalScrollView, Boolean> carousels = new java.util.WeakHashMap<>();

    /** centre: the focused tile slides to the middle (Theme 1 / Cinema / Kids); else to the left edge (All apps). */
    private void carousel(HorizontalScrollView hs, boolean centre) {
        hs.setSmoothScrollingEnabled(!lite);
        carousels.put(hs, centre);
    }

    private void carouselTo(View n) {
        if (n == null) return;
        android.view.ViewParent p = n.getParent();
        while (p instanceof View && !(p instanceof HorizontalScrollView && carousels.containsKey(p))) p = p.getParent();
        if (!(p instanceof HorizontalScrollView)) return;
        final HorizontalScrollView hs = (HorizontalScrollView) p;
        Boolean centre = carousels.get(hs);
        int x = 0;
        View v = n;
        while (v != hs) {
            x += v.getLeft();
            android.view.ViewParent pp = v.getParent();
            if (!(pp instanceof View)) return;
            v = (View) pp;
            if (v != hs) x -= v.getScrollX();
        }
        final int target = Math.max(0, centre != null && centre ? x + n.getWidth() / 2 - hs.getWidth() / 2 : x - dp(40));
        hs.post(() -> {
            if (lite) hs.scrollTo(target, 0);
            else hs.smoothScrollTo(target, 0);
        });
    }

    private void keep(View v) {
        keepViews.add(v);
    }

    /** The wallpaper photo and person layer at screen size (light mode: 16-bit photo, at most 1280 wide). */
    private void loadPictures() {
        String ver = Store.getStr(Wall.K_VER, "0") + (lite ? "L" : "");
        if (ver.equals(loadedVer) && (bgBmp != null || !Wall.file(this, false).exists())) return;
        loadedVer = ver;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int maxW = lite ? Math.min(1280, Math.max(960, sw)) : Math.max(1280, sw);
        bgBmp = Wall.load(Wall.file(this, false), maxW, lite);
        fgBmp = Store.getBool(Wall.K_DEPTH, false) ? Wall.load(Wall.file(this, true), maxW, false) : null;
    }

    /** Day / night colour over the photo (changes with the clock). */
    private void addTint() {
        tintView = new View(this);
        tintView.setBackgroundColor(ZhHomeExtras.tint());
        keep(tintView);
        wallView.addView(tintView, new FrameLayout.LayoutParams(-1, -1));
    }

    /** A sideways row of Keep watching cards, or null (off / nothing on the go). */
    private View kwRow(int w, int h, int max, Set<String> only) {
        kwHasZh = false;
        if (!ZhHomeExtras.kwOn()) return null;
        List<ZhHomeExtras.Card> cards = ZhHomeExtras.cards(this, only, lite ? Math.min(max, 4) : max);
        if (cards.isEmpty()) return null;
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        LinearLayout r = new LinearLayout(this);
        r.setClipChildren(false);
        r.setPadding(dp(8), dp(6), dp(8), dp(6));
        for (int i = 0; i < cards.size(); i++) {
            ZhHomeExtras.Card k = cards.get(i);
            View c = kwCard(k, w, h);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            lp.setMargins(i == 0 ? 0 : dp(14), 0, 0, 0);
            r.addView(c, lp);
            if (kwFirst == null) kwFirst = c;
            if (k.w != null) kwHasZh = true;
            if (pill != null) c.setNextFocusUpId(pill.getId());
        }
        hs.addView(r);
        carousel(hs, true);
        return hs;
    }

    /** One show: its poster (or the app's banner), the title, the app / episode, how far you got. */
    private View kwCard(final ZhHomeExtras.Card k, int w, int h) {
        View keepFirst = firstTile;
        FrameLayout f = tile(k.title, null, 0, null, v -> ZhHomeExtras.open(this, k));
        firstTile = keepFirst;                            // Home still starts on the apps (unless chosen)
        f.setId(View.generateViewId());
        f.setTag("kw:" + k.pkg + ":" + k.title);
        f.removeAllViews();
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        if (!k.poster.isEmpty()) ZhHomeExtras.poster(this, k.poster, w, iv);
        else {
            Drawable d = art.get(k.pkg);
            if (d != null) cardArt(iv, d);
            else {
                final AppEntry a = new AppEntry();
                a.pkg = k.pkg;
                a.label = k.title;
                bg.execute(() -> {
                    Drawable dd = loadArt(a);
                    main.post(() -> {
                        if (dd == null) return;
                        art.put(a.pkg, dd);
                        cardArt(iv, dd);
                    });
                });
            }
        }
        View sc = new View(this);
        sc.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xE6000000, 0x00000000}));
        f.addView(sc, new FrameLayout.LayoutParams(-1, h * 3 / 4, Gravity.BOTTOM));
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(10), 0, dp(10), dp(8));
        TextView t = Ui.text(this, 13, Color.WHITE, true);
        t.setText(k.title);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t);
        TextView sub = Ui.text(this, 11, 0xB3FFFFFF, false);
        sub.setText(k.sub);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(sub);
        if (k.dur > 0 && k.pos > 0) {
            FrameLayout bar = new FrameLayout(this);
            bar.setBackground(Ui.card(this, 0x40FFFFFF, 0, 2));
            View fill = new View(this);
            fill.setBackground(Ui.card(this, ZhHomeExtras.accent(), 0, 2));
            bar.addView(fill, new FrameLayout.LayoutParams((int) ((w - dp(20)) * Math.min(1f, (float) k.pos / k.dur)), dp(3)));
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(3));
            bl.topMargin = dp(5);
            c.addView(bar, bl);
        }
        f.addView(c, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        f.setBackground(Ui.card(this, 0x1AFFFFFF, 0, 16));
        f.setOnFocusChangeListener((v, has) -> {
            int glow = avgColour(iv.getDrawable(), ZhHomeExtras.accent());
            lift(v, has, glow, 16);
            if (has) showHero(k, glow);
            else {
                main.removeCallbacks(heroOff);
                main.postDelayed(heroOff, 80);              // moving to another card shows that one instead
            }
        });
        return f;
    }

    private void cardArt(ImageView iv, Drawable d) {
        iv.setImageDrawable(d);
        boolean banner = d.getIntrinsicWidth() > d.getIntrinsicHeight() * 1.4f;
        iv.setScaleType(banner ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        if (!banner) iv.setPadding(dp(20), dp(8), dp(20), dp(34));
    }

    // ---------------------------------------------------------------- Now playing card

    private String npIcon = "pause";

    private void nowCard(int gravity, int left, int top) {
        if (!Store.getBool(ZhHomeExtras.K_NP, true)) return;
        LinearLayout c = new LinearLayout(this);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(6), dp(6), dp(8), dp(6));
        c.setBackground(Ui.card(this, 0x8C14161E, 0x1FFFFFFF, 26));
        npArt = new ImageView(this);
        npArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        npArt.setBackground(Ui.card(this, 0xFF2C3039, 0, 20));
        npArt.setClipToOutline(true);
        c.addView(npArt, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(10), 0, dp(6), 0);
        npTitle = Ui.text(this, 14, Color.WHITE, true);
        npTitle.setSingleLine(true);
        npTitle.setEllipsize(TextUtils.TruncateAt.END);
        npTitle.setMaxWidth(dp(220));
        tx.addView(npTitle);
        npSub = Ui.text(this, 12, 0xB3FFFFFF, false);
        npSub.setSingleLine(true);
        npSub.setEllipsize(TextUtils.TruncateAt.END);
        npSub.setMaxWidth(dp(220));
        tx.addView(npSub);
        c.addView(tx);
        c.addView(npBtn("skip-back", "prev"));
        npPlay = npBtn("pause", "toggle");
        c.addView(npPlay);
        c.addView(npBtn("skip-forward", "next"));
        c.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, gravity);
        if ((gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END) lp.setMargins(0, top, left, 0);
        else lp.setMargins(left, top, 0, 0);
        wallView.addView(c, lp);
        npCard = c;
    }

    private ImageView npBtn(final String icon, final String cmd) {
        final ImageView b = new ImageView(this);
        b.setImageDrawable(new UiKit.Icon(this, icon, 18, Color.WHITE));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        b.setTag("np:" + cmd);
        b.setContentDescription(cmd);
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? Ui.card(this, 0xFFFFFFFF, 0, 18) : null);
            String ic = "toggle".equals(cmd) ? npIcon : icon;
            b.setImageDrawable(new UiKit.Icon(this, ic, 18, has ? 0xFF111111 : Color.WHITE));
        });
        b.setOnClickListener(v -> {
            ZhHomeExtras.control(this, cmd);
            main.postDelayed(this::refreshNow, 700);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(36), dp(36));
        lp.leftMargin = dp(4);
        b.setLayoutParams(lp);
        return b;
    }

    private void refreshNow() {
        if (npCard == null) return;
        ZhHomeExtras.Now n = ZhHomeExtras.now(this);
        if (n == null) {
            if (npCard.getVisibility() == View.VISIBLE && npCard.findFocus() != null && firstTile != null) firstTile.requestFocus();
            npCard.setVisibility(View.GONE);
            return;
        }
        npTitle.setText(n.title);
        String who = n.artist.isEmpty() ? n.app : n.artist + " · " + n.app;
        if (n.playing) {
            android.text.SpannableString ss = new android.text.SpannableString("● " + who);
            ss.setSpan(new android.text.style.ForegroundColorSpan(ZhHomeExtras.accent()), 0, 1, 0);
            npSub.setText(ss);
        } else npSub.setText(who);
        if (n.art != null) npArt.setImageBitmap(n.art);
        else npArt.setImageDrawable(new UiKit.Icon(this, "music", 22, 0xCCFFFFFF));
        npIcon = n.playing ? "pause" : "play";
        npPlay.setImageDrawable(new UiKit.Icon(this, npIcon, 18, npPlay.hasFocus() ? 0xFF111111 : Color.WHITE));
        npCard.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------- idle fade · start focus · keys

    private void idleReset() {
        main.removeCallbacks(idleRun);
        int m = Store.getInt(ZhHomeExtras.K_IDLE, 5);
        if (m > 0 && resumed) main.postDelayed(idleRun, m * 60000L);
    }

    /** Nothing pressed for a while: only the photo and the clock stay (kind to OLED screens). */
    private void fadeOut() {
        if (!resumed || faded || fullView || wallView.getVisibility() != View.VISIBLE || panel != null) return;
        faded = true;
        hideHero();
        for (int i = 0; i < wallView.getChildCount(); i++) {
            View v = wallView.getChildAt(i);
            if (keepViews.contains(v)) continue;
            v.animate().alpha(0f).setDuration(lite ? 0 : 900).start();
        }
        showIdlePicture();
        main.postDelayed(shiftRun, 60000);
    }

    // ---------------------------------------------------------------- the idle clock's own picture (set from the phone)

    private FrameLayout idleLayer;
    private TextView idleClock, idleDate;

    /**
     * Idle with its own picture: the photo full screen, the big clock, and the person drawn again in front of it
     * (like an iPhone lock screen). Decoded only now and let go when a key is pressed — nothing kept in memory.
     */
    private void showIdlePicture() {
        java.io.File f = Wall.idleFile(this, false);
        if (!f.exists()) return;                          // none: the home wallpaper stays, as before
        int sw = getResources().getDisplayMetrics().widthPixels;
        int maxW = lite ? Math.min(1280, Math.max(960, sw)) : Math.max(1280, sw);
        Bitmap ib = Wall.load(f, maxW, lite);
        if (ib == null) return;
        Bitmap ifg = Store.getBool(Wall.K_IDLE_DEPTH, false) ? Wall.load(Wall.idleFile(this, true), maxW, false) : null;
        idleLayer = new FrameLayout(this);
        ImageView b = new ImageView(this);
        b.setScaleType(ImageView.ScaleType.CENTER_CROP);
        b.setImageBitmap(ib);
        idleLayer.addView(b, new FrameLayout.LayoutParams(-1, -1));
        int dim = Store.getInt(Wall.K_DIM, 20);
        if (dim > 0) {
            View d = new View(this);
            d.setBackgroundColor(Color.argb(Math.min(204, dim * 255 / 100), 0, 0, 0));
            idleLayer.addView(d, new FrameLayout.LayoutParams(-1, -1));
        }
        View t = new View(this);
        t.setBackgroundColor(ZhHomeExtras.tint());
        idleLayer.addView(t, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout ck = new LinearLayout(this);
        ck.setOrientation(LinearLayout.VERTICAL);
        ck.setGravity(Gravity.CENTER_HORIZONTAL);
        int col = Wall.color();
        idleDate = Ui.text(this, 22, col, false);
        idleDate.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        idleDate.setShadowLayer(dp(9), 0, dp(1), 0x59000000);
        idleClock = Ui.text(this, 150, col, false);
        idleClock.setIncludeFontPadding(false);
        idleClock.setTypeface(Wall.typeface());
        if (!"thin".equals(Store.getStr(Wall.K_STYLE, "bold"))) idleClock.setLetterSpacing(-0.03f);
        idleClock.setShadowLayer(dp(14), 0, dp(2), 0x59000000);
        ck.addView(idleDate, new LinearLayout.LayoutParams(-2, -2));
        ck.addView(idleClock, new LinearLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        cl.topMargin = dp(44);
        idleLayer.addView(ck, cl);
        if (ifg != null) {
            ImageView fgi = new ImageView(this);
            fgi.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fgi.setImageBitmap(ifg);
            idleLayer.addView(fgi, new FrameLayout.LayoutParams(-1, -1));
        }
        idleLayer.setAlpha(0f);
        wallView.addView(idleLayer, new FrameLayout.LayoutParams(-1, -1));
        idleLayer.animate().alpha(1f).setDuration(lite ? 0 : 900).start();
        updateClock();
    }

    private void hideIdlePicture() {
        if (idleLayer == null) return;
        wallView.removeView(idleLayer);                   // the pictures go with it
        idleLayer = null;
        idleClock = null;
        idleDate = null;
    }

    private void fadeIn() {
        faded = false;
        hideIdlePicture();
        main.removeCallbacks(shiftRun);
        for (int i = 0; i < wallView.getChildCount(); i++) {
            View v = wallView.getChildAt(i);
            if (keepViews.contains(v) || heroViews.contains(v)) continue;
            v.animate().alpha(1f).setDuration(lite ? 0 : 250).start();
        }
        if (clockBox != null) {
            clockBox.setTranslationX(0);
            clockBox.setTranslationY(clockTy);              // back to its fitted place
        }
        View f = getCurrentFocus();                       // back on a show: its hero again
        if (f != null && f.getOnFocusChangeListener() != null && f.getTag() != null && String.valueOf(f.getTag()).startsWith("kw:"))
            f.getOnFocusChangeListener().onFocusChange(f, true);
        idleReset();
    }

    /** Where Home lands: the apps (default), Keep watching, or the top (profile / quick buttons). */
    private void focusStart() {
        String st = Store.getStr(ZhHomeExtras.K_START, "apps");
        View f = null;
        if ("watch".equals(st)) f = kwFirst;
        else if ("top".equals(st)) {
            if (pill != null) f = pill;
            else if (npCard != null && npCard.getVisibility() == View.VISIBLE) f = npPlay;
        }
        if (f == null || !f.isAttachedToWindow()) f = firstTile;
        if (f != null) f.requestFocus();
    }

    private static int dirOf(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return View.FOCUS_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return View.FOCUS_DOWN;
            default: return 0;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (down) {
            idleReset();
            if (faded) {                                  // the first press only wakes the home
                fadeIn();
                swallowUp = k;
                return true;
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP && swallowUp == k) {
            swallowUp = -1;
            return true;
        }
        if (down && ZhHomeExtras.kids() && k == KeyEvent.KEYCODE_SETTINGS) {
            grownUps();
            return true;
        }
        // Gear / Settings button. With Google TV's home switched off nothing else catches it (KTC boards send
        // KEY_CALENDAR, others SETTINGS or NOTIFICATION), so ZH Home opens the TV's Settings itself.
        if (!ZhHomeExtras.kids() && (k == KeyEvent.KEYCODE_SETTINGS || k == KeyEvent.KEYCODE_CALENDAR
                || k == KeyEvent.KEYCODE_NOTIFICATION)) {
            if (down && e.getRepeatCount() == 0) settings(Settings.ACTION_SETTINGS);
            return true;
        }
        int dir = dirOf(k);
        if (down && dir != 0) {
            if (probe != null) probe.kick();
            String ck = ZhHomeExtras.click();
            if (!"tv".equals(ck)) {                       // move the focus ourselves: no built-in click
                View f = getCurrentFocus();
                if (f != null) {
                    View n = f.focusSearch(dir);
                    if (n != null && n != f && n.requestFocus(dir)) {
                        if ("soft".equals(ck)) ZhHomeExtras.tick();
                        return true;
                    }
                }
            }
        }
        if (down && e.getRepeatCount() == 0 && "soft".equals(ZhHomeExtras.click())
                && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER))
            ZhHomeExtras.tick();
        return super.dispatchKeyEvent(e);
    }

    // ---------------------------------------------------------------- 🧒 kids mode

    /** Kids: big shows and only the allowed apps; Grown-ups + parent PIN to leave. */
    private void buildKids() {
        View had = getCurrentFocus();
        Object hadTag = had == null ? null : had.getTag();
        wallView.removeAllViews();
        firstTile = null;
        pill = null;
        panel = null;

        loadPictures();
        ImageView bgi = new ImageView(this);
        bgi.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (bgBmp != null) bgi.setImageBitmap(bgBmp);
        else bgi.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF1E3A8A, 0xFF6D28D9, 0xFFDB2777}));
        keep(bgi);
        wallView.addView(bgi, new FrameLayout.LayoutParams(-1, -1));
        View dm = new View(this);
        dm.setBackgroundColor(0x4D000000);
        keep(dm);
        wallView.addView(dm, new FrameLayout.LayoutParams(-1, -1));
        addTint();
        addHeroBackdrop();

        LinearLayout tl = new LinearLayout(this);
        tl.setOrientation(LinearLayout.VERTICAL);
        clock = Ui.text(this, 20, Color.WHITE, true);            // small time: the shows are the big thing
        clock.setIncludeFontPadding(false);
        tl.addView(clock);
        date = Ui.text(this, 1, 0, false);
        date.setVisibility(View.GONE);
        tl.addView(date);
        net = Ui.text(this, 1, 0, false);
        net.setVisibility(View.GONE);
        FrameLayout.LayoutParams tll = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        tll.setMargins(dp(44), dp(30), 0, 0);
        keep(tl);
        clockBox = tl;
        wallView.addView(tl, tll);

        TextView gu = chip(T.t("Grown-ups"), "lock", v -> grownUps());
        gu.setTag("kids:grown");
        FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(-2, dp(34), Gravity.TOP | Gravity.END);
        gl.setMargins(0, dp(34), dp(40), 0);
        wallView.addView(gu, gl);

        TextView hi = Ui.text(this, 40, Color.WHITE, true);          // shown while no show is focused
        hi.setText(T.t("Hi! What shall we watch?"));
        hi.setShadowLayer(dp(8), 0, dp(1), 0x80000000);
        FrameLayout.LayoutParams hil = new FrameLayout.LayoutParams(dp(640), -2, Gravity.TOP | Gravity.START);
        hil.setMargins(dp(56), dp(120), 0, 0);
        wallView.addView(hi, hil);
        hiView = hi;
        kidsHi = hi;
        addHeroText(dp(96));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        Set<String> allowed = ZhHomeExtras.kidsApps();
        float kks = ZhHomeExtras.pct(ZhHomeExtras.L_CARDS);
        View kw = kwRow(dp(Math.round(240 * kks)), dp(Math.round(135 * kks)), 6, allowed);
        kwAnchor = kw;
        if (kw != null) {
            LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
            kl.bottomMargin = dp(14);
            col.addView(kw, kl);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        LinearLayout ar = new LinearLayout(this);
        ar.setClipChildren(false);
        ar.setPadding(dp(10), dp(10), dp(10), dp(10));
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();
        for (AppEntry a : apps(this)) if (allowed.contains(a.pkg) && !byPkg.containsKey(a.pkg)) byPkg.put(a.pkg, a);
        int n = 0;
        for (AppEntry a : byPkg.values()) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(n == 0 ? 0 : dp(26), 0, 0, 0);
            ar.addView(kidsAppTile(a), lp);
            n++;
        }
        if (n == 0) {
            TextView none = Ui.text(this, 15, 0xCCFFFFFF, false);
            none.setText(T.t("No apps chosen yet — Grown-ups → PIN → change the kids' apps"));
            ar.addView(none);
            firstTile = gu;
        }
        hs.addView(ar);
        col.addView(hs);
        carousel(hs, true);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.START);
        cl.setMargins(dp(46), 0, 0, dp(30));
        wallView.addView(col, cl);
        dockView = col;

        final Object want = hadTag;
        main.post(() -> {
            View f = want == null ? null : wallView.findViewWithTag(want);
            if (f != null) f.requestFocus();
            else if (firstTile != null) firstTile.requestFocus();
        });
    }

    private TextView kidsHi;

    /** A kids' app: its round-cornered icon with the name under it (big, easy). */
    private View kidsAppTile(final AppEntry a) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setClipChildren(false);
        final FrameLayout box = new FrameLayout(this);
        box.setFocusable(true);
        box.setClickable(true);
        box.setTag("kid:" + a.pkg);
        box.setContentDescription(a.label);
        box.setBackground(Ui.card(this, 0x24FFFFFF, 0, 26));
        box.setClipToOutline(true);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(14), dp(14), dp(14), dp(14));
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        Drawable d = art.get("icon:" + a.pkg);
        if (d != null) iv.setImageDrawable(d);
        else bgLoadIcon(a, iv);
        box.setOnClickListener(v -> openApp(a));
        Integer b = BRAND.get(a.pkg);
        glows.put(box, b != null ? b : ZhHomeExtras.accent());
        box.setOnFocusChangeListener((v, has) -> lift(v, has, glowOf(v), 26));
        c.addView(box, new LinearLayout.LayoutParams(dp(84), dp(84)));
        TextView t = Ui.text(this, 13, 0xD9FFFFFF, false);
        t.setText(a.label);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setMaxWidth(dp(110));
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(8), 0, 0);
        c.addView(t);
        if (firstTile == null) firstTile = box;
        return c;
    }

    private void grownUps() {
        ZhHomeExtras.grownUps(this, () -> {
            String[] items = {T.t("Leave kids mode"), T.t("Change the kids' apps or PIN")};
            new GlassDialog(this).setTitle(T.t("Grown-ups")).setItems(items, (d, w) -> {
                if (w == 0) {
                    Store.putBool(ZhHomeExtras.K_KIDS, false);
                    render();
                } else ZhHomeExtras.kidsSetup(this, apps(this), this::render);
            }).setNegativeButton(T.t("Close"), null).show();
        });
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
        new GlassDialog(this).setTitle(a.label).setItems(items.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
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
        new GlassDialog(this).setTitle(T.t("Add to favourites")).setItems(names, (d, w) -> {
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
        static final String K_IDLE_DEPTH = "zh_idle_depth"; // idle picture: person in front of the clock

        static java.io.File file(Context c, boolean fg) {
            return new java.io.File(c.getFilesDir(), fg ? "zh_wall_fg.png" : "zh_wall.jpg");
        }

        /** The idle clock's own picture (and its person layer); none = the home wallpaper is used. */
        static java.io.File idleFile(Context c, boolean fg) {
            return new java.io.File(c.getFilesDir(), fg ? "zh_idle_fg.png" : "zh_idle.jpg");
        }

        static void clearIdle(Context c) {
            //noinspection ResultOfMethodCallIgnored
            idleFile(c, false).delete();
            //noinspection ResultOfMethodCallIgnored
            idleFile(c, true).delete();
            Store.putBool(K_IDLE_DEPTH, false);
            changed();
        }

        static boolean isImage(java.io.File f) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
            return o.outWidth > 0 && o.outHeight > 0;
        }

        /** Decoded no wider than about maxW (memory: 1 GB TVs). Null when there is none. */
        static Bitmap load(java.io.File f, int maxW) {
            return load(f, maxW, false);
        }

        /** rgb565: half the memory (no see-through parts — the photo, not the person layer). */
        static Bitmap load(java.io.File f, int maxW, boolean rgb565) {
            try {
                if (!f.exists()) return null;
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                int s = 1;
                while (o.outWidth / (s * 2) >= maxW) s *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = s;
                if (rgb565) o.inPreferredConfig = Bitmap.Config.RGB_565;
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
                        .put("city", Store.getStr(ZhWeather.K_CITY, "")).put("face", Store.getInt(StandByView.K_FACE, 0))
                        .put("hasIdle", idleFile(c, false).exists()).put("idleDepth", Store.getBool(K_IDLE_DEPTH, false));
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
            bootChecks = 0;
        }

        private static int bootChecks;

        /**
         * The accessibility service just started (TV restart, ZH Play update): if the TV's own home is on the
         * screen, open ZH Home. Checked at 2, 5, 9, 15, 25 and 40 s, since Google TV's home can take a while.
         */
        static void atStart(final TvAccess s) {
            if (!on()) return;
            bootChecks = 6;
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            final long[] at = {2000, 5000, 9000, 15000, 25000, 40000};
            for (final long t : at) {
                h.postDelayed(() -> {
                    if (bootChecks <= 0 || !on()) return;          // ZH Home already up (launched() stops the checks)
                    bootChecks--;
                    String p = s.frontPackage();
                    if (p == null) return;
                    boolean stock = false;
                    for (String k : stockHomes(s)) if (k.startsWith(p + "/")) stock = true;
                    if (!stock) return;
                    lastOpen = 0;                                  // not a repeat: always allowed
                    pendingAt = -1;
                    try {
                        s.startActivity(new Intent(s, ZhLauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                    } catch (Throwable ignored) {
                    }
                }, t);
            }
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
                    "✨ " + T.t("Home extras: Keep watching, Now playing, light mode, sleep timer…"),
                    (ZhHomeExtras.kids() ? "✓ " : "") + "🧒 " + T.t("Kids mode (parent PIN, chosen apps only)"),
                    T.t("1. Make ZH Home the default home app (if this TV allows it)"),
                    (on() ? "✓ " : "") + T.t("2. Home button helper (works on every TV)") + (on() && !acc ? "  — " + T.t("turn on ZH Play in Accessibility") : ""),
                    T.t("3. Remove the TV's own home screen (computer + ADB, for experts)"),
                    T.t("Open the TV's own home screen"),
                    "↩ " + T.t("Back to the TV's original home screen (undo everything)")};
            new GlassDialog(a).setTitle(T.t("ZH Home setup") + "\n" + status).setItems(items, (d, w0) -> {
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
                if (w0 == items.length - 1) {                     // undo: the TV's own home again
                    ZhHomeUndo.dialog(a);
                    return;
                }
                if (w0 == 2) {
                    if (a instanceof ZhLauncherActivity) ZhHomeExtras.settingsDialog((ZhLauncherActivity) a);
                    return;
                }
                if (w0 == 3) {
                    ZhHomeExtras.kidsSetup(a, apps(a), Wall::changed);
                    return;
                }
                int w = w0 - 4;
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
            new GlassDialog(a).setTitle(T.t("Home button helper"))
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
            new GlassDialog(a).setTitle(T.t("Remove the TV's own home screen (ADB)"))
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
