package com.mytv.player;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * ZH Browser settings (Browser settings screen) and how they are applied to each tab:
 * search engine, home page, cookies, Do Not Track, JavaScript, pop-ups, text size, safe browsing,
 * downloads (folder, ask first, Wi-Fi only), clear-on-exit, and private tabs.
 */
final class BrowserPrefs {
    private BrowserPrefs() {
    }

    // ------------------------------------------------------------------ search & home

    static final String[][] ENGINES = {
            {"Google", "https://www.google.com/search?q=%s"},
            {"Bing", "https://www.bing.com/search?q=%s"},
            {"DuckDuckGo", "https://duckduckgo.com/?q=%s"},
            {"Brave Search", "https://search.brave.com/search?q=%s"},
            {"Yahoo", "https://search.yahoo.com/search?p=%s"},
            {"Ecosia", "https://www.ecosia.org/search?q=%s"},
            {"YouTube", "https://www.youtube.com/results?search_query=%s"}};

    static int engine() {
        return Math.max(0, Math.min(ENGINES.length - 1, Store.getInt("b_engine", 0)));
    }

    static String searchUrl(String q) {
        return ENGINES[engine()][1].replace("%s", Uri.encode(q));
    }

    /** "" = ZH Play's start page. */
    static String homeUrl() {
        return Store.getStr("b_home", "");
    }

    // ------------------------------------------------------------------ privacy

    static final int COOKIES_ALL = 0, COOKIES_NO_THIRD = 1, COOKIES_NONE = 2;

    static int cookies() {
        return Store.getInt("b_cookies", COOKIES_ALL);
    }

    static boolean dnt() {
        return Store.getBool("b_dnt", false);
    }

    static boolean javascript() {
        return Store.getBool("b_js", true);
    }

    static boolean popups() {
        return Store.getBool("b_popups", true);
    }

    static boolean safeBrowsing() {
        return Store.getBool("b_safe", true);
    }

    /** Text size 50 … 200 %. */
    static int textZoom() {
        return Store.getInt("b_textzoom", 100);
    }

    /** Extra request headers for pages opened from the address bar (Do Not Track). */
    static java.util.Map<String, String> headers() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        if (dnt()) {
            m.put("DNT", "1");
            m.put("Sec-GPC", "1");
        }
        if (BrowserExtras.dataSaver()) m.put("Save-Data", "on");          // Data saver: sites may send lighter pages
        return m;
    }

    /** The settings above → one tab. */
    static void apply(WebView w, boolean privateTab) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(javascript());
        s.setSupportMultipleWindows(popups());
        s.setJavaScriptCanOpenWindowsAutomatically(popups());
        s.setTextZoom(Math.max(50, Math.min(200, textZoom())));
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(safeBrowsing());
        s.setBlockNetworkImage(BrowserExtras.blockImages(w.getContext()));   // Images / Data saver
        if (privateTab) {
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);              // nothing kept on disk
            //noinspection deprecation
            s.setSaveFormData(false);
        }
        int ck = cookies();
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(ck != COOKIES_NONE);
        cm.setAcceptThirdPartyCookies(w, ck == COOKIES_ALL);
    }

    // ------------------------------------------------------------------ downloads

    /** Ask before every download (name can be changed). */
    static boolean askDownload() {
        return Store.getBool("b_dl_ask", true);
    }

    /** Downloads/ZH Play (true) or straight in Downloads (false). */
    static boolean ownFolder() {
        return Store.getBool("b_dl_own", true);
    }

    static boolean wifiOnly() {
        return Store.getBool("b_dl_wifi", false);
    }

    static String folderLabel() {
        return ownFolder() ? "Downloads/" + BrowserDownloads.FOLDER : "Downloads";
    }

    // ------------------------------------------------------------------ clear on exit

    static boolean exitHistory() {
        return Store.getBool("b_exit_hist", false);
    }

    static boolean exitCookies() {
        return Store.getBool("b_exit_cookies", false);
    }

    static boolean exitCache() {
        return Store.getBool("b_exit_cache", false);
    }

    static boolean exitTabs() {
        return Store.getBool("b_exit_tabs", false);
    }

    /** Leaving the browser: clear what the settings say. */
    static void clearOnExit(Context c, WebView anyTab) {
        if (exitHistory()) BrowserData.clearHistory();
        if (exitCookies()) {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            android.webkit.WebStorage.getInstance().deleteAllData();
        }
        if (exitCache() && anyTab != null) anyTab.clearCache(true);
        if (exitTabs()) BrowserData.saveTabs(new java.util.ArrayList<String[]>(), 0);
    }

    // ------------------------------------------------------------------ private tabs

    static final String PRIVATE_PROFILE = "zh_private";

    /**
     * A private tab gets its own cookies and site storage (WebView profiles, newer Android System WebView):
     * nothing it does is seen by — or left in — the normal tabs. Must be called before the tab loads anything.
     * Returns false where WebView can't do that (then private tabs still keep no history, cache or tabs).
     */
    static boolean isolate(WebView w) {
        try {
            Class<?> feat = Class.forName("androidx.webkit.WebViewFeature");
            boolean ok = (Boolean) feat.getMethod("isFeatureSupported", String.class).invoke(null, "MULTI_PROFILE");
            if (!ok) return false;
            Class<?> store = Class.forName("androidx.webkit.ProfileStore");
            Object ps = store.getMethod("getInstance").invoke(null);
            store.getMethod("getOrCreateProfile", String.class).invoke(ps, PRIVATE_PROFILE);
            Class.forName("androidx.webkit.WebViewCompat").getMethod("setProfile", WebView.class, String.class)
                    .invoke(null, w, PRIVATE_PROFILE);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Whether private tabs are fully separate on this device. */
    static boolean isolationSupported() {
        try {
            Class<?> feat = Class.forName("androidx.webkit.WebViewFeature");
            return (Boolean) feat.getMethod("isFeatureSupported", String.class).invoke(null, "MULTI_PROFILE");
        } catch (Throwable t) {
            return false;
        }
    }

    /** The last private tab closed: throw away everything it stored (cookies, logins, site data). */
    static void endPrivate() {
        try {
            Class<?> store = Class.forName("androidx.webkit.ProfileStore");
            Object ps = store.getMethod("getInstance").invoke(null);
            store.getMethod("deleteProfile", String.class).invoke(ps, PRIVATE_PROFILE);
        } catch (Throwable ignored) {
            // still in use for a moment, or not supported: nothing more to do
        }
    }
}
