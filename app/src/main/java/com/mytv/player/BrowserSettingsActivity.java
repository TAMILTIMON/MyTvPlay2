package com.mytv.player;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * ZH Browser → Settings: everything in one place, like other browsers —
 * General · Privacy & security · Site settings · History & bookmarks · Downloads · Private tabs · Clear on exit.
 */
public class BrowserSettingsActivity extends Activity {
    static final String EXTRA_SECTION = "section";
    static final int SEC_GENERAL = 0, SEC_PRIVACY = 1, SEC_SITES = 2, SEC_HISTORY = 3, SEC_DOWNLOADS = 4, SEC_PRIVATE = 5, SEC_EXIT = 6, SEC_PASSWORDS = 7, SEC_ADVANCED = 8, SEC_RESET = 9;
    private static final int REQ_LIBRARY = 81;

    static void open(Activity a, int section) {
        a.startActivityForResult(new Intent(a, BrowserSettingsActivity.class).putExtra(EXTRA_SECTION, section), 71);
    }

    private LinearLayout body;
    private ScrollView scroll;
    private final View[] sections = new View[10];
    // ---- search the settings
    private EditText search;
    private String filter = "";
    private String sectionTitle = "";
    private final List<View[]> drawn = new ArrayList<>();          // {header, card, rows shown (as Integer tag)}

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new ZhText(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(40));
        scroll.addView(body);
        setContentView(scroll);
        draw();
        final int sec = getIntent().getIntExtra(EXTRA_SECTION, 0);
        if (sec > 0) scroll.post(() -> {
            if (sections[sec] != null) scroll.scrollTo(0, sections[sec].getTop());
        });
    }

    // ------------------------------------------------------------------ building blocks

    private LinearLayout card;

    private void header() {
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.darkButton(this, "arrow-left", 42, false, v -> finish()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView t = text(21, Ui.TEXT, true);
        t.setText(T.t("Browser settings"));
        t.setPadding(dp(12), 0, 0, 0);
        head.addView(t);
        body.addView(head);
        // search box: stays the same view across redraws so typing is never interrupted
        if (search == null) {
            search = new EditText(this);
            search.setHint(T.t("Search settings"));
            search.setSingleLine(true);
            search.setTextColor(Ui.TEXT);
            search.setHintTextColor(Ui.DIM);
            search.setBackground(Ui.card(this, Ui.FIELD, Ui.STROKE, 18));
            search.setPadding(dp(14), dp(10), dp(14), dp(10));
            search.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "search", 18, Ui.DIM), null, null, null);
            search.setCompoundDrawablePadding(dp(8));
            search.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence c, int a, int b2, int d) { }
                public void onTextChanged(CharSequence c, int a, int b2, int d) { }
                public void afterTextChanged(android.text.Editable e) {
                    String f = e.toString().trim().toLowerCase(java.util.Locale.ROOT);
                    if (f.equals(filter)) return;
                    filter = f;
                    draw();
                    scroll.post(() -> scroll.scrollTo(0, 0));
                }
            });
        }
        if (search.getParent() != null) ((android.view.ViewGroup) search.getParent()).removeView(search);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.setMargins(0, dp(12), 0, 0);
        body.addView(search, sl);
    }

    /** While searching: does this setting match (its name, explanation or section)? */
    private boolean wanted(String title, String sub) {
        if (filter.isEmpty()) return true;
        String all = (title + " " + (sub == null ? "" : sub) + " " + sectionTitle).toLowerCase(java.util.Locale.ROOT);
        for (String w : filter.split("\\s+")) if (!w.isEmpty() && !all.contains(w)) return false;
        return true;
    }

    /** After drawing while searching: hide sections with no match and the info notes; say so if nothing matched. */
    private void applyFilter() {
        if (filter.isEmpty()) return;
        int total = 0;
        for (View[] d : drawn) {
            LinearLayout c = (LinearLayout) d[1];
            int rows = 0;
            for (int i = 0; i < c.getChildCount(); i++) {
                View ch = c.getChildAt(i);
                if ("row".equals(ch.getTag())) rows++;
                else ch.setVisibility(View.GONE);                      // info text, only shown without a search
            }
            if (rows == 0) {
                d[0].setVisibility(View.GONE);
                c.setVisibility(View.GONE);
            }
            total += rows;
        }
        if (total == 0) {
            TextView t = text(14, Ui.DIM, false);
            t.setText(T.t("No setting matches") + " \"" + filter + "\"");
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(40), 0, 0);
            body.addView(t);
        }
    }

    private void section(int id, String icon, String title) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(4), dp(22), 0, dp(6));
        h.addView(UiKit.icon(this, icon, 18, Ui.ACCENT), new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = text(14, Ui.ACCENT, true);
        t.setText("  " + title.toUpperCase(java.util.Locale.getDefault()));
        h.addView(t);
        body.addView(h);
        sections[id] = h;
        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.card(this, Ui.CARD, Ui.STROKE, 18));
        card.setPadding(dp(4), dp(4), dp(4), dp(4));
        body.addView(card);
        sectionTitle = title;
        drawn.add(new View[]{h, card});
    }

    /** A row: title, small explanation, value on the right. */
    private void row(String title, String sub, String value, View.OnClickListener l) {
        if (!wanted(title, sub)) return;                                // searching: leave it out
        LinearLayout r = new LinearLayout(this);
        r.setTag("row");
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(11), dp(12), dp(11));
        r.setBackground(Ui.listSelector(this));
        r.setFocusable(true);
        r.setClickable(true);
        r.setOnClickListener(l);
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(15, Ui.TEXT, false);
        t.setText(title);
        tx.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = text(12, Ui.DIM, false);
            s.setText(sub);
            tx.addView(s);
        }
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        if (value != null) {
            TextView v = text(14, Ui.ACCENT, true);
            v.setText(value);
            v.setPadding(dp(10), 0, 0, 0);
            v.setMaxWidth(dp(170));
            v.setGravity(Gravity.END);
            r.addView(v);
        }
        card.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private void toggle(String title, String sub, final String key, boolean def, final Runnable after) {
        final boolean on = Store.getBool(key, def);
        row(title, sub, T.t(on ? "On" : "Off"), v -> {
            Store.putBool(key, !on);
            if (after != null) after.run();
            draw();
        });
    }

    private static int indexOfAfter(int[] secs) {
        for (int i = 0; i < secs.length; i++) if (secs[i] == PrivLock.after()) return i;
        return 1;
    }

    private interface Pick {
        void on(int i);
    }

    private void choose(String title, String[] items, int sel, Pick p) {
        new UiDialog(this).setTitle(title).setSingleChoiceItems(items, sel, (d, w) -> {
            d.dismiss();
            p.on(w);
            draw();
        }).setNegativeButton(T.t("Cancel"), null).show();
    }

    // ------------------------------------------------------------------ the page

    private void draw() {
        int y = scroll.getScrollY();
        // the title and the search box stay put (typing keeps the keyboard); only the settings below are redrawn
        if (search == null || search.getParent() != body) {
            body.removeAllViews();
            header();
        } else {
            int keep = body.indexOfChild(search) + 1;
            body.removeViews(keep, body.getChildCount() - keep);
        }
        drawn.clear();
        sectionTitle = "";

        // ── General
        section(SEC_GENERAL, "settings", T.t("General"));
        String[] eng = new String[BrowserPrefs.ENGINES.length];
        for (int i = 0; i < eng.length; i++) eng[i] = BrowserPrefs.ENGINES[i][0];
        row(T.t("Search engine"), T.t("Used when you type words in the address bar"), eng[BrowserPrefs.engine()],
                v -> choose(T.t("Search engine"), eng, BrowserPrefs.engine(), i -> Store.putInt("b_engine", i)));
        String home = BrowserPrefs.homeUrl();
        row(T.t("Home page"), T.t("What the house button and new tabs open"), home.isEmpty() ? T.t("ZH Play start page") : home, v -> homeDialog());
        final int[] zooms = {75, 90, 100, 115, 130, 150, 175, 200};
        String[] zn = new String[zooms.length];
        int zs = 2;
        for (int i = 0; i < zooms.length; i++) {
            zn[i] = zooms[i] + " %";
            if (zooms[i] == BrowserPrefs.textZoom()) zs = i;
        }
        row(T.t("Text size"), T.t("Bigger or smaller text on every page"), BrowserPrefs.textZoom() + " %",
                v -> choose(T.t("Text size"), zn, -1, i -> Store.putInt("b_textzoom", zooms[i])));
        toggle(T.t("Desktop site"), T.t("Ask sites for their computer version"), "b_desktop", false, null);
        toggle(T.t("Restore tabs"), T.t("Open the last tabs again when the browser starts"), "b_restore", true, null);
        toggle(T.t("Background play"), T.t("Keep page audio / video playing with the screen off"), "b_bgplay", true, null);
        toggle("📺 " + T.t("Site Cast buttons → ZH Play TV"), T.t("A website's own Cast button sends the video to your ZH Play TV (applies to new tabs)"), "b_cast", true, null);
        toggle("📡 " + T.t("Send site videos through this phone"), T.t("For sites the TV can't open by itself (\"cannot play\"): the phone fetches the video like the browser and passes it to the TV. Keep ZH Play open on the phone while watching."), "b_relay", true, null);
        toggle(T.t("Page equalizer"), T.t("Music equalizer on page sound"), "b_eq", true, null);
        toggle(T.t("Pull to refresh"), T.t("Pull down at the top of a page to reload it"), "b_pull", true, null);
        toggle(T.t("Voice search button"), T.t("Microphone in the address bar (opens again to apply)"), "b_mic", true, null);
        final String[] lc = new String[BrowserTools.LANGS.length], ln = new String[BrowserTools.LANGS.length];
        int ls = -1;
        for (int i = 0; i < lc.length; i++) {
            lc[i] = BrowserTools.LANGS[i][0];
            ln[i] = BrowserTools.LANGS[i][1];
            if (lc[i].equalsIgnoreCase(BrowserTools.translateLang())) ls = i;
        }
        final int ls0 = ls;
        toggle(T.t("Swipe to change tab"), T.t("Swipe the address bar left or right"), "b_swipe_tabs", true, null);
        row(T.t("Open links in apps"), T.t("YouTube, Instagram, Maps… when the app is installed"),
                T.t(new String[]{"Ask", "Always", "Never"}[Math.max(0, Math.min(2, BrowserExtras.appsMode()))]),
                v -> choose(T.t("Open links in apps"), new String[]{T.t("Ask"), T.t("Always"), T.t("Never")}, BrowserExtras.appsMode(),
                        i -> Store.putInt("b_apps", i)));
        row(T.t("Night light"), T.t("Warm colour over pages — easier on the eyes at night"),
                BrowserExtras.nightOn() ? BrowserExtras.nightLevel() + " %" : T.t("Off"), v -> BrowserExtras.nightDialog(this, this::draw));
        row(T.t("Images"), T.t("Block pictures to save data and load faster"), BrowserExtras.imagesLabel(),
                v -> choose(T.t("Images"), new String[]{T.t("Always show"), T.t("Block on mobile data"), T.t("Never load")},
                        BrowserExtras.imagesMode(), i -> Store.putInt("b_img", i)));
        toggle(T.t("Data saver"), T.t("On mobile data: no images, and asks sites for lighter pages"), "b_saver", false, null);
        row(T.t("Translate pages into"), T.t("Menu → Translate page"), BrowserTools.langName(BrowserTools.translateLang()),
                v -> choose(T.t("Translate pages into"), ln, ls0, i -> Store.putStr("b_tr_lang", lc[i])));

        // ── Privacy & security
        section(SEC_PRIVACY, "shield", T.t("Privacy & security"));
        String[] ck = {T.t("Allow all cookies"), T.t("Block third-party cookies"), T.t("Block all cookies (many sites won't log in)")};
        row(T.t("Cookies"), T.t("Small files sites keep to remember you"), ck[BrowserPrefs.cookies()].replaceAll(" \\(.*", ""),
                v -> choose(T.t("Cookies"), ck, BrowserPrefs.cookies(), i -> Store.putInt("b_cookies", i)));
        toggle(T.t("Do Not Track"), T.t("Ask sites not to track you (sites may ignore it)"), "b_dnt", false, null);
        toggle(T.t("JavaScript"), T.t("Most sites need it — switch off only for problem pages"), "b_js", true, null);
        toggle(T.t("Pop-ups & new windows"), T.t("Let sites open new windows"), "b_popups", true, null);
        if (android.os.Build.VERSION.SDK_INT >= 26)
            toggle(T.t("Safe Browsing"), T.t("Warn about dangerous and deceptive sites"), "b_safe", true, null);
        row(T.t("Clear browsing data…"), T.t("History, cookies, cached files, site permissions, downloads list"), null, v -> clearDialog());

        // ── Site settings
        section(SEC_SITES, "globe", T.t("Site settings"));
        row(T.t("Permissions per site"), T.t("Location, camera, microphone, notifications, pop-ups, autoplay…"),
                String.valueOf(SiteSettings.sites().size()), v -> SiteSettings.showAll(this, null));
        row(T.t("Cookies & data per site"), T.t("See sites you visited and clear one site's cookies and storage"), null, v -> sitesData());
        row(T.t("Reset all site permissions"), T.t("Every site asks again"), null, v -> new UiDialog(this)
                .setTitle(T.t("Reset all site permissions?"))
                .setPositiveButton(T.t("Reset"), (d, w) -> {
                    for (String h : new ArrayList<>(SiteSettings.sites())) SiteSettings.reset(h);
                    UiKit.makeToast(this, T.t("Done"), Toast.LENGTH_SHORT).show();
                    draw();
                }).setNegativeButton(T.t("Cancel"), null).show());

        // ── History & bookmarks
        section(SEC_HISTORY, "clock", T.t("History & bookmarks"));
        row(T.t("History"), T.t("Search, open or delete pages you visited"), String.valueOf(BrowserData.history().size()), v -> library(0));
        row(T.t("Bookmarks"), T.t("Edit, delete or open your bookmarks"), String.valueOf(BrowserData.bookmarks().size()), v -> library(1));
        row(T.t("Clear history…"), T.t("Last hour, today, last 7 days, last 4 weeks or all"), null, v -> clearHistoryRange());
        row(T.t("Bookmark folders"), T.t("In Bookmarks: + Folder; hold a bookmark → Move to folder"), String.valueOf(BrowserData.folders().size()), v -> library(1));
        row(T.t("Import bookmarks"), T.t("A bookmarks .html file from Chrome, Firefox, Edge, Brave…"), null, v -> libraryAction("import"));
        row(T.t("Export bookmarks"), T.t("Save as bookmarks .html — opens in any browser"), null, v -> libraryAction("export"));

        // ── Downloads
        section(SEC_DOWNLOADS, "download", T.t("Downloads"));
        row(T.t("Downloads"), T.t("Open, share, retry, delete each download"), null, v -> BrowserDownloads.show(this));
        toggle(T.t("Ask before downloading"), T.t("Shows the file and lets you change its name"), "b_dl_ask", true, null);
        row(T.t("Save to"), T.t("Where files go"), BrowserPrefs.folderLabel(), v -> choose(T.t("Save to"),
                new String[]{"Downloads/" + BrowserDownloads.FOLDER, "Downloads"}, BrowserPrefs.ownFolder() ? 0 : 1,
                i -> Store.putBool("b_dl_own", i == 0)));
        toggle(T.t("Wi-Fi only"), T.t("Big downloads wait for Wi-Fi (no mobile data)"), "b_dl_wifi", false, null);

        // ── Passwords
        section(SEC_PASSWORDS, "key-round", T.t("Passwords"));
        row(T.t("Saved passwords"), T.t("See, copy, add or delete — fingerprint protected"), BrowserPasswords.all().size() + "",
                v -> BrowserPasswords.manager(this));
        toggle(T.t("Offer to save passwords"), T.t("Encrypted with this phone's key store; never in backups"), "b_pw_on", true, null);
        toggle(T.t("Fingerprint before filling"), T.t("Ask for fingerprint, face or screen lock to fill a password"), "b_pw_auth", true, null);

        // ── Advanced: user scripts, sync with the TV
        section(SEC_ADVANCED, "code", T.t("Advanced"));
        row(T.t("User scripts & styles"), T.t("Your own JavaScript / CSS on the sites you choose; installs .user.js links"),
                String.valueOf(BrowserScripts.all().size()), v -> BrowserScripts.manager(this, null, this::draw));
        toggle(T.t("Run user scripts"), T.t("Switch all of them off at once"), "b_scripts_on", true, null);
        if (!Ui.isTv(this)) {
            row(T.t("Sync with TV"), T.t("Bookmarks, folders, user scripts and open tabs with the paired TV"),
                    BrowserSync.canSync() ? Store.getStr("last_tv", "") : T.t("No TV paired"),
                    v -> BrowserSync.panel(this, u -> {
                        setResult(RESULT_OK, new Intent().putExtra(BrowserLibraryActivity.RESULT_URL, u)
                                .putExtra(BrowserLibraryActivity.RESULT_NEW_TAB, true));
                        finish();
                    }));
            toggle(T.t("Automatic sync with TV"), T.t("Both ways when you leave the browser (at most every 10 minutes)"), "b_sync_auto", false, null);
        } else {
            TextView si = text(13, Ui.DIM, false);
            si.setText(T.t("Sync with the phone: on the phone open ZH Browser → Browser settings → Advanced → Sync with TV."));
            si.setPadding(dp(12), dp(10), dp(12), dp(10));
            card.addView(si);
        }

        // ── Private tabs
        section(SEC_PRIVATE, "eye-off", T.t("Private tabs"));
        TextView pi = text(13, Ui.TEXT, false);
        pi.setText(BrowserPrefs.isolationSupported()
                ? T.t("Private tabs keep no history, no cache and are never restored. They have their own cookies and logins, separate from normal tabs, and everything is deleted when the last private tab closes.")
                : T.t("Private tabs keep no history, no cache and are never restored. On this device they share cookies with normal tabs — update \"Android System WebView\" from the Play Store for fully separate private tabs."));
        pi.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.addView(pi);
        // Lock: its own PIN or pattern, or the phone's screen lock (PrivLock)
        row(T.t("Lock private tabs"), T.t("Ask for a PIN, pattern or fingerprint when you come back to private tabs"),
                T.t(PrivLock.on() ? "On" : "Off"), v -> {
                    if (PrivLock.on()) PrivLock.turnOff(this, this::draw);
                    else PrivLock.setup(this, this::draw);
                });
        if (PrivLock.on()) {
            row(T.t("Lock type"), T.t("Set or change the PIN / pattern"), PrivLock.label(this), v -> PrivLock.setup(this, this::draw));
            final int[] secs = {0, 5, 60, 300, 1800};
            final String[] sn = {T.t("Right away"), T.t("After 5 seconds"), T.t("After 1 minute"), T.t("After 5 minutes"), T.t("After 30 minutes")};
            int cur = 1;
            for (int i = 0; i < secs.length; i++) if (secs[i] == PrivLock.after()) cur = i;
            row(T.t("Lock after leaving the browser"), null, sn[cur],
                    v -> choose(T.t("Lock after leaving the browser"), sn, indexOfAfter(secs),
                            i -> Store.putInt("b_priv_lock_after", secs[i])));
            if (!PrivLock.PHONE.equals(PrivLock.type()))
                toggle(T.t("Fingerprint also unlocks"), T.t("Besides the PIN / pattern (uses the phone's screen lock)"), "b_priv_lock_bio", true, null);
        }
        toggle(T.t("Block screenshots in private tabs"), T.t("Also hides them in the recent apps screen"), "b_priv_secure", true, null);
        toggle(T.t("Private mode for all tabs"), T.t("No history for any tab while on (the older private switch)"), "b_private", false, null);

        // ── Clear on exit
        section(SEC_EXIT, "trash", T.t("Clear when leaving the browser"));
        toggle(T.t("History"), null, "b_exit_hist", false, null);
        toggle(T.t("Cookies & site data"), T.t("Logs you out of sites each time"), "b_exit_cookies", false, null);
        toggle(T.t("Cached files"), null, "b_exit_cache", false, null);
        toggle(T.t("Open tabs"), T.t("Start with a fresh tab next time"), "b_exit_tabs", false, null);
        // ── Reset (keeps bookmarks, history, passwords…)
        section(SEC_RESET, "refresh-cw", T.t("Reset"));
        row(T.t("Reset browser settings"), T.t("Back to how the browser came — bookmarks, history and passwords are kept"), null, v -> resetDialog());

        applyFilter();
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    // ------------------------------------------------------------------ dialogs

    private void homeDialog() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        e.setHint("https://…");
        e.setText(BrowserPrefs.homeUrl());
        new UiDialog(this).setTitle(T.t("Home page")).setView(e)
                .setPositiveButton(T.t("Use this address"), (d, w) -> {
                    String u = e.getText().toString().trim();
                    if (!u.isEmpty() && !u.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) u = "https://" + u;
                    Store.putStr("b_home", u);
                    draw();
                })
                .setNeutralButton(T.t("ZH Play start page"), (d, w) -> {
                    Store.putStr("b_home", "");
                    draw();
                })
                .setNegativeButton(T.t("Cancel"), null).show();
    }

    private static final long HOUR = 3600_000L;

    /** Every switch / choice of the browser (not your data). Removed = back to its default. */
    static final String[] SETTING_KEYS = {
            "b_apps", "b_audio", "b_bgplay", "b_cookies", "b_dark", "b_desktop", "b_dl_ask", "b_dl_own", "b_dl_wifi", "b_dnt",
            "b_engine", "b_eq", "b_exit_cache", "b_exit_cookies", "b_exit_hist", "b_exit_tabs", "b_home", "b_img", "b_js", "b_mic",
            "b_night", "b_night_lvl", "b_pip", "b_popups", "b_priv_secure", "b_private", "b_reader_size", "b_reader_theme",
            "b_restore", "b_safe", "b_saver", "b_scripts_on", "b_swipe_tabs", "b_sync_auto", "b_tab_groups", "b_textzoom",
            "b_tr_lang", "b_appmode", "shield_on", "shield_yt", "shield_off", "af_pause", "af_resume"};
    static final String[] LOOK_KEYS = {"bl_accent", "bl_anim", "bl_bg", "bl_blur", "bl_custom_grad", "bl_dim", "bl_engine", "bl_glass",
            "bl_show_clock", "bl_show_recent", "bl_show_shortcuts", "bl_show_stats"};

    /** Reset: settings back to default. Bookmarks, history, saved passwords, saved pages, downloads, user scripts,
     *  open tabs and the private-tabs lock are never touched. */
    private void resetDialog() {
        final String[] items = {T.t("Browser settings (search engine, home page, text size, every switch)"),
                T.t("Site permissions & autoplay (every site asks again)"),
                T.t("Cached pictures and files"),
                T.t("Start page look (background, colours)"),
                T.t("Cookies and site data (logs you out of sites)")};
        final boolean[] on = {true, true, true, false, false};
        new UiDialog(this).setTitle(T.t("Reset browser settings"))
                .setMultiChoiceItems(items, on, (d, w, c) -> on[w] = c)
                .setPositiveButton(T.t("Reset"), (d, w) -> {
                    if (on[0]) for (String k : SETTING_KEYS) Store.remove(k);
                    if (on[1]) for (String h : new ArrayList<>(SiteSettings.sites())) SiteSettings.reset(h);
                    if (on[2]) {
                        try {
                            new android.webkit.WebView(this).clearCache(true);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (on[3]) for (String k : LOOK_KEYS) Store.remove(k);
                    if (on[4]) {
                        android.webkit.CookieManager.getInstance().removeAllCookies(null);
                        android.webkit.CookieManager.getInstance().flush();
                        android.webkit.WebStorage.getInstance().deleteAllData();
                    }
                    new UiDialog(this).setTitle(T.t("Browser settings reset"))
                            .setMessage(T.t("Kept: bookmarks, history, saved passwords, saved pages, downloads, user scripts, open tabs and the private tabs lock.")
                                    + "\n\n" + T.t("Reload open pages to use the new settings."))
                            .setPositiveButton(T.t("OK"), null).show();
                    draw();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void clearDialog() {
        final String[] ranges = {T.t("Last hour"), T.t("Last 24 hours"), T.t("Last 7 days"), T.t("Last 4 weeks"), T.t("All time")};
        final long[] since = {HOUR, 24 * HOUR, 7 * 24 * HOUR, 28 * 24 * HOUR, Long.MAX_VALUE};
        choose(T.t("Clear browsing data — time range"), ranges, 4, r -> {
            final String[] items = {T.t("Browsing history"), T.t("Cookies and site data (logs you out)"), T.t("Cached pictures and files"),
                    T.t("Site permissions"), T.t("Downloads list (files stay)")};
            final boolean[] on = {true, false, true, false, false};
            new UiDialog(this).setTitle(T.t("Clear") + " — " + ranges[r])
                    .setMultiChoiceItems(items, on, (d, w, c) -> on[w] = c)
                    .setPositiveButton(T.t("Clear"), (d, w) -> {
                        if (on[0]) {
                            if (since[r] == Long.MAX_VALUE) BrowserData.clearHistory();
                            else BrowserData.clearSince(System.currentTimeMillis() - since[r]);
                        }
                        if (on[1]) {                              // (cookies have no dates: all of them)
                            android.webkit.CookieManager.getInstance().removeAllCookies(null);
                            android.webkit.CookieManager.getInstance().flush();
                            android.webkit.WebStorage.getInstance().deleteAllData();
                        }
                        if (on[2]) {
                            try {
                                new android.webkit.WebView(this).clearCache(true);
                            } catch (Throwable ignored) {
                            }
                        }
                        if (on[3]) for (String h : new ArrayList<>(SiteSettings.sites())) SiteSettings.reset(h);
                        if (on[4]) Store.putStr("b_dl_ids", "[]");
                        UiKit.makeToast(this, T.t("Cleared"), Toast.LENGTH_SHORT).show();
                        draw();
                    }).setNegativeButton(T.t("Cancel"), null).show();
        });
    }

    private void clearHistoryRange() {
        final String[] ranges = {T.t("Last hour"), T.t("Last 24 hours"), T.t("Last 7 days"), T.t("Last 4 weeks"), T.t("All time")};
        final long[] since = {HOUR, 24 * HOUR, 7 * 24 * HOUR, 28 * 24 * HOUR, Long.MAX_VALUE};
        choose(T.t("Clear history"), ranges, -1, r -> {
            if (since[r] == Long.MAX_VALUE) BrowserData.clearHistory();
            else BrowserData.clearSince(System.currentTimeMillis() - since[r]);
            UiKit.makeToast(this, T.t("History cleared") + " — " + ranges[r], Toast.LENGTH_SHORT).show();
        });
    }

    /** Sites you visited (and sites with permissions): clear one site's cookies & storage. */
    private void sitesData() {
        Set<String> hosts = new LinkedHashSet<>();
        for (BrowserData.Entry e : BrowserData.history()) {
            String h = BrowserData.host(e.url);
            if (h != null && !h.isEmpty()) hosts.add(h);
        }
        hosts.addAll(SiteSettings.sites());
        final List<String> l = new ArrayList<>(hosts);
        if (l.isEmpty()) {
            UiKit.makeToast(this, T.t("No sites yet"), Toast.LENGTH_SHORT).show();
            return;
        }
        new UiDialog(this).setTitle(T.t("Cookies & data per site"))
                .setItems(l.toArray(new String[0]), (d, w) -> {
                    final String h = l.get(w);
                    new UiDialog(this).setTitle(h)
                            .setItems(new String[]{T.t("Clear cookies & site data"), T.t("Permissions for this site"), T.t("Delete this site's history")},
                                    (d2, w2) -> {
                                        if (w2 == 0) {
                                            SiteSettings.clearData(h);
                                            UiKit.makeToast(this, T.t("Cleared") + ": " + h, Toast.LENGTH_SHORT).show();
                                        } else if (w2 == 1) SiteSettings.show(this, h, null);
                                        else {
                                            List<String> urls = new ArrayList<>();
                                            for (BrowserData.Entry e : BrowserData.history())
                                                if (h.equals(BrowserData.host(e.url))) urls.add(e.url);
                                            BrowserData.deleteHistory(urls);
                                            UiKit.makeToast(this, T.t("Deleted") + ": " + urls.size(), Toast.LENGTH_SHORT).show();
                                        }
                                    }).show();
                }).setNegativeButton(T.t("Close"), null).show();
    }

    // ------------------------------------------------------------------ history / bookmarks (open a page → back to the browser)

    private void libraryAction(String action) {
        startActivityForResult(new Intent(this, BrowserLibraryActivity.class).putExtra(BrowserLibraryActivity.EXTRA_TAB, 1)
                .putExtra(BrowserLibraryActivity.EXTRA_ACTION, action), REQ_LIBRARY);
    }

    private void library(int tab) {
        startActivityForResult(new Intent(this, BrowserLibraryActivity.class).putExtra(BrowserLibraryActivity.EXTRA_TAB, tab), REQ_LIBRARY);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (BrowserPasswords.onResult(req, res)) return;          // fingerprint / screen lock answer
        if (req == REQ_LIBRARY && res == RESULT_OK && data != null && data.getStringExtra(BrowserLibraryActivity.RESULT_URL) != null) {
            setResult(RESULT_OK, data);                           // the browser opens the page
            finish();
            return;
        }
        draw();
    }
}
