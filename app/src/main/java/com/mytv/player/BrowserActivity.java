package com.mytv.player;

import android.annotation.SuppressLint;
import android.app.PictureInPictureParams;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Browse the web, search, and play what you find: video/stream links found on a page show up
 * under "🎬 Videos"; long-press (or OK on) a link to play it. TV remote uses an on-screen cursor.
 */
public class BrowserActivity extends AppCompatActivity {
    public static final String EXTRA_URL = "url";
    /** Opened from Music to LISTEN: audio only; the browser steps back once the sound starts. */
    public static final String EXTRA_LISTEN = "listen";
    /** A magnet / .torrent link to add on seedr.cc (used when Seedr's app API refuses to add). */
    public static final String EXTRA_SEEDR_ADD = "seedr_add";
    // ---- Browser pinch-to-zoom (works on YouTube and every site) ----
    // WebView already has built-in pinch-zoom but it doesn't work in fullscreen mode (the system WebView
    // intercepts touch events for the address bar area). We attach a ScaleGestureDetector to webBox
    // so pinch-zoom works everywhere, and a reset-zoom button in fullscreen.
    private float userZoom = 1f, userZoomAnchorX, userZoomAnchorY;
    private long lastTapMs;
    private volatile boolean pageVideo, inPipSession;
    static boolean pipAuto() { return Store.getBool("b_pip", true); }

    private final Runnable pipKeepAlive = new Runnable() {
        @Override public void run() {
            if (!isInPictureInPictureMode()) return;
            resumeMediaForPip();
            main.postDelayed(this, 2500);
        }
    };
    private static final float ZOOM_MIN = 0.5f, ZOOM_MAX = 5f;

    /** Apply zoom via WebView's native zoom API — this works inside YouTube fullscreen
     *  because it zooms at the compositor level, bypassing CSS stacking contexts. */
    @SuppressWarnings("deprecation")
    private void applyBrowserZoom() {
        if (web == null) return;
        // setInitialScale(100) = 1×, setInitialScale(200) = 2×, etc.
        int pct = Math.round(userZoom * 100);
        // WebView.zoomTo() is the modern API (API 21+) but needs reflection; use setInitialScale
        // with a reload trick. Better: use zoomBy through the built-in zoom if available.
        // The reliable cross-version approach: pinch dispatched to the WebView directly via ScaleGestureDetector
        // → WebView's own zoom handling which works everywhere including inside iframes/fullscreen.
        // We set initial scale and let WebView handle the rest.
        web.getSettings().setLoadWithOverviewMode(false);
        web.getSettings().setUseWideViewPort(true);
        web.setInitialScale(pct);
        // Also zoom via JS visualViewport if the page supports it (YouTube fullscreen uses this)
        String js;
        if (Math.abs(userZoom - 1f) < 0.01f) {
            js = "(function(){try{document.documentElement.style.zoom='';}catch(e){}})();";
        } else {
            js = String.format(java.util.Locale.US,
                    "(function(){try{document.documentElement.style.zoom='%f';}catch(e){}})();",
                    userZoom);
        }
        web.evaluateJavascript(js, null);
        View btn = root.findViewWithTag("fs_fit");
        if (btn instanceof ImageView) {
            boolean zoomed = userZoom > 1.01f;
            UiKit.setIcon(this, (ImageView) btn, zoomed ? "zoom-out" : "zoom-in", 22, zoomed ? Ui.ACCENT : android.graphics.Color.WHITE);
            btn.setContentDescription(T.t(zoomed ? "Reset zoom" : "Pinch to zoom"));
        }
    }

    private void resetBrowserZoom() {
        userZoom = 1f;
        applyBrowserZoom();
        UiKit.makeToast(this, T.t("Zoom reset"), Toast.LENGTH_SHORT).show();
    }

    private boolean listenBack;

    private WebView web;
    private EditText bar;
    private ProgressBar loading;
    private CursorView cursor;
    private FrameLayout root, webBox;
    private LinearLayout mainColumn, topBar;
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private final Map<String, String> found = new LinkedHashMap<>();
    /** url → {Referer, Origin} the page sent for it (the player iframe's, not always the tab's). */
    private final Map<String, String[]> foundHdr = new java.util.concurrent.ConcurrentHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean tv;

    static final String[][] DEFAULT_BOOKMARKS = {
            {"Google", "https://www.google.com"},
            {"YouTube", "https://m.youtube.com"},
            {"Internet Archive – free movies", "https://archive.org/details/movies"},
            {"Dailymotion", "https://www.dailymotion.com"},
            {"Vimeo", "https://vimeo.com/watch"},
            {"Wikipedia", "https://www.wikipedia.org"},
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Store.init(this);
        Ui.apply(this, darkChrome());
        super.onCreate(savedInstanceState);
        BrowserPrefs.endPrivate();                                  // anything a private tab left last time: gone
        systemBars();
        if (sleepAt > 0) {
            if (sleepAt < SystemClock.elapsedRealtime()) sleepAt = 0;
            else main.post(sleepFire);
        }
        tv = Ui.isTv(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        mainColumn = new LinearLayout(this);
        mainColumn.setOrientation(LinearLayout.VERTICAL);
        root.addView(mainColumn, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Shield.init(this);
        final boolean narrow = getResources().getConfiguration().screenWidthDp < 600 && !tv;

        // ---- top: toolbar (address bar, compact VPN button, Shield, Videos tracker, Tabs)
        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 8);
        topBar.setPadding(p, Ui.dp(this, 4), p, p);
        topBar.setBackgroundColor(Ui.BAR);
        if (!narrow) {
            topBar.addView(navBtn("arrow-left", v -> { if (web.canGoBack()) web.goBack(); }));
            topBar.addView(navBtn("arrow-right", v -> { if (web.canGoForward()) web.goForward(); }));
            topBar.addView(navBtn("house", v -> home()));
        }
        LinearLayout omni = new LinearLayout(this);
        omni.setGravity(Gravity.CENTER_VERTICAL);
        omni.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
        omni.setBackground(Ui.card(this, Ui.FIELD, Ui.STROKE, 24));
        siteIcon = new ImageView(this);
        siteIcon.setScaleType(ImageView.ScaleType.CENTER);
        omni.addView(siteIcon, new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26)));
        siteIcon.setContentDescription(T.t("Site settings"));
        siteIcon.setOnClickListener(v -> SiteSettings.show(this, hosts.get(web), () -> web.reload()));
        bar = new EditText(this);
        bar.setSingleLine(true);
        bar.setHint(T.t("Search or type a web address"));
        bar.setTextColor(Ui.TEXT);
        bar.setHintTextColor(Ui.DIM);
        bar.setTextSize(15);
        bar.setBackground(null);
        bar.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        bar.setImeOptions(EditorInfo.IME_ACTION_GO);
        bar.setSelectAllOnFocus(true);
        bar.setOnEditorActionListener((v, a1, e) -> {
            hideSuggest();
            go(bar.getText().toString());
            bar.clearFocus();
            return true;
        });
        bar.setOnFocusChangeListener((v, f) -> {
            if (f) {
                String u = web.getUrl();
                bar.setText(u == null || u.startsWith("data:") || u.startsWith("about:") || u.contains("tamilcastplay.local") ? "" : u);
                bar.selectAll();
            } else {
                hideSuggest();
                updateOmni();
            }
        });
        bar.addTextChangedListener(new android.text.TextWatcher() {
            int before;

            public void beforeTextChanged(CharSequence c, int st, int cnt, int after) {
                before = c.length();
            }

            public void onTextChanged(CharSequence c, int st, int b, int cnt) {
            }

            public void afterTextChanged(android.text.Editable e) {
                if (completing || !bar.hasFocus()) return;
                boolean typedMore = e.length() > before;
                suggest(e.toString(), typedMore);
            }
        });
        omni.addView(bar, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1));
        reloadBtn = new ImageView(this);
        reloadBtn.setScaleType(ImageView.ScaleType.CENTER);
        reloadBtn.setImageDrawable(new UiKit.Icon(this, "refresh-cw", 18, Ui.DIM));
        reloadBtn.setFocusable(true);
        reloadBtn.setOnClickListener(v -> {
            if (pageLoading) web.stopLoading();
            else web.reload();
        });
        omni.addView(reloadBtn, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
        if (!tv && Store.getBool("b_mic", true)) {                     // Voice search (Browser settings → General)
            ImageView mic = new ImageView(this);
            mic.setScaleType(ImageView.ScaleType.CENTER);
            mic.setImageDrawable(new UiKit.Icon(this, "mic", 18, Ui.DIM));
            mic.setContentDescription(T.t("Voice search"));
            mic.setFocusable(true);
            mic.setOnClickListener(v -> voiceSearch());
            omni.addView(mic, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 40)));
        }
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1);
        olp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 6), 0);
        topBar.addView(omni, olp);

        // Compact VPN Logo Button
        vpnIcon = UiKit.roundButton(this, "lock", 42, false, v -> WgVpn.panel(this));
        vpnIcon.setContentDescription("VPN");
        LinearLayout.LayoutParams vpnLp = new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42));
        vpnLp.setMargins(0, 0, Ui.dp(this, 4), 0);
        topBar.addView(vpnIcon, vpnLp);

        // Brave-style shield with blocked trackers count
        FrameLayout sh = new FrameLayout(this);
        shieldIcon = UiKit.roundButton(this, "shield-check", 42, false, v -> shieldPanel());
        sh.addView(shieldIcon, new FrameLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));
        shieldBadge = Ui.text(this, 10, Color.WHITE, true);
        shieldBadge.setGravity(Gravity.CENTER);
        shieldBadge.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        shieldBadge.setBackground(Ui.card(this, SHIELD_ORANGE, 0, 9));
        sh.addView(shieldBadge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 18), Gravity.TOP | Gravity.END));
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shLp.setMargins(0, 0, Ui.dp(this, 4), 0);
        topBar.addView(sh, shLp);

        // Compact Videos Button with Ad-Tracker Badge Style
        FrameLayout vidBox = new FrameLayout(this);
        videosIcon = UiKit.roundButton(this, "film", 42, false, v -> showVideos());
        videosIcon.setContentDescription(T.t("Videos on page"));
        vidBox.addView(videosIcon, new FrameLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));
        videosBadge = Ui.text(this, 10, Color.WHITE, true);
        videosBadge.setGravity(Gravity.CENTER);
        videosBadge.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        videosBadge.setBackground(Ui.card(this, Ui.ACCENT, 0, 9));
        videosBadge.setVisibility(View.GONE);
        vidBox.addView(videosBadge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 18), Gravity.TOP | Gravity.END));
        topBar.addView(vidBox);
        // PiP button in the address bar — shown when a video is playing (like Brave)
        if (!tv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            pipBarBtn = UiKit.roundButton(this, "maximize", 42, false, v -> enterPipMode());
            pipBarBtn.setContentDescription(T.t("Picture in Picture"));
            pipBarBtn.setVisibility(View.GONE);
            LinearLayout.LayoutParams pipLp = new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42));
            pipLp.setMargins(0, 0, Ui.dp(this, 4), 0);
            topBar.addView(pipBarBtn, pipLp);
        }

        tabsBtn = tabCounter();
        if (!narrow) {
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
            tl.setMargins(Ui.dp(this, 6), 0, 0, 0);
            topBar.addView(tabsBtn, tl);
            topBar.addView(navBtn("ellipsis-vertical", v -> menu()));
        }
        mainColumn.addView(topBar);

        loading = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loading.setMax(100);
        loading.setProgressDrawable(new android.graphics.drawable.ClipDrawable(Ui.gradient(this, 0), Gravity.START,
                android.graphics.drawable.ClipDrawable.HORIZONTAL));
        loading.setBackgroundColor(0x00000000);
        mainColumn.addView(loading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3)));
        bottomBar = narrow ? buildBottomBar() : null;
        webBox = new FrameLayout(this);
        web = new BgWebView(this);
        tabs.add(web);
        webBox.addView(web, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (tv) {
            cursor = new CursorView(this);
            webBox.addView(cursor, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        // Pinch-to-zoom on the WebView: use WebView's built-in zoom by forwarding touch events
        // through a ScaleGestureDetector that calls zoomIn/zoomOut on the WebView itself.
        final android.view.ScaleGestureDetector pinchZ = new android.view.ScaleGestureDetector(this,
            new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(android.view.ScaleGestureDetector d) {
                    userZoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, userZoom * d.getScaleFactor()));
                    applyBrowserZoom();
                    return true;
                }
        });
        webBox.setOnTouchListener((v2, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                // store coordinates so the long-press handler can ask JS what's under the finger
                web.evaluateJavascript("window._zhLpX=" + (int)ev.getX()
                        + ";window._zhLpY=" + (int)ev.getY() + ";", null);
            }
            if (ev.getPointerCount() >= 2) {
                pinchZ.onTouchEvent(ev);
                return true;                    // consume two-finger events, leave single-finger to WebView
            }
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP && userZoom > 1.01f) {
                long now = System.currentTimeMillis();
                if (now - lastTapMs < 300) { resetBrowserZoom(); return true; }  // double-tap resets
                lastTapMs = now;
            }
            return false;
        });
        mainColumn.addView(webBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        findBar = buildFindBar();
        mainColumn.addView(findBar);
        if (bottomBar != null) mainColumn.addView(bottomBar);
        setContentView(root);
        if (Store.getBool("b_appmode", false)) main.post(() -> setAppMode(true, false));
        watchAudioDevices();                                           // Bluetooth on / off: keep page sound alive   // App mode stays on until you leave it

        configure(web);

        // Start-up: bring back the last tabs (or the home page), then open what was asked for.
        boolean restoring = (Store.getBool("b_restore", true) || Store.getBool("b_restore_once", false))
                && !BrowserData.savedTabs().isEmpty();
        Store.putBool("b_restore_once", false);
        if (restoring) restoreTabs();
        String wanted = intentUrl(getIntent());
        if (wanted == null) {
            if (!restoring) home();
        } else if (restoring) {
            newTab(wanted);                      // keep the restored tabs, the new link opens beside them
        } else {
            go(wanted);                          // first tab
        }
        String seedrAdd = getIntent().getStringExtra(EXTRA_SEEDR_ADD);
        if (seedrAdd != null) sendToSeedr(seedrAdd);
        if (tv) web.requestFocus();
        WgVpn.onChange = () -> main.post(this::updateVpnBar);
        updateVpnBar();
        buildEqFab();
        BrowserExtras.applyNight(this);                           // Night light
        swipeTabs();                                              // swipe the address bar to change tab
        MusicFx.onChange = () -> main.post(() -> {
            String js = BrowserMedia.eqCall();
            for (WebView t : tabs) t.evaluateJavascript(js, null);
        });
        BrowserPlayService.control = c -> main.post(() -> {
            for (WebView t : tabs) t.evaluateJavascript("window.__zhCmd&&window.__zhCmd('" + c + "')", null);
        });
    }

    // ---------------------------------------------------------------- Picture-in-Picture (PiP)
    // Script overrides the Page Visibility API and intercepts programmatic pause attempts
    /** The ZH Play logo (orange தீ on black) for the start page — embedded, the page has no files of its own. */
    private static final String START_LOGO = "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAPYElEQVR42u2da5Ac11XHf/fenufuzr6klVaS4+hhRU8LWbJiZFzBMSAIUNhxPpAQx0AlgeJhUpUUAccxrsKGGAc+UHxyChvzIWWTGEIIEEkxsR27DLYsWQE9SrIUyav3SrurfcxMz3Tfy4d7e7b3IWl3vTs7I82tau1qune6+3/ued5zzhVMfUhAAKH7fxbYAuwAbgduBla7a67nYYAjwEngLWAn8DaQd+eVu0bP5k1V7Pf1wJPAMXejxmGxeNJhMxlmMx4iNqM3AM8ApXE3DxxX6BsIcO3eORj3eclhtGES/N7XrH8M8GM3Kt9ggE+FIOXY/32H2Yy5IfqDTuD7DeBnTIjvOwynRYTowtudsmkA//4IccRhOSUiSPdzK9AXA78B6syOCLs+h2kc4ysq3E7geAP8WSfCcYftFRWzcid2N8CfMyLsdhir8fJeObPqz4DfduaVR2PM1pAO01WOED+MHDbhThrnxf5vjBNEA7dZ96CNm+gbnXIWMkaAh4GE0+B1Db64yjHPj6Udxg87zGX0TGuA/U7s1NXsF+4thBAYY9DGvtlV7expXj8HXBAAm4DDkQ74MnCXYw9VD8BLYY/IOYkDmZCCtBJkPUmTJ8l4koQSSAGBnni9EqJaUy4KZiaAIrBbuKjmQRfN1FezU2tlKAGhQ68lKdnaleKOxRnWdyRZ0qToSCuySpBUAk8IO+W0wdeGS8WQnwwG7Ov1eeNcgb0XfIruy+LfO4cjwvgksE4AHwFeioWba1rcRHx8c4vH725s5RMrW1ie81BKgAFjINRWtOjxekGAJ0BamUUp0By7XOY7x4f5ux9f5sxIUC0iRN7yPQJ4HPhKrYufOPhf3NzGn27poDPr4Zc1fmgInTyPgLZSRYx5Z+0IRIUYgpQnSHqSc8MBf/jqBb797nA1iBBh/YRwAaMdtSx+Ihg9KXjmnkV8el2OvB9SCg1CCMCQVpKU55A3Bq1BGxPTGQIpqZwvOMJJIQiNIev0xP3/cYbvHB+x+sXMuRjaKYB3gZVucolaBF+6Gfnczy/iM+tb6R8J8KRAG0gpQdoTHL9c5rUzBfZf9OkZDugrhhRDO+uVsEq5K6tYkUuwaUGKu5ZkWNSkGPI1wn1/SgkGS5qtL7zHqeEAMXdEiLA+5jnwqVX5H4H/1ds7KuAnpCAwhtakomc44Ik9fXzr6BD9/tRXAW9q9viTLR18fkOOQmBQAgqBpqvZ43Prczz6P31IBHNkpEZYr5yzO8ymtXPXkgwv3beUQtk4U9LQlla8fqbAp3ed48RQMMG+v9J7WwlkKjL+6bu7+OyGVgZ9jQCaEoI3z/v8zIs9FX0xlwDJ+ZrV6hqH58BMSMHX71yAxJqToYFcSvGj0wV+6btnODFkxZFw5wJtwZ38MJXzCWmf49lDgwTaVKZkoGFxVtHkyarMzHkJuE1ZrhrDZ9e1sq07w0AhQElLkPP5gN/YdY6hskY5jpjJMwhgJDCEmglKV1RJIHvVFSnW4nhgTY57VzVT8LW1TK4gJA1wV3eGQjlERUrXEzz6yiV6hgM8aWfsVEMVo3Q1FW/4I0vSpD3B5aJGCIEn4WIxZKSsrz8COIuRrV0pPr42h84H1im6yiiUtQ0fGMh4goOXSjx7aDBikCmZG6GZeHFSCT6+spmvbuskX9ZIKQi1QSnJngs+oamOZzwvImi4pPHzIQOFEO8KBIg+VVI45Qql0HBTi8eue5fyBy/3cqi/dEWQIpGyui3Bw1s7ODcSUjaGhBQszio2L0yxsTNFMTAExlQ4tBwa/v7g5TlXvvNKgJakJJVVdGEQSlw1bljWJmbPW8J8dFmWV+5fxq/9+xneOFuc1GmqhHnbkzy4qQ1KepQFDQShYaiknT4wKCFoySoeef0ib1/w59oRmx8CRC/0+tkirT8eoFjSyEm0nRLWKWpLSZbnEizPJUh7gkFfIwX0F0PaU5J/+sVutn+rh1MjwSRK1Hq8CzMKvxjS77hNxMShEoKEhGxCUQoNX361l7/a21818OO6rmZHxhOs70jxextb+cyaHPmy9VzL2tCe9XjuwGV+8wfnJ4DmSUGgDU/duYAv3bkA8kFs+cO9ujFcLIS8fLrAX+/t57/PF6sK/rwRQE4x/G7GmayPbuvgsQ93MuiHNobvzt/2wnscu1weA170+093p9nenaEjKWlNKQTghzYsfbi/xJ4LRU7GHLmwymjUPAdEZmT0kPt+/QOsa0+SDwzaGNoyit956TxPHxiszPqZTIhp+Sf1roSvxRmRzR4PKXjOTNz1Xp5bF6bQzk43wK2dKZSwbn0EZjSzlBCjTpWZGNvWMb9ARSts5gYiQKQMA7eIciUDP3SyYV+vP0bRCgOLsqoSapio+GuawedXBI2XuStyCW5pS/DBXIIlWcWCrEdzQpCSwvoLBrqbFbctTBE5qgkh6C2GvHm+WEnvmJmFZsgmFf94aJAXjg5VvPbrkgNEzENd0uTxwJoWfnV5E+vak7SllE2WgUlDkaE25IPR4FnZGBakJfevan5fzxRqg8p4vHWuOMZrv+4I4MxzAL64uZ0/vq2driYPHRoKoWaopNGTpIuMynTGeM8CKGvIF8Ips3P8uyJ9E2hDm9QUguoKBK/qM99YT/i5n1vEfbe0UPBDBgoB0mUvRHGalBKouEaN6YI4BxggoQS59PQj637ZUHKhaOPC4LLKy1JeNcGXwsZ2nt+xmI+taKY/b2P5UaQzl5QIARcLIQf6SpweDhgqG8raWimhNtzSlmB7d4ZSYOPJCSk4lw/Y3ZOvrBlMhQtDbbizO8Oq1gQlPX+KumoEiJYW/+LDHXxsRTN9IwFJJTAGlISWhGRXzwjPHhzijXMFeoaDSe3yT65u4e6bshTL9mRaCY4OlPj8f12Y9jM9/dEu1ncmKfrXOQEia2dLV4ov/FQ7g4XQgg9IaW3v33rpPP/gwsyTecyRk9WUEBO8ZU+ISqDOTON5knL+l8GrqgMe2tRG0hM2/i6sWZnyBJ/cea6SjxNlsBozLrjmlhUn44rIopqO4RKa2ggBzPmacLRWuzir+IWbshRKBiUFoYGWlOSFo8N8+91hEk4PBIZqJ8xe3wSIuHx7d4bFTV7F6pDCBsX+dv+Ay78xNwzo1eUAZ2dvW5R2EWBr42eU4Eh/iXcu+hPETYMAsziiWMyH2hJgXN4O4CnB/oslSqFNirpB8Z9bAgjszJYCljV7hJHTYwwIwYE+fwyXNAgwRyPrSdpTikCPZi9jDGdGAm70MbcEcBM7rQQZz3mpwv1j4FLRxfSNaRBgTh0xSSUnc1Q0GQqBbnBANW5iruA8NfCfawI44MsGQh1basQWTGS8RilyVTgg1GY0AzlWItQgQJUIkA8MAyVdsfetGQpdGa9hhs61BBIuffxC3mammZiJtKxZNTigWjc4MVSuhCKitMHVbckx3vJUhifHqJcGAa7pCjjx8n+XSpWqB4FNjt3QmSSpRKVYYkoEEFEnhVGTtpK9IBoEmMQEteDsv+gThHYdQAgohobluaSNETH1ipSMN/GR/cDUK/7VCMbZn3t7fU4OBqTVaBZCNiXZcXOTfZApUEBgY0pjBJCAy+UGAa6qiJWA4bLm9bMFkp5NMZRCUA40n7qlBU9aPXA1ALVbmF/bnsDoWDWkgJ6hct1aU1WtkvzmkSEr74XtXJIvazZ3pXhwTQ5tuGK1jHRif2mzx5auNIVAj6aPGDjQV2oo4as6Yk7J/vBUgb0XijQl7JKkFIJ82fC17QtY256krG0JUZSfIyslq1ZRP3RrGwuytphCYAk2VNK8eb44bWvqhuMAKaCkDV97ux9PWfFhs9oMrSnJP/9yNxs7LRGixXftFuJL2nDvimYe2tTGsK9tprSBpoTktTMFjgyUq15YMVujalkRUdXhi8eG+ebhIT61NkffSEBKWS5YmUvw8n3LeObQIP/2kxFODJURCD7Q4nH/ymY+tz5X6XZiEyosW/3NOwN1q4CrSgAYbUb3+69c4EPtSbYsStNXCEhKQSEwpD3Bl7Z08IVNbQy4ArrWpO1iMlzSGEylWrKj2eMb+wf4QU++kvTV0AHX9AksBQZ8za987wyvnsrTkfUq8rusYaAQkA8MWU+Q9SxhBoqhFUfOEupo9vju0WH+6Ee9tnpmhuBr19og0LjDVF2MVb1XhHFrxOdGAnb862me2tOHAdoyHk2ebTMGNuO5UgMgbei6LePhScHX3+rjE/95lkJgKl3wZjJakhIvo+jMSBZk7O/ZRHWF2bwVaMSV5rqOJA+uyXHPsgwfzCUsMC51PNSG4cBwajjg1dMFvnHwMu+4KpmZPnx07wfW5Ni2OI3vOvmlkpLvHRth53sjSCGqYlXNa4VMvBlTBMxNzR6Lsh4tSdtwLx8YzucDTgwFlGLN9a6X7LmaqJKUrr/btUqCovWE2ZLT1tcQTofYKG1UHHJDESD+MJO18Ix6bVyPuRM1Xyd8vQ9Z77On3hcz67JF/fjK9vmsdL/hCBA3X7Mu2y6qbKzHeFBd6YDoYTcvTPGVrR2s70xigIOXSjyxp499vX7dKbW6ed6ormvbojS7711KLiXx3UpYKmF7vt39L6fY1+vPS9eT614JR61mH7+jk1xScilvWxeXQsOlfEhrWvLI1o7KtfVkBR2LvWPNsqk20JZSrG1PUigbkkpUmnQnpcAvGzYtSNGUkNPKspjH+QRwTGJ7R9f2xBExj/kqLeaqtw/DrBHgXQnsqXUCRBHUPj/k6ECJjGe7G1Z20NR2LeFAn89wWY9p8FTjBNgjsXtbhbWuD6I+E4+92YevDR1pVWlz3JlW5APDX+7pjzNMrYv+kHrbwkS6B/zZpRkev6OTVW1JMIbDA2UeeeMSr50tVK6p4TFmC5Pow6eok93zXH6vAUx3VpnFWTXpOWp/V72n4lRZg90Dty42Zh4PtKgf8KONoH2HOdKFIw4Dz8dkU23zcKzIQ8zyGsEcj0jXPu8w9xpbGVbX8pmwlaFyHyqg1xHj7nqwiupwRDsn/Tnwovt9jL3Q2M52HrazHW9qNzZ0nscNnePBucaW5vOwpXlcFIHdiP5I7It0A9BpmZsR+EccljCNnQqjCzuxO+2ZBiGmDbxx2HVOF3wm+YPHnPPQIMTUgPcdZswU/PGKGWAD8AxQGnfzoF486DnwaINxn5ccRhsmwe99jTgF1wNPuoWcxuy3xzGHyfrpzvrpUCfabzgKVWSBLdidWG930dTVN4AHHSnWk8BbwE7gbSAfA95MNSj7/49MCRyADyvqAAAAAElFTkSuQmCC";

    /** In PiP: detach the playing <video> from its clipping container and attach it directly to <body>
     * as a position:fixed full-screen overlay. YouTube's player keeps running; we just move where the
     * pixels appear. The original position is saved so PIP_UNFILL_JS can restore it exactly. */

    /**
     * PiP keep-alive for YouTube: YouTube uses an internal state machine whose scheduler bypasses
     * blocking HTMLMediaElement.pause — it checks its own playerState before honouring play().
     * Fix: MutationObserver catches the "paused-mode" class + a 900 ms interval calls playVideo()
     * while overriding pauseVideo/stopVideo so the scheduler cannot switch state.
     */
    private static final String PIP_BLOCK_PAUSE_JS =
            "(function(){\n"
            + "  if(window._zhPipGuard){clearInterval(window._zhPipGuard);window._zhPipGuard=null;}\n"
            + "  function spoof(){try{Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});}catch(e){}"
            + "try{Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});}catch(e){}}\n"
            + "  spoof();\n"
            + "  try{if(!window._zhOrig){window._zhOrig=HTMLMediaElement.prototype.pause;"
            + "HTMLMediaElement.prototype.pause=function(){if(!window._zhPipGuard)window._zhOrig.call(this);};}}catch(e){}\n"
            + "  function patchYt(){var mp=document.getElementById('movie_player');"
            + "if(!mp||mp._zhYtP)return;mp._zhYtP=true;"
            + "['pauseVideo','stopVideo'].forEach(function(fn){if(typeof mp[fn]==='function'){"
            + "mp['_O_'+fn]=mp[fn];mp[fn]=function(){if(!window._zhPipGuard&&mp['_O_'+fn])mp['_O_'+fn].call(mp);};}});}\n"
            + "  patchYt();\n"
            + "  try{if(window._zhMO)window._zhMO.disconnect();"
            + "window._zhMO=new MutationObserver(function(){patchYt();"
            + "var m=document.getElementById('movie_player');"
            + "if(m&&m.classList.contains('paused-mode')&&typeof m.playVideo==='function')m.playVideo();});"
            + "var m0=document.getElementById('movie_player');"
            + "if(m0)window._zhMO.observe(m0,{attributes:true,attributeFilter:['class']});}catch(e){}\n"
            + "  window._zhPipGuard=setInterval(function(){spoof();"
            + "try{var m=document.getElementById('movie_player');if(m&&typeof m.playVideo==='function')m.playVideo();}catch(e){}"
            + "document.querySelectorAll('video').forEach(function(v){"
            + "try{if(v.paused&&!v.ended){var p=v.play();if(p&&p.catch)p.catch(function(){});}}catch(e){}});},900);\n"
            + "})();";

    private static final String PIP_UNBLOCK_PAUSE_JS =
            "(function(){"
            + "if(window._zhPipGuard){clearInterval(window._zhPipGuard);window._zhPipGuard=null;}"
            + "if(window._zhMO){window._zhMO.disconnect();window._zhMO=null;}"
            + "try{if(window._zhOrig){HTMLMediaElement.prototype.pause=window._zhOrig;window._zhOrig=null;}}catch(e){}"
            + "try{var m=document.getElementById('movie_player');if(m&&m._zhYtP){m._zhYtP=false;"
            + "['pauseVideo','stopVideo'].forEach(function(fn){if(m['_O_'+fn])m[fn]=m['_O_'+fn];});}}catch(e){}"
            + "})();";

    public void resumeMediaForPip() {
        if (web != null) {
            try { web.onResume(); } catch (Exception ignored) {}
            // spoof document.hidden so the page doesn't pause on visibilitychange
            web.evaluateJavascript(
                "(function(){try{"
                + "Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});"
                + "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});"
                + "document.dispatchEvent(new Event('visibilitychange'));"
                + "}catch(e){}})();", null);
            if (isInPictureInPictureMode()) {
                web.evaluateJavascript(PIP_BLOCK_PAUSE_JS, null);
            }
        }
    }

    public boolean enterPipMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;
        try {
            PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
            View target = (customView != null && customView.getWidth() > 0) ? customView : webBox;
            float ar = (float) target.getWidth() / Math.max(1, target.getHeight());
            ar = Math.max(0.42f, Math.min(2.38f, ar));
            b.setAspectRatio(new Rational(Math.round(ar * 1000), 1000));
            Rect rect = new Rect();
            target.getGlobalVisibleRect(rect);
            b.setSourceRectHint(rect);
            return enterPictureInPictureMode(b.build());
        } catch (Exception e) {
            return false;
        }
    }

    /** Text-selection floating toolbar: Search, Translate, Share (plus system Copy / Select all). */
    @Override
    public void onActionModeStarted(android.view.ActionMode mode) {
        super.onActionModeStarted(mode);
        if (mode.getMenu() == null) return;
        // setShowAsAction returns void — assign MenuItem first, then set listener (no chaining).
        if (mode.getMenu().findItem(9876) == null) {
            android.view.MenuItem mi = mode.getMenu().add(android.view.Menu.NONE, 9876, 0, "🔍 " + T.t("Search in new tab"));
            mi.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
            mi.setOnMenuItemClickListener(item -> {
                handleSelectedText(mode, "search_tab");
                return true;
            });
        }
        if (mode.getMenu().findItem(9877) == null) {
            android.view.MenuItem mi = mode.getMenu().add(android.view.Menu.NONE, 9877, 1, "🌐 " + T.t("Web search"));
            mi.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
            mi.setOnMenuItemClickListener(item -> {
                handleSelectedText(mode, "search");
                return true;
            });
        }
        if (mode.getMenu().findItem(9878) == null) {
            android.view.MenuItem mi = mode.getMenu().add(android.view.Menu.NONE, 9878, 2, "🔤 " + T.t("Translate"));
            mi.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
            mi.setOnMenuItemClickListener(item -> {
                handleSelectedText(mode, "translate");
                return true;
            });
        }
        if (mode.getMenu().findItem(9879) == null) {
            android.view.MenuItem mi = mode.getMenu().add(android.view.Menu.NONE, 9879, 3, "📤 " + T.t("Share"));
            mi.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
            mi.setOnMenuItemClickListener(item -> {
                handleSelectedText(mode, "share");
                return true;
            });
        }
    }

    /** Read current selection and run Search / Translate / Share. */
    private void handleSelectedText(android.view.ActionMode mode, String action) {
        if (web == null) return;
        web.evaluateJavascript("(function(){var s=window.getSelection();return s?s.toString():''})()", val -> {
            if (val == null || "null".equals(val) || val.length() <= 2) return;
            String q = (val.length() >= 2 && val.charAt(0) == '"') ? val.substring(1, val.length() - 1) : val;
            q = q.replace("\\n", "\n").replace("\\\"", "\"").trim();
            if (q.isEmpty()) return;
            final String text = q;
            main.post(() -> {
                try {
                    if ("search_tab".equals(action)) {
                        newTab(BrowserLook.searchUrl() + android.net.Uri.encode(text));
                    } else if ("search".equals(action)) {
                        go(BrowserLook.searchUrl() + android.net.Uri.encode(text));
                    } else if ("translate".equals(action)) {
                        // Prefer a translate app via ACTION_PROCESS_TEXT; fall back to Google Translate in a new tab
                        boolean opened = false;
                        try {
                            Intent i = new Intent(Intent.ACTION_PROCESS_TEXT);
                            i.setType("text/plain");
                            i.putExtra(Intent.EXTRA_PROCESS_TEXT, text);
                            i.putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true);
                            if (i.resolveActivity(getPackageManager()) != null) {
                                startActivity(Intent.createChooser(i, T.t("Translate")));
                                opened = true;
                            }
                        } catch (Exception ignored) {
                        }
                        if (!opened) {
                            newTab("https://translate.google.com/?sl=auto&tl=en&text="
                                    + android.net.Uri.encode(text) + "&op=translate");
                        }
                    } else if ("share".equals(action)) {
                        startActivity(Intent.createChooser(
                                new Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_TEXT, text),
                                T.t("Share")));
                    }
                } catch (Exception ignored) {
                }
                try {
                    mode.finish();
                } catch (Exception ignored) {
                }
            });
        });
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // only for a playing VIDEO (songs / audio mode keep playing quietly in the background), and only if switched on
        if (!tv && pipAuto() && !audioMode() && (customView != null || (pagePlaying && pageVideo))) {
            enterPipMode();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        handlePipChange(isInPictureInPictureMode);
    }

    private void handlePipChange(boolean inPip) {
        main.removeCallbacks(pipKeepAlive);
        if (inPip) {
            if (topBar != null) topBar.setVisibility(View.GONE);
            if (bottomBar != null) bottomBar.setVisibility(View.GONE);
            if (findBar != null) findBar.setVisibility(View.GONE);
            if (loading != null) loading.setVisibility(View.GONE);
            if (eqFab != null) eqFab.setVisibility(View.GONE);
            if (fsSide != null) fsSide.setVisibility(View.GONE);
            if (lockLayer != null) lockLayer.setVisibility(View.GONE);
            View eq = root.findViewWithTag("fs_eq");
            if (eq != null) eq.setVisibility(View.GONE);
            View pipBtn = root.findViewWithTag("fs_pip");
            if (pipBtn != null) pipBtn.setVisibility(View.GONE);
            View fitBtn = root.findViewWithTag("fs_fit");
            if (fitBtn != null) fitBtn.setVisibility(View.GONE);
            hideSuggest();

            // Block YouTube's pause + force play a few times, then soft keep-alive
            if (web != null) {
                inPipSession = true;
                web.evaluateJavascript(PIP_BLOCK_PAUSE_JS, null);
            }
            resumeMediaForPip();
            main.postDelayed(this::resumeMediaForPip, 400);
            main.postDelayed(pipKeepAlive, 3000);
        } else {
            if (web != null) {
                inPipSession = false;
                web.evaluateJavascript(PIP_UNBLOCK_PAUSE_JS, null);
            }
            if (topBar != null) topBar.setVisibility(appMode ? View.GONE : View.VISIBLE);
            if (bottomBar != null) bottomBar.setVisibility(appMode ? View.GONE : View.VISIBLE);
            if (eqFab != null) eqFab.setVisibility(pageMedia && Store.getBool("b_eq", true) && customView == null ? View.VISIBLE : View.GONE);
            if (fsSide != null) fsSide.setVisibility(customView != null && !locked ? View.VISIBLE : View.GONE);
            if (lockLayer != null) lockLayer.setVisibility(View.VISIBLE);
            View eq = root.findViewWithTag("fs_eq");
            if (eq != null) eq.setVisibility(Store.getBool("b_eq", true) ? View.VISIBLE : View.GONE);
            View pipBtn = root.findViewWithTag("fs_pip");
            if (pipBtn != null) pipBtn.setVisibility(View.VISIBLE);
            View fitBtnR = root.findViewWithTag("fs_fit");
            if (fitBtnR != null) fitBtnR.setVisibility(View.VISIBLE);

            resumeMediaForPip();
        }
    }

    // ---------------------------------------------------------------- open tabs kept between starts
    private void restoreTabs() {
        List<String[]> st = BrowserData.savedTabs();
        int cur = 0;
        try {
            cur = Integer.parseInt(st.get(st.size() - 1)[2]);
        } catch (Exception ignored) {
        }
        go(st.get(0)[1]);
        for (int i = 1; i < st.size(); i++) newTab(st.get(i)[1]);
        try {                                                      // tab groups
            org.json.JSONArray gs = new org.json.JSONArray(Store.getStr("b_tab_groups", "[]"));
            for (int i = 0; i < gs.length() && i < tabs.size(); i++) {
                if (!gs.getString(i).isEmpty()) tabGroup.put(tabs.get(i), gs.getString(i));
            }
        } catch (Exception ignored) {
        }
        if (cur >= 0 && cur < tabs.size()) switchTo(tabs.get(cur));
    }

    private void saveTabs() {
        List<String[]> l = new ArrayList<>();
        org.json.JSONArray gs = new org.json.JSONArray();          // tab groups, in the same order
        boolean anyLoaded = false;
        for (WebView t : tabs) {
            String u = t.getUrl();
            if (u != null) anyLoaded = true;
            if (u != null && u.startsWith("http") && !privTabs.contains(t)) {
                l.add(new String[]{t.getTitle() == null ? "" : t.getTitle(), u});
                gs.put(tabGroup.get(t) == null ? "" : tabGroup.get(t));
            }
        }
        // Tabs that haven't loaded yet (start-up) must not wipe the last saved set.
        if (!anyLoaded && !tabs.isEmpty()) return;
        if (Store.getBool("b_private", false)) {
            l.clear();
            gs = new org.json.JSONArray();
        }
        BrowserData.saveTabs(l, Math.max(0, tabs.indexOf(web)));
        Store.putStr("b_tab_groups", gs.toString());
    }

    // ---------------------------------------------------------------- media on pages: background play, EQ button
    private ImageView eqFab;
    private volatile boolean pageMedia, pagePlaying;
    private String lastEqWarn = "";

    private void buildEqFab() {
        eqFab = UiKit.roundButton(this, "sliders-vertical", 50, true, v -> eqSheet());
        eqFab.setContentDescription(T.t("Equalizer"));
        eqFab.setElevation(Ui.dp(this, 8));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(this, 50), Ui.dp(this, 50), Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, Ui.dp(this, 16), Ui.dp(this, 16));
        webBox.addView(eqFab, lp);
        eqFab.setVisibility(View.GONE);
    }

    private volatile String pageSong = "";

    private void mediaState(boolean playing, String title, boolean video, boolean has) {
        mediaState(playing, title, video, has, -1, -1);
    }

    private void mediaState(boolean playing, String title, boolean video, boolean has, long pos, long dur) {
        updateVideos();
        if (!pageSong.isEmpty()) title = pageSong;
        else if (title != null) title = title.replaceAll("\\s*-\\s*YouTube$", "");
        pageMedia = has;
        pageVideo = playing && video;
        if (pipBarBtn != null) {
            pipBarBtn.setVisibility(!tv && playing && video && !audioMode() ? View.VISIBLE : View.GONE);
        }
        if (listenBack && playing) {                     // from Music: playing → back to where you were
            listenBack = false;
            UiKit.makeToast(this, "🎧 " + T.t("Playing in the background — use the notification to pause"), Toast.LENGTH_LONG).show();
            main.postDelayed(() -> moveTaskToBack(true), 1200);
        }
        pagePlaying = playing;
        // ownsFocus = true: the WebView asks Android for audio focus itself when sound plays. A second request from
        // ZH Play here knocked the page's own focus out → YouTube paused right after "Tap to unmute".
        // Other apps still pause the page (WebView's own focus); calls are still caught by the call watcher.
        if (playing) ZhAudioFocus.playing(this, "browser", browserFocus, true);
        else ZhAudioFocus.paused("browser");
        if (eqFab != null) eqFab.setVisibility(has && Store.getBool("b_eq", true) && customView == null ? View.VISIBLE : View.GONE);
        if (fsSide != null) fsSide.setVisibility(customView != null && !locked ? View.VISIBLE : View.GONE);
        if (!Store.getBool("b_bgplay", true)) return;
        if (playing) {
            askNotifications();
            BrowserPlayService.update(this, title, true, video, pos, dur);
        } else if (has && BrowserPlayService.title.length() > 0) BrowserPlayService.update(this, title, false, video, pos, dur);
        else if (!has) BrowserPlayService.stop(this);
    }

    private boolean askedNotif;

    private void askNotifications() {
        if (askedNotif || Build.VERSION.SDK_INT < 33 || tv) return;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        askedNotif = true;
        if (shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS) || !Store.getBool("asked_notif", false)) {
            Store.putBool("asked_notif", true);
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 76);
            return;
        }
        new UiDialog(this).setTitle(T.t("Play / pause from the notification"))
                .setMessage(T.t("Notifications are off for ZH Play, so the player controls (play / pause, timeline) can't be shown. Turn them on?"))
                .setPositiveButton(T.t("Open settings"), (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()));
                    } catch (Exception ignored) {
                    }
                })
                .setNegativeButton(T.t("Not now"), null).show();
    }

    private void injectMedia(WebView v) {
        v.evaluateJavascript(BrowserMedia.js(Store.getBool("b_bgplay", true)), null);
        v.evaluateJavascript(BrowserMedia.eqCall(), null);
    }

    // ---------------------------------------------------------------- equalizer panel over the page
    private void eqSheet() {
        final android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 14));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xF20B0B0F);
        float rr = Ui.dp(this, 22);
        bg.setCornerRadii(new float[]{rr, rr, rr, rr, 0, 0, 0, 0});
        box.setBackground(bg);
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, 16, android.graphics.Color.WHITE, true);
        t.setText(T.t("Equalizer"));
        h.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final android.widget.Button on = new android.widget.Button(this);
        on.setAllCaps(false);
        on.setTextColor(android.graphics.Color.WHITE);
        final Runnable paintOn = () -> {
            on.setText(MusicFx.on() ? "ON" : "OFF");
            on.setBackground(MusicFx.on() ? Ui.gradient(this, 16) : Ui.card(this, 0xFF2A2A33, 0, 16));
        };
        paintOn.run();
        on.setOnClickListener(v -> {
            MusicFx.setOn(!MusicFx.on());
            paintOn.run();
        });
        h.addView(on, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 36)));
        final android.widget.Button pr = new android.widget.Button(this);
        pr.setAllCaps(false);
        pr.setTextColor(android.graphics.Color.WHITE);
        pr.setText(MusicFx.presetLabel());
        pr.setBackground(Ui.card(this, 0xFF24242C, 0, 16));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36));
        pl.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        h.addView(pr, pl);
        h.addView(UiKit.darkButton(this, "maximize", 36, false, v -> {
            d.dismiss();
            startActivity(new android.content.Intent(this, PowerEqActivity.class));
        }));
        box.addView(h);
        final PowerViews.EqCurveView curve = new PowerViews.EqCurveView(this);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 80));
        cl.setMargins(0, Ui.dp(this, 8), 0, Ui.dp(this, 6));
        box.addView(curve, cl);
        final int[] cols = {0xFFEF4444, 0xFFF97316, 0xFFF59E0B, 0xFFEAB308, 0xFF84CC16, 0xFF22C55E, 0xFF14B8A6, 0xFF06B6D4, 0xFF3B82F6, 0xFF8B5CF6};
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        hs.addView(row);
        final List<PowerViews.GlowSlider> sliders = new ArrayList<>();
        for (int i = -1; i < 10; i++) {
            final int k = i;
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            PowerViews.GlowSlider s = new PowerViews.GlowSlider(this, k < 0 ? -1200 : MusicFx.MIN, k < 0 ? 1200 : MusicFx.MAX, k < 0 ? 0xFFE5E7EB : cols[k]);
            s.setValue(k < 0 ? MusicFx.preamp() : MusicFx.bands()[k]);
            s.setContentDescription(k < 0 ? T.t("Preamp") : MusicFx.LABELS[k]);
            s.setListener((v, done) -> {
                if (k < 0) MusicFx.setPreamp(v);
                else {
                    int[] b = MusicFx.bands();
                    b[k] = v;
                    MusicFx.setBands(b);
                    Store.putStr("mfx_user_cur", "");
                    Store.putInt("mfx_preset", -1);
                }
                MusicFx.apply();
                curve.invalidate();
                pr.setText(MusicFx.presetLabel());
            });
            sliders.add(s);
            col.addView(s, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 160)));
            TextView n = Ui.text(this, 11, android.graphics.Color.WHITE, true);
            n.setText(k < 0 ? T.t("Pre") : MusicFx.LABELS[k]);
            col.addView(n);
            row.addView(col, new LinearLayout.LayoutParams(Ui.dp(this, 48), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        box.addView(hs);
        LinearLayout tone = new LinearLayout(this);
        tone.setGravity(Gravity.CENTER);
        tone.setPadding(0, Ui.dp(this, 8), 0, 0);
        final PowerViews.Knob kb = new PowerViews.Knob(this, -100, 100, 0, 0xFFEF4444, true);
        final PowerViews.Knob kt = new PowerViews.Knob(this, -100, 100, 0, 0xFF22C55E, true);
        kb.setValue(MusicFx.bassTone());
        kt.setValue(MusicFx.trebleTone());
        kb.setContentDescription(T.t("Bass"));
        kt.setContentDescription(T.t("Treble"));
        PowerViews.OnValue tl = (v, done) -> {
            MusicFx.setTone(kb.get(), kt.get());
            MusicFx.apply();
            curve.invalidate();
        };
        kb.setListener(tl);
        kt.setListener(tl);
        for (Object[] o : new Object[][]{{kb, T.t("Bass")}, {kt, T.t("Treble")}}) {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.addView((View) o[0], new LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 76)));
            TextView n = Ui.text(this, 12, android.graphics.Color.WHITE, true);
            n.setText((String) o[1]);
            c.addView(n);
            tone.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(tone);
        pr.setOnClickListener(v -> {
            String[] names = new String[MusicFx.PRESETS.length];
            for (int i = 0; i < names.length; i++) names[i] = T.t(MusicFx.PRESETS[i]);
            new UiDialog(this).setTitle(T.t("Presets")).setItems(names, (dd, w) -> {
                MusicFx.preset(w);
                MusicFx.apply();
                int[] b = MusicFx.bands();
                for (int i = 0; i < 10; i++) sliders.get(i + 1).setValue(b[i]);
                curve.invalidate();
                pr.setText(MusicFx.presetLabel());
            }).show();
        });
        if (lastEqWarn.equals(hosts.get(web))) {
            TextView warn = Ui.text(this, 11, 0xFFFBBF24, false);
            warn.setText(T.t("This site doesn't allow the equalizer on its video — it plays normally"));
            warn.setPadding(0, Ui.dp(this, 8), 0, 0);
            box.addView(warn);
        }
        d.setContentView(box);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        d.show();
    }

    // ---------------------------------------------------------------- fullscreen video: lock against mis-touches
    private FrameLayout lockLayer;
    private ImageView lockBtn;
    private boolean locked;
    private int oldOrientation = -1;
    private LinearLayout fsSide;                                     // lock (+ equalizer) on the left edge, middle
    private final Runnable hideLock = () -> {                        // the side buttons fade out (not away) while unlocked
        if (fsSide != null && customView != null && !locked) fsSide.animate().alpha(0.35f).setDuration(300).start();
    };
    private TextView unlockPill;
    private final long[] lockTaps = new long[3];
    private long lockHintAt;
    private final Runnable hideUnlockPill = () -> {
        if (unlockPill != null) unlockPill.setVisibility(View.GONE);
    };

    /**
     * Full-screen web video: only a lock (and the equalizer) on the left edge, half-way down — away from the corners
     * where sites keep their own buttons. Locked: nothing is shown and every touch is held; triple-tap the screen
     * to show the Unlock button.
     */
    private void showLockUi() {
        removeLockUi(false);                                         // never two sets (and no leftovers)
        lockLayer = new FrameLayout(this);
        lockLayer.setOnTouchListener((v, e) -> {
            if (!locked) return false;                               // unlocked: touches go to the site's player
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) onLockedTap();
            return true;
        });
        root.addView(lockLayer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fsSide = new LinearLayout(this);
        fsSide.setOrientation(LinearLayout.VERTICAL);
        fsSide.setGravity(Gravity.CENTER_HORIZONTAL);
        lockBtn = UiKit.darkButton(this, "lock", 44, false, v -> setLocked(true));
        lockBtn.setContentDescription(T.t("Lock screen"));
        fsSide.addView(lockBtn, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
        ImageView eq = UiKit.darkButton(this, "sliders-vertical", 44, false, v -> {
            if (!locked) eqSheet();
        });
        eq.setContentDescription(T.t("Equalizer"));
        eq.setTag("fs_eq");
        LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44));
        eqLp.setMargins(0, Ui.dp(this, 12), 0, 0);
        if (Store.getBool("b_eq", true)) fsSide.addView(eq, eqLp);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        sl.setMargins(Ui.dp(this, 14), 0, 0, 0);
        root.addView(fsSide, sl);

        unlockPill = Ui.text(this, 16, android.graphics.Color.WHITE, true);
        unlockPill.setText(T.t("Unlock"));
        unlockPill.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "lock", 20, android.graphics.Color.WHITE), null, null, null);
        unlockPill.setCompoundDrawablePadding(Ui.dp(this, 8));
        unlockPill.setGravity(Gravity.CENTER);
        unlockPill.setPadding(Ui.dp(this, 22), Ui.dp(this, 12), Ui.dp(this, 24), Ui.dp(this, 12));
        unlockPill.setBackground(Ui.gradient(this, 26));
        unlockPill.setElevation(Ui.dp(this, 8));
        unlockPill.setFocusable(true);
        unlockPill.setVisibility(View.GONE);
        unlockPill.setOnClickListener(v -> setLocked(false));
        root.addView(unlockPill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        flashLock();
        if (!tv) {
            oldOrientation = getRequestedOrientation();
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
    }

    private void setLocked(boolean on) {
        locked = on;
        if (lockLayer != null) lockLayer.setClickable(on);
        main.removeCallbacks(hideUnlockPill);
        if (unlockPill != null) unlockPill.setVisibility(View.GONE);
        if (fsSide != null) fsSide.setVisibility(on ? View.GONE : View.VISIBLE);
        UiKit.makeToast(this, T.t(on ? "Screen locked — triple-tap the screen to unlock" : "Unlocked"), Toast.LENGTH_SHORT).show();
        if (!on) flashLock();
    }

    /** Locked: 3 quick taps show the Unlock button for 3 seconds; other taps just remind how. */
    private void onLockedTap() {
        long now = SystemClock.elapsedRealtime();
        lockTaps[0] = lockTaps[1];
        lockTaps[1] = lockTaps[2];
        lockTaps[2] = now;
        if (lockTaps[0] > 0 && now - lockTaps[0] < 700) {
            lockTaps[0] = lockTaps[1] = lockTaps[2] = 0;
            if (unlockPill != null) {
                unlockPill.setVisibility(View.VISIBLE);
                unlockPill.bringToFront();
                if (tv) unlockPill.requestFocus();
                main.removeCallbacks(hideUnlockPill);
                main.postDelayed(hideUnlockPill, 3000);
            }
        } else if (now - lockHintAt > 4000 && (unlockPill == null || unlockPill.getVisibility() != View.VISIBLE)) {
            lockHintAt = now;
            UiKit.makeToast(this, T.t("Screen locked — triple-tap to unlock"), Toast.LENGTH_SHORT).show();
        }
    }

    private void flashLock() {
        if (fsSide == null || locked) return;
        fsSide.animate().alpha(1f).setDuration(150).start();
        main.removeCallbacks(hideLock);
        main.postDelayed(hideLock, 3000);
    }

    private void removeLockUi() {
        removeLockUi(true);
    }

    private void removeLockUi(boolean restoreOrientation) {
        locked = false;
        main.removeCallbacks(hideLock);
        main.removeCallbacks(hideUnlockPill);
        if (lockLayer != null) root.removeView(lockLayer);
        if (fsSide != null) root.removeView(fsSide);
        if (unlockPill != null) root.removeView(unlockPill);
        for (String tag : new String[]{"fs_eq", "fs_pip", "fs_fit"}) {     // older builds' buttons: never left behind
            View x;
            while ((x = root.findViewWithTag(tag)) != null && x.getParent() instanceof ViewGroup) {
                ViewGroup par = (ViewGroup) x.getParent();
                par.removeView(x);
                if (par != root && par.getChildCount() == 0 && par.getParent() == root) root.removeView(par);
            }
        }
        lockLayer = null;
        lockBtn = null;
        fsSide = null;
        unlockPill = null;
        if (restoreOrientation && !tv && oldOrientation != -2) {
            setRequestedOrientation(oldOrientation == -1 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED : oldOrientation);
        }
    }

    static int darkMode() {
        return Store.getInt("b_dark", 0);
    }

    static final String AUDIO_JS = "(function(){if(window.__zhAudio)return;window.__zhAudio=1;"
            + "var st=document.createElement('style');st.id='zh-audio';"
            + "st.textContent='video{opacity:0!important}.zh-am{position:absolute;inset:0;z-index:2147483646;display:flex;"
            + "flex-direction:column;align-items:center;justify-content:center;background:linear-gradient(135deg,#2a1f4d,#0b0913);"
            + "color:#fff;font:600 15px/1.4 sans-serif;pointer-events:none;text-align:center}.zh-am b{font-size:44px;margin-bottom:6px}"
            + ".zh-am small{opacity:.7;font-weight:400;font-size:12px}';"
            + "(document.head||document.documentElement).appendChild(st);"
            + "function tick(){document.querySelectorAll('video').forEach(function(v){var p=v.parentElement;if(!p)return;"
            + "for(var i=0;i<p.children.length;i++)if(p.children[i].className==='zh-am')return;"
            + "var d=document.createElement('div');d.className='zh-am';d.innerHTML='<b>🎧</b>Audio mode<small>video hidden · sound playing</small>';"
            + "if(getComputedStyle(p).position==='static')p.style.position='relative';p.appendChild(d);});"
            + "var mp=document.getElementById('movie_player');"
            + "if(mp&&mp.setPlaybackQualityRange){try{mp.setPlaybackQualityRange('tiny','tiny');}catch(e){}}}"
            + "tick();window.__zhAudioT=setInterval(tick,1500);})();";
    static final String VIDEO_JS = "(function(){if(!window.__zhAudio)return;window.__zhAudio=0;clearInterval(window.__zhAudioT);"
            + "var s=document.getElementById('zh-audio');if(s)s.remove();document.querySelectorAll('.zh-am').forEach(function(d){d.remove();});"
            + "var mp=document.getElementById('movie_player');if(mp&&mp.setPlaybackQualityRange){try{mp.setPlaybackQualityRange('auto','auto');}catch(e){}}})();";

    static boolean audioMode() {
        return Store.getBool("b_audio", false);
    }

    private void setAudioMode(boolean on) {
        Store.putBool("b_audio", on);
        for (WebView t : tabs) t.evaluateJavascript(on ? AUDIO_JS : VIDEO_JS, null);
        UiKit.makeToast(this, on ? "🎧 " + T.t("Audio mode on — video hidden, sound keeps playing") : T.t("Audio mode off"),
                Toast.LENGTH_SHORT).show();
    }

    private static long sleepAt;

    private final Runnable sleepFire = new Runnable() {
        public void run() {
            long left = sleepAt - SystemClock.elapsedRealtime();
            if (sleepAt == 0) return;
            if (left > 10_000) {
                main.postDelayed(this, Math.min(left - 10_000, 60_000));
                return;
            }
            for (WebView t : tabs) t.evaluateJavascript(FADE_JS, null);
            main.postDelayed(() -> {
                if (sleepAt == 0) return;
                sleepAt = 0;
                for (WebView t : tabs) t.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause();});", null);
                BrowserPlayService.stop(BrowserActivity.this);
                UiKit.makeToast(BrowserActivity.this, "⏲ " + T.t("Sleep timer — browser closed"), Toast.LENGTH_LONG).show();
                saveTabs();
                if (Build.VERSION.SDK_INT >= 21) finishAndRemoveTask();
                else finish();
            }, Math.max(0, left));
        }
    };
    private static final String FADE_JS = "(function(){var k=0;var t=setInterval(function(){k++;"
            + "document.querySelectorAll('video,audio').forEach(function(m){if(m.__zv===undefined)m.__zv=m.volume;"
            + "m.volume=Math.max(0,m.__zv*(1-k/10));});if(k>=10)clearInterval(t);},1000);})();";

    private String sleepLabel() {
        if (sleepAt == 0) return T.t("Off");
        long m = Math.max(0, (sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000);
        return m + " " + T.t("min left");
    }

    private void sleepTimer() {
        final int[] mins = {0, 10, 15, 30, 45, 60, 90, 120, -1};
        String[] names = new String[mins.length];
        for (int i = 0; i < mins.length; i++)
            names[i] = mins[i] == 0 ? T.t("Off") : mins[i] < 0 ? T.t("Custom…") : mins[i] + " " + T.t("minutes");
        new UiDialog(this).setTitle("⏲ " + T.t("Sleep timer") + " · " + sleepLabel()).setItems(names, (d, w) -> {
            if (mins[w] < 0) {
                final EditText e = new EditText(this);
                e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
                e.setHint(T.t("minutes"));
                new UiDialog(this).setTitle(T.t("Sleep timer")).setView(e).setPositiveButton(T.t("Start"), (d2, w2) -> {
                    try {
                        startSleep(Math.max(1, Math.min(600, Integer.parseInt(e.getText().toString().trim()))));
                    } catch (Exception ignored) {
                    }
                }).setNegativeButton(T.t("Cancel"), null).show();
                return;
            }
            startSleep(mins[w]);
        }).show();
    }

    private void startSleep(int minutes) {
        main.removeCallbacks(sleepFire);
        if (minutes <= 0) {
            sleepAt = 0;
            UiKit.makeToast(this, T.t("Sleep timer off"), Toast.LENGTH_SHORT).show();
            return;
        }
        sleepAt = SystemClock.elapsedRealtime() + minutes * 60_000L;
        main.post(sleepFire);
        UiKit.makeToast(this, "⏲ " + T.t("The browser closes in") + " " + minutes + " " + T.t("minutes")
                + " (" + T.t("sound fades out first") + ")", Toast.LENGTH_LONG).show();
    }

    private boolean darkChrome() {
        int m = darkMode();
        if (m == 1) return true;
        if (m == 2) return false;
        int ui = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return ui == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    @SuppressWarnings("deprecation")
    private void systemBars() {
        android.view.Window w = getWindow();
        int barColor = Ui.dark() ? 0xFF0F0D16 : 0xFFF6F5FB;
        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(barColor);
        w.setNavigationBarColor(barColor);
        if (Build.VERSION.SDK_INT >= 23) {
            View d = w.getDecorView();
            int f = d.getSystemUiVisibility();
            f = Ui.dark() ? f & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : f | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26)
                f = Ui.dark() ? f & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : f | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            d.setSystemUiVisibility(f);
        }
    }

    private void redrawKeepingTabs() {
        saveTabs();
        Store.putBool("b_restore_once", true);
        recreate();
    }

    private boolean wantDark() {
        int m = darkMode();
        if (m == 2) return false;
        if (m == 1) return true;
        int ui = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return ui == android.content.res.Configuration.UI_MODE_NIGHT_YES || Ui.dark();
    }

    private boolean cssDark() {
        if (!wantDark()) return false;
        if (Build.VERSION.SDK_INT >= 33) return !Ui.dark();
        return Build.VERSION.SDK_INT < 29;
    }

    @SuppressWarnings("deprecation")
    private void applyDark(WebView w) {
        boolean on = wantDark();
        WebSettings st = w.getSettings();
        try {
            if (Build.VERSION.SDK_INT >= 33) st.setAlgorithmicDarkeningAllowed(on);
            else if (Build.VERSION.SDK_INT >= 29) st.setForceDark(on ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
        } catch (Throwable ignored) {
        }
    }

    private static final String DARK_JS = "(function(){if(document.getElementById('zh-dark'))return;"
            + "if(window.matchMedia&&matchMedia('(prefers-color-scheme: dark)').matches){var bg=getComputedStyle(document.body||document.documentElement).backgroundColor;"
            + "var m=bg.match(/\\d+/g);if(m&&(+m[0]+ +m[1]+ +m[2])<200)return;}"
            + "var s=document.createElement('style');s.id='zh-dark';"
            + "s.textContent='html{filter:invert(1) hue-rotate(180deg)!important;background:#fff!important}"
            + "img,video,picture,canvas,iframe,svg image,[style*=\"background-image\"]{filter:invert(1) hue-rotate(180deg)!important}';"
            + "(document.head||document.documentElement).appendChild(s);})();";
    private static final String LIGHT_JS = "(function(){var s=document.getElementById('zh-dark');if(s)s.remove();})();";

    /** The tab using the microphone for a web call (Meet, WhatsApp Web…): see ZhAudioFocus.selfCall. */
    private WebView micTab;

    private void configure(final WebView web) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        applyDark(web);
        s.setGeolocationEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setDomStorageEnabled(true);
        // autoplay is decided per site (Site settings → Autoplay sound) at every page load — see applySite()
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        applyUa(web);
        BrowserDesktop.attach(web);                                  // desktop site: computer-wide pages in every frame
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        BrowserPrefs.apply(web, privTabs.contains(web));          // Browser settings: cookies, JavaScript, pop-ups, text size…

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return handleNav(r.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap f) {
                if (micTab != null && v == micTab) {                 // the web call's page was left
                    micTab = null;
                    ZhAudioFocus.selfCall(false);
                }
                String h = android.net.Uri.parse(url).getHost();
                hosts.put(v, h == null ? "" : h.toLowerCase(java.util.Locale.ROOT));
                applySite(v, hosts.get(v));
                pageBlocked.put(v, 0);
                if (v != web) return;
                pageLoading = true;
                found.clear();
                updateVideos();
                updateOmni();
                updateShield();
                checkApp(url);                                         // Open in app?
            }

            /**
             * The page's engine (renderer) crashed or Android closed it to free memory.
             * Without this, Android closes the whole app. Now only that tab is rebuilt.
             */
            @Override
            public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                final boolean crashed = Build.VERSION.SDK_INT >= 26 && d != null && d.didCrash();
                CrashLog.record("Browser page engine " + (crashed ? "crashed" : "closed by Android (memory)"),
                        String.valueOf(hosts.get(v)));
                main.post(() -> replaceDeadTab(v, crashed));
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                
                if (pendingSeedrMagnet != null && url != null && url.contains("seedr.cc")) {
                    final String mag = pendingSeedrMagnet;
                    pendingSeedrMagnet = null;
                    main.postDelayed(() -> injectMagnetToSeedr(mag), 2000);  // wait for Seedr's React app to mount
                }
                if (audioMode() && url != null && !url.contains("tamilcastplay.local")) {
                    v.evaluateJavascript(AUDIO_JS, null);
                }
                if (cssDark() && url != null && !url.contains("tamilcastplay.local")) v.evaluateJavascript(DARK_JS, null);
                if (url != null && url.startsWith("http") && !Store.getBool("b_private", false) && !privTabs.contains(v)) {
                    BrowserData.visit(v.getTitle(), url);
                    addHistory(v.getTitle(), url);
                }
                injectMedia(v);
                passwordsOnPage(v, url);
                if (url != null && url.startsWith("http")) BrowserScripts.run(v, hosts.get(v), false);   // user scripts & styles
                saveTabs();
                String h = hosts.get(v);
                if (Shield.enabled() && !Shield.siteOff(h)) {
                    v.evaluateJavascript(Shield.cosmeticJs(), null);
                    if (h != null && h.contains("youtube.com") && Shield.ytSkip()) v.evaluateJavascript(Shield.youtubeJs(), null);
                }
                if (v == web) {
                    pageLoading = false;
                    updateOmni();
                    updateShield();
                }
                Shield.save();
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                WebResourceResponse castShim = BrowserCast.intercept(u);     // 📺 site Cast buttons → ZH Play TV
                if (castShim != null) return castShim;
                if (!r.isForMainFrame() && Shield.blocked(u, hosts.get(v))) {
                    Shield.counted();
                    Integer n = pageBlocked.get(v);
                    pageBlocked.put(v, n == null ? 1 : n + 1);
                    if (v == web) main.post(BrowserActivity.this::updateShield);
                    return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
                rememberHeaders(u, r);
                sniff(u, null);
                return null;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int pr) {
                if (pr >= 10) v.evaluateJavascript(SiteSettings.pageJs(hosts.get(v)), null);
                if (pr >= 30 && pr < 100) BrowserScripts.run(v, hosts.get(v), true);    // user styles early (no flash)
                String yh = hosts.get(v);
                if (pr >= 5 && yh != null && yh.contains("youtube.com") && Shield.enabled() && !Shield.siteOff(yh) && Shield.ytSkip()) {
                    v.evaluateJavascript(Shield.youtubeJs(), null);
                }
                if (pr >= 70) injectMedia(v);
                if (pr >= 10) BrowserCast.inject(v);                    // no-op when it's already there (document start)
                if (pr >= 10) BrowserDesktop.inject(v);                 // desktop site (no-op when off / already there)
                loading.setProgress(pr);
                loading.setVisibility(pr >= 100 ? View.INVISIBLE : View.VISIBLE);
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(final String origin, final android.webkit.GeolocationPermissions.Callback cb) {
                final String h = hostOf(origin);
                ask(h, "location", new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION},
                        ok -> cb.invoke(origin, ok, false));
            }

            @Override
            public void onPermissionRequest(final android.webkit.PermissionRequest req) {
                final String h = hostOf(req.getOrigin().toString());
                final List<String> grant = new ArrayList<>();
                final List<String> android_ = new ArrayList<>();
                final List<String> keys = new ArrayList<>();
                for (String res : req.getResources()) {
                    if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                        keys.add("camera");
                        android_.add(android.Manifest.permission.CAMERA);
                    } else if (android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                        keys.add("mic");
                        android_.add(android.Manifest.permission.RECORD_AUDIO);
                    } else if (android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) {
                        grant.add(res);
                    }
                }
                if (keys.isEmpty()) {
                    if (grant.isEmpty()) req.deny();
                    else req.grant(grant.toArray(new String[0]));
                    return;
                }
                askMany(h, keys, android_, ok -> {
                    if (ok && keys.contains("mic")) {                // a web call (Meet…): its call mode must not pause anything
                        micTab = web;                                // this tab (configure's own tab)
                        ZhAudioFocus.selfCall(true);
                    }
                    if (ok) {
                        for (String res : req.getResources()) if (!grant.contains(res)) grant.add(res);
                        req.grant(grant.toArray(new String[0]));
                    } else if (!grant.isEmpty()) req.grant(grant.toArray(new String[0]));
                    else req.deny();
                });
            }

            @Override
            public boolean onShowFileChooser(WebView v, android.webkit.ValueCallback<Uri[]> cb, FileChooserParams params) {
                String h = hosts.get(v);
                if (!SiteSettings.allowed(h, "files")) {
                    UiKit.makeToast(BrowserActivity.this, T.t("File uploads are blocked for this site — tap the lock to allow"), Toast.LENGTH_LONG).show();
                    cb.onReceiveValue(null);
                    return true;
                }
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    Intent i = params.createIntent();
                    if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(Intent.createChooser(i, T.t("Choose a file")), 72);
                } catch (Exception e) {
                    fileCb = null;
                    cb.onReceiveValue(null);
                }
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean userGesture, android.os.Message msg) {
                String h = hosts.get(v);
                if (!SiteSettings.allowed(h, "popups")) {
                    UiKit.makeToast(BrowserActivity.this, "🪟 " + T.t("Pop-up blocked — tap the lock to allow pop-ups here"), Toast.LENGTH_SHORT).show();
                    return false;
                }
                WebView w = new BgWebView(BrowserActivity.this);
                configure(w);
                tabs.add(w);
                switchTo(w);
                tabsBtn.setText(String.valueOf(tabCount()));
                ((WebView.WebViewTransport) msg.obj).setWebView(w);
                msg.sendToTarget();
                return true;
            }

            @Override
            public void onReceivedTitle(WebView v, String title) {
                BrowserData.title(v.getUrl(), title);
            }

            @Override
            public void onReceivedIcon(WebView v, Bitmap icon) {
                BrowserData.saveIcon(BrowserActivity.this, v.getUrl(), icon);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                customView = view;
                customCb = cb;
                root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                if (!tv) ZhFullscreen.enter(BrowserActivity.this);       // no status / nav bar, fills beside the punch-hole camera
                showLockUi();
                if (eqFab != null) eqFab.setVisibility(View.GONE);
            }

            @Override
            public void onHideCustomView() {
                hideCustom();
            }
        });
        castBridge().attach(web);                                    // 📺 site Cast buttons → ZH Play TV
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void ad() {
                Shield.counted();
                Integer n = pageBlocked.get(web);
                pageBlocked.put(web, n == null ? 1 : n + 1);
                main.post(BrowserActivity.this::updateShield);
            }
        }, "TamilShield");
        web.addJavascriptInterface(new Object() {                     // Saved passwords: a log-in form was sent
            @android.webkit.JavascriptInterface
            public void seen(final String u, final String p, final String h) {
                main.post(() -> onLoginSeen(web, u, p, h));
            }
        }, "ZHPass");
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void state(final boolean playing, final String title, final boolean video, final boolean has, final double pos, final double dur) {
                main.post(() -> {
                    tabPlaying.put(web, playing);                     // this tab (configure's own tab)
                    if (playing) stopOtherTabs(web);                 // a new tab plays → the one playing before stops
                    mediaState(playing, title, video, has, (long) (pos * 1000), (long) (dur * 1000));
                });
            }

            @android.webkit.JavascriptInterface
            public void meta(final String t, final String artist, final String art) {
                pageSong = t == null ? "" : t;
                BrowserPlayService.artist = artist == null ? "" : artist;
                BrowserPlayService.artwork(art);
            }

            @android.webkit.JavascriptInterface
            public void eq(final String status) {
                if ("stuck".equals(status)) {                      // the sound output could not be restarted
                    main.post(() -> soundStuck(web));
                    return;
                }
                if (!"blocked".equals(status)) return;
                main.post(() -> {
                    String h = hosts.get(web);
                    if (h != null && !h.equals(lastEqWarn)) {
                        lastEqWarn = h;
                        UiKit.makeToast(BrowserActivity.this, T.t("This site doesn't allow the equalizer on its video — it plays normally"),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "ZHMedia");
        web.setFindListener((active, count, done) -> {
            if (findCount != null) findCount.setText(count == 0 ? "0/0" : (active + 1) + "/" + count);
        });
        web.setDownloadListener((url, ua, cd, mime, len) -> {
            final String name = android.webkit.URLUtil.guessFileName(url, cd, mime);
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                web.evaluateJavascript(BrowserDownloads.blobJs(url, name), null);
                UiKit.makeToast(this, T.t("Saving…") + " " + name, Toast.LENGTH_SHORT).show();
                return;
            }
            if (isPlayable(url, mime)) {
                pendingDl = new String[]{ua, cd, mime};
                offer(url, name);
                return;
            }
            if (url.startsWith("http") && ("application/x-bittorrent".equalsIgnoreCase(mime) || name.toLowerCase(Locale.US).endsWith(".torrent"))
                    && !Formats.isTorrent(url)) {
                torrentDownloadMenu(url, ua, cd, mime);                // look inside / Seedr / or save the file
                return;
            }
            if (!BrowserPrefs.askDownload()) {                    // Browser settings → Ask before downloading: off
                BrowserDownloads.start(this, url, ua, cd, mime, web.getUrl());
                return;
            }
            final EditText nameBox = new EditText(this);              // the name can be changed
            nameBox.setSingleLine(true);
            nameBox.setText(name);
            nameBox.setSelectAllOnFocus(false);
            int dot = name.lastIndexOf('.');
            nameBox.setSelection(0, dot > 0 ? dot : name.length());
            LinearLayout dlBox = new LinearLayout(this);
            dlBox.setOrientation(LinearLayout.VERTICAL);
            dlBox.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), 0);
            dlBox.addView(nameBox);
            TextView dlInfo = Ui.text(this, 13, Ui.DIM, false);
            dlInfo.setText((len > 0 ? TvInfo.gb(len) + "  ·  " : "") + T.t("Saved in") + " " + BrowserPrefs.folderLabel()
                    + (BrowserPrefs.wifiOnly() ? "  ·  " + T.t("Wi-Fi only") : ""));
            dlInfo.setPadding(0, Ui.dp(this, 6), 0, 0);
            dlBox.addView(dlInfo);
            new UiDialog(this).setTitle(T.t("Download this file?"))
                    .setView(dlBox)
                    .setPositiveButton(T.t("Download"), (d, w) -> BrowserDownloads.start(this, url, ua, cd, mime, web.getUrl(),
                            nameBox.getText().toString()))
                    .setNeutralButton(T.t("Settings"), (d, w) -> BrowserSettingsActivity.open(this, BrowserSettingsActivity.SEC_DOWNLOADS))
                    .setNegativeButton(T.t("Cancel"), null).show();
        });
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void save(final String dataUrl, final String name, final String mime) {
                new Thread(() -> {
                    String m;
                    try {
                        m = "✓ " + T.t("Saved in Downloads/ZH Play") + ": " + BrowserDownloads.saveData(BrowserActivity.this, dataUrl, name, mime);
                    } catch (Exception e) {
                        m = T.t("Can't download this") + ": " + e.getMessage();
                    }
                    final String m2 = m;
                    main.post(() -> UiKit.makeToast(BrowserActivity.this, m2, Toast.LENGTH_LONG).show());
                }).start();
            }

            @android.webkit.JavascriptInterface
            public void fail(final String why) {
                main.post(() -> UiKit.makeToast(BrowserActivity.this, T.t("Can't download this") + ": " + why, Toast.LENGTH_LONG).show());
            }
        }, "ZHDl");
        // Long-press: links / images / magnets get a menu; plain text must return false so WebView
        // can start its native text selection (copy / translate / search toolbar).
        web.setLongClickable(true);
        web.setOnLongClickListener(v -> {
            WebView.HitTestResult h = web.getHitTestResult();
            String u = h.getExtra();
            int t = h.getType();
            // Magnet / torrent links often report UNKNOWN_TYPE — probe via JS, but never
            // consume the event for plain text (that would block selection).
            if (u == null || t == WebView.HitTestResult.UNKNOWN_TYPE) {
                web.evaluateJavascript(
                    "(function(){var el=document.elementFromPoint(window._zhLpX||0,window._zhLpY||0);"
                    + "for(var e=el;e;e=e.parentElement){"
                    + "  if(e.tagName==='A'&&e.href&&(e.href.startsWith('magnet:')||e.href.indexOf('.torrent')>0))"
                    + "    return e.href;"
                    + "}"
                    + "return null;})()",
                    val -> {
                        if (val != null && !val.equals("null")) {
                            String link = val.startsWith("\"") ? val.substring(1, val.length() - 1) : val;
                            if (link.startsWith("magnet:") || Formats.isTorrent(link)) {
                                main.post(() -> showMagnetMenu(link));
                            }
                        }
                    });
                // Only consume when we already know it's a magnet from HitTestResult
                if (u != null && u.startsWith("magnet:")) {
                    showMagnetMenu(u);
                    return true;
                }
                // Plain text / empty hit → let WebView start text selection
                return false;
            }
            if (t == WebView.HitTestResult.SRC_ANCHOR_TYPE
                    || t == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                if (u.startsWith("magnet:") || Formats.isTorrent(u)) {
                    showMagnetMenu(u);
                    return true;
                }
                pendingDl = null;
                offer(u, null);
                return true;
            }
            if (t == WebView.HitTestResult.IMAGE_TYPE) {
                final String img = u;
                new UiDialog(this).setTitle(T.t("Image"))
                        .setItems(new String[]{"⬇  " + T.t("Download image"), T.t("Open image in a new tab"), T.t("Copy image link")}, (d, w) -> {
                            if (w == 0) {
                                if (img.startsWith("data:") || img.startsWith("blob:")) web.evaluateJavascript(BrowserDownloads.blobJs(img, ""), null);
                                else BrowserDownloads.start(this, img, web.getSettings().getUserAgentString(), null, null, web.getUrl());
                            } else if (w == 1) newTab(img);
                            else copy(img);
                        }).show();
                return true;
            }
            // EDIT_TEXT_TYPE, SRC_ANCHOR_TYPE already handled, everything else (incl. text) → selection
            return false;
        });
    }

    // ---------------------------------------------------------------- tabs
    private final List<WebView> tabs = new ArrayList<>();
    /** Private tabs: no history / cache / restore; own cookies where WebView allows (Browser settings → Private tabs). */
    private final java.util.Set<WebView> privTabs = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<WebView, Boolean>());
    private Button tabsBtn;

    // ---- sound through the page equalizer goes silent after a Bluetooth change
    private Object audioDevCb;                                        // AudioDeviceCallback (Android 6+)
    private final java.util.Set<WebView> stuckAsked = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<WebView, Boolean>());

    /** Bluetooth / headphones connected or removed: restart the pages' sound output (it can die on a route change). */
    private void watchAudioDevices() {
        if (Build.VERSION.SDK_INT < 23 || audioDevCb != null) return;
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            android.media.AudioDeviceCallback cb = new android.media.AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(android.media.AudioDeviceInfo[] d) {
                    kickPageSound();
                }

                @Override
                public void onAudioDevicesRemoved(android.media.AudioDeviceInfo[] d) {
                    kickPageSound();
                }
            };
            am.registerAudioDeviceCallback(cb, main);
            audioDevCb = cb;
        } catch (Throwable ignored) {
        }
    }

    private void kickPageSound() {
        main.postDelayed(() -> {
            for (WebView t : tabs) {
                try {
                    t.evaluateJavascript("window.__zhEqKick&&window.__zhEqKick()", null);
                } catch (Throwable ignored) {
                }
            }
        }, 700);
    }

    /** The page's sound could not be brought back: offer a reload, or playing without the page equalizer. */
    private void soundStuck(WebView w) {
        if (w == null || isFinishing() || stuckAsked.contains(w)) return;
        stuckAsked.add(w);
        new UiDialog(this).setTitle(T.t("No sound from this page?"))
                .setMessage(T.t("The sound stopped after an audio change (Bluetooth or a notification). Reload the page to bring it back. Turning off Page equalizer avoids this."))
                .setPositiveButton(T.t("Reload page"), (d, x) -> {
                    stuckAsked.remove(w);
                    w.reload();
                })
                .setNeutralButton(T.t("Turn off equalizer"), (d, x) -> {
                    Store.putBool("b_eq", false);
                    String js = BrowserMedia.eqCall();
                    for (WebView t : tabs) t.evaluateJavascript(js, null);
                    stuckAsked.remove(w);
                    w.reload();
                })
                .setNegativeButton(T.t("Not now"), null).show();
    }

    /** Which tabs play sound right now (from each page). */
    private final java.util.Map<WebView, Boolean> tabPlaying = new java.util.WeakHashMap<>();
    private boolean framesPlaying;

    /** Only one tab plays: when one starts, the others stop (and a stopped tab kept behind is taken off the screen). */
    private void stopOtherTabs(WebView now) {
        for (final WebView t : new ArrayList<>(tabs)) {
            if (t == now || !Boolean.TRUE.equals(tabPlaying.get(t))) continue;
            tabPlaying.put(t, false);
            try {
                t.evaluateJavascript("window.__zhCmd&&window.__zhCmd('pauseall')", null);
            } catch (Throwable ignored) {
            }
            if (t != web && t.getParent() == webBox) main.postDelayed(() -> {
                if (t != web && t.getParent() == webBox && !Boolean.TRUE.equals(tabPlaying.get(t))) {
                    try {
                        t.onPause();
                    } catch (Throwable ignored) {
                    }
                    webBox.removeView(t);
                }
            }, 800);
        }
    }

    private void switchTo(WebView w) {
        if (w == null) return;
        if (w == web && w.getParent() != null) return;
        // left a private tab for a normal tab: private tabs lock again (coming back asks for the PIN / pattern)
        if (PrivLock.on() && web != null && web != w && privTabs.contains(web) && !privTabs.contains(w)) privLocked = true;

        snap(web);

        boolean reuse = false;
        if (web != null && web != w) {
            // a tab that is playing keeps playing when you switch: it stays in place, under the tab you open
            // (taking a WebView off the screen makes the page "hidden" — sites then stop their music / video)
            boolean keep = Boolean.TRUE.equals(tabPlaying.get(web));
            if (!keep) {
                try {
                    web.onPause();
                } catch (Throwable ignored) {
                }
                webBox.removeView(web);
            } else {
                web.setFocusable(false);
                web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
        }
        // the tab you open is still on screen (it was playing behind): keep it attached — just bring it up
        if (w.getParent() == webBox) {
            boolean otherWebAbove = false;
            for (int i = webBox.indexOfChild(w) + 1; i < webBox.getChildCount(); i++)
                if (webBox.getChildAt(i) instanceof WebView) otherWebAbove = true;
            if (otherWebAbove) {                                       // a kept tab is drawn above: move that one under
                for (int i = webBox.getChildCount() - 1; i > webBox.indexOfChild(w); i--) {
                    View c = webBox.getChildAt(i);
                    if (c instanceof WebView) {
                        webBox.removeView(c);
                        webBox.addView(c, 0);
                    }
                }
            }
            reuse = true;
        } else if (w.getParent() instanceof ViewGroup) {
            ((ViewGroup) w.getParent()).removeView(w);
        }

        web = w;
        web.setFocusable(true);
        web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        try {
            web.onResume();
        } catch (Throwable ignored) {
        }

        if (!reuse) {
            int at = 0;                                                // above the tabs kept playing behind, under the rest
            for (int i = 0; i < webBox.getChildCount(); i++) if (webBox.getChildAt(i) instanceof WebView) at = i + 1;
            webBox.addView(web, at, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        String again = reloadOnOpen.remove(w);                          // a tab rebuilt after its page engine stopped
        if (again != null) w.loadUrl(again);
        found.clear();
        updateVideos();
        tabsBtn.setText(String.valueOf(tabCount()));
        updateOmni();
        updateShield();
        w.requestFocus();
        updateLock();                                              // locked private tab?
    }

    // ================================================================ Browser Part 2: tab groups, prompts, passwords, apps, swipe, lock
    private final java.util.Map<WebView, String> tabGroup = new java.util.WeakHashMap<>();
    private String tabFilter;                                         // tabs screen: show one group
    private final java.util.Set<WebView> imgOn = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<WebView, Boolean>());
    private boolean privLocked;
    private long stoppedAt;
    private FrameLayout lockCover;
    private LinearLayout promptBar;
    private final Runnable hidePromptRun = this::hidePrompt;
    private final java.util.Set<String> appAsked = new java.util.HashSet<>();
    private String[] pwSeen;                                          // host, user, password of the last log-in form sent
    private final Runnable pwOffer = this::offerSavePassword;
    private String fillOfferedFor = "";
    private long fillOfferedAt;

    private interface Named {
        void name(String n);
    }

    // ---- tab groups
    private java.util.List<String> groupNames() {
        java.util.LinkedHashSet<String> g = new java.util.LinkedHashSet<>();
        for (WebView x : tabs) if (tabGroup.get(x) != null) g.add(tabGroup.get(x));
        return new ArrayList<>(g);
    }

    private void groupMenu(final WebView w) {
        final java.util.List<String> gl = groupNames();
        List<String> items = new ArrayList<>();
        for (String g : gl) items.add(g + (g.equals(tabGroup.get(w)) ? "  (" + T.t("this tab") + ")" : ""));
        items.add("+ " + T.t("New group…"));
        if (tabGroup.get(w) != null) items.add(T.t("Remove from group"));
        new UiDialog(this).setTitle(T.t("Put this tab in a group")).setItems(items.toArray(new String[0]), (d, k) -> {
            if (k < gl.size()) tabGroup.put(w, gl.get(k));
            else if (k == gl.size()) {
                askGroupName(null, n -> {
                    tabGroup.put(w, n);
                    saveTabs();
                    if (tabsView != null) showTabs();
                });
                return;
            } else tabGroup.remove(w);
            saveTabs();
            if (tabsView != null) showTabs();
        }).show();
    }

    private void askGroupName(String old, final Named cb) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint(T.t("Group name (Movies, Work, Shopping…)"));
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        if (old != null) e.setText(old);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 6), Ui.dp(this, 20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new UiDialog(this).setTitle(T.t(old == null ? "New group" : "Rename group")).setView(box)
                .setPositiveButton(T.t("OK"), (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (!n.isEmpty()) cb.name(n.length() > 24 ? n.substring(0, 24) : n);
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void groupOptions(final String g) {
        new UiDialog(this).setTitle(g).setItems(new String[]{T.t("Rename group"), T.t("Ungroup (keep the tabs)"), T.t("Close all tabs in this group")}, (d, k) -> {
            if (k == 0) {
                askGroupName(g, n -> {
                    for (WebView x : tabs) if (g.equals(tabGroup.get(x))) tabGroup.put(x, n);
                    if (g.equals(tabFilter)) tabFilter = n;
                    saveTabs();
                    showTabs();
                });
                return;
            }
            if (k == 1) {
                for (WebView x : tabs) if (g.equals(tabGroup.get(x))) tabGroup.remove(x);
            } else {
                for (WebView x : new ArrayList<>(tabs)) if (g.equals(tabGroup.get(x))) closeTab(x);
            }
            tabFilter = null;
            saveTabs();
            showTabs();
        }).show();
    }

    // ---- small card at the bottom of the page: "Save password?", "Open in app?"
    private void showPrompt(String icon, String text, String[] labels, final Runnable[] acts, long ms) {
        hidePrompt();
        promptBar = new LinearLayout(this);
        promptBar.setOrientation(LinearLayout.VERTICAL);
        promptBar.setBackground(Ui.card(this, Ui.SOLID, Ui.STROKE, 18));
        promptBar.setElevation(Ui.dp(this, 10));
        promptBar.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10));
        promptBar.setClickable(true);
        LinearLayout r1 = new LinearLayout(this);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        r1.addView(UiKit.icon(this, icon, 20, Ui.ACCENT), new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26)));
        TextView t = Ui.text(this, 14, Ui.TEXT, false);
        t.setText(text);
        t.setMaxLines(3);
        t.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 6), 0);
        r1.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r1.addView(UiKit.closeButton(this, v -> hidePrompt()), new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)));
        promptBar.addView(r1);
        LinearLayout r2 = new LinearLayout(this);
        r2.setGravity(Gravity.END);
        r2.setPadding(0, Ui.dp(this, 8), Ui.dp(this, 4), 0);
        for (int i = 0; i < labels.length; i++) {
            final Runnable act = acts[i];
            Button b = Ui.button(this, labels[i], i == labels.length - 1);
            b.setOnClickListener(v -> {
                hidePrompt();
                act.run();
            });
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40));
            bl.setMargins(Ui.dp(this, 8), 0, 0, 0);
            r2.addView(b, bl);
        }
        promptBar.addView(r2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        int m = Ui.dp(this, 10);
        lp.setMargins(m, m, m, m);
        if (getResources().getConfiguration().screenWidthDp >= 600) lp.width = Ui.dp(this, 460);
        webBox.addView(promptBar, lp);
        if (tv) r2.getChildAt(r2.getChildCount() - 1).requestFocus();
        main.removeCallbacks(hidePromptRun);
        main.postDelayed(hidePromptRun, ms);
    }

    private void hidePrompt() {
        main.removeCallbacks(hidePromptRun);
        if (promptBar != null) webBox.removeView(promptBar);
        promptBar = null;
    }

    // ---- saved passwords
    private void onLoginSeen(WebView v, String u, String p, String h) {
        if (!BrowserPasswords.enabled() || p == null || p.isEmpty() || privTabs.contains(v) || Store.getBool("b_private", false)) return;
        String top = hosts.get(v);
        if (top == null || h == null) return;
        if (!BrowserPasswords.bare(top).equals(BrowserPasswords.bare(h.replaceFirst(":\\d+$", "")))) return;   // only the page's own form
        if (BrowserPasswords.never(top) || BrowserPasswords.known(top, u == null ? "" : u, p)) return;
        pwSeen = new String[]{top, u == null ? "" : u, p};
        main.removeCallbacks(pwOffer);
        main.postDelayed(pwOffer, 2500);                              // waits until typing / clicking has finished
    }

    private void offerSavePassword() {
        final String[] s = pwSeen;
        pwSeen = null;
        if (s == null || isFinishing()) return;
        boolean update = false;
        for (BrowserPasswords.Login x : BrowserPasswords.forHost(s[0])) if (x.user.equals(s[1])) update = true;
        showPrompt("key-round", T.t(update ? "Update the saved password?" : "Save password?") + "\n"
                        + BrowserPasswords.bare(s[0]) + (s[1].isEmpty() ? "" : " · " + s[1]),
                new String[]{T.t("Never"), T.t(update ? "Update" : "Save")},
                new Runnable[]{() -> {
                    BrowserPasswords.setNever(s[0], true);
                    UiKit.makeToast(this, T.t("Passwords won't be saved for this site"), Toast.LENGTH_SHORT).show();
                }, () -> UiKit.makeToast(this, BrowserPasswords.save(s[0], s[1], s[2])
                        ? "✓ " + T.t("Password saved — fingerprint protected") : T.t("Can't save passwords on this Android version"),
                        Toast.LENGTH_SHORT).show()}, 20000);
    }

    private void passwordsOnPage(final WebView v, String url) {
        if (!BrowserPasswords.enabled() || url == null || !url.startsWith("http")) return;
        if (!privTabs.contains(v) && !Store.getBool("b_private", false)) v.evaluateJavascript(BrowserPasswords.WATCH_JS, null);
        if (v != web || !url.startsWith("https")) return;            // offer filling only on secure pages
        final String h = hosts.get(v);
        final List<BrowserPasswords.Login> l = BrowserPasswords.forHost(h);
        if (l.isEmpty()) return;
        if (BrowserPasswords.bare(h).equals(fillOfferedFor) && System.currentTimeMillis() - fillOfferedAt < 60000) return;
        v.evaluateJavascript(BrowserPasswords.HAS_FORM_JS, r -> {
            if (!"true".equals(r) || v != web) return;
            fillOfferedFor = BrowserPasswords.bare(h);
            fillOfferedAt = System.currentTimeMillis();
            showPrompt("key-round", T.t("Fill your saved password?") + "\n" + BrowserPasswords.bare(h) + " · "
                            + (l.size() == 1 ? l.get(0).user : l.size() + " " + T.t("accounts")),
                    new String[]{T.t("Fill")}, new Runnable[]{() -> fillNow(v)}, 15000);
        });
    }

    private void fillNow(final WebView v) {
        final String h = hosts.get(v);
        final List<BrowserPasswords.Login> l = BrowserPasswords.forHost(h);
        if (l.isEmpty()) {
            UiKit.makeToast(this, T.t("No saved password for this site"), Toast.LENGTH_SHORT).show();
            return;
        }
        BrowserPasswords.Ok pick = () -> {
            if (l.size() == 1) {
                doFill(v, h, l.get(0));
                return;
            }
            String[] n = new String[l.size()];
            for (int i = 0; i < n.length; i++) n[i] = l.get(i).user.isEmpty() ? T.t("(no user name)") : l.get(i).user;
            new UiDialog(this).setTitle(T.t("Which account?")).setItems(n, (d, k) -> doFill(v, h, l.get(k))).show();
        };
        if (BrowserPasswords.askAuth()) BrowserPasswords.auth(this, T.t("Fill password"), pick);
        else pick.ok();
    }

    private void doFill(WebView v, String h, BrowserPasswords.Login x) {
        if (h == null || !h.equals(hosts.get(v))) return;             // the page changed meanwhile: never fill another site
        v.evaluateJavascript(BrowserPasswords.fillJs(x.user, x.password()), r -> {
            if (!"true".equals(r)) UiKit.makeToast(this, T.t("No password box on this page"), Toast.LENGTH_SHORT).show();
        });
    }

    // ---- open links in apps (Ask)
    private void checkApp(String url) {
        if (BrowserExtras.appsMode() != BrowserExtras.APPS_ASK || tv || url == null || !url.startsWith("http") || privTabs.contains(web)) return;
        String h = BrowserData.host(url);
        if (appAsked.contains(h)) return;
        final String[] app = BrowserExtras.appFor(this, url);
        if (app == null) return;
        appAsked.add(h);
        final String u = url;
        showPrompt("external-link", T.t("Open in the app?") + "\n" + app[1], new String[]{T.t("Open")},
                new Runnable[]{() -> BrowserExtras.openInApp(this, web.getUrl() == null ? u : web.getUrl(), app[0])}, 7000);
    }

    // ---- swipe the address bar left / right: next / previous tab
    private void swipeTabs() {
        if (tv || bar == null) return;
        final android.view.GestureDetector gd = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(android.view.MotionEvent e1, android.view.MotionEvent e2, float vx, float vy) {
                if (e1 == null || !Store.getBool("b_swipe_tabs", true) || bar.hasFocus() || tabs.size() < 2) return false;
                float dx = e2.getX() - e1.getX();
                if (Math.abs(dx) < Ui.dp(BrowserActivity.this, 50) || Math.abs(vx) < 2 * Math.abs(vy)) return false;
                int i = (tabs.indexOf(web) + (dx < 0 ? 1 : -1) + tabs.size()) % tabs.size();
                switchTo(tabs.get(i));
                UiKit.makeToast(BrowserActivity.this, T.t("Tab") + " " + (i + 1) + " / " + tabs.size(), Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        bar.setOnTouchListener((v, e) -> {
            if (gd.onTouchEvent(e)) {
                android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
                c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                v.onTouchEvent(c);                                    // so the bar doesn't open the keyboard
                c.recycle();
                return true;
            }
            return false;
        });
    }

    // ---- lock private tabs when you come back to the browser
    @Override
    protected void onStop() {
        super.onStop();
        stoppedAt = System.currentTimeMillis();
        if (PrivLock.on() && PrivLock.after() == 0 && !privTabs.isEmpty()) {   // Lock after: Right away
            privLocked = true;
            updateLock();
        }
        if (!tv) BrowserSync.auto();                                // Sync with TV → Automatic (at most every 10 min)
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (stoppedAt > 0 && Store.getBool("b_priv_lock", false) && !privTabs.isEmpty()
                && System.currentTimeMillis() - stoppedAt >= PrivLock.after() * 1000L) privLocked = true;   // Browser settings → Lock after
        stoppedAt = 0;
        updateLock();
    }

    private void updateLock() {
        if (webBox == null) return;
        if (privLocked && PrivLock.on() && tabsView != null && tabsPrivate && !tabsShownLocked) showTabs();   // tabs screen open on private cards: hide them
        boolean priv = web != null && privTabs.contains(web);
        if (priv && Store.getBool("b_priv_secure", true)) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        if (privTabs.isEmpty()) privLocked = false;
        if (!(privLocked && priv)) {
            if (lockCover != null) lockCover.setVisibility(View.GONE);
            unblur();
            return;
        }
        if (lockCover == null) {
            lockCover = new FrameLayout(this);
            lockCover.setClickable(true);
            lockBlur = new ImageView(this);                            // the page, blurred (older Android)
            lockBlur.setScaleType(ImageView.ScaleType.FIT_XY);
            lockCover.addView(lockBlur, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View tint = new View(this);                                // dims it so the lock stands out
            tint.setBackgroundColor((Ui.BG & 0x00FFFFFF) | 0x8C000000);
            lockCover.addView(tint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(Ui.dp(this, 28), Ui.dp(this, 22), Ui.dp(this, 28), Ui.dp(this, 22));
            c.setBackground(Ui.card(this, (Ui.CARD & 0x00FFFFFF) | 0xE6000000, Ui.STROKE, 24));
            c.addView(UiKit.icon(this, "lock-keyhole", 44, Ui.ACCENT), new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56)));
            TextView t = Ui.text(this, 17, Ui.TEXT, true);
            t.setText(T.t("Private tabs are locked"));
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 16));
            c.addView(t);
            privUnlockBtn = Ui.button(this, T.t("Unlock"), true);
            privUnlockBtn.setOnClickListener(v -> unlockPrivate());
            c.addView(privUnlockBtn, new LinearLayout.LayoutParams(Ui.dp(this, 180), Ui.dp(this, 46)));
            lockCover.addView(c, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        }
        if (lockCover.getParent() != webBox) {
            if (lockCover.getParent() instanceof ViewGroup) ((ViewGroup) lockCover.getParent()).removeView(lockCover);
            webBox.addView(lockCover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        blurPage();
        lockCover.setVisibility(View.VISIBLE);
        lockCover.bringToFront();
        if (tv) lockCover.post(() -> privUnlockBtn.requestFocus());
    }

    private ImageView lockBlur;
    private Button privUnlockBtn;
    private WebView blurredWeb;

    /** Behind the lock: the page blurred — live blur on Android 12+, a blurred picture of it before that. */
    private void blurPage() {
        if (web == null) return;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (blurredWeb != null && blurredWeb != web) blurredWeb.setRenderEffect(null);
                web.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(Ui.dp(this, 28), Ui.dp(this, 28),
                        android.graphics.Shader.TileMode.CLAMP));
                blurredWeb = web;
                lockBlur.setImageDrawable(null);
                lockBlur.setVisibility(View.GONE);
                return;
            } catch (Throwable ignored) {
                // fall back to the picture
            }
        }
        Bitmap b = blurredShot(web);
        if (b == null) {
            Bitmap th = thumbs.get(web);                               // taken when the tab was left
            if (th != null && !th.isRecycled()) b = blurSmall(th);
        }
        lockBlur.setImageBitmap(b);
        lockBlur.setBackgroundColor(Ui.BG);                            // nothing to show: plain background, page hidden
        lockBlur.setVisibility(View.VISIBLE);
    }

    private void unblur() {
        if (blurredWeb != null && Build.VERSION.SDK_INT >= 31) {
            try {
                blurredWeb.setRenderEffect(null);
            } catch (Throwable ignored) {
            }
        }
        blurredWeb = null;
        if (lockBlur != null) lockBlur.setImageDrawable(null);
    }

    /** The visible page drawn small (1/8), then blurred — far too blurry to read. */
    private Bitmap blurredShot(WebView w) {
        try {
            if (w.getWidth() <= 0 || w.getHeight() <= 0) return null;
            Bitmap b = Bitmap.createBitmap(Math.max(1, w.getWidth() / 8), Math.max(1, w.getHeight() / 8), Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.scale(1 / 8f, 1 / 8f);
            c.translate(-w.getScrollX(), -w.getScrollY());
            w.draw(c);
            Bitmap out = blurSmall(b);
            if (out != b) b.recycle();
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Shrinks to about 60 px wide and box-blurs three times; scaled back up it looks like a frosted page. */
    private static Bitmap blurSmall(Bitmap src) {
        try {
            int w = Math.max(1, Math.min(60, src.getWidth())), h = Math.max(1, src.getHeight() * w / Math.max(1, src.getWidth()));
            Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
            if (s.getConfig() != Bitmap.Config.ARGB_8888) {
                Bitmap c = s.copy(Bitmap.Config.ARGB_8888, true);
                if (s != src) s.recycle();
                s = c;
            } else if (s == src || !s.isMutable()) s = s.copy(Bitmap.Config.ARGB_8888, true);
            int[] px = new int[w * h], tmp = new int[w * h];
            s.getPixels(px, 0, w, 0, 0, w, h);
            for (int pass = 0; pass < 3; pass++) {
                boxBlur(px, tmp, w, h, 2, true);
                boxBlur(tmp, px, w, h, 2, false);
            }
            s.setPixels(px, 0, w, 0, 0, w, h);
            return s;
        } catch (Throwable e) {
            return null;
        }
    }

    private static void boxBlur(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int rs = 0, gs = 0, bs = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int xx = horizontal ? Math.min(w - 1, Math.max(0, x + k)) : x;
                    int yy = horizontal ? y : Math.min(h - 1, Math.max(0, y + k));
                    int p = in[yy * w + xx];
                    rs += (p >> 16) & 0xff;
                    gs += (p >> 8) & 0xff;
                    bs += p & 0xff;
                    n++;
                }
                out[y * w + x] = 0xff000000 | ((rs / n) << 16) | ((gs / n) << 8) | (bs / n);
            }
    }

    private void unlockPrivate() {
        PrivLock.unlock(this, T.t("Unlock private tabs"), () -> {          // own PIN / pattern, or the phone's screen lock
            privLocked = false;
            updateLock();
        }, () -> {                                                         // Forgot? → close all private tabs
            for (WebView w : new ArrayList<>(privTabs)) closeTab(w);
            privLocked = false;
            updateLock();
            UiKit.makeToast(this, T.t("Private tabs closed — set a new lock in Browser settings → Private tabs"), Toast.LENGTH_LONG).show();
        });
    }

    /** Menu → Privacy & security → Private tabs lock. */
    private void privLockMenu() {
        if (!PrivLock.on()) {
            PrivLock.setup(this, () -> UiKit.makeToast(this, T.t("Private tabs lock is on"), Toast.LENGTH_SHORT).show());
            return;
        }
        String[] items = {T.t("Lock now"), T.t("Change PIN / pattern"), T.t("More lock settings"), T.t("Turn off the lock")};
        new UiDialog(this).setTitle(T.t("Private tabs lock") + " · " + PrivLock.label(this)).setItems(items, (d, w) -> {
            if (w == 0) {
                if (privTabs.isEmpty()) {
                    UiKit.makeToast(this, T.t("No private tab is open"), Toast.LENGTH_SHORT).show();
                    return;
                }
                privLocked = true;
                updateLock();
                UiKit.makeToast(this, T.t("Private tabs locked"), Toast.LENGTH_SHORT).show();
            } else if (w == 1) PrivLock.setup(this, null);
            else if (w == 2) BrowserSettingsActivity.open(this, BrowserSettingsActivity.SEC_PRIVATE);
            else PrivLock.turnOff(this, () -> {
                    privLocked = false;
                    updateLock();
                    UiKit.makeToast(this, T.t("Private tabs lock is off"), Toast.LENGTH_SHORT).show();
                });
        }).setNegativeButton(T.t("Close"), null).show();
    }

    /** Tabs rebuilt after their page engine stopped: the page loads again when the tab is opened. */
    private final java.util.Map<WebView, String> reloadOnOpen = new java.util.WeakHashMap<>();

    private void replaceDeadTab(WebView dead, boolean crashed) {
        if (isFinishing() || isDestroyed()) return;
        String url = null, title = null;
        try {
            url = dead.getUrl();
            title = dead.getTitle();
        } catch (Throwable ignored) {
        }
        int i = tabs.indexOf(dead);
        boolean current = dead == web;
        boolean priv = privTabs.remove(dead);
        String grp = tabGroup.remove(dead);
        thumbs.remove(dead);                                           // (not recycled: the tabs screen may still show it)
        try {
            if (dead.getParent() instanceof ViewGroup) ((ViewGroup) dead.getParent()).removeView(dead);
            dead.destroy();
        } catch (Throwable ignored) {
        }
        if (current) web = null;
        if (i < 0) return;

        WebView w = new BgWebView(this);
        if (priv) {
            BrowserPrefs.isolate(w);
            privTabs.add(w);
        }
        configure(w);
        tabs.set(i, w);
        if (grp != null) tabGroup.put(w, grp);
        if (url != null && url.startsWith("http")) {
            if (title != null) w.setTag(title);
            reloadOnOpen.put(w, url);
        }
        if (current) {
            switchTo(w);
            String u = reloadOnOpen.remove(w);
            if (u == null) home();
            else if (crashed) {                                        // a crash may repeat: ask before loading it again
                home();
                final String fu = u;
                showPrompt("refresh-cw", T.t("This page stopped working and was closed, so ZH Play kept running.") + "\n" + BrowserData.host(u),
                        new String[]{T.t("Load again")}, new Runnable[]{() -> go(fu)}, 20000);
            } else {
                go(u);                                                  // Android freed memory: just load it again
                UiKit.makeToast(this, T.t("Page reloaded (Android had closed it to free memory)"), Toast.LENGTH_SHORT).show();
            }
        }
        if (tabsView != null) showTabs();
    }

    private void newTab(String url) {
        WebView w = new BgWebView(this);
        configure(w);
        tabs.add(w);
        switchTo(w);
        if (url == null) home();
        else go(url);
        tabsBtn.setText(String.valueOf(tabCount()));
    }

    /** A private tab (menu → New private tab). */
    private void newPrivateTab(String url) {
        WebView w = new BgWebView(this);
        boolean own = BrowserPrefs.isolate(w);                     // own cookies & storage — before it loads anything
        privTabs.add(w);
        configure(w);
        tabs.add(w);
        switchTo(w);
        if (url == null) home();
        else go(url);
        tabsBtn.setText(String.valueOf(tabCount()));
        UiKit.makeToast(this, T.t("Private tab") + " — " + T.t(own ? "no history, own cookies; all deleted when you close it"
                : "no history or cache (cookies are shared on this device)"), Toast.LENGTH_LONG).show();
    }

    private void closeTab(WebView w) {
        if (w == micTab) {                                             // the web call's tab closed
            micTab = null;
            ZhAudioFocus.selfCall(false);
        }
        if (!privTabs.contains(w)) BrowserExtras.closed(w.getTitle(), w.getUrl());   // Recently closed tabs
        tabGroup.remove(w);
        if (tabs.size() <= 1) {
            w.loadUrl("about:blank");
            home();
            return;
        }
        int i = tabs.indexOf(w);
        tabs.remove(w);

        Bitmap thumb = thumbs.remove(w);
        if (thumb != null && !thumb.isRecycled()) {
            thumb.recycle();
        }

        if (w == web) switchTo(tabs.get(Math.max(0, i - 1)));
        webBox.removeView(w);                                          // (also when it was kept playing behind)
        tabPlaying.remove(w);

        boolean wasPrivate = privTabs.remove(w);
        try {
            if (wasPrivate) w.clearCache(true);
            w.stopLoading();
            w.loadUrl("about:blank");
            w.clearHistory();
            w.removeAllViews();
            w.destroy();
        } catch (Throwable ignored) {
        }
        if (wasPrivate && privTabs.isEmpty()) main.postDelayed(BrowserPrefs::endPrivate, 1500);   // last private tab: forget everything

        tabsBtn.setText(String.valueOf(tabCount()));
    }

    // ---------------------------------------------------------------- history
    private void addHistory(String title, String url) {
        if (url == null || !url.startsWith("http") || Store.getBool("b_private", false)) return;
        try {
            org.json.JSONArray a = new org.json.JSONArray(Store.getStr("bhist", "[]"));
            org.json.JSONArray out = new org.json.JSONArray();
            out.put(new org.json.JSONObject()
                    .put("t", title == null || title.isEmpty() ? url : title)
                    .put("u", url)
                    .put("w", System.currentTimeMillis()));
            for (int i = 0; i < a.length() && out.length() < 500; i++) {
                if (!a.getJSONObject(i).optString("u").equals(url)) out.put(a.getJSONObject(i));
            }
            Store.putStr("bhist", out.toString());
        } catch (Exception ignored) {
        }
    }

    /** Returns [title, url, whenMs] newest first. */
    private List<String[]> history(int max) {
        List<String[]> l = new ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(Store.getStr("bhist", "[]"));
            for (int i = 0; i < a.length() && l.size() < max; i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                l.add(new String[]{
                        o.optString("t"),
                        o.optString("u"),
                        String.valueOf(o.optLong("w", 0))
                });
            }
        } catch (Exception ignored) {
        }
        return l;
    }

    /** Grouped (Today / Yesterday / Last week / …) searchable history sheet. */
    private void showHistory() {
        final List<String[]> all = history(500);
        if (all.isEmpty()) {
            UiKit.makeToast(this, T.t("No history yet"), Toast.LENGTH_SHORT).show();
            return;
        }

        final android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 12));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Ui.SOLID);
        float rr = Ui.dp(this, 24);
        bg.setCornerRadii(new float[]{rr, rr, rr, rr, 0, 0, 0, 0});
        box.setBackground(bg);

        View handle = new View(this);
        handle.setBackground(Ui.card(this, Ui.STROKE, 0, 3));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 5));
        hl.gravity = Gravity.CENTER_HORIZONTAL;
        hl.setMargins(0, 0, 0, Ui.dp(this, 10));
        box.addView(handle, hl);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, 18, Ui.TEXT, true);
        title.setText("🕘 " + T.t("History"));
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button clearBtn = Ui.button(this, "🗑 " + T.t("Clear"), false);
        clearBtn.setOnClickListener(v -> {
            new UiDialog(this).setTitle(T.t("Clear history"))
                    .setMessage(T.t("Remove all browsing history?"))
                    .setPositiveButton(T.t("Clear"), (dd, w) -> {
                        Store.putStr("bhist", "[]");
                        d.dismiss();
                        UiKit.makeToast(this, "🧹 ✅", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton(T.t("Cancel"), null).show();
        });
        top.addView(clearBtn);
        box.addView(top);

        // Search
        final EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("🔍 " + T.t("Search history"));
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.DIM);
        search.setBackground(Ui.card(this, Ui.FIELD, Ui.STROKE, 16));
        search.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, Ui.dp(this, 10), 0, Ui.dp(this, 8));
        box.addView(search, slp);

        final android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.62f);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        final Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                String q = search.getText() == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);

                // Bucket by relative day
                long now = System.currentTimeMillis();
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
                cal.set(java.util.Calendar.MINUTE, 0);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                long startToday = cal.getTimeInMillis();
                long startYesterday = startToday - 24L * 60 * 60 * 1000;
                long startWeek = startToday - 7L * 24 * 60 * 60 * 1000;
                long startMonth = startToday - 30L * 24 * 60 * 60 * 1000;
                long startYear = startToday - 365L * 24 * 60 * 60 * 1000;

                // section key -> items
                LinkedHashMap<String, List<String[]>> groups = new LinkedHashMap<>();
                String[] keys = {
                        T.t("Today"),
                        T.t("Yesterday"),
                        T.t("Last 7 days"),
                        T.t("Last 30 days"),
                        T.t("Last year"),
                        T.t("Older")
                };
                for (String k : keys) groups.put(k, new ArrayList<>());

                int shown = 0;
                for (String[] e : all) {
                    String t = e[0] == null ? "" : e[0];
                    String u = e[1] == null ? "" : e[1];
                    if (!q.isEmpty()) {
                        if (!t.toLowerCase(Locale.ROOT).contains(q)
                                && !u.toLowerCase(Locale.ROOT).contains(q)) continue;
                    }
                    long when = 0;
                    try {
                        when = Long.parseLong(e[2]);
                    } catch (Exception ignored) {
                    }
                    String section;
                    if (when >= startToday) section = keys[0];
                    else if (when >= startYesterday) section = keys[1];
                    else if (when >= startWeek) section = keys[2];
                    else if (when >= startMonth) section = keys[3];
                    else if (when >= startYear) section = keys[4];
                    else section = keys[5];
                    groups.get(section).add(e);
                    shown++;
                }

                if (shown == 0) {
                    TextView empty = Ui.text(BrowserActivity.this, 14, Ui.DIM, false);
                    empty.setText(T.t("No matching history"));
                    empty.setPadding(Ui.dp(BrowserActivity.this, 8), Ui.dp(BrowserActivity.this, 24), 0, 0);
                    list.addView(empty);
                    return;
                }

                for (Map.Entry<String, List<String[]>> g : groups.entrySet()) {
                    List<String[]> items = g.getValue();
                    if (items.isEmpty()) continue;
                    list.addView(UiRows.header(BrowserActivity.this, g.getKey() + "  ·  " + items.size()));
                    for (final String[] e : items) {
                        String host;
                        try {
                            host = android.net.Uri.parse(e[1]).getHost();
                            if (host != null) host = host.replaceFirst("^www\\.", "");
                        } catch (Exception ex) {
                            host = e[1];
                        }
                        String sub = host == null ? e[1] : host;
                        long when = 0;
                        try {
                            when = Long.parseLong(e[2]);
                        } catch (Exception ignored) {
                        }
                        if (when > 0) {
                            java.text.SimpleDateFormat tf = new java.text.SimpleDateFormat("HH:mm", Locale.getDefault());
                            if (when < startToday - 24L * 60 * 60 * 1000) {
                                tf = new java.text.SimpleDateFormat("d MMM · HH:mm", Locale.getDefault());
                            }
                            sub = sub + "  ·  " + tf.format(new java.util.Date(when));
                        }
                        list.addView(UiRows.row(BrowserActivity.this, "globe",
                                e[0] == null || e[0].isEmpty() ? e[1] : e[0],
                                sub, -1, false, v2 -> {
                                    d.dismiss();
                                    go(e[1]);
                                }));
                    }
                }
            }
        };
        rebuild.run();
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            public void onTextChanged(CharSequence c, int a, int b, int d) { }
            public void afterTextChanged(android.text.Editable e) {
                rebuild.run();
            }
        });

        d.setContentView(box);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
        d.show();
    }

    private void clearData() {
        final String[] items = {T.t("History"), T.t("Cached pictures and files"), T.t("Cookies and site data (logs you out of sites)"),
                T.t("Close all tabs")};
        final boolean[] on = {true, true, false, false};
        new UiDialog(this).setTitle("🧹 " + T.t("Clear browsing data"))
                .setMultiChoiceItems(items, on, (d, w, c) -> on[w] = c)
                .setPositiveButton(T.t("Clear"), (d, w) -> {
                    if (on[0]) {
                        Store.putStr("bhist", "[]");
                        for (WebView t : tabs) t.clearHistory();
                    }
                    if (on[1]) {
                        web.clearCache(true);
                        android.webkit.WebStorage.getInstance().deleteAllData();
                    }
                    if (on[2]) {
                        CookieManager.getInstance().removeAllCookies(null);
                        CookieManager.getInstance().flush();
                        android.webkit.WebStorage.getInstance().deleteAllData();
                    }
                    if (on[3]) {
                        while (tabs.size() > 1) closeTab(tabs.get(tabs.size() - 1));
                        home();
                    }
                    UiKit.makeToast(this, "🧹 ✅", Toast.LENGTH_SHORT).show();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    /** Phone or desktop site (BrowserDesktop: identity, client hints, computer-wide page — like Chrome). */
    private void applyUa(WebView w) {
        BrowserDesktop.apply(this, w);
    }

    /** Desktop site on / off: every tab gets it, this page reloads (like Chrome). */
    private void toggleDesktop() {
        boolean d = !BrowserDesktop.on();
        BrowserDesktop.set(d);
        for (WebView t : tabs) applyUa(t);
        UiKit.makeToast(this, T.t(d ? "Desktop site: On" : "Desktop site: Off"), Toast.LENGTH_SHORT).show();
        if (web != null) {
            String u = web.getUrl();
            if (u != null && u.startsWith("http") && !d) {
                // back to the phone site: some sites sent us to their computer address (www.) — load the page again
                web.loadUrl(u);
            } else web.reload();
        }
    }

    // =====================================================================
    // modern browser chrome
    // =====================================================================
    private static final int SHIELD_ORANGE = 0xFFFB542B;
    private static final int VPN_GREEN = 0xFF10B981;

    private ImageView siteIcon, reloadBtn, shieldIcon, vpnIcon, videosIcon, pipBarBtn;
    private TextView shieldBadge, videosBadge, findCount;
    private volatile boolean pageLoading;
    private final java.util.Map<WebView, String> hosts = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<WebView, String>());
    private final java.util.Map<WebView, Integer> pageBlocked = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<WebView, Integer>());
    private final java.util.Map<WebView, Bitmap> thumbs = new java.util.WeakHashMap<>();
    private LinearLayout bottomBar, findBar;
    private EditText findIn;

    private ImageView navBtn(String icon, View.OnClickListener l) {
        ImageView b = UiKit.roundButton(this, icon, 40, false, l);
        b.setBackground(Ui.focusCard(this, 20));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
        lp.setMargins(Ui.dp(this, 2), 0, Ui.dp(this, 2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private Button tabCounter() {
        Button b = new Button(this);
        b.setText("1");
        b.setTextSize(13);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setTextColor(Ui.TEXT);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinHeight(0);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(Ui.dp(this, 6));
        g.setStroke(Ui.dp(this, 2), Ui.TEXT);
        android.graphics.drawable.InsetDrawable in = new android.graphics.drawable.InsetDrawable(g, Ui.dp(this, 9));
        b.setBackground(in);
        b.setOnClickListener(v -> showTabs());
        return b;
    }

    private void updateVpnBar() {
        if (vpnIcon == null) return;
        boolean on = WgVpn.on();
        int tint = on ? VPN_GREEN : Ui.DIM;
        vpnIcon.setImageDrawable(new UiKit.Icon(this, "lock", 20, tint));
    }

    private LinearLayout buildBottomBar() {
        LinearLayout bb = new LinearLayout(this);
        bb.setGravity(Gravity.CENTER);
        bb.setBackgroundColor(Ui.BAR);
        bb.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
        View[] items = {navBtn("arrow-left", v -> { if (web.canGoBack()) web.goBack(); }),
                navBtn("arrow-right", v -> { if (web.canGoForward()) web.goForward(); }),
                navBtn("house", v -> home()), tabsBtn, navBtn("ellipsis-vertical", v -> menu())};
        for (View v : items) {
            if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
            bb.addView(v, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1));
        }
        return bb;
    }

    private LinearLayout buildFindBar() {
        LinearLayout f = new LinearLayout(this);
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setBackgroundColor(Ui.BAR);
        f.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4));
        findIn = new EditText(this);
        findIn.setSingleLine(true);
        findIn.setHint(T.t("Find in page"));
        findIn.setTextColor(Ui.TEXT);
        findIn.setHintTextColor(Ui.DIM);
        findIn.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            public void onTextChanged(CharSequence c, int a, int b, int d) { }
            public void afterTextChanged(android.text.Editable e) {
                web.findAllAsync(e.toString());
            }
        });
        f.addView(findIn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        findCount = Ui.text(this, 13, Ui.DIM, false);
        findCount.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        f.addView(findCount);
        f.addView(navBtn("chevron-up", v -> web.findNext(false)));
        f.addView(navBtn("chevron-down", v -> web.findNext(true)));
        f.addView(navBtn("x", v -> {
            web.clearMatches();
            f.setVisibility(View.GONE);
            hideKeyboard();
        }));
        f.setVisibility(View.GONE);
        return f;
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && getCurrentFocus() != null) imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
    }

    private static boolean isStartPage(String u) {
        return u == null || u.startsWith("data:") || u.startsWith("about:") || u.contains("tamilcastplay.local");
    }

    private void updateOmni() {
        if (bar == null || web == null) return;
        String u = web.getUrl();
        boolean start = isStartPage(u);
        String ic = start ? "search" : u.startsWith("https") ? "lock" : "globe";
        siteIcon.setImageDrawable(new UiKit.Icon(this, ic, 16, start ? Ui.DIM : u.startsWith("https") ? 0xFF22C55E : Ui.DIM));
        if (!bar.hasFocus()) {
            String h = start ? "" : android.net.Uri.parse(u).getHost();
            bar.setText(h == null ? u : h.replaceFirst("^www\\.", ""));
        }
        reloadBtn.setImageDrawable(new UiKit.Icon(this, pageLoading ? "x" : "refresh-cw", 18, Ui.DIM));
        reloadBtn.setVisibility(start ? View.GONE : View.VISIBLE);
        if (privTabs.contains(web)) {                              // private tab: a mask icon and a hint
            siteIcon.setImageDrawable(new UiKit.Icon(this, "eye-off", 16, 0xFFA78BFA));
            bar.setHint(T.t("Private tab — search or type an address"));
        } else bar.setHint(T.t("Search or type a web address"));
    }

    private void updateShield() {
        if (shieldBadge == null) return;
        Integer n = pageBlocked.get(web);
        String h = hosts.get(web);
        boolean on = Shield.enabled() && !Shield.siteOff(h);
        shieldBadge.setText(n == null || n == 0 ? "" : n > 99 ? "99+" : String.valueOf(n));
        shieldBadge.setVisibility(n == null || n == 0 || !on ? View.GONE : View.VISIBLE);
        shieldIcon.setImageDrawable(new UiKit.Icon(this, on ? "shield-check" : "shield-off", 20, on ? SHIELD_ORANGE : Ui.DIM));
    }

    private void shieldPanel() {
        final String h = hosts.get(web) == null ? "" : hosts.get(web);
        Integer n = pageBlocked.get(web);
        long tot = Shield.total.get();
        boolean siteOn = !Shield.siteOff(h);
        String upd = Store.getLong("shield_updated", 0) == 0 ? T.t("built-in list") :
                new java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(new java.util.Date(Store.getLong("shield_updated", 0)));
        String msg = (h.isEmpty() ? "" : h + "\n\n") + T.t("Blocked on this page") + ": " + (n == null ? 0 : n)
                + "\n" + T.t("Blocked in total") + ": " + tot + "  (≈ " + Math.max(1, tot * 2 / 60) + " min " + T.t("saved") + ")"
                + "\n" + T.t("Filter list") + ": " + Shield.size() + " " + T.t("ad / tracker servers") + " · " + upd;
        String[] items = {(siteOn ? "🛡 " : "🔓 ") + T.t("Shield for this site") + ": " + T.t(siteOn ? "On" : "Off"),
                "▶ " + T.t("Skip YouTube ads") + ": " + T.t(Shield.ytSkip() ? "On" : "Off"),
                "🛡 " + T.t("Shield everywhere") + ": " + T.t(Shield.enabled() ? "On" : "Off"),
                "🔄 " + T.t("Update filter lists now")};
        new UiDialog(this).setTitle("🛡 " + T.t("Shield") + "\n" + msg).setItems(items, (d, w) -> {
            if (w == 0 && !h.isEmpty()) {
                Shield.setSite(h, Shield.siteOff(h));
                web.reload();
            } else if (w == 1) {
                Store.putBool("shield_yt", !Shield.ytSkip());
                web.reload();
            } else if (w == 2) {
                Store.putBool("shield_on", !Shield.enabled());
                web.reload();
            } else if (w == 3) {
                UiKit.makeToast(this, "…", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    int c = Shield.update(this);
                    main.post(() -> UiKit.makeToast(this, c + " " + T.t("ad / tracker servers"), Toast.LENGTH_LONG).show());
                }).start();
            }
            updateShield();
        }).show();
    }

    private void menu() {
        final android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 18));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Ui.SOLID);
        float rr = Ui.dp(this, 24);
        bg.setCornerRadii(new float[]{rr, rr, rr, rr, 0, 0, 0, 0});
        box.setBackground(bg);
        View handle = new View(this);
        handle.setBackground(Ui.card(this, Ui.STROKE, 0, 3));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 5));
        hl.gravity = Gravity.CENTER_HORIZONTAL;
        hl.setMargins(0, 0, 0, Ui.dp(this, 12));
        box.addView(handle, hl);
        final boolean priv = Store.getBool("b_private", false), desk = Store.getBool("b_desktop", false);
        final String cur = web.getUrl();
        Object[][] it = {
                {"plus", T.t("New tab"), (Runnable) () -> newTab(null)},
                {"eye-off", T.t(priv ? "Private: On" : "Private tab"), (Runnable) () -> {
                    Store.putBool("b_private", !priv);
                    UiKit.makeToast(this, T.t("Private (no history)") + ": " + T.t(!priv ? "On" : "Off"), Toast.LENGTH_SHORT).show();
                }},
                {"download", T.t("Downloads"), (Runnable) () -> BrowserDownloads.show(this)},
                {"palette", T.t("Appearance"), (Runnable) this::appearance},
                {"lock", "VPN" + (WgVpn.on() ? " · " + T.t("On") : ""), (Runnable) () -> WgVpn.panel(this)},
                {"shield", T.t("Site settings"), (Runnable) () -> {
                    String h = hosts.get(web);
                    if (h != null && !h.isEmpty() && !h.equals("tamilcastplay.local")) SiteSettings.show(this, h, () -> web.reload());
                    else SiteSettings.showAll(this, null);
                }},
                {"bookmark", T.t("Bookmarks"), (Runnable) () -> library(1)},
                {"star", T.t(cur != null && BrowserData.isBookmarked(cur) ? "Remove bookmark" : "Add bookmark"), (Runnable) () -> {
                    if (cur == null || isStartPage(cur)) return;
                    if (BrowserData.isBookmarked(cur)) {
                        BrowserData.toggleBookmark(web.getTitle(), cur);
                        UiKit.makeToast(this, T.t("Bookmark removed"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    askShortcutName(cur, web.getTitle(), name -> {
                        BrowserData.toggleBookmark(name, cur);
                        // Keep local start-page shortcuts in sync with a short label
                        List<String[]> bl = bookmarkList();
                        boolean found = false;
                        for (String[] b : bl) {
                            if (cur.equals(b[1])) { b[0] = name; found = true; break; }
                        }
                        if (!found) bl.add(0, new String[]{name, cur});
                        saveBookmarks(bl);
                        UiKit.makeToast(this, T.t("Added to bookmarks"), Toast.LENGTH_SHORT).show();
                        if (isStartPage(web.getUrl())) home();
                    });
                }},
                {"clock", T.t("History"), (Runnable) () -> library(0)},   // full screen: dates, weeks, months, choose several to delete
                {"audio-lines", T.t("Background play") + ": " + T.t(Store.getBool("b_bgplay", true) ? "On" : "Off"), (Runnable) () -> {
                    Store.putBool("b_bgplay", !Store.getBool("b_bgplay", true));
                    UiKit.makeToast(this, T.t("Background play") + ": " + T.t(Store.getBool("b_bgplay", true) ? "On" : "Off")
                            + " — " + T.t("reload the page"), Toast.LENGTH_LONG).show();
                    if (!Store.getBool("b_bgplay", true)) BrowserPlayService.stop(this);
                }},
                {"sliders-vertical", T.t("Page equalizer") + ": " + T.t(Store.getBool("b_eq", true) ? "On" : "Off"), (Runnable) () -> {
                    Store.putBool("b_eq", !Store.getBool("b_eq", true));
                    String js = BrowserMedia.eqCall();
                    for (WebView t : tabs) t.evaluateJavascript(js, null);
                    mediaState(pagePlaying, web.getTitle(), false, pageMedia);
                }},
                {"layers", T.t("Restore tabs") + ": " + T.t(Store.getBool("b_restore", true) ? "On" : "Off"), (Runnable) () ->
                        Store.putBool("b_restore", !Store.getBool("b_restore", true))},
                {"text-search", T.t("Find in page"), (Runnable) () -> {
                    findBar.setVisibility(View.VISIBLE);
                    findIn.requestFocus();
                }},
                {"monitor", T.t(desk ? "Mobile site" : "Desktop site"), (Runnable) this::toggleDesktop},
                {"share-2", T.t("Share"), (Runnable) () -> {
                    if (cur == null || isStartPage(cur)) return;
                    startActivity(android.content.Intent.createChooser(new android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, cur), T.t("Share")));
                }},
                {"cast", T.t("Open on TV"), (Runnable) () -> {
                    if (cur == null || isStartPage(cur)) return;
                    final String tvIp = Store.getStr("last_tv", "");
                    if (tvIp.isEmpty() || tv) return;
                    new Thread(() -> {
                        try {
                            HashMap<String, String> pm = new HashMap<>();
                            pm.put("url", cur);
                            TvClient.post(tvIp, "/browse", pm);
                        } catch (Exception ignored) {
                        }
                    }).start();
                    UiKit.makeToast(this, T.t("Opening on the TV…"), Toast.LENGTH_SHORT).show();
                }},
                {"film", T.t("Videos on page"), (Runnable) this::showVideos},
                {"shield-check", T.t("Shield"), (Runnable) this::shieldPanel},
                {"trash", T.t("Clear data"), (Runnable) this::clearData},
                {"refresh-cw", T.t("Reload"), (Runnable) () -> web.reload()},
                {"layers", T.t("Tabs"), (Runnable) this::showTabs},
                {"copy", T.t("Copy link"), (Runnable) () -> {
                    if (cur == null) return;
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("url", cur));
                    UiKit.makeToast(this, T.t("Copied"), Toast.LENGTH_SHORT).show();
                }},
                {"house", T.t("Exit browser"), (Runnable) () -> Ui.goHome(this, tv)},
                {"maximize", T.t("Picture in Picture"), (Runnable) () -> {
                    if (!enterPipMode()) {
                        UiKit.makeToast(this, T.t("PiP is not supported or no video is playing"), Toast.LENGTH_SHORT).show();
                    }
                }},
                {"smartphone", T.t("Add to Home screen"), (Runnable) this::addToHomeScreen},
                {"eye-off", T.t("New private tab"), (Runnable) () -> newPrivateTab(null)},                       // 25
                {"settings", T.t("Browser settings"), (Runnable) () -> BrowserSettingsActivity.open(this, 0)},   // 26
                {"languages", T.t("Translate page"), (Runnable) () -> BrowserTools.translatePage(this, web)},      // 27
                {"book-open", T.t("Reader mode"), (Runnable) () -> BrowserTools.readerMode(this, web)},            // 28
                {"volume-2", T.t("Read aloud"), (Runnable) () -> {                                                 // 29
                    if (BrowserTools.reading()) BrowserTools.openControls(this);
                    else BrowserTools.readAloud(this, web);
                }},
                {"save", T.t("Save page offline"), (Runnable) () -> BrowserTools.savePage(this, web)},             // 30
                {"archive", T.t("Saved pages"), (Runnable) () -> BrowserTools.savedPages(this, this::openOffline)}, // 31
                {"printer", T.t("Print / Save as PDF"), (Runnable) () -> BrowserTools.print(this, web)},          // 32
                {"qr-code", T.t("Page QR code"), (Runnable) () -> BrowserTools.showQr(this, web.getUrl())},        // 33
                {"scan-line", T.t("Scan QR code"), (Runnable) () -> BrowserTools.scanQr(this, this::go)},          // 34
                {"scroll-text", T.t("Long screenshot"), (Runnable) () -> BrowserTools.longScreenshot(this, web)},  // 35
                {"mic", T.t("Voice search"), (Runnable) this::voiceSearch},                                        // 36
                {"history", T.t("Recently closed tabs"), (Runnable) () -> BrowserExtras.recentlyClosed(this, this::newTab)}, // 37
                {"key-round", T.t("Saved passwords"), (Runnable) () -> BrowserPasswords.manager(this)},           // 38
                {"key-round", T.t("Fill saved password"), (Runnable) () -> fillNow(web)},                        // 39
                {"sunset", T.t("Night light"), (Runnable) () -> BrowserExtras.nightDialog(this)},                // 40
                {"image", T.t("Load images on this tab"), (Runnable) () -> {                                      // 41
                    imgOn.add(web);
                    web.getSettings().setBlockNetworkImage(false);
                }},
                {"external-link", T.t("Open in app"), (Runnable) () -> {                                          // 42
                    String u = web.getUrl();
                    String[] app = BrowserExtras.appFor(this, u);
                    if (app == null || !BrowserExtras.openInApp(this, u, app[0]))
                        UiKit.makeToast(this, T.t("No app on this phone opens this page"), Toast.LENGTH_SHORT).show();
                }},
                {"info", T.t("Page info"), (Runnable) () -> {                                                     // 43
                    Integer nb = pageBlocked.get(web);
                    BrowserTools.pageInfo(this, web, nb == null ? 0 : nb, () -> SiteSettings.show(this, hosts.get(web), () -> web.reload()),
                            () -> BrowserTools.viewSource(this, web));
                }},
                {"code", T.t("Page source"), (Runnable) () -> BrowserTools.viewSource(this, web)},               // 44
                {"code", T.t("User scripts & styles"), (Runnable) () -> BrowserScripts.manager(this, hosts.get(web), null)}, // 45
                {"folder-sync", T.t("Sync with TV"), (Runnable) () -> BrowserSync.panel(this, this::newTab)}       // 46
        };

        LinearLayout quick = new LinearLayout(this);
        for (int i : new int[]{0, 25, 20, 6, 8, 26}) {             // 26 = Browser settings, always one tap away
            final Runnable run = (Runnable) it[i][2];
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 8));
            c.setBackground(Ui.focusCard(this, 16));
            c.setFocusable(true);
            c.setClickable(true);
            int ic = (i == 1 && priv) ? SHIELD_ORANGE : Ui.ACCENT;
            c.addView(UiKit.icon(this, (String) it[i][0], 22, ic), new LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28)));
            TextView t = Ui.text(this, 11, Ui.TEXT, false);
            String label = (String) it[i][1];
            if (i == 20) label = T.t("Tabs") + " (" + tabs.size() + ")";
            else if (i == 1) label = T.t(priv ? "Private: On" : "Private tab");
            else if (i == 26) label = T.t("Settings");
            t.setText(label);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(Ui.dp(this, 2), Ui.dp(this, 4), Ui.dp(this, 2), 0);
            c.addView(t);
            c.setOnClickListener(v -> {
                d.dismiss();
                run.run();
                if (i == 1) main.postDelayed(this::menu, 120);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
            quick.addView(c, lp);
        }
        box.addView(quick);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        String host = hosts.get(web);
        boolean site = host != null && !host.isEmpty() && !host.equals("tamilcastplay.local");
        boolean bm = cur != null && BrowserData.isBookmarked(cur);
        Object[][] sections = {
                {"§", T.t("Settings")},
                {26, T.t("Browser settings"), T.t("Search engine, cookies, site data, downloads, history, clear on exit"), -1, false},
                {"§", T.t("Page view")},
                {-9, T.t("App mode"), T.t(tv ? "Page only, full screen — Menu key leaves" : "Page only, full screen — swipe down from the top to leave"), appMode ? 1 : 0, false},
                {13, T.t("Desktop site"), T.t(desk ? "On — computer version of sites" : "Off"), desk ? 1 : 0, false},
                {24, T.t("Add to Home screen"), T.t("This page as an app icon"), -1, false},
                {"§", T.t("Listening & Viewing")},
                {23, T.t("Picture in Picture"), T.t("Floating video window — open now"), -1, false},
                {-4, T.t("Automatic Picture in Picture"), T.t(pipAuto() ? "On — Home while a video plays" : "Off"), pipAuto() ? 1 : 0, false},
                {-2, T.t("Audio only"), T.t(audioMode() ? "On — video hidden, sound playing" : "Off"), audioMode() ? 1 : 0, false},
                {-3, T.t("Sleep timer"), sleepLabel(), -1, false},
                {"§", T.t("This page")},
                {-5, T.t("Add to Music"), T.t("Music → Links (YouTube plays as audio)"), -1, false},
                {-6, T.t("Open Seedr"), T.t("Cloud torrent manager"), -1, false},
                {-7, T.t("Torrent playlist"), T.t("Torrents saved to watch later"), -1, false},
                {19, T.t("Reload"), null, -1, false},
                {12, T.t("Find in page"), null, -1, false},
                {16, T.t("Videos on page"), found.isEmpty() ? null : found.size() + " " + T.t("found"), -1, false},
                {7, T.t(bm ? "Remove bookmark" : "Add bookmark"), null, -1, false},
                {14, T.t("Share"), null, -1, false},
                {21, T.t("Copy link"), null, -1, false},
                {15, T.t("Open on TV"), tv ? null : Store.getStr("last_tv", ""), -1, false},
                {"§", T.t("Page tools")},
                {27, T.t("Translate page"), T.t("Whole page into") + " " + BrowserTools.langName(BrowserTools.translateLang()), -1, false},
                {43, T.t("Page info"), T.t("Secure?, certificate, cookies, trackers"), -1, false},
                {44, T.t("Page source"), null, -1, false},
                {28, T.t("Reader mode"), T.t("Just the article — bigger text, no ads"), -1, false},
                {29, T.t(BrowserTools.reading() ? "Read aloud — playing" : "Read aloud"), T.t("The phone reads the page to you"), -1, false},
                {30, T.t("Save page offline"), T.t("Read later without internet"), -1, false},
                {31, T.t("Saved pages"), null, -1, false},
                {32, T.t("Print / Save as PDF"), null, -1, false},
                {35, T.t("Long screenshot"), T.t("The whole page as one picture"), -1, false},
                {33, T.t("Page QR code"), T.t("Open this page on another phone"), -1, false},
                {34, T.t("Scan QR code"), null, -1, false},
                {36, T.t("Voice search"), null, -1, false},
                {42, T.t("Open in app"), cur == null || BrowserExtras.appFor(this, cur) == null ? T.t("No app for this page")
                        : BrowserExtras.appFor(this, cur)[1], -1, false},
                {39, T.t("Fill saved password"), cur == null ? null : BrowserPasswords.forHost(hosts.get(web)).size() + " " + T.t("saved for this site"), -1, false},
                {41, T.t("Load images on this tab"), T.t("Images:") + " " + BrowserExtras.imagesLabel(), -1, false},
                {"§", T.t("Privacy & security")},
                {25, T.t("New private tab"), T.t("No history; own cookies, deleted when closed"), -1, false},
                {-8, T.t("Private tabs lock"), PrivLock.on() ? T.t("On") + " — " + PrivLock.label(this) : T.t("Off — set a PIN or pattern"), -1, false},
                {1, T.t("Private mode (all tabs)"), T.t("No history is saved"), priv ? 1 : 0, false},
                {17, T.t("Shield"), T.t(Shield.enabled() ? "Ads & trackers blocked" : "Off"), -1, false},
                {5, T.t("Site settings"), site ? host : T.t("All sites"), -1, false},
                {4, "VPN", WgVpn.status(this), -1, false},
                {18, T.t("Clear data"), T.t("History, cookies, cache"), -1, true},
                {"§", T.t("Browser")},
                {45, T.t("User scripts & styles"), BrowserScripts.countFor(hosts.get(web)) > 0
                        ? BrowserScripts.countFor(hosts.get(web)) + " " + T.t("running on this site") : T.t("Your own JavaScript / CSS on sites"), -1, false},
                {46, T.t("Sync with TV"), T.t("Bookmarks, scripts and open tabs"), -1, false},
                {37, T.t("Recently closed tabs"), BrowserExtras.closedList().size() + "", -1, false},
                {38, T.t("Saved passwords"), T.t("Fingerprint protected"), -1, false},
                {40, T.t("Night light"), T.t(BrowserExtras.nightOn() ? "On" : "Off"), -1, false},
                {2, T.t("Downloads"), T.t("Open, share, retry, delete each file"), -1, false},
                {8, T.t("History"), null, -1, false},
                {"§", T.t("Customize")},
                {-1, T.t("Dark mode for websites"), T.t(new String[]{"Follow the phone", "On", "Off"}[darkMode()]), -1, false},
                {3, T.t("Appearance"), T.t(BrowserLook.BG_NAMES[java.util.Arrays.asList(BrowserLook.BG_IDS).indexOf(BrowserLook.bg()) < 0 ? 0
                        : java.util.Arrays.asList(BrowserLook.BG_IDS).indexOf(BrowserLook.bg())]), -1, false},
                {9, T.t("Background play"), T.t("Keep playing with the screen off"), Store.getBool("b_bgplay", true) ? 1 : 0, false},
                {10, T.t("Page equalizer"), T.t("EQ button on pages with sound"), Store.getBool("b_eq", true) ? 1 : 0, false},
                {11, T.t("Restore tabs"), T.t("Open last tabs next time"), Store.getBool("b_restore", true) ? 1 : 0, false},
                {"§", ""},
                {22, T.t("Exit browser"), null, -1, false}};
        for (Object[] sct : sections) {
            if ("§".equals(sct[0])) {
                if (!((String) sct[1]).isEmpty()) list.addView(UiRows.header(this, (String) sct[1]));
                continue;
            }
            int i = (Integer) sct[0];
            if (i == 23 && tv) continue;
            if (i == -9) {                                              // App mode: the page alone, full screen
                list.addView(UiRows.row(this, "app-window", (String) sct[1], (String) sct[2], (Integer) sct[3], false, v -> {
                    d.dismiss();
                    setAppMode(!appMode, true);
                }));
                continue;
            }
            if (i == -8) {                                              // private tabs lock: PIN / pattern
                list.addView(UiRows.row(this, "lock-keyhole", (String) sct[1], (String) sct[2], -1, false, v -> {
                    d.dismiss();
                    privLockMenu();
                }));
                continue;
            }
            if (i == -7) {                                              // ⭐ saved torrents
                list.addView(UiRows.row(this, "list", (String) sct[1], (String) sct[2], -1, false, v -> {
                    d.dismiss();
                    TorrentPlaylistActivity.open(this);
                }));
                continue;
            }
            if (i == -6) {                                              // open Seedr manager
                list.addView(UiRows.row(this, "cloud-download", (String) sct[1], (String) sct[2], -1, false, v -> {
                    d.dismiss();
                    SeedrActivity.open(this);
                }));
                continue;
            }
            if (i == -5) {                                              // add this page to Music → Links
                list.addView(UiRows.row(this, "list-music", (String) sct[1], (String) sct[2], -1, false, v -> {
                    d.dismiss();
                    String u = web.getUrl();
                    if (u == null || u.contains("tamilcastplay.local")) return;
                    if (!MusicLinks.isYouTube(u) && !pageMedia) {
                        UiKit.makeToast(this, T.t("Open a song / video page first (or long-press a media link)"), Toast.LENGTH_LONG).show();
                        return;
                    }
                    String t = !pageSong.isEmpty() ? pageSong : web.getTitle();
                    UiKit.makeToast(this, MusicLinks.add(t, MusicLinks.isYouTube(u) ? u : (found.isEmpty() ? u : found.keySet().iterator().next()), "")
                            ? "✓ " + T.t("Added to Music → Links") : T.t("Already in Links"), Toast.LENGTH_SHORT).show();
                }));
                continue;
            }
            if (i == -4) {                                              // automatic PiP on / off
                list.addView(UiRows.row(this, "maximize", (String) sct[1], (String) sct[2], (Integer) sct[3], false, v -> {
                    d.dismiss();
                    Store.putBool("b_pip", !pipAuto());
                    UiKit.makeToast(this, T.t("Automatic Picture in Picture") + ": " + T.t(pipAuto() ? "On" : "Off"), Toast.LENGTH_SHORT).show();
                    main.postDelayed(this::menu, 120);
                }));
                continue;
            }
            if (i == -2) {
                list.addView(UiRows.row(this, "headphones", (String) sct[1], (String) sct[2], (Integer) sct[3], false, v -> {
                    d.dismiss();
                    setAudioMode(!audioMode());
                    main.postDelayed(this::menu, 120);
                }));
                continue;
            }
            if (i == -3) {
                list.addView(UiRows.row(this, "timer", (String) sct[1], (String) sct[2], -1, false, v -> {
                    d.dismiss();
                    sleepTimer();
                }));
                continue;
            }
            if (i == -1) {
                list.addView(UiRows.row(this, "moon", (String) sct[1], (String) sct[2], -1, false, v -> {
                    d.dismiss();
                    new UiDialog(this).setTitle(T.t("Dark mode for websites")).setSingleChoiceItems(
                            new String[]{T.t("Follow the phone"), T.t("On"), T.t("Off")}, darkMode(), (d2, k) -> {
                                Store.putInt("b_dark", k);
                                d2.dismiss();
                                for (WebView t : tabs) {
                                    applyDark(t);
                                    t.evaluateJavascript(cssDark() ? DARK_JS : LIGHT_JS, null);
                                }
                                if (darkChrome() != Ui.dark()) redrawKeepingTabs();
                                UiKit.makeToast(this, T.t("Dark mode for websites") + ": " + T.t(new String[]{"Follow the phone", "On", "Off"}[k]),
                                        Toast.LENGTH_SHORT).show();
                            }).show();
                }));
                continue;
            }
            if (i == 15 && tv) continue;
            if (tv && (i == 34 || i == 35 || i == 32 || i == 42 || i == 46)) continue;
            if (i == 41 && !BrowserExtras.blockImages(this)) continue;   // only when images are being blocked
            if (i == 39 && (cur == null || BrowserPasswords.forHost(hosts.get(web)).isEmpty())) continue;      // need a camera / printing / big memory: phone only
            final Runnable run = (Runnable) it[i][2];
            final boolean isToggle = (Integer) sct[3] >= 0;
            list.addView(UiRows.row(this, (String) it[i][0], (String) sct[1], (String) sct[2], (Integer) sct[3], (Boolean) sct[4], v -> {
                d.dismiss();
                run.run();
                if (isToggle) main.postDelayed(this::menu, 120);
            }));
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(list);
        sv.setVerticalScrollBarEnabled(false);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.62f);
        list.measure(View.MeasureSpec.makeMeasureSpec(getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(maxH, list.getMeasuredHeight())));
        d.setContentView(box);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
        d.show();
    }

    private void snap(WebView w) {
        try {
            if (w == null || w.getWidth() <= 0 || w.getHeight() <= 0) return;
            Bitmap old = thumbs.get(w);
            if (old != null && !old.isRecycled()) {
                old.recycle();
            }
            Bitmap b = Bitmap.createBitmap(w.getWidth() / 3, w.getHeight() / 3, Bitmap.Config.RGB_565);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.scale(1 / 3f, 1 / 3f);
            c.translate(-w.getScrollX(), -w.getScrollY());
            w.draw(c);
            thumbs.put(w, b);
        } catch (Throwable ignored) {
        }
    }

    private FrameLayout tabsView;
    private boolean tabsPrivate;                                     // tabs screen: showing the private side
    private boolean tabsShownLocked;                                 // …and it showed the lock, not the tabs

    /** Tabs on the side you're on: normal tabs, or private tabs while in one. */
    private int tabCount() {
        boolean priv = web != null && privTabs.contains(web);
        int n = 0;
        for (WebView x : tabs) if (privTabs.contains(x) == priv) n++;
        return n;
    }

    /** Tabs screen → Private side: opens after the PIN / pattern / fingerprint when private tabs are locked. */
    private void unlockForTabs(Runnable then) {
        if (!privLocked || !PrivLock.on()) {
            then.run();
            return;
        }
        PrivLock.unlock(this, T.t("Unlock private tabs"), () -> {
            privLocked = false;
            updateLock();
            then.run();
        }, () -> {
            for (WebView w : new ArrayList<>(privTabs)) closeTab(w);
            privLocked = false;
            updateLock();
            tabsPrivate = false;
            if (tabsView != null) showTabs();
        });
    }

    private void showTabs() {
        snap(web);
        if (tabsView == null) tabsPrivate = web != null && privTabs.contains(web);   // opens on the side you're on
        if (privTabs.isEmpty()) tabsPrivate = false;
        final boolean pside = tabsPrivate;
        final boolean locked = pside && privLocked && PrivLock.on();
        tabsShownLocked = locked;
        final List<WebView> normal = new ArrayList<>(), priv = new ArrayList<>();
        for (WebView x : tabs) (privTabs.contains(x) ? priv : normal).add(x);
        if (tabsView != null) root.removeView(tabsView);
        tabsView = new FrameLayout(this);
        tabsView.setBackgroundColor(Ui.BG);
        tabsView.setClickable(true);
        tabsView.setFocusable(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 12), Ui.dp(this, tv ? 16 : 22), Ui.dp(this, 12), Ui.dp(this, 8));
        tabsView.addView(col);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(navBtn("arrow-left", v -> {
            root.removeView(tabsView);
            tabsView = null;
        }));
        TextView h = Ui.text(this, 19, Ui.TEXT, true);
        h.setText("  " + T.t(pside ? "Private tabs" : "Tabs") + " · " + (pside ? priv.size() : normal.size()));
        top.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        Button closeAll = Ui.button(this, T.t("Close all"), false);
        closeAll.setOnClickListener(v -> {
            if (pside) {                                              // private side: asks for the lock first
                unlockForTabs(() -> new UiDialog(this).setTitle(T.t("Close all private tabs?"))
                        .setMessage(T.t("Their history, cookies and logins are deleted."))
                        .setPositiveButton(T.t("Close all"), (dd, ww) -> {
                            for (WebView x : new ArrayList<>(privTabs)) closeTab(x);
                            tabsPrivate = false;
                            showTabs();
                        }).setNegativeButton(T.t("Cancel"), null).show());
                return;
            }
            if (tabFilter != null) {                                 // a group is shown: close just that group
                for (WebView x : new ArrayList<>(tabs)) if (tabFilter.equals(tabGroup.get(x))) closeTab(x);
                tabFilter = null;
                showTabs();
                return;
            }
            // normal tabs only — private tabs stay (they're closed from the private side)
            if (normal.isEmpty()) return;
            WebView keep = normal.get(0);
            for (int i = normal.size() - 1; i >= 1; i--) closeTab(normal.get(i));
            switchTo(keep);
            home();
            root.removeView(tabsView);
            tabsView = null;
        });
        top.addView(navBtn("history", v -> BrowserExtras.recentlyClosed(this, u -> {   // Recently closed tabs
            root.removeView(tabsView);
            tabsView = null;
            newTab(u);
        })));
        top.addView(closeAll);

        Button add = Ui.button(this, "＋ " + T.t(pside ? "Private" : "New tab"), true);
        add.setOnClickListener(v -> {
            if (pside) {
                unlockForTabs(() -> {
                    if (tabsView != null) root.removeView(tabsView);
                    tabsView = null;
                    newPrivateTab(null);
                });
                return;
            }
            root.removeView(tabsView);
            tabsView = null;
            String grp = tabFilter;
            newTab(null);
            if (grp != null) tabGroup.put(web, grp);                 // new tab inside the shown group
        });
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40));
        al.setMargins(Ui.dp(this, 8), 0, 0, 0);
        top.addView(add, al);
        col.addView(top);

        // Normal tabs | Private tabs — private ones never show among the normal cards
        if (!priv.isEmpty()) {
            LinearLayout sides = new LinearLayout(this);
            sides.setPadding(0, Ui.dp(this, 12), 0, 0);
            for (int k = 0; k < 2; k++) {
                final boolean p = k == 1;
                boolean on = p == pside;
                Button sb = Ui.button(this, (p ? T.t("Private") + " · " + priv.size() : T.t("Tabs") + " · " + normal.size()), false);
                sb.setTextSize(13);
                sb.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, p ? (privLocked && PrivLock.on() ? "lock-keyhole" : "eye-off") : "layers",
                        16, on ? Color.WHITE : Ui.TEXT), null, null, null);
                sb.setCompoundDrawablePadding(Ui.dp(this, 6));
                sb.setBackground(on ? Ui.gradient(this, 18) : Ui.card(this, Ui.CARD, Ui.STROKE, 18));
                sb.setTextColor(on ? Color.WHITE : Ui.TEXT);
                sb.setOnClickListener(v -> {
                    tabsPrivate = p;
                    showTabs();
                });
                LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1);
                sl.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
                sides.addView(sb, sl);
            }
            col.addView(sides);
        }

        if (locked) {                                                 // private side, locked: nothing shown until unlocked
            LinearLayout lk = new LinearLayout(this);
            lk.setOrientation(LinearLayout.VERTICAL);
            lk.setGravity(Gravity.CENTER);
            lk.addView(UiKit.icon(this, "lock-keyhole", 44, Ui.ACCENT), new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56)));
            TextView lt = Ui.text(this, 16, Ui.TEXT, true);
            lt.setText(priv.size() + " " + T.t(priv.size() == 1 ? "private tab is locked" : "private tabs are locked"));
            lt.setGravity(Gravity.CENTER);
            lt.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 16));
            lk.addView(lt);
            Button ub = Ui.button(this, T.t("Unlock"), true);
            ub.setOnClickListener(v -> unlockForTabs(this::showTabs));
            lk.addView(ub, new LinearLayout.LayoutParams(Ui.dp(this, 180), Ui.dp(this, 46)));
            col.addView(lk, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            root.addView(tabsView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            ub.requestFocus();
            return;
        }

        // Tab groups: All · each group (long-press a tab to put it in a group) — normal tabs only
        java.util.LinkedHashSet<String> groups = new java.util.LinkedHashSet<>();
        if (!pside) for (WebView x : normal) if (tabGroup.get(x) != null) groups.add(tabGroup.get(x));
        if (tabFilter != null && !groups.contains(tabFilter)) tabFilter = null;
        final List<WebView> shown = new ArrayList<>();
        for (WebView x : pside ? priv : normal) if (pside || tabFilter == null || tabFilter.equals(tabGroup.get(x))) shown.add(x);
        if (!groups.isEmpty()) {
            LinearLayout chips = new LinearLayout(this);
            chips.setPadding(0, Ui.dp(this, 10), 0, 0);
            List<String> names = new ArrayList<>();
            names.add(null);
            names.addAll(groups);
            for (final String gname : names) {
                int n = 0;
                for (WebView x : normal) if (gname == null || gname.equals(tabGroup.get(x))) n++;
                TextView c = Ui.text(this, 13, Ui.TEXT, gname == null ? tabFilter == null : gname.equals(tabFilter));
                c.setText((gname == null ? T.t("All") : "● " + gname) + "  " + n);
                if (gname != null) {
                    android.text.SpannableString sp = new android.text.SpannableString(c.getText());
                    sp.setSpan(new android.text.style.ForegroundColorSpan(BrowserExtras.groupColor(gname)), 0, 1, 0);
                    c.setText(sp);
                }
                boolean on = gname == null ? tabFilter == null : gname.equals(tabFilter);
                c.setBackground(Ui.card(this, on ? Ui.FIELD : Ui.BG, on ? Ui.ACCENT : Ui.STROKE, 18));
                c.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
                c.setFocusable(true);
                c.setOnClickListener(v -> {
                    tabFilter = gname;
                    showTabs();
                });
                if (gname != null) c.setOnLongClickListener(v -> {
                    groupOptions(gname);
                    return true;
                });
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cl.setMargins(0, 0, Ui.dp(this, 8), 0);
                chips.addView(c, cl);
            }
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(chips);
            col.addView(hs);
        }

        android.widget.GridView g = new android.widget.GridView(this);
        g.setNumColumns(tv ? 4 : 2);
        g.setHorizontalSpacing(Ui.dp(this, 10));
        g.setVerticalSpacing(Ui.dp(this, 12));
        g.setPadding(0, Ui.dp(this, 12), 0, 0);
        g.setSelector(Ui.listSelector(this));
        g.setDrawSelectorOnTop(true);
        g.setFocusable(true);
        g.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        g.setAdapter(new android.widget.BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int p) { return shown.get(p); }
            public long getItemId(int p) { return p; }
            public View getView(int p, View cv, ViewGroup parent) {
                final int pos = p;
                final WebView w = shown.get(pos);

                LinearLayout card = new LinearLayout(BrowserActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(Ui.card(BrowserActivity.this, Ui.SOLID, w == web ? Ui.ACCENT : Ui.STROKE, 16));
                card.setPadding(Ui.dp(BrowserActivity.this, 6), Ui.dp(BrowserActivity.this, 6), Ui.dp(BrowserActivity.this, 6), Ui.dp(BrowserActivity.this, 6));
                card.setFocusable(false);

                card.setOnClickListener(v -> {
                    root.removeView(tabsView);
                    tabsView = null;
                    switchTo(w);
                });
                card.setOnLongClickListener(v -> {                    // tab groups
                    groupMenu(w);
                    return true;
                });

                LinearLayout head = new LinearLayout(BrowserActivity.this);
                head.setGravity(Gravity.CENTER_VERTICAL);
                TextView t = Ui.text(BrowserActivity.this, 12, Ui.TEXT, true);
                String title = w.getTitle();
                String grp = tabGroup.get(w);
                android.text.SpannableString st = new android.text.SpannableString((grp != null ? "● " : "")
                        + (privTabs.contains(w) ? "🕶 " + T.t("Private") + " · " : "")
                        + (title == null || title.isEmpty() || isStartPage(w.getUrl()) ? T.t("New tab") : title));
                if (grp != null) st.setSpan(new android.text.style.ForegroundColorSpan(BrowserExtras.groupColor(grp)), 0, 1, 0);
                t.setText(st);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setPadding(Ui.dp(BrowserActivity.this, 4), 0, 0, 0);
                head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

                ImageView x = UiKit.closeButton(BrowserActivity.this, v -> {
                    if (privTabs.contains(w)) {                      // private tab: the lock is asked first
                        unlockForTabs(() -> {
                            closeTab(w);
                            showTabs();
                        });
                        return;
                    }
                    closeTab(w);
                    showTabs();
                });
                head.addView(x, new LinearLayout.LayoutParams(Ui.dp(BrowserActivity.this, 28), Ui.dp(BrowserActivity.this, 28)));
                card.addView(head);

                ImageView pic = new ImageView(BrowserActivity.this);
                pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
                pic.setBackground(Ui.card(BrowserActivity.this, Ui.FIELD, 0, 10));
                pic.setClipToOutline(true);
                pic.setFocusable(false);
                pic.setClickable(false);

                Bitmap b = thumbs.get(w);
                if (privLocked && privTabs.contains(w)) pic.setImageDrawable(new UiKit.Icon(BrowserActivity.this, "lock-keyhole", 32, Ui.DIM));
                else if (b != null && !b.isRecycled()) pic.setImageBitmap(b);
                else pic.setImageDrawable(new UiKit.Icon(BrowserActivity.this, "globe", 32, Ui.DIM));

                LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(BrowserActivity.this, tv ? 120 : 170));
                pl.setMargins(0, Ui.dp(BrowserActivity.this, 6), 0, 0);
                card.addView(pic, pl);

                return card;
            }
        });

        g.setOnItemClickListener((pa, v, pos, id) -> {
            root.removeView(tabsView);
            tabsView = null;
            switchTo(shown.get(pos));
        });
        g.setOnItemLongClickListener((pa, v, pos, id) -> {          // TV remote: long OK
            groupMenu(shown.get(pos));
            return true;
        });

        col.addView(g, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(tabsView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        g.requestFocus();
    }

    private static String esc(String s) {
        return android.text.Html.escapeHtml(s == null ? "" : s);
    }

    private void home() {
        String hu = BrowserPrefs.homeUrl();                       // Browser settings → Home page
        if (!hu.isEmpty() && web != null && !hu.equals(web.getUrl())) {
            web.loadUrl(hu);
            return;
        }
        boolean dk = Ui.dark();
        String bg = dk ? "#0b0913" : "#f6f5fb", fg = dk ? "#f3f0ff" : "#1b1530", dim = dk ? "#a59fbd" : "#6b6482",
                card = dk ? "rgba(255,255,255,.06)" : "#ffffff", line = dk ? "rgba(255,255,255,.10)" : "rgba(27,21,48,.10)";
        String acc = BrowserLook.accent(), acc2 = String.format("#%06X", Ui.ACCENT2 & 0xFFFFFF);
        boolean pic = BrowserLook.hasBackground();
        if (pic) {
            fg = "#ffffff";
            dim = "rgba(255,255,255,.75)";
            card = BrowserLook.glass() ? "rgba(20,16,32,.38)" : "rgba(20,16,32,.82)";
            line = "rgba(255,255,255,.16)";
        } else if (!BrowserLook.glass()) card = dk ? "#17141f" : "#ffffff";
        long tot = Shield.total.get();
        StringBuilder h = new StringBuilder();
        h.append("<html><head><meta name=viewport content='width=device-width,initial-scale=1'><style>")
                .append("*{box-sizing:border-box}body{margin:0;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;color:").append(fg)
                .append(";background:").append(bg).append(";padding:28px 18px 40px}")
                .append(".wrap{max-width:760px;margin:0 auto}")
                .append(".logo{display:flex;align-items:center;justify-content:center;gap:12px;margin:26px 0 22px}")
                .append(".logo i{width:48px;height:48px;border-radius:15px;background:#000 url(data:image/png;base64,").append(START_LOGO)
                .append(") center/cover no-repeat;display:block;box-shadow:0 10px 28px rgba(0,0,0,.25)}")
                .append(".logo b{font-size:24px;letter-spacing:.3px}")
                .append("form{display:flex;align-items:center;background:").append(card).append(";border:1px solid ").append(line)
                .append(";border-radius:28px;padding:4px 6px 4px 18px;box-shadow:0 6px 22px rgba(0,0,0,.12)}")
                .append("input{flex:1;border:0;outline:0;background:transparent;color:").append(fg).append(";font-size:17px;padding:12px 4px}")
                .append("button{border:0;border-radius:22px;padding:11px 18px;font-size:15px;font-weight:600;color:#fff;background:linear-gradient(135deg,")
                .append(acc).append(",").append(acc2).append(")}")
                .append(".stats{display:flex;justify-content:space-around;gap:10px;margin:18px 0 6px;padding:14px;border-radius:20px;background:").append(card)
                .append(";border:1px solid ").append(line).append("}.stats div{text-align:center}.stats b{display:block;font-size:22px;color:#FB542B}")
                .append(".stats span{font-size:12px;color:").append(dim).append("}")
                .append("h2{font-size:13px;letter-spacing:.12em;text-transform:uppercase;color:").append(dim).append(";margin:26px 4px 12px}")
                .append(".g{display:grid;grid-template-columns:repeat(4,1fr);gap:12px}@media(min-width:600px){.g{grid-template-columns:repeat(6,1fr)}}")
                .append(".s{display:flex;flex-direction:column;align-items:center;gap:8px;text-decoration:none;color:").append(fg)
                .append(";font-size:12px;padding:10px 4px;border-radius:16px}.s:focus{outline:3px solid ").append(acc).append("}")
                .append(".s em{width:52px;height:52px;border-radius:16px;display:grid;place-items:center;font-style:normal;font-weight:700;font-size:20px;color:#fff}")
                .append(".s small{max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
                .append(".r{display:flex;flex-direction:column;gap:2px}.r a{display:block;padding:12px 14px;border-radius:14px;text-decoration:none;color:").append(fg)
                .append(";background:").append(card).append(";border:1px solid ").append(line).append(";margin-bottom:8px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}")
                .append(".r a small{display:block;color:").append(dim).append(";font-size:12px}p{color:").append(dim).append(";font-size:13px;text-align:center;margin-top:26px}")
                .append(BrowserLook.glass() ? "form,.stats,.r a,.clock{backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px)}" : "")
                .append(".clock{text-align:center;margin:8px 0 4px;padding:6px}.clock b{display:block;font-size:52px;font-weight:300;letter-spacing:1px}")
                .append(".clock span{color:").append(dim).append(";font-size:15px}")
                .append(".cz{position:fixed;right:14px;bottom:14px;padding:9px 14px;border-radius:20px;font-size:13px;text-decoration:none;color:#fff;")
                .append("background:rgba(0,0,0,.45);border:1px solid rgba(255,255,255,.2);backdrop-filter:blur(8px)}")
                .append(BrowserLook.backgroundCss(this, dk)).append(BrowserLook.animCss())
                .append("</style></head><body><div class=wrap>")
                .append("<div class=logo><i></i><b>ZH Play</b></div>");
        if (BrowserLook.show("clock")) {
            h.append("<div class=clock><b id=zt></b><span id=zg></span></div><script>(function(){function t(){var d=new Date();")
                    .append("document.getElementById('zt').textContent=d.toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'});var hr=d.getHours();")
                    .append("document.getElementById('zg').textContent=hr<12?'").append(esc(T.t("Good morning"))).append("':hr<17?'")
                    .append(esc(T.t("Good afternoon"))).append("':'").append(esc(T.t("Good evening"))).append("';}t();setInterval(t,10000);})();</script>");
        }
        h.append("<form onsubmit=\"location.href='").append(BrowserLook.searchUrl()).append("'+encodeURIComponent(q.value);return false\">")
                .append("<input id=q placeholder='").append(esc(T.t("Search Google or type a web address"))).append("'><button>")
                .append(esc(T.t("Search"))).append("</button></form>");
        if (Shield.enabled() && BrowserLook.show("stats")) {
            h.append("<div class=stats><div><b>").append(tot).append("</b><span>").append(esc(T.t("Ads & trackers blocked"))).append("</span></div>")
                    .append("<div><b>").append(Math.max(0, tot * 2 / 60)).append(" min</b><span>").append(esc(T.t("Time saved"))).append("</span></div>")
                    .append("<div><b>").append(String.format(java.util.Locale.US, "%.1f MB", tot * 0.05)).append("</b><span>").append(esc(T.t("Data saved")))
                    .append("</span></div></div>");
        }
        String[] colors = {"#ef4444", "#f97316", "#eab308", "#22c55e", "#14b8a6", "#3b82f6", "#8b5cf6", "#ec4899"};
        List<String[]> bm = bookmarkList();
        if (!bm.isEmpty() && BrowserLook.show("shortcuts")) {
            h.append("<h2>").append(esc(T.t("Shortcuts"))).append("</h2><div class=g>");
            int i = 0;
            for (String[] b : bm) {
                if (i >= 12) break;
                String label = b[0] == null ? "" : b[0].trim();
                // Never let a long title stretch the home grid — clamp display name
                if (label.length() > 16) label = label.substring(0, 14).trim() + "…";
                if (label.isEmpty()) label = shortShortcutName("", b[1]);
                String letter = label.isEmpty() ? "?" : label.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
                h.append("<a class=s href='").append(b[1].replace("'", "%27")).append("'><em style='background:").append(colors[i % colors.length])
                        .append("'>").append(esc(letter)).append("</em><small>").append(esc(label)).append("</small></a>");
                i++;
            }
            h.append("</div>");
        }
        List<String[]> rec = Store.getBool("b_private", false) ? new ArrayList<String[]>() : history(6);
        if (!rec.isEmpty() && BrowserLook.show("recent")) {
            h.append("<h2>").append(esc(T.t("Recent"))).append("</h2><div class=r>");
            for (String[] b : rec) {
                h.append("<a href='").append(b[1].replace("'", "%27")).append("'>").append(esc(b[0])).append("<small>")
                        .append(esc(android.net.Uri.parse(b[1]).getHost())).append("</small></a>");
            }
            h.append("</div>");
        }
        h.append("<p>").append(esc(T.t("Videos found on a page appear under the film button. Long-press any link to play it."))).append("</p></div><a class=cz href='https://tamilcastplay.local/appearance'>✎ ").append(esc(T.t("Customize")))
                .append("</a></body></html>");
        web.loadDataWithBaseURL("https://tamilcastplay.local/", h.toString(), "text/html", "utf-8", null);
        hosts.put(web, "");
        bar.setText("");
        updateOmni();
        updateShield();
    }

    private Button small(String label, View.OnClickListener l) {
        Button b = Ui.button(this, label, false);
        b.setOnClickListener(l);
        b.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        b.setMinWidth(Ui.dp(this, 44));
        b.setMinimumWidth(Ui.dp(this, 44));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44));
        lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void showMagnetMenu(final String u) {
        final boolean signedIn = SeedrApi.hasToken();
        new UiDialog(this).setTitle("🧲 " + T.t("Torrent link"))
            .setItems(new String[]{
                "☁  " + T.t("Send to Seedr") + (signedIn ? "  ✓" : ""),
                "▶  " + T.t("Play / open here"),
                "📋  " + T.t("Copy link"),
                "📂  " + T.t("Open Seedr"),
                "🔍  " + T.t("Look inside (files, sizes, fits Seedr?)"),
                "📱→📺  " + T.t("Play on TV — this phone downloads it (pick episodes)"),
                "⭐  " + T.t("Save to Torrent playlist (watch later)"),
                "⬇  " + T.t("Download with ZH Torrent (choose files)")
            }, (d2, w) -> {
                if (w == 7) {
                    TorrentManagerActivity.add(this, u);
                    return;
                }
                if (w == 6) {
                    TorrentPlaylistActivity.save(this, u, web == null ? "" : web.getUrl());
                    return;
                }
                if (w == 0) addToSeedr(u);
                else if (w == 1) { pendingDl = null; offer(u, null); }
                else if (w == 2) copy(u);
                else if (w == 3) SeedrActivity.open(this);
                else {
                    if (w == 5) Store.putBool("tor_phone", true);       // the tick box starts on "this phone downloads"
                    peekTorrent(u);
                }
            }).show();
    }

    /** A .torrent served from an address without ".torrent" in it: the torrent options, or save the file. */
    private void torrentDownloadMenu(final String url, final String ua, final String cd, final String mime) {
        new UiDialog(this).setTitle("🧲 " + T.t("Torrent file"))
                .setItems(new String[]{
                        "🔍  " + T.t("Look inside (files, sizes, fits Seedr?)"),
                        "☁  " + T.t("Send to Seedr"),
                        "▶  " + T.t("Play / open here"),
                        "⬇  " + T.t("Save the .torrent file"),
                        "⭐  " + T.t("Save to Torrent playlist (watch later)"),
                        "⬇  " + T.t("Download with ZH Torrent (choose files)")
                }, (d, w) -> {
                    if (w == 5) {
                        TorrentManagerActivity.add(this, url);
                        return;
                    }
                    if (w == 4) {
                        TorrentPlaylistActivity.save(this, url, web.getUrl());
                        return;
                    }
                    if (w == 0) peekTorrent(url);
                    else if (w == 1) addToSeedr(url);
                    else if (w == 2) { pendingDl = null; offer(url, null); }
                    else BrowserDownloads.start(this, url, ua, cd, mime, web.getUrl());
                }).show();
    }

    /** 🔍 Every file of a magnet / .torrent, its size, and whether it fits the Seedr space. */
    private void peekTorrent(String u) {
        TorrentPeek.show(this, u, new TorrentPeek.Host() {
            @Override
            public void playOnTv(List<String[]> items) {
                String ip = Store.getStr("last_tv", "");
                if (ip.isEmpty()) {
                    UiKit.makeToast(BrowserActivity.this, T.t("Connect to your TV in Remote first"), Toast.LENGTH_LONG).show();
                    return;
                }
                for (int i = 0; i < items.size(); i++)                 // first one now, the rest queued in order
                    sendToTv(ip, items.get(i)[0], items.get(i)[1], i == 0 ? "now" : "queue");
            }

            @Override
            public void playOnTvFromPhone(List<String[]> items) {
                PhoneTorrent.cast(BrowserActivity.this, Store.getStr("last_tv", ""), items);
            }

            @Override
            public void playHere(String uri, String title) {
                List<Store.Item> one = new ArrayList<>();
                one.add(new Store.Item(title, uri, ""));
                Remote.play(BrowserActivity.this, one, 0);
            }

            @Override
            public void search(String q) {
                newTab(BrowserPrefs.searchUrl(q));
            }

            @Override
            public void addToSeedr(String link) {
                BrowserActivity.this.addToSeedr(link);
            }

            @Override
            public boolean hasTv() {
                return !tv && !Store.getStr("last_tv", "").isEmpty();
            }
        });
    }

    /** ☁ Add a magnet / .torrent link to Seedr (a .torrent becomes its magnet link). */
    private void addToSeedr(final String u) {
        if (!SeedrApi.hasToken()) {                 // sign in once in the Seedr screen; the link is added right after
            SeedrActivity.open(this, u);
            return;
        }
        UiKit.makeToast(this, "☁ " + T.t("Sending to Seedr…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            boolean ok = false, website = false;
            try {
                SeedrApi.AddResult res = SeedrApi.addMagnet(u);
                ok = res.ok;
                website = res.website;
                msg = res.msg;
            } catch (Exception e) {
                msg = e.getMessage();
            }
            final boolean fOk = ok, fWebsite = website;
            final String fMsg = msg;
            main.post(() -> {
                if (fOk) {
                    UiKit.makeToast(this, fMsg, Toast.LENGTH_LONG).show();
                    return;
                }
                if (fWebsite) {          // Seedr's app API no longer adds: do it on seedr.cc
                    sendToSeedr(u);
                    return;
                }
                new UiDialog(this).setTitle("☁ Seedr").setMessage(fMsg)
                        .setPositiveButton(T.t("Open Seedr"), (x, y) -> SeedrActivity.open(this))
                        .setNeutralButton(T.t("Add on seedr.cc"), (x, y) -> sendToSeedr(u))
                        .setNegativeButton(T.t("Close"), null).show();
            });
        }).start();
    }

    private String pendingSeedrMagnet;

    /** Open seedr.cc in an existing tab (reuse it if already open), paste the magnet, and submit. */
    private void sendToSeedr(final String magnet) {
        final String seedrUrl = "https://www.seedr.cc/files";
        // look for an existing Seedr tab to reuse
        for (WebView tab : tabs) {
            String u = tab.getUrl();
            if (u != null && u.contains("seedr.cc")) {
                // switch to that tab and inject the magnet into the Add Torrent box
                switchTo(tab);
                copy(magnet);
                injectMagnetToSeedr(magnet);
                UiKit.makeToast(this, "☁ " + T.t("Adding on seedr.cc…"), Toast.LENGTH_SHORT).show();
                return;
            }
        }
        // no Seedr tab: open one and inject after it loads
        newTab(seedrUrl);
        pendingSeedrMagnet = magnet;
        copy(magnet);
        UiKit.makeToast(this, "☁ " + T.t("Adding on seedr.cc…"), Toast.LENGTH_SHORT).show();
    }

    /**
     * seedr.cc add script: fills the site's "Paste link URL Here" box and presses its add control
     * (falls back to Enter / form submit / nearby buttons), while watching the site's own network
     * calls to confirm it really sent its add request (POST …/task) and what seedr.cc answered.
     * Result in window.__zhR = {state: working|sent|nothing|noinput, input, tries[], task{url,status,resp}}.
     * Source + tests: tested against mock pages (icon +, Enter-only, form-only, no reaction, signed out).
     */
    private static final String SEEDR_ADD_JS =
            "(function (m) { var R = window.__zhR = { state: 'working', input: '', tries: [], task: null, page: location.hr"
            + "ef }; function fdStr(f) { var a = []; try { f.forEach(function (v, k) { a.push(k + '=' + String(v).slice(0, 80"
            + ")); }); } catch (e) {} return a.join('&'); } function bodyStr(b) { if (b == null) return ''; if (typeof b === "
            + "'string') return b.slice(0, 300); if (typeof FormData !== 'undefined' && b instanceof FormData) return fdStr(b"
            + ").slice(0, 300); if (typeof URLSearchParams !== 'undefined' && b instanceof URLSearchParams) return b.toString"
            + "().slice(0, 300); return '[' + typeof b + ']'; } var WATCH = /\\/task|torrent|magnet/i; if (!window.__zhHooked)"
            + " { window.__zhHooked = 1; var oOpen = XMLHttpRequest.prototype.open, oSend = XMLHttpRequest.prototype.send; XM"
            + "LHttpRequest.prototype.open = function (meth, url) { this.__zu = String(url); this.__zm = meth; return oOpen.a"
            + "pply(this, arguments); }; XMLHttpRequest.prototype.send = function (b) { var x = this; if (WATCH.test(x.__zu |"
            + "| '') && x.__zm && String(x.__zm).toUpperCase() !== 'GET') { var rec = { url: x.__zu, method: x.__zm, body: bo"
            + "dyStr(b) }; window.__zhR.task = rec; window.__zhR.state = 'sent'; x.addEventListener('loadend', function () { "
            + "rec.status = x.status; rec.resp = String(x.responseText || '').slice(0, 300); }); } return oSend.apply(this, a"
            + "rguments); }; if (window.fetch) { var oFetch = window.fetch; window.fetch = function (u, o) { var url = typeof"
            + " u === 'string' ? u : (u && u.url) || ''; var meth = (o && o.method) || (u && u.method) || 'GET'; var p = oFet"
            + "ch.apply(this, arguments); if (WATCH.test(url) && String(meth).toUpperCase() !== 'GET') { var rec = { url: url"
            + ", method: meth, body: bodyStr(o && o.body) }; window.__zhR.task = rec; window.__zhR.state = 'sent'; p.then(fun"
            + "ction (r) { rec.status = r.status; return r.clone().text().then(function (t) { rec.resp = t.slice(0, 300); });"
            + " }) .catch(function (e) { rec.status = 'ERR ' + e; }); } return p; }; } } function setVal(i, v) { var d = Obje"
            + "ct.getOwnPropertyDescriptor(Object.getPrototypeOf(i), 'value'); if (d && d.set) d.set.call(i, v); else i.value"
            + " = v; i.dispatchEvent(new Event('input', { bubbles: true })); i.dispatchEvent(new Event('change', { bubbles: t"
            + "rue })); i.dispatchEvent(new KeyboardEvent('keyup', { key: 'v', bubbles: true })); } function visible(e) { ret"
            + "urn e.offsetParent !== null || e.getClientRects().length > 0; } function find() { var c = document.querySelect"
            + "orAll('input,textarea'); for (var k = 0; k < c.length; k++) { var e = c[k]; if (e.type === 'hidden' || e.type "
            + "=== 'checkbox' || e.type === 'radio' || !visible(e)) continue; var h = ((e.placeholder || '') + ' ' + (e.name "
            + "|| '') + ' ' + (e.id || '') + ' ' + (e.getAttribute('aria-label') || '')).toLowerCase(); if (/search|mail|pass"
            + "|user|name/.test(h) && !/link|url|magnet|torrent/.test(h)) continue; if (/magnet|torrent|paste|link|url/.test("
            + "h)) return e; } return null; } function label(b) { var cn = b.className; cn = (cn && cn.baseVal !== undefined)"
            + " ? cn.baseVal : (cn || ''); return ((b.textContent || '').trim() + ' ' + (b.getAttribute('title') || '') + ' '"
            + " + (b.getAttribute('aria-label') || '') + ' ' + cn).toLowerCase().trim(); } function describe(e) { if (!e) ret"
            + "urn 'none'; var cn = e.className; cn = (cn && cn.baseVal !== undefined) ? cn.baseVal : (cn || ''); return '<' "
            + "+ e.tagName.toLowerCase() + (e.id ? '#' + e.id : '') + (cn ? '.' + String(cn).trim().split(/\\s+/).join('.') : "
            + "'') + '> \"' + (e.textContent || e.placeholder || '').trim().slice(0, 20) + '\"'; } function candidates(i) { var"
            + " plus = [], other = [], seen = []; var p = i.parentElement; for (var lv = 0; lv < 4 && p; lv++, p = p.parentEl"
            + "ement) { var bs = p.querySelectorAll('button,a,[role=button],i,span,svg,div,label,input[type=submit],input[typ"
            + "e=button]'); for (var j = 0; j < bs.length; j++) { var b = bs[j]; if (b === i || b.contains(i)) continue; var "
            + "t = label(b); if (t.length > 40 || /folder|clear|close|search|upload|delete|remove|logout|menu/.test(t)) conti"
            + "nue; var target = (b.closest && b.closest('button,a,[role=button]')) || b; if (seen.indexOf(target) >= 0) cont"
            + "inue; seen.push(target); if (/^\\+$|\\badd\\b|plus|submit|\\u271a|\\u2795/.test(t)) plus.push(target); else if (/^("
            + "button|a)$/i.test(target.tagName) || target.getAttribute('role') === 'button') other.push(target); } } return "
            + "plus.concat(other.slice(0, 3)); } function press(el) { ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].fo"
            + "rEach(function (t) { try { el.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true, view: window "
            + "})); } catch (e) {} }); el.click(); } function enter(i) { ['keydown', 'keypress', 'keyup'].forEach(function (t"
            + ") { i.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true,"
            + " cancelable: true })); }); } var tries = 0; function go() { var i = find(); if (!i) { if (++tries < 40) return"
            + " setTimeout(go, 500); R.state = 'noinput'; return; } R.input = describe(i); i.focus(); setVal(i, m); var steps"
            + " = []; candidates(i).forEach(function (b) { steps.push({ name: 'click ' + describe(b), run: function () { pres"
            + "s(b); } }); }); steps.splice(Math.min(1, steps.length), 0, { name: 'Enter key', run: function () { enter(i); }"
            + " }); if (i.form) steps.push({ name: 'form submit', run: function () { i.form.requestSubmit ? i.form.requestSub"
            + "mit() : i.form.submit(); } }); var k = 0; function next() { if (R.task) { R.state = 'sent'; return; } if (k >="
            + " steps.length) { R.state = 'nothing'; return; } if (i.value !== m) setVal(i, m); R.tries.push(steps[k].name); "
            + "try { steps[k].run(); } catch (e) { R.tries.push('error: ' + e); } k++; setTimeout(next, 2500); } setTimeout(n"
            + "ext, 400); } go(); })";

    private void injectMagnetToSeedr(final String magnet) {
        final WebView w = web;
        if (w == null) return;
        w.evaluateJavascript(SEEDR_ADD_JS + "(" + org.json.JSONObject.quote(magnet) + ");", null);
        final long start = System.currentTimeMillis();
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                w.evaluateJavascript("JSON.stringify(window.__zhR||{})", v -> {
                    org.json.JSONObject r;
                    try {
                        Object o = new org.json.JSONTokener(v == null ? "\"{}\"" : v).nextValue();
                        r = new org.json.JSONObject(o instanceof String ? (String) o : "{}");
                    } catch (Exception e) {
                        r = new org.json.JSONObject();
                    }
                    String state = r.optString("state", "");
                    org.json.JSONObject task = r.optJSONObject("task");
                    boolean timeUp = System.currentTimeMillis() - start > 45_000;
                    if (task != null && task.has("status")) {
                        seedrReport(r, task);
                    } else if (("working".equals(state) || "sent".equals(state) || state.isEmpty()) && !timeUp) {
                        main.postDelayed(this, 2000);           // still trying, or waiting for seedr.cc's answer
                    } else {
                        seedrReport(r, task);
                    }
                });
            }
        }, 2000);
    }

    /** Tell the user what seedr.cc really did with the link. */
    private void seedrReport(org.json.JSONObject r, org.json.JSONObject task) {
        String state = r.optString("state", "");
        if (task != null && task.has("status")) {
            int code = task.optInt("status", 0);
            String resp = task.optString("resp", "");
            boolean refused = resp.contains("\"result\":false") || resp.contains("\"error\"");
            if (code >= 200 && code < 300 && !refused) {
                UiKit.makeToast(this, "☁ " + T.t("Added to Seedr ✓ — it appears in Seedr → Transfers"), Toast.LENGTH_LONG).show();
                return;
            }
            new UiDialog(this).setTitle("☁ seedr.cc")
                    .setMessage(T.t("seedr.cc answered:") + " HTTP " + code + "\n\n" + resp
                            + "\n\n" + T.t("(Free plan: one download at a time, and limited space.)"))
                    .setPositiveButton(T.t("OK"), null).show();
            return;
        }
        if ("noinput".equals(state)) {
            new UiDialog(this).setTitle("☁ seedr.cc")
                    .setMessage(T.t("Sign in to seedr.cc in this tab once (ZH Browser keeps you signed in), then send the link again. The link is copied — you can also paste it in “Paste link URL Here”."))
                    .setPositiveButton(T.t("OK"), null).show();
            return;
        }
        // the box was filled but seedr.cc never sent its add request: show exactly what was tried
        org.json.JSONArray tries = r.optJSONArray("tries");
        StringBuilder sb = new StringBuilder();
        sb.append(T.t("seedr.cc did not react. The link is copied — tap + next to “Paste link URL Here” yourself.")).append("\n\n");
        sb.append(T.t("Report (send a screenshot of this to fix it):")).append("\n");
        sb.append("page: ").append(r.optString("page")).append("\n");
        sb.append("box: ").append(r.optString("input", "?")).append("\n");
        if (tries != null) for (int i = 0; i < tries.length(); i++) sb.append("• ").append(tries.optString(i)).append("\n");
        new UiDialog(this).setTitle("☁ seedr.cc").setMessage(sb.toString())
                .setPositiveButton(T.t("OK"), null).show();
    }

    private void go(String text) {
        text = text.trim();
        if (text.isEmpty()) return;
        if (text.startsWith("magnet:") || Formats.isTorrent(text)) {
            offer(text, null);
            return;
        }
        String url;
        if (text.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) url = text;
        else if (!text.contains(" ") && text.contains(".")) url = "https://" + text;
        else url = BrowserPrefs.searchUrl(text);                   // Browser settings → Search engine
        if (BrowserPrefs.dnt()) web.loadUrl(url, BrowserPrefs.headers());
        else web.loadUrl(url);
        web.requestFocus();
    }

    private boolean handleNav(String u) {
        if (u.startsWith("https://tamilcastplay.local/appearance")) {
            main.post(this::appearance);
            return true;
        }
        String l = u.toLowerCase(Locale.US);
        if (BrowserScripts.isUserScript(u)) {                          // a .user.js link: offer to install it
            BrowserScripts.install(this, u, hosts.get(web), null);
            return true;
        }
        if (l.startsWith("magnet:") || Formats.isTorrent(u)) {
            // tap on magnet/torrent → show the full menu including Seedr
            showMagnetMenu(u);
            return true;
        }
        if (isPlayable(u, null)) {
            offer(u, null);
            return true;
        }
        if (l.startsWith("http") && BrowserExtras.appsMode() == BrowserExtras.APPS_ALWAYS && !privTabs.contains(web)) {
            String[] app = BrowserExtras.appFor(this, u);              // Browser settings → Open links in apps: Always
            if (app != null && BrowserExtras.openInApp(this, u, app[0])) return true;
        }
        if (l.startsWith("http") || l.startsWith("data:") || l.startsWith("about:")) return false;
        try {
            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u)));
        } catch (Exception ignored) {
        }
        return true;
    }

    private static boolean isPlayable(String url, String mime) {
        if (mime != null && (mime.startsWith("video/") || mime.startsWith("audio/") || mime.contains("bittorrent")
                || mime.contains("mpegurl") || mime.contains("dash+xml"))) return true;
        String e = Formats.ext(url);
        if (e.equals("ts") || e.equals("m4s") || e.equals("aac") && url.contains("seg")) return false;
        return Formats.isVideo(url) || Formats.isAudio(url) || e.equals("m3u8") || e.equals("mpd") || e.equals("torrent");
    }

    private void rememberHeaders(String u, WebResourceRequest r) {
        try {
            if (!u.startsWith("http")) return;
            String l = u.toLowerCase(Locale.US);
            if (!(isPlayable(u, null) || l.contains(".m3u8") || l.contains(".mpd") || l.contains("mime=video"))) return;
            Map<String, String> h = r.getRequestHeaders();
            if (h == null) return;
            String ref = null, org = null;
            for (Map.Entry<String, String> e : h.entrySet()) {
                if ("referer".equalsIgnoreCase(e.getKey())) ref = e.getValue();
                else if ("origin".equalsIgnoreCase(e.getKey())) org = e.getValue();
            }
            if (ref == null && org == null) return;
            if (foundHdr.size() > 200) foundHdr.clear();
            foundHdr.put(u, new String[]{ref, org});
        } catch (Exception ignored) {
        }
    }

    /**
     * The link the TV should open. Through this phone (BrowserRelay) when that's on: the site gets
     * the browser's own Referer, Origin and cookies, which many streaming sites insist on.
     */
    private String tvLink(String url, String referer) {
        if (url == null || !url.startsWith("http") || Formats.isTorrent(url)) return url;
        String[] h = foundHdr.get(url);
        String ref = h != null && h[0] != null ? h[0] : referer != null && referer.startsWith("http") ? referer : (web == null ? null : web.getUrl());
        if (!BrowserRelay.enabled()) return withHeaders(url, ref);
        RemoteService.start(this);                                   // the phone's server the TV reads from
        String ua = web == null ? Net.UA : web.getSettings().getUserAgentString();
        return BrowserRelay.wrap(url, ref, h != null ? h[1] : null, ua);
    }

    /**
     * Playing a site's HLS stream on this device: through this device's own relay (127.0.0.1), so the
     * video engine gets the browser's Referer / Origin / cookies and clean pieces (some sites hide them
     * behind fake picture headers, which the engine can choke on).
     */
    private String localPlayLink(String url) {
        if (url == null || !url.startsWith("http") || !BrowserRelay.enabled() || !url.toLowerCase(Locale.US).contains(".m3u8"))
            return withHeaders(url);
        try {
            RemoteService.start(this);
            String[] h = foundHdr.get(url);
            String ref = h != null && h[0] != null ? h[0] : (web == null ? null : web.getUrl());
            String ua = web == null ? Net.UA : web.getSettings().getUserAgentString();
            return BrowserRelay.wrap("127.0.0.1", url, ref, h != null ? h[1] : null, ua);
        } catch (Exception e) {
            return withHeaders(url);
        }
    }

    private void sniff(String url, String mime) {
        if (!url.startsWith("http")) return;
        String l = url.toLowerCase(Locale.US);
        boolean hit = isPlayable(url, mime) || l.contains(".m3u8") || l.contains(".mpd") || l.contains("mime=video");
        if (!hit) return;
        final String clean = url;
        main.post(() -> {
            if (found.containsKey(clean) || found.size() > 60) return;
            String name = Formats.titleFromUrl(clean);
            if (clean.toLowerCase(Locale.US).contains(".m3u8")) name = "📡 " + T.t("Stream") + " · " + name;
            found.put(clean, name);
            updateVideos();
        });
    }

    private void updateVideos() {
        if (videosBadge == null) return;
        int count = found.size();
        String pu = web == null ? null : web.getUrl();
        if (pu != null && MusicLinks.isYouTube(pu)) {             // a YouTube video page: the video itself is offered
            videosBadge.setText("YT");
            videosBadge.setVisibility(View.VISIBLE);
            return;
        }
        if (count > 0) {
            videosBadge.setText(count > 99 ? "99+" : String.valueOf(count));
            videosBadge.setVisibility(View.VISIBLE);
        } else {
            videosBadge.setVisibility(View.GONE);
        }
    }

    private void showVideos() {
        String pageUrl = web == null ? null : web.getUrl();
        if (pageUrl != null && MusicLinks.isYouTube(pageUrl)) {
            youtubeActions(pageUrl);                  // YouTube streams through hidden blob: links — offer the video itself
            return;
        }
        if (found.isEmpty()) {
            UiKit.makeToast(this, T.t("No videos found on this page yet. Start the video on the page first."), Toast.LENGTH_LONG).show();
            return;
        }
        final List<String> us = new ArrayList<>(found.keySet());
        String[] names = new String[us.size()];
        for (int i = 0; i < names.length; i++) names[i] = found.get(us.get(i));
        new UiDialog(this).setTitle(T.t("Videos on this page"))
                .setItems(names, (d, w) -> {
                    if (w < 0 || w >= us.size()) return;
                    String n = names[w];
                    if (n != null && n.startsWith("📡 ")) n = n.substring(n.indexOf("·") + 1).trim();   // "📡 Stream · master.m3u8" → page title is nicer
                    if (n != null && (n.isEmpty() || n.toLowerCase(Locale.US).matches("(master|index|playlist|video|stream)\\.(m3u8|mpd)"))) n = null;
                    try {
                        offer(us.get(w), n);
                    } catch (Exception e) {
                        CrashLog.record("Browser video list", String.valueOf(e));
                        UiKit.makeToast(this, T.t("Could not open this video"), Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    /** A YouTube video: listen, add to Music, play on the TV, picture-in-picture. */
    private void youtubeActions(final String url) {
        final String title = pageSong.isEmpty() ? (web.getTitle() == null ? "YouTube" : web.getTitle().replaceAll("\\s*-\\s*YouTube$", "")) : pageSong;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        labels.add("🎵  " + T.t("Listen (audio only, in the background)"));
        acts.add(() -> {
            if (!audioMode()) setAudioMode(true);
            UiKit.makeToast(this, "🎧 " + T.t("Audio only — press Home: it keeps playing, pause from the notification"), Toast.LENGTH_LONG).show();
        });
        labels.add("＋  " + T.t("Add to Music (Links)"));
        acts.add(() -> UiKit.makeToast(this, MusicLinks.add(title, url, "") ? "✓ " + T.t("Added to Music → Links") : T.t("Already in Links"),
                Toast.LENGTH_SHORT).show());
        final String tvIp = Store.getStr("last_tv", "");
        if (!tv && !tvIp.isEmpty()) {
            labels.add("📺  " + T.t("Play on TV (YouTube app)"));
            acts.add(() -> new Thread(() -> {
                String m;
                try {
                    HashMap<String, String> p = new HashMap<>();
                    p.put("q", url);
                    p.put("where", "ytplay");
                    m = TvClient.post(tvIp, "/search", p).optString("msg", T.t("Sent"));
                } catch (Exception e) {
                    m = T.t("Cannot reach the TV");
                }
                final String m2 = m;
                main.post(() -> UiKit.makeToast(this, m2, Toast.LENGTH_LONG).show());
            }).start());
        }
        labels.add("⧉  " + T.t("Picture in Picture"));
        acts.add(() -> {
            if (!enterPipMode()) UiKit.makeToast(this, T.t("Start the video first"), Toast.LENGTH_SHORT).show();
        });
        // YTDLnis (external app) — same engine as a full yt-dlp client
        labels.add("⬇  " + T.t("Download video (YTDLnis)"));
        acts.add(() -> sendToYtdlnis(url, "video", false));
        labels.add("🎵  " + T.t("Download audio (YTDLnis)"));
        acts.add(() -> sendToYtdlnis(url, "audio", false));
        labels.add("ℹ  " + T.t("Why no built-in download?"));
        acts.add(() -> new UiDialog(this).setTitle(T.t("Why no built-in download?"))
                .setMessage(T.t("YouTube stream addresses change often. ZH Play can play and listen in-app. "
                        + "For saving files, install free YTDLnis (yt-dlp) — use the Download options above. "
                        + "It supports 1000+ sites, not only YouTube."))
                .setPositiveButton(T.t("OK"), null)
                .setNeutralButton(T.t("Get YTDLnis"), (d, w) -> openYtdlnisInstall()).show());
        new UiDialog(this).setTitle(title).setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
    }

    private BrowserCast cast;

    /** Calls / other apps' sound: pause every playing video / song in every tab and frame, continue them after. */
    private final ZhAudioFocus.Player browserFocus = new ZhAudioFocus.Player() {
        @Override
        public void pause() {
            mediaCmd("fpause");
        }

        @Override
        public void resume() {
            mediaCmd("fresume");
        }

        @Override
        public void duck(boolean on) {
            mediaCmd(on ? "duck" : "unduck");
        }
    };

    private void mediaCmd(String c) {
        BrowserCast.sendMediaCmd(c);                                       // frames (embedded players)
        for (WebView t : tabs) {
            try {
                t.evaluateJavascript("window.__zhCmd&&window.__zhCmd('" + c + "')", null);
            } catch (Throwable ignored) {
            }
        }
    }

    private BrowserCast castBridge() {
        if (cast == null) cast = new BrowserCast(this, new BrowserCast.Host() {
            @Override
            public String bestStream() {
                return bestFoundStream();
            }

            @Override
            public String withHeaders(String url, String referer) {
                return tvLink(url, referer);                         // through this phone when that's on
            }

            @Override
            public boolean isTv() {
                return tv;
            }

            @Override
            public String pageTitle() {
                return web == null || web.getTitle() == null ? "" : web.getTitle();
            }

            @Override
            public void framePlaying(boolean playing) {                 // embedded players (iframes) too
                main.post(() -> {
                    framesPlaying = playing;
                    if (playing && web != null) {                    // an embedded player in the tab you see
                        tabPlaying.put(web, true);
                        stopOtherTabs(web);
                    } else if (!playing && web != null && !pagePlaying) tabPlaying.put(web, false);
                    if (playing) ZhAudioFocus.playing(BrowserActivity.this, "browser-frames", browserFocus, true);   // WebView holds focus itself
                    else ZhAudioFocus.paused("browser-frames");
                });
            }
        });
        return cast;
    }

    /** The stream a site's own player is playing (for Cast from hls.js players with blob: addresses). */
    private String bestFoundStream() {
        String best = null, video = null;
        for (String u : found.keySet()) {
            String l = u.toLowerCase(Locale.US);
            if (Formats.isTorrent(u) || u.startsWith("magnet:")) continue;
            if (l.contains(".m3u8") || l.contains(".mpd")) {
                if (best == null || l.contains("master") || l.contains("playlist")) best = u;   // a master playlist has every quality
            } else if (video == null || !l.contains(".ts")) video = u;
        }
        return best != null ? best : video;
    }

    private String withHeaders(String u, String referer) {
        if (u == null || !u.startsWith("http")) return u;
        String[] fh = foundHdr.get(u);
        if (fh != null && fh[0] != null) referer = fh[0];
        if (referer == null || !referer.startsWith("http")) return withHeaders(u);
        String ua = web.getSettings().getUserAgentString();
        return u + "|Referer=" + Uri.encode(referer) + "&User-Agent=" + Uri.encode(ua);
    }

    private String withHeaders(String u) {
        if (!u.startsWith("http")) return u;
        String page = web.getUrl();
        String ua = web.getSettings().getUserAgentString();
        return u + "|Referer=" + Uri.encode(page == null ? "" : page) + "&User-Agent=" + Uri.encode(ua);
    }

    private void offer(final String rawUrl, String title) {
        // boost magnet: add top public trackers so the engine finds peers faster
        final String url = rawUrl.startsWith("magnet:") ? TorrentEngine.boostMagnet(this, rawUrl) : rawUrl;
        final String t = title != null ? title : (web.getTitle() != null && !Formats.isTorrent(url) ? web.getTitle() : Formats.titleFromUrl(url));
        final List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (Formats.isTorrent(url)) {
            labels.add("⬇ " + T.t("Download with ZH Torrent (choose files)"));
            acts.add(() -> TorrentManagerActivity.add(this, rawUrl));
            labels.add("⬇ " + T.t("Download for later") + (tv ? "" : " (" + T.t("on the TV") + ")"));
            acts.add(() -> {
                if (tv) UiKit.makeToast(this, TorrentDownloads.add(this, url), Toast.LENGTH_LONG).show();
                else {
                    final String tvIp = Store.getStr("last_tv", "");
                    if (tvIp.isEmpty()) {
                        UiKit.makeToast(this, TorrentDownloads.add(this, url), Toast.LENGTH_LONG).show();
                        return;
                    }
                    new Thread(() -> {
                        String m;
                        try {
                            HashMap<String, String> p = new HashMap<>();
                            p.put("url", url);
                            m = TvClient.post(tvIp, "/dl", p).optString("msg", "Sent");
                        } catch (Exception e) {
                            m = T.t("Cannot reach the TV");
                        }
                        final String m2 = m;
                        main.post(() -> UiKit.makeToast(this, m2, Toast.LENGTH_LONG).show());
                    }).start();
                }
            });
        }
        labels.add(T.t(tv ? "▶ Play on this TV" : "▶ Play on this phone"));
        acts.add(() -> {
            List<Store.Item> one = new ArrayList<>();
            one.add(new Store.Item(t, localPlayLink(url), ""));
            Store.addRecent(new Store.Item(t, withHeaders(url), ""));   // Recent keeps the lasting link
            Remote.play(this, one, 0);
        });
        final String tvIp = Store.getStr("last_tv", "");
        if (!tv && !tvIp.isEmpty()) {
            labels.add(T.t("📺 Send to TV"));
            acts.add(() -> sendToTv(tvIp, tvLink(url, null), t, "now"));
            labels.add(T.t("+ Add to TV queue"));
            acts.add(() -> sendToTv(tvIp, tvLink(url, null), t, "queue"));
            if (BrowserRelay.enabled() && url.startsWith("http") && !Formats.isTorrent(url)) {
                labels.add("📺 " + T.t("Send to TV — direct (the phone can sleep)"));
                acts.add(() -> sendToTv(tvIp, withHeaders(url, null), t, "now"));
            }
        }
        if (Remote.player != null) {
            labels.add(T.t("+ Add to queue"));
            acts.add(() -> {
                Remote.player.enqueue(new Store.Item(t, withHeaders(url), ""));
            });
        }
        if (Formats.isTorrent(url)) {
            labels.add("📂 " + T.t("Choose files (torrents with several videos)"));
            acts.add(() -> torrentFiles(url, t));
        }
        if (!tv && !tvIp.isEmpty()) {
            labels.add("💾 " + T.t("Add to TV playlist “From browser”"));
            acts.add(() -> addToTvPlaylist(tvIp, java.util.Collections.singletonList(new Store.Item(t, Formats.isTorrent(url) ? url : withHeaders(url), ""))));
        }
        labels.add("💾 " + T.t(tv ? "Save to playlist “From browser”" : "Save to this phone's playlist “From browser”"));
        acts.add(() -> {
            Store.add(T.t("From browser"), new Store.Item(t, Formats.isTorrent(url) ? url : withHeaders(url), ""));
            UiKit.makeToast(this, T.t("Saved"), Toast.LENGTH_SHORT).show();
        });
        if (url.startsWith("http")) {
            final String[] dl = pendingDl;
            labels.add("⬇ " + T.t(tv ? "Download to this TV" : "Download to this phone"));
            acts.add(() -> BrowserDownloads.start(this, url, dl != null ? dl[0] : web.getSettings().getUserAgentString(),
                    dl != null ? dl[1] : null, dl != null ? dl[2] : null, web.getUrl()));
            // External YTDLnis (yt-dlp) — works for YouTube and 1000+ sites when installed
            labels.add("⬇ " + T.t("Download video (YTDLnis)"));
            acts.add(() -> sendToYtdlnis(url, "video", false));
            labels.add("🎵 " + T.t("Download audio (YTDLnis)"));
            acts.add(() -> sendToYtdlnis(url, "audio", false));
        }
        if (!Formats.isTorrent(url) && url.startsWith("http")) {
            labels.add("🎵 " + T.t("Add to Music (Links)"));
            acts.add(() -> UiKit.makeToast(this, MusicLinks.add(t, url, "") ? "✓ " + T.t("Added to Music → Links") : T.t("Already in Links"),
                    Toast.LENGTH_SHORT).show());
        }
        labels.add(T.t("Open link here"));
        acts.add(() -> web.loadUrl(url));
        labels.add(T.t("Open in a new tab"));
        acts.add(() -> newTab(url));
        labels.add(T.t("Copy link"));
        acts.add(() -> copy(url));
        new UiDialog(this).setTitle((Formats.isTorrent(url) ? "🧲 " + T.t("Torrent found — play or download?") + "\n" : "") + t)
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
    }

    private static final String YTDLNIS_PKG = "com.deniscerri.ytdl";

    private boolean isYtdlnisInstalled() {
        try {
            getPackageManager().getPackageInfo(YTDLNIS_PKG, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Hand off a URL to YTDLnis (official intent API).
     * type: "video" | "audio" | "command"
     * background: true = no download card, runs in YTDLnis queue
     */
    private void sendToYtdlnis(String url, String type, boolean background) {
        if (url == null || url.isEmpty()) return;
        if (!isYtdlnisInstalled()) {
            new UiDialog(this).setTitle("YTDLnis")
                    .setMessage(T.t("YTDLnis is not installed. It is a free yt-dlp downloader for 1000+ sites. Install it, then try again."))
                    .setPositiveButton(T.t("Get YTDLnis"), (d, w) -> openYtdlnisInstall())
                    .setNegativeButton(T.t("Cancel"), null).show();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/*");
            i.setPackage(YTDLNIS_PKG);
            i.putExtra(Intent.EXTRA_TEXT, url);
            i.putExtra("TYPE", type == null ? "video" : type);
            i.putExtra("BACKGROUND", background ? "true" : "false");
            startActivity(i);
            UiKit.makeToast(this, "⬇ YTDLnis: " + type, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            // fallback: generic share so user can still pick YTDLnis from the sheet
            try {
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("text/plain");
                share.putExtra(Intent.EXTRA_TEXT, url);
                startActivity(Intent.createChooser(share, T.t("Download with…")));
            } catch (Exception e2) {
                UiKit.makeToast(this, T.t("Could not open YTDLnis"), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void openYtdlnisInstall() {
        // Prefer F-Droid / GitHub release page; Play may not list it
        String[] urls = {
                "https://f-droid.org/packages/com.deniscerri.ytdl/",
                "https://github.com/deniscerri/ytdlnis/releases",
                "https://ytdlnis.org/"
        };
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(urls[0])));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(urls[1])));
            } catch (Exception e2) {
                copy(urls[1]);
                UiKit.makeToast(this, T.t("Link copied") + ": github.com/deniscerri/ytdlnis", Toast.LENGTH_LONG).show();
            }
        }
    }

    private android.webkit.ValueCallback<Uri[]> fileCb;
    private String[] pendingDl;

    private void copy(String text) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link", text));
        UiKit.makeToast(this, T.t("Copied"), Toast.LENGTH_SHORT).show();
    }

    private void addToTvPlaylist(final String ip, final List<Store.Item> items) {
        new Thread(() -> {
            String msg;
            try {
                int n = 0;
                for (Store.Item it : items) {
                    HashMap<String, String> p = new HashMap<>();
                    p.put("url", it.u);
                    p.put("title", it.t);
                    p.put("playlist", T.t("From browser"));
                    if (TvClient.post(ip, "/add", p).optBoolean("ok", true)) n++;
                }
                msg = n + " " + T.t("added to the TV playlist “From browser”");
            } catch (TvClient.AuthNeeded e) {
                msg = T.t("Open the remote and enter the TV PIN first");
            } catch (Exception e) {
                msg = T.t("Cannot reach the TV");
            }
            final String m = msg;
            main.post(() -> UiKit.makeToast(this, m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void torrentFiles(final String url, final String title) {
        final AlertDialog wait = new UiDialog(this).setTitle(T.t("Getting the file list…"))
                .setMessage(T.t("This can take up to a minute (the torrent's info comes from other people).")).setNegativeButton(T.t("Cancel"), null).show();
        new Thread(() -> {
            try {
                final List<Object[]> files = TorrentEngine.get(this).listFiles(url);
                main.post(() -> {
                    if (!wait.isShowing()) return;
                    wait.dismiss();
                    pickTorrentFiles(url, title, files);
                });
            } catch (final Exception e) {
                main.post(() -> {
                    wait.dismiss();
                    UiKit.makeToast(this, e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private void pickTorrentFiles(final String url, final String title, List<Object[]> files) {
        final List<Object[]> media = new ArrayList<>();
        for (Object[] f : files) if ((Boolean) f[3]) media.add(f);
        if (media.isEmpty()) {
            UiKit.makeToast(this, T.t("This torrent has no videos or songs"), Toast.LENGTH_LONG).show();
            return;
        }
        final String[] names = new String[media.size()];
        final boolean[] on = new boolean[media.size()];
        for (int i = 0; i < names.length; i++) {
            String path = (String) media.get(i)[1];
            names[i] = path.substring(path.lastIndexOf('/') + 1) + "  ·  " + TvInfo.gb((Long) media.get(i)[2]);
            on[i] = true;
        }
        new UiDialog(this).setTitle(media.size() + " " + T.t("files in this torrent"))
                .setMultiChoiceItems(names, on, (d, w, c) -> on[w] = c)
                .setPositiveButton(T.t("Next"), (d, w) -> {
                    final List<Store.Item> chosen = new ArrayList<>();
                    for (int i = 0; i < on.length; i++) {
                        if (!on[i]) continue;
                        String path = (String) media.get(i)[1];
                        String nm = path.substring(path.lastIndexOf('/') + 1).replaceAll("\\.[A-Za-z0-9]{2,4}$", "");
                        chosen.add(new Store.Item(nm, TorrentEngine.withFile(url, (Integer) media.get(i)[0]), ""));
                    }
                    if (chosen.isEmpty()) return;
                    torrentActions(chosen);
                })
                .setNegativeButton(T.t("Cancel"), null).show();
    }

    private void torrentActions(final List<Store.Item> chosen) {
        final String tvIp = Store.getStr("last_tv", "");
        final List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        labels.add("▶ " + T.t(tv ? "Play on this TV" : "Play on this phone") + " (" + chosen.size() + ")");
        acts.add(() -> Remote.play(this, chosen, 0));
        if (!tv && !tvIp.isEmpty()) {
            labels.add("📺 " + T.t("Send to TV") + " (" + chosen.size() + ")");
            acts.add(() -> sendManyToTv(tvIp, chosen, "now"));
            labels.add("+ " + T.t("Add to TV queue"));
            acts.add(() -> sendManyToTv(tvIp, chosen, "queue"));
            labels.add("💾 " + T.t("Add to TV playlist “From browser”"));
            acts.add(() -> addToTvPlaylist(tvIp, chosen));
        }
        labels.add("💾 " + T.t(tv ? "Save to playlist “From browser”" : "Save to this phone's playlist “From browser”"));
        acts.add(() -> {
            for (Store.Item it : chosen) Store.add(T.t("From browser"), it);
            UiKit.makeToast(this, chosen.size() + " " + T.t("saved"), Toast.LENGTH_SHORT).show();
        });
        new UiDialog(this).setTitle(chosen.size() + " " + T.t("files"))
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
    }

    private void sendManyToTv(final String ip, final List<Store.Item> items, final String mode) {
        new Thread(() -> {
            String msg;
            try {
                StringBuilder us = new StringBuilder(), ts = new StringBuilder();
                for (Store.Item it : items) {
                    us.append(it.u).append('\n');
                    ts.append(it.t).append('\n');
                }
                HashMap<String, String> p = new HashMap<>();
                p.put("urls", us.toString());
                p.put("titles", ts.toString());
                p.put("mode", mode);
                msg = TvClient.post(ip, "/playmany", p).optString("msg", T.t("Sent"));
            } catch (TvClient.AuthNeeded e) {
                msg = T.t("Open the remote and enter the TV PIN first");
            } catch (Exception e) {
                msg = T.t("Cannot reach the TV");
            }
            final String m = msg;
            main.post(() -> UiKit.makeToast(this, m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void sendToTv(final String ip, final String url, final String title, final String mode) {
        new Thread(() -> {
            String msg;
            try {
                HashMap<String, String> p = new HashMap<>();
                p.put("url", url);
                p.put("title", title);
                p.put("mode", mode);
                JSONObject r = TvClient.post(ip, "/play", p);
                msg = r.optString("msg", r.optBoolean("ok") ? "Sent" : "Failed");
            } catch (TvClient.AuthNeeded e) {
                msg = T.t("Open the remote and enter the TV PIN first");
            } catch (Exception e) {
                msg = T.t("Cannot reach the TV");
            }
            final String m = msg;
            main.post(() -> UiKit.makeToast(this, m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private List<String[]> bookmarkList() {
        List<String[]> l = new ArrayList<>();
        String saved = Store.getStr("bookmarks", "");
        if (saved.isEmpty() && !Store.getBool("bm_set", false)) {
            for (String[] b : DEFAULT_BOOKMARKS) l.add(b);
            return l;
        }
        for (String line : saved.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab > 0) l.add(new String[]{line.substring(0, tab), line.substring(tab + 1)});
        }
        return l;
    }

    private void saveBookmarks(List<String[]> l) {
        StringBuilder sb = new StringBuilder();
        for (String[] b : l) sb.append(b[0].replace("\t", " ").replace("\n", " ")).append('\t').append(b[1]).append('\n');
        Store.putStr("bookmarks", sb.toString());
        Store.putBool("bm_set", true);
    }

    /**
     * Short label that fits under a home / start-page icon (≈12–16 characters).
     * Prefers a clean site name; falls back to a trimmed page title.
     */
    private static String shortShortcutName(String title, String url) {
        String host = null;
        try {
            host = Uri.parse(url == null ? "" : url).getHost();
            if (host != null) {
                host = host.replaceFirst("(?i)^www\\.", "");
                // strip common multi-level prefixes: m.youtube.com → youtube.com
                if (host.startsWith("m.") || host.startsWith("mobile.")) {
                    host = host.substring(host.indexOf('.') + 1);
                }
            }
        } catch (Exception ignored) {
        }
        String t = title == null ? "" : title.trim();
        // Drop common site suffixes that make titles huge
        t = t.replaceAll("(?i)\\s*[-–—|]\\s*(YouTube|Wikipedia|Google|Facebook|Instagram|Twitter|X|Reddit|Vimeo|Dailymotion).*$", "");
        t = t.replaceAll("\\s+", " ").trim();
        // Prefer a readable host brand when title is empty or is basically the URL
        if (t.isEmpty() || (url != null && t.equalsIgnoreCase(url)) || t.length() > 40) {
            if (host != null && !host.isEmpty()) {
                // youtube.com → YouTube, archive.org → Archive
                String brand = host;
                int dot = brand.indexOf('.');
                if (dot > 0) brand = brand.substring(0, dot);
                if (brand.length() <= 12) {
                    return brand.substring(0, 1).toUpperCase(Locale.ROOT) + brand.substring(1);
                }
                return brand.substring(0, Math.min(12, brand.length()));
            }
        }
        if (t.length() <= 16) return t;
        // Keep first words until ~14 chars
        StringBuilder sb = new StringBuilder();
        for (String w : t.split(" ")) {
            if (sb.length() > 0 && sb.length() + 1 + w.length() > 14) break;
            if (sb.length() > 0) sb.append(' ');
            sb.append(w);
            if (sb.length() >= 12) break;
        }
        String out = sb.toString().trim();
        if (out.isEmpty()) out = t.substring(0, Math.min(14, t.length()));
        if (out.length() > 16) out = out.substring(0, 14).trim() + "…";
        return out;
    }

    private interface NamePicked {
        void on(String name);
    }

    /** Ask the user for a short shortcut / bookmark name. Skip or empty → compact auto name. */
    private void askShortcutName(final String url, final String pageTitle, final NamePicked done) {
        final String suggested = shortShortcutName(pageTitle, url);
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(suggested);
        e.setSelectAllOnFocus(true);
        e.setHint(T.t("Short name (fits under icon)"));
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        e.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        int pad = Ui.dp(this, 8);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad, pad, 0);
        TextView tip = Ui.text(this, 12, Ui.DIM, false);
        tip.setText(T.t("Keep it short so it fits on the home screen without overlapping other icons."));
        tip.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), Ui.dp(this, 8));
        wrap.addView(tip);
        wrap.addView(e);
        new UiDialog(this).setTitle("⭐ " + T.t("Shortcut name"))
                .setView(wrap)
                .setPositiveButton(T.t("Add"), (d, w) -> {
                    String name = e.getText() == null ? "" : e.getText().toString().trim();
                    if (name.isEmpty()) name = suggested;
                    // Hard cap so launcher / start-page grid never bleeds
                    if (name.length() > 18) name = name.substring(0, 16).trim() + "…";
                    done.on(name);
                })
                .setNegativeButton(T.t("Cancel"), null)
                .setNeutralButton(T.t("Use short name"), (d, w) -> done.on(suggested))
                .show();
        e.requestFocus();
    }

    /** Pin this page as an Android home-screen shortcut with a short label. */
    private void addToHomeScreen() {
        final String url = web == null ? null : web.getUrl();
        if (url == null || isStartPage(url) || !url.startsWith("http")) {
            UiKit.makeToast(this, T.t("Open a webpage first"), Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageTitle = web.getTitle();
        askShortcutName(url, pageTitle, name -> pinHomeShortcut(name, url));
    }

    /** The page's biggest app icon (apple-touch-icon / sized icons), like Chrome uses for home-screen icons. */
    private static final String BEST_ICON_JS = "(function(){try{var best='',bs=0;var ls=document.querySelectorAll("
            + "'link[rel~=apple-touch-icon],link[rel~=apple-touch-icon-precomposed],link[rel~=icon]');"
            + "for(var i=0;i<ls.length;i++){var l=ls[i];var sz=0;var s=l.getAttribute('sizes')||'';var m=s.match(/(\\d+)x/);"
            + "if(s=='any')sz=256;else if(m)sz=+m[1];else if((l.getAttribute('rel')||'').indexOf('apple')>=0)sz=180;else sz=32;"
            + "if(/\\.svg(\\?|$)/i.test(l.href))continue;if(sz>bs){bs=sz;best=l.href;}}return best;}catch(e){return ''}})()";

    private void pinHomeShortcut(final String name, final String url) {
        if (tv) {
            UiKit.makeToast(this, T.t("TV home screens don't take shortcuts — add a bookmark instead"), Toast.LENGTH_LONG).show();
            return;
        }
        UiKit.makeToast(this, T.t("Adding to Home screen…"), Toast.LENGTH_SHORT).show();
        final Bitmap favicon = BrowserData.icon(this, url);
        final WebView w = web;
        if (w == null) {
            buildAndPin(name, url, null, favicon);
            return;
        }
        w.evaluateJavascript(BEST_ICON_JS, value -> {
            String href = value == null ? "" : value.replaceAll("^\"|\"$", "").replace("\\/", "/");
            if (!href.startsWith("http")) {
                buildAndPin(name, url, null, favicon);
                return;
            }
            new Thread(() -> {
                Bitmap big = null;
                try {
                    byte[] data = Net.fetch(href, 2_000_000).data;
                    big = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
                } catch (Throwable ignored) {
                }
                final Bitmap fb = big;
                main.post(() -> buildAndPin(name, url, fb, favicon));
            }, "zh-shortcut-icon").start();
        });
    }

    /** A round 192 px icon: the site's big icon, else its favicon, else a coloured letter. Then pin it. */
    private void buildAndPin(String name, String url, Bitmap big, Bitmap favicon) {
        Bitmap logo = big != null && big.getWidth() >= 48 ? big : favicon != null && !favicon.isRecycled() ? favicon : null;
        int S = 192;
        Bitmap out = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
        if (logo != null) {
            p.setColor(0xFFFFFFFF);
            c.drawCircle(S / 2f, S / 2f, S / 2f, p);
            float box = logo.getWidth() >= 96 ? S * 0.66f : S * 0.5f;           // small favicons stay crisp: drawn smaller
            float sc = box / Math.max(logo.getWidth(), logo.getHeight());
            float lw = logo.getWidth() * sc, lh = logo.getHeight() * sc;
            c.drawBitmap(logo, null, new android.graphics.RectF((S - lw) / 2f, (S - lh) / 2f, (S + lw) / 2f, (S + lh) / 2f), p);
        } else {
            int[] colors = {0xFF2563EB, 0xFF16A34A, 0xFFDC2626, 0xFF9333EA, 0xFFEA580C, 0xFF0891B2, 0xFFDB2777, 0xFF4F46E5};
            String host = Uri.parse(url).getHost();
            p.setColor(colors[Math.abs((host == null ? url : host).hashCode()) % colors.length]);
            c.drawCircle(S / 2f, S / 2f, S / 2f, p);
            String letter = name.trim().isEmpty() ? "?" : name.trim().substring(0, 1).toUpperCase(java.util.Locale.ROOT);
            p.setColor(0xFFFFFFFF);
            p.setTextSize(S * 0.48f);
            p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            android.graphics.Rect r = new android.graphics.Rect();
            p.getTextBounds(letter, 0, letter.length(), r);
            c.drawText(letter, S / 2f, S / 2f + r.height() / 2f, p);
        }
        pinNow(name, url, out);
    }

    private void pinNow(String name, String url, Bitmap icon) {
        try {
            // straight into ZH Browser (a new tab with this page), whatever the default browser is
            Intent launch = new Intent(this, BrowserActivity.class).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url))
                    .putExtra(EXTRA_URL, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            String label = name.length() > 25 ? name.substring(0, 25) : name;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
                if (sm != null && sm.isRequestPinShortcutSupported()) {
                    String id = "zh_web_" + Integer.toHexString(url.hashCode());
                    android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, id)
                            .setShortLabel(label)
                            .setLongLabel(name)
                            .setIcon(android.graphics.drawable.Icon.createWithBitmap(icon))
                            .setIntent(launch)
                            .build();
                    sm.requestPinShortcut(info, null);                    // Android shows "Add to Home screen?"
                    return;
                }
            }
            // older phones / launchers that still take the old way
            Intent add = new Intent("com.android.launcher.action.INSTALL_SHORTCUT");
            add.putExtra(Intent.EXTRA_SHORTCUT_INTENT, launch);
            add.putExtra(Intent.EXTRA_SHORTCUT_NAME, label);
            add.putExtra(Intent.EXTRA_SHORTCUT_ICON, icon);
            add.putExtra("duplicate", false);
            sendBroadcast(add);
            UiKit.makeToast(this, T.t("Shortcut added") + ": " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            UiKit.makeToast(this, T.t("Can't add shortcut") + ": " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void bookmarks() {
        final List<String[]> l = bookmarkList();
        final String cur = web.getUrl();
        List<String> names = new ArrayList<>();
        final boolean canAdd = cur != null && cur.startsWith("http");
        if (canAdd) names.add("⭐ " + T.t("Add this page"));
        for (String[] b : l) names.add(b[0]);
        new UiDialog(this).setTitle(T.t("Bookmarks"))
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    if (canAdd && w == 0) {
                        askShortcutName(cur, web.getTitle(), name -> {
                            l.add(0, new String[]{name, cur});
                            saveBookmarks(l);
                            try {
                                BrowserData.toggleBookmark(name, cur);
                            } catch (Exception ignored) {
                            }
                            UiKit.makeToast(this, T.t("Saved") + ": " + name, Toast.LENGTH_SHORT).show();
                            if (isStartPage(web.getUrl())) home();
                        });
                        return;
                    }
                    final String[] b = l.get(w - (canAdd ? 1 : 0));
                    new UiDialog(this).setTitle(b[0])
                            .setItems(new String[]{T.t("Open"), T.t("Rename"), T.t("Remove")}, (d2, w2) -> {
                                if (w2 == 0) web.loadUrl(b[1]);
                                else if (w2 == 1) {
                                    askShortcutName(b[1], b[0], name -> {
                                        b[0] = name;
                                        saveBookmarks(l);
                                        UiKit.makeToast(this, T.t("Saved") + ": " + name, Toast.LENGTH_SHORT).show();
                                        if (isStartPage(web.getUrl())) home();
                                    });
                                } else {
                                    l.remove(b);
                                    saveBookmarks(l);
                                }
                            }).show();
                }).show();
    }

    /**
     * The address an intent asks the browser to open, or null when it asks for nothing.
     * Handles ZH Play's own EXTRA_URL / EXTRA_LISTEN (Music → Links), PROCESS_TEXT (text selected
     * in another app), WEB_SEARCH (voice / system search) and VIEW (a link opened from another app).
     */
    private String intentUrl(android.content.Intent intent) {
        if (intent == null) return null;
        listenBack = intent.getBooleanExtra(EXTRA_LISTEN, false);
        if (listenBack) setAudioMode(true);
        String direct = intent.getStringExtra(EXTRA_URL);
        if (direct != null && !direct.trim().isEmpty()) return direct.trim();
        CharSequence proc = intent.getCharSequenceExtra(android.content.Intent.EXTRA_PROCESS_TEXT);
        if (proc != null && proc.toString().trim().length() > 0)
            return BrowserLook.searchUrl() + android.net.Uri.encode(proc.toString().trim());
        String query = intent.getStringExtra(android.app.SearchManager.QUERY);
        if (query == null) query = intent.getStringExtra("query");
        if (query != null && !query.trim().isEmpty())
            return BrowserLook.searchUrl() + android.net.Uri.encode(query.trim());
        android.net.Uri data = intent.getData();
        if (data != null) {
            String url = data.toString();
            if (url.startsWith("http") || url.startsWith("magnet:") || Formats.isTorrent(url)) return url;
        }
        return null;
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String seedrAdd = intent.getStringExtra(EXTRA_SEEDR_ADD);
        if (seedrAdd != null) {
            sendToSeedr(seedrAdd);
            return;
        }
        String url = intentUrl(intent);
        if (url != null) newTab(url);            // the browser is already open: a new tab, the others stay
    }

    private LinearLayout suggestBox;
    private boolean completing;

    private void hideSuggest() {
        if (suggestBox != null) suggestBox.setVisibility(View.GONE);
    }

    private void suggest(String typed, boolean inlineComplete) {
        String q = typed.trim();
        if (bar.getSelectionStart() != bar.getSelectionEnd() && bar.getSelectionEnd() == typed.length()) {
            q = typed.substring(0, bar.getSelectionStart()).trim();
        }
        if (q.isEmpty()) {
            hideSuggest();
            return;
        }
        if (suggestBox == null) {
            suggestBox = new LinearLayout(this);
            suggestBox.setOrientation(LinearLayout.VERTICAL);
            suggestBox.setBackground(Ui.card(this, Ui.dark() ? 0xF21A1722 : 0xF2FFFFFF, Ui.STROKE, 16));
            suggestBox.setElevation(Ui.dp(this, 10));
            suggestBox.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
            lp.setMargins(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), 0);
            webBox.addView(suggestBox, lp);
        }
        final String ql = q.toLowerCase(java.util.Locale.ROOT);
        List<BrowserData.Entry> hits = new ArrayList<>();
        List<Integer> score = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (BrowserData.Entry e : BrowserData.bookmarks()) addHit(e, ql, true, hits, score, seen);
        for (BrowserData.Entry e : BrowserData.history()) addHit(e, ql, false, hits, score, seen);
        Integer[] order = new Integer[hits.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (x, y) -> score.get(y) - score.get(x));
        suggestBox.removeAllViews();
        boolean looksUrl = q.contains(".") && !q.contains(" ");
        if (looksUrl) suggestRow("globe", q, T.t("Open this address"), q, null);
        int n = 0;
        String completion = null;
        for (Integer k : order) {
            if (n >= 6) break;
            BrowserData.Entry e = hits.get(k);
            String host = BrowserData.host(e.url);
            if (completion == null && host.toLowerCase(java.util.Locale.ROOT).startsWith(ql)) completion = host;
            suggestRow(null, e.title == null || e.title.isEmpty() ? host : e.title, host + (score.get(k) >= 1000 ? "  ★" : ""), e.url, e.url);
            n++;
        }
        suggestRow("search", q, T.t("Search") + " · " + BrowserLook.ENGINES[Store.getInt("bl_engine", 0)], q, null);
        suggestBox.setVisibility(View.VISIBLE);
        if (inlineComplete && completion != null && completion.length() > q.length() && typed.equals(q)) {
            completing = true;
            bar.setText(completion);
            bar.setSelection(q.length(), completion.length());
            completing = false;
        }
    }

    private void addHit(BrowserData.Entry e, String ql, boolean bookmark, List<BrowserData.Entry> hits, List<Integer> score,
                        java.util.Set<String> seen) {
        if (e.url == null || seen.contains(e.url)) return;
        String host = BrowserData.host(e.url).toLowerCase(java.util.Locale.ROOT);
        String t = e.title == null ? "" : e.title.toLowerCase(java.util.Locale.ROOT), u = e.url.toLowerCase(java.util.Locale.ROOT);
        int sc;
        if (host.startsWith(ql) || host.startsWith("m." + ql)) sc = 500;
        else if (t.contains(ql)) sc = 300;
        else if (u.contains(ql)) sc = 200;
        else return;
        sc += Math.min(200, e.visits * 10) + (bookmark ? 1000 : 0);
        seen.add(e.url);
        hits.add(e);
        score.add(sc);
    }

    private void suggestRow(String icon, String title, String sub, final String go, final String fill) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        r.setBackground(Ui.focusCard(this, 10));
        ImageView ic = new ImageView(this);
        Bitmap fav = icon == null ? BrowserData.icon(this, go) : null;
        if (fav != null) ic.setImageBitmap(fav);
        else ic.setImageDrawable(new UiKit.Icon(this, icon == null ? "globe" : icon, 18, Ui.DIM));
        r.addView(ic, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 6), 0);
        TextView t = Ui.text(this, 14, Ui.TEXT, false);
        t.setText(title);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView sv = Ui.text(this, 11, Ui.DIM, false);
        sv.setText(sub);
        sv.setSingleLine(true);
        sv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(t);
        col.addView(sv);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (fill != null) {
            TextView up = Ui.text(this, 18, Ui.DIM, true);
            up.setText("↖");
            up.setGravity(Gravity.CENTER);
            up.setContentDescription(T.t("Edit this address"));
            up.setOnClickListener(v -> {
                completing = true;
                bar.setText(fill);
                bar.setSelection(fill.length());
                completing = false;
                suggest(fill, false);
            });
            r.addView(up, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
        }
        r.setOnClickListener(v -> {
            hideSuggest();
            go(go);
            bar.clearFocus();
        });
        suggestBox.addView(r);
    }

    private static String hostOf(String origin) {
        String h = Uri.parse(origin).getHost();
        return h == null ? "" : h.toLowerCase(java.util.Locale.ROOT);
    }

    private void applySite(WebView v, String h) {
        WebSettings st = v.getSettings();
        boolean start = h == null || h.isEmpty() || h.equals("tamilcastplay.local");
        st.setJavaScriptEnabled(start || SiteSettings.allowed(h, "js"));
        st.setMediaPlaybackRequiresUserGesture(!start && !SiteSettings.allowed(h, "autoplay"));
        CookieManager.getInstance().setAcceptCookie(start || SiteSettings.allowed(h, "cookies"));
    }

    private interface Answer {
        void on(boolean ok);
    }

    private Answer pendingAnswer;
    private String[] pendingPerms;

    private void ask(final String host, final String key, final String[] androidPerms, final Answer ans) {
        java.util.List<String> keys = new ArrayList<>();
        keys.add(key);
        askMany(host, keys, java.util.Arrays.asList(androidPerms), ans);
    }

    private void askMany(final String host, final List<String> keys, final List<String> androidPerms, final Answer ans) {
        main.post(() -> {
            boolean anyBlock = false, allAllow = true;
            for (String k : keys) {
                String v = SiteSettings.get(host, k);
                if ("block".equals(v)) anyBlock = true;
                if (!"allow".equals(v)) allAllow = false;
            }
            if (anyBlock) {
                ans.on(false);
                return;
            }
            final Runnable thenAndroid = () -> {
                List<String> need = new ArrayList<>();
                for (String p : androidPerms) if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
                if (need.isEmpty()) ans.on(true);
                else {
                    pendingAnswer = ans;
                    pendingPerms = need.toArray(new String[0]);
                    requestPermissions(pendingPerms, 74);
                }
            };
            if (allAllow) {
                thenAndroid.run();
                return;
            }
            StringBuilder what = new StringBuilder();
            for (String k : keys) {
                if (what.length() > 0) what.append(" + ");
                for (int i = 0; i < SiteSettings.KEYS.length; i++)
                    if (SiteSettings.KEYS[i].equals(k)) what.append(SiteSettings.ICONS[i]).append(" ").append(T.t(SiteSettings.NAMES[i]));
            }
            final boolean[] remember = {true};
            new UiDialog(this).setTitle(host)
                    .setMultiChoiceItems(new String[]{T.t("Remember for this site")}, remember, (d, w, c) -> remember[0] = c)
                    .setMessage(null)
                    .setPositiveButton(T.t("Allow") + " " + what, (d, w) -> {
                        if (remember[0]) for (String k : keys) SiteSettings.set(host, k, "allow");
                        thenAndroid.run();
                    })
                    .setNegativeButton(T.t("Block"), (d, w) -> {
                        if (remember[0]) for (String k : keys) SiteSettings.set(host, k, "block");
                        ans.on(false);
                    })
                    .setOnCancelListener(d -> ans.on(false)).show();
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req != 74 || pendingAnswer == null) return;
        boolean ok = r.length > 0;
        for (int x : r) if (x != android.content.pm.PackageManager.PERMISSION_GRANTED) ok = false;
        Answer a = pendingAnswer;
        pendingAnswer = null;
        a.on(ok);
    }

    private void appearance() {
        BrowserLook.settings(this, () -> {
            if (isStartPage(web.getUrl())) home();
        }, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
            startActivityForResult(i, 73);
        });
    }

    private void library(int tab) {
        startActivityForResult(new android.content.Intent(this, BrowserLibraryActivity.class)
                .putExtra(BrowserLibraryActivity.EXTRA_TAB, tab), 71);
    }

    /** Voice search: speak a search or a web address. */
    private void voiceSearch() {
        try {
            startActivityForResult(new android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, T.t("Say a search or a web address")), 74);
        } catch (Throwable t) {
            UiKit.makeToast(this, T.t("Voice input isn't available on this device"), Toast.LENGTH_LONG).show();
        }
    }

    /** Opens a page saved for offline reading (Menu → Saved pages). */
    private void openOffline(String u) {
        web.getSettings().setAllowFileAccess(true);
        web.loadUrl(u);
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (WgVpn.onResult(this, req, res, data)) {
            updateVpnBar();
            return;
        }
        if (BrowserPasswords.onResult(req, res)) return;           // fingerprint / screen lock answer
        if (req == 73) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                try {
                    BrowserLook.setPhoto(this, data.getData());
                    if (isStartPage(web.getUrl())) home();
                    appearance();
                } catch (Exception e) {
                    UiKit.makeToast(this, T.t("Can't use this picture") + ": " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
            return;
        }
        if (req == 74) {                                                // Voice search
            if (res == RESULT_OK && data != null) {
                java.util.ArrayList<String> r = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
                if (r != null && !r.isEmpty()) go(r.get(0));
            }
            return;
        }
        if (req == 75) {                                                // QR scanner app
            if (res == RESULT_OK && data != null && data.getStringExtra("SCAN_RESULT") != null)
                BrowserTools.scanned(this, data.getStringExtra("SCAN_RESULT"), this::go);
            return;
        }
        if (req == 72) {
            if (fileCb != null) fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
            return;
        }
        if (req != 71 || res != RESULT_OK || data == null) return;
        String u = data.getStringExtra(BrowserLibraryActivity.RESULT_URL);
        if (u == null) return;
        if (data.getBooleanExtra(BrowserLibraryActivity.RESULT_NEW_TAB, false)) newTab(u);
        else go(u);
    }

    @Override
    protected void onResume() {
        super.onResume();
        for (WebView t : tabs) {
            BrowserPrefs.apply(t, privTabs.contains(t));
            if (imgOn.contains(t)) t.getSettings().setBlockNetworkImage(false);   // "Load images" on this tab
        }
        BrowserExtras.applyNight(this);
        if (appMode && !Store.getBool("b_appmode", false)) setAppMode(false, false);   // settings were reset
        updateVpnBar();
        resumeMediaForPip();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveTabs();

        // Prevent web engine from suspending while in PiP
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode()) {
            if (web != null) {
                web.onResume();
            }
        }
    }

    // ================================================================ App mode: the page alone, full screen
    private boolean appMode;
    private boolean imeHooked, barsHooked;
    private long appModeSince;
    private TextView exitPill;
    private final Runnable hidePill = () -> {
        if (exitPill != null) exitPill.animate().alpha(0f).setDuration(200).withEndAction(() -> {
            if (exitPill != null) exitPill.setVisibility(View.GONE);
        }).start();
        if (appMode && !tv && customView == null) ZhFullscreen.enter(this);
    };

    /** App mode: swiping down from the top shows the phone's bars — and this "Exit App mode" button for a few seconds. */
    private void showExitPill() {
        if (!appMode || tv || customView != null) return;
        if (SystemClock.elapsedRealtime() - appModeSince < 1000) return;   // the bars hiding as App mode starts
        if (exitPill == null) {
            exitPill = Ui.text(this, 14, Color.WHITE, true);
            exitPill.setText(T.t("Exit App mode"));
            exitPill.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "x", 16, Color.WHITE), null, null, null);
            exitPill.setCompoundDrawablePadding(Ui.dp(this, 6));
            exitPill.setGravity(Gravity.CENTER);
            exitPill.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 10));
            exitPill.setBackground(Ui.gradient(this, 22));
            exitPill.setElevation(Ui.dp(this, 8));
            exitPill.setOnClickListener(v -> setAppMode(false, true));
        }
        if (exitPill.getParent() == null) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = Ui.dp(this, 56);                                 // just below the status bar
            root.addView(exitPill, lp);
        }
        exitPill.bringToFront();
        exitPill.setVisibility(View.VISIBLE);
        exitPill.setAlpha(0f);
        exitPill.animate().alpha(1f).setDuration(180).start();
        main.removeCallbacks(hidePill);
        main.postDelayed(hidePill, 4000);
    }

    /** App mode: no address bar, no bottom bar, no system bars, fills beside the camera. Volume up + down leaves it. */
    private void setAppMode(boolean on, boolean announce) {
        appMode = on;
        Store.putBool("b_appmode", on);
        int vis = on ? View.GONE : View.VISIBLE;
        if (topBar != null) topBar.setVisibility(vis);
        if (bottomBar != null) bottomBar.setVisibility(vis);
        if (loading != null) loading.setVisibility(vis);
        if (on && findBar != null) findBar.setVisibility(View.GONE);
        hideSuggest();
        if (!tv && Build.VERSION.SDK_INT >= 30 && !imeHooked) {      // full screen: keep typed-in fields above the keyboard
            imeHooked = true;
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                try {
                    if (appMode && ins.isVisible(android.view.WindowInsets.Type.statusBars())) main.post(this::showExitPill);
                } catch (Throwable ignored) {
                }
                int kb = 0;
                if (appMode && customView == null) {
                    try {
                        kb = ins.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                    } catch (Throwable ignored) {
                    }
                }
                if (mainColumn.getPaddingBottom() != kb) mainColumn.setPadding(0, 0, 0, kb);
                return v.onApplyWindowInsets(ins);
            });
        }
        if (!tv && Build.VERSION.SDK_INT < 30 && !barsHooked) {        // older Android: the bars came back = swiped down
            barsHooked = true;
            //noinspection deprecation
            getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(ui -> {
                //noinspection deprecation
                if (appMode && (ui & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) showExitPill();
            });
        }
        if (on) appModeSince = SystemClock.elapsedRealtime();
        else {
            main.removeCallbacks(hidePill);
            if (exitPill != null) exitPill.setVisibility(View.GONE);
        }
        if (!on && mainColumn.getPaddingBottom() != 0) mainColumn.setPadding(0, 0, 0, 0);
        if (!tv) {
            if (on) ZhFullscreen.enter(this);
            else if (customView == null) {
                ZhFullscreen.exit(this);
                systemBars();
            }
        }
        if (web != null) web.requestFocus();
        if (announce || on) UiKit.makeToast(this, T.t(on
                ? (tv ? "App mode — press Menu to leave" : "App mode — swipe down from the top, then tap Exit App mode")
                : "App mode off"), Toast.LENGTH_LONG).show();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !tv && (appMode || customView != null)) ZhFullscreen.enter(this);   // bars come back after a dialog: hide again
    }

    private void hideCustom() {
        if (customView != null) {
            removeLockUi();
            root.removeView(customView);
            customView = null;
            if (customCb != null) customCb.onCustomViewHidden();
            if (!tv) {
                if (appMode) ZhFullscreen.enter(this);                 // back to App mode: stays full screen
                else {
                    ZhFullscreen.exit(this);
                    systemBars();
                }
            }
            refitPage();
        }
    }

    /**
     * After full screen the page must fit the screen again: the phone turns back to portrait and the bars come back,
     * but the WebView can keep the landscape width / zoom (YouTube then looks cut off or too wide).
     * Re-lays out the screen and the page a few times while the rotation settles.
     */
    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (customView == null && !isInPictureInPictureMode()) refitPage();   // rotated: the page fits the new width
    }

    private void refitPage() {
        final WebView w = web;
        if (w == null) return;
        final String js = "(function(){try{window.dispatchEvent(new Event('resize'));"
                + "var d=document.documentElement;if(d.scrollWidth<=window.innerWidth+2&&window.scrollX)window.scrollTo(0,window.scrollY);"
                + "}catch(e){}})();";
        for (long delay : new long[]{120, 600, 1300}) {
            main.postDelayed(() -> {
                if (w != web || customView != null || isFinishing()) return;
                try {
                    root.requestApplyInsets();
                    mainColumn.requestLayout();
                    webBox.requestLayout();
                    w.requestLayout();
                    if (w.getScrollX() != 0) w.scrollTo(0, w.getScrollY());   // no sideways shift left from landscape
                    for (int i = 0; i < 8 && w.zoomOut(); i++) ;             // back to the page's normal (fit) zoom
                    w.evaluateJavascript(js, null);
                } catch (Throwable ignored) {
                }
            }, delay);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (appMode && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            // (volume keys are left alone: they only change the volume)
            if (code == KeyEvent.KEYCODE_MENU) {                      // TV remote: Menu leaves App mode
                setAppMode(false, true);
                return true;
            }
        }
        if (code == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_DOWN) {
            bar.requestFocus();
            return true;
        }
        if (tv && cursor != null && customView == null && web != null && web.hasFocus()) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            int step = Ui.dp(this, Math.min(48, 10 + e.getRepeatCount() * 4));
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (down) {
                        if (cursor.y <= Ui.dp(this, 12)) {
                            bar.requestFocus();
                            return true;
                        } else if (cursor.y <= Ui.dp(this, 40)) {
                            web.scrollBy(0, -step * 3);
                        } else {
                            cursor.move(0, -step);
                        }
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down) {
                        if (cursor.y >= webBox.getHeight() - Ui.dp(this, 40)) web.scrollBy(0, step * 3);
                        else cursor.move(0, step);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) cursor.move(-step, 0);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) cursor.move(step, 0);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (down && e.getRepeatCount() == 0) clickAt(cursor.x, cursor.y, false);
                    else if (down && e.getRepeatCount() == 10) clickAt(cursor.x, cursor.y, true);
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private void clickAt(float x, float y, boolean longPress) {
        long t = SystemClock.uptimeMillis();
        MotionEvent d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
        web.dispatchTouchEvent(d);
        d.recycle();
        long up = longPress ? 700 : 60;
        main.postDelayed(() -> {
            long t2 = SystemClock.uptimeMillis();
            MotionEvent u = MotionEvent.obtain(t, t2, MotionEvent.ACTION_UP, x, y, 0);
            web.dispatchTouchEvent(u);
            u.recycle();
        }, up);
    }

    @Override
    public void onBackPressed() {
        if (tabsView != null) {
            root.removeView(tabsView);
            tabsView = null;
            return;
        }
        if (locked && customView != null) {
            flashLock();
            UiKit.makeToast(this, T.t("Screen locked — triple-tap the screen to unlock"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (customView != null) hideCustom();
        else if (bar.hasFocus() && tv) web.requestFocus();
        else if (web.canGoBack()) web.goBack();
        else if (appMode) new UiDialog(this).setTitle(T.t("Leave App mode?"))   // first page in App mode: don't just close
                .setMessage(T.t(tv ? "Tip: press Menu to leave App mode any time." : "Tip: swipe down from the top of the screen and tap Exit App mode, any time."))
                .setPositiveButton(T.t("Leave App mode"), (d, w) -> setAppMode(false, true))
                .setNegativeButton(T.t("Close browser"), (d, w) -> super.onBackPressed())
                .setNeutralButton(T.t("Stay"), null).show();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(sleepFire);
        if (isFinishing()) sleepAt = 0;
        saveTabs();
        if (isFinishing()) {
            BrowserTools.stopAloud();
            BrowserExtras.forget(this);
            BrowserPrefs.clearOnExit(this, web);                    // Browser settings → Clear when leaving
            if (!privTabs.isEmpty()) {
                for (WebView t : privTabs) try {
                    t.clearCache(true);
                } catch (Throwable ignored) {
                }
                privTabs.clear();
                main.postDelayed(BrowserPrefs::endPrivate, 1000);
            }
        }
        MusicFx.onChange = null;
        WgVpn.onChange = null;
        BrowserPlayService.control = null;
        BrowserPlayService.stop(this);
        ZhAudioFocus.gone("browser");
        ZhAudioFocus.gone("browser-frames");
        micTab = null;
        ZhAudioFocus.selfCall(false);
        if (audioDevCb != null && Build.VERSION.SDK_INT >= 23) {
            try {
                ((android.media.AudioManager) getSystemService(AUDIO_SERVICE))
                        .unregisterAudioDeviceCallback((android.media.AudioDeviceCallback) audioDevCb);
            } catch (Throwable ignored) {
            }
            audioDevCb = null;
        }

        for (Bitmap b : thumbs.values()) {
            if (b != null && !b.isRecycled()) {
                b.recycle();
            }
        }
        thumbs.clear();

        for (WebView w : tabs) {
            try {
                w.stopLoading();
                w.loadUrl("about:blank");
                w.clearHistory();
                w.removeAllViews();
                w.destroy();
            } catch (Throwable ignored) {
            }
        }
        tabs.clear();
        super.onDestroy();
    }

    static final class CursorView extends View {
        float x = -1, y = -1;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();

        CursorView(android.content.Context c) {
            super(c);
            setFocusable(false);
            setClickable(false);
            fill.setColor(Color.WHITE);
            edge.setColor(Ui.ACCENT);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(3 * getResources().getDisplayMetrics().density);
        }

        void move(float dx, float dy) {
            if (x < 0) {
                x = getWidth() / 2f;
                y = getHeight() / 2f;
            }
            x = Math.max(0, Math.min(getWidth() - 1, x + dx));
            y = Math.max(0, Math.min(getHeight() - 1, y + dy));
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            return false;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (x < 0) {
                x = getWidth() / 2f;
                y = getHeight() / 2f;
            }
            float s = getResources().getDisplayMetrics().density * 1.6f;
            arrow.reset();
            arrow.moveTo(x, y);
            arrow.lineTo(x, y + 18 * s);
            arrow.lineTo(x + 5 * s, y + 13.5f * s);
            arrow.lineTo(x + 8.5f * s, y + 21 * s);
            arrow.lineTo(x + 11.5f * s, y + 19.5f * s);
            arrow.lineTo(x + 8 * s, y + 12 * s);
            arrow.lineTo(x + 14 * s, y + 12 * s);
            arrow.close();
            c.drawPath(arrow, fill);
            c.drawPath(arrow, edge);
        }
    }
}