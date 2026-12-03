package com.mytv.player;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ZH Browser user scripts and custom styles (like Tampermonkey / Stylus): your own JavaScript or CSS on the sites you choose.
 * Also installs ".user.js" scripts from a link (their @name / @match / @include lines are read).
 */
final class BrowserScripts {
    private BrowserScripts() {
    }

    static final String KEY = "b_scripts";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static final class Script {
        String name = "", sites = "*", code = "";
        boolean css, on = true, early;                         // early: CSS goes in while the page is still loading

        JSONObject json() throws Exception {
            return new JSONObject().put("n", name).put("s", sites).put("c", code).put("css", css).put("on", on).put("e", early);
        }

        static Script from(JSONObject o) {
            Script s = new Script();
            s.name = o.optString("n");
            s.sites = o.optString("s", "*");
            s.code = o.optString("c");
            s.css = o.optBoolean("css");
            s.on = o.optBoolean("on", true);
            s.early = o.optBoolean("e", s.css);
            return s;
        }

        /** Sites: "*" = all, or a list like "youtube.com, *.example.org, news.*". */
        boolean matches(String host) {
            if (host == null || host.isEmpty()) return false;
            host = host.toLowerCase(Locale.ROOT);
            for (String p : sites.toLowerCase(Locale.ROOT).split("[,\\s]+")) {
                p = p.trim().replaceFirst("^\\*?://", "").replaceFirst("/.*$", "");
                if (p.isEmpty()) continue;
                if (p.equals("*")) return true;
                if (p.startsWith("*.")) p = p.substring(2);
                if (p.contains("*")) {
                    if (host.matches(p.replace(".", "\\.").replace("*", ".*"))) return true;
                } else if (host.equals(p) || host.endsWith("." + p)) return true;
            }
            return false;
        }
    }

    static List<Script> all() {
        List<Script> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Store.getStr(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) l.add(Script.from(a.getJSONObject(i)));
        } catch (Exception ignored) {
        }
        return l;
    }

    static void save(List<Script> l) {
        JSONArray a = new JSONArray();
        try {
            for (Script s : l) a.put(s.json());
        } catch (Exception ignored) {
        }
        Store.putStr(KEY, a.toString());
    }

    static boolean any() {
        return !"[]".equals(Store.getStr(KEY, "[]")) && Store.getBool("b_scripts_on", true);
    }

    // ================================================================== running them

    private static String styleJs(int i, String css) {
        return "(function(){var id='zh-user-css-" + i + "';if(document.getElementById(id))return;var s=document.createElement('style');s.id=id;"
                + "s.textContent=" + JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(s);})()";
    }

    private static String scriptJs(int i, String code) {
        return "(function(){if(window['__zhus" + i + "'])return;window['__zhus" + i + "']=1;" + GM + "try{\n" + code + "\n}catch(e){console.error('ZH user script: '+e);}})()";
    }

    /** The common Tampermonkey helpers, so most .user.js scripts run. */
    private static final String GM = "var unsafeWindow=window,GM_info={script:{name:'ZH'}};"
            + "function GM_addStyle(c){var s=document.createElement('style');s.textContent=c;(document.head||document.documentElement).appendChild(s);return s;}"
            + "function GM_setValue(k,v){try{localStorage.setItem('zhgm_'+k,JSON.stringify(v));}catch(e){}}"
            + "function GM_getValue(k,d){try{var v=localStorage.getItem('zhgm_'+k);return v==null?d:JSON.parse(v);}catch(e){return d;}}"
            + "function GM_deleteValue(k){try{localStorage.removeItem('zhgm_'+k);}catch(e){}}"
            + "function GM_openInTab(u){window.open(u,'_blank');}function GM_log(m){console.log(m);}"
            + "function GM_setClipboard(t){try{navigator.clipboard.writeText(t);}catch(e){}}";

    /** early = page still loading (styles only); otherwise page finished (styles and scripts). */
    static void run(WebView w, String host, boolean early) {
        if (!any()) return;
        List<Script> l = all();
        for (int i = 0; i < l.size(); i++) {
            Script s = l.get(i);
            if (!s.on || !s.matches(host)) continue;
            if (s.css) w.evaluateJavascript(styleJs(i, s.code), null);
            else if (!early) w.evaluateJavascript(scriptJs(i, s.code), null);
        }
    }

    static int countFor(String host) {
        int n = 0;
        if (!Store.getBool("b_scripts_on", true)) return 0;
        for (Script s : all()) if (s.on && s.matches(host)) n++;
        return n;
    }

    // ================================================================== ready-made ones

    static final String[][] TEMPLATES = {
            {"Hide cookie & consent pop-ups", "*", "css",
                    "[id*=cookie i][class*=banner i],[class*=cookie-banner i],[id*=consent i],[class*=consent i][class*=banner i],"
                            + "#onetrust-banner-sdk,#CybotCookiebotDialog,.fc-consent-root,.qc-cmp2-container{display:none!important}"
                            + "html,body{overflow:auto!important}"},
            {"Bigger, easier text", "*", "css", "p,li,article{font-size:1.12em!important;line-height:1.65!important}"},
            {"Allow copy, select & right-click", "*", "js",
                    "['copy','cut','paste','selectstart','contextmenu','mousedown'].forEach(function(t){document.addEventListener(t,function(e){e.stopPropagation();},true);});"
                            + "var s=document.createElement('style');s.textContent='*{user-select:text!important;-webkit-user-select:text!important}';document.documentElement.appendChild(s);"},
            {"Hide sticky headers & footers", "*", "js",
                    "document.querySelectorAll('body *').forEach(function(e){var p=getComputedStyle(e).position;if((p=='fixed'||p=='sticky')&&e.offsetHeight<window.innerHeight*0.4&&!e.querySelector('video'))e.style.setProperty('display','none','important');});"},
            {"Grayscale pages", "*", "css", "html{filter:grayscale(1)!important}"},
    };

    // ================================================================== the screen

    interface After {
        void done();
    }

    static void manager(final Activity a, final String host, final After after) {
        final List<Script> l = all();
        List<String> items = new ArrayList<>();
        boolean master = Store.getBool("b_scripts_on", true);
        items.add(T.t(master ? "All scripts: ON — tap to switch off" : "All scripts: OFF — tap to switch on"));
        for (Script s : l) {
            items.add((s.on ? "[on]  " : "[off]  ") + (s.css ? "CSS · " : "JS · ") + s.name + (host != null && s.matches(host) ? "  · " + T.t("this site") : ""));
        }
        items.add("+ " + T.t("New script / style"));
        items.add("+ " + T.t("Ready-made"));
        items.add("+ " + T.t("Install from a link (.user.js)"));
        new UiDialog(a).setTitle(T.t("User scripts & styles") + " · " + l.size()).setItems(items.toArray(new String[0]), (d, w) -> {
            if (w == 0) {
                Store.putBool("b_scripts_on", !Store.getBool("b_scripts_on", true));
                manager(a, host, after);
            } else if (w <= l.size()) one(a, l, w - 1, host, after);
            else if (w == l.size() + 1) edit(a, null, -1, host, after);
            else if (w == l.size() + 2) templates(a, host, after);
            else installFromLink(a, host, after);
        }).setNegativeButton(T.t("Close"), (d, w) -> {
            if (after != null) after.done();
        }).show();
    }

    private static void one(final Activity a, final List<Script> l, final int i, final String host, final After after) {
        final Script s = l.get(i);
        new UiDialog(a).setTitle(s.name).setItems(new String[]{T.t(s.on ? "Switch off" : "Switch on"), T.t("Edit"), T.t("Delete")}, (d, w) -> {
            if (w == 0) {
                s.on = !s.on;
                save(l);
                manager(a, host, after);
            } else if (w == 1) edit(a, s, i, host, after);
            else {
                new UiDialog(a).setTitle(T.t("Delete this script?")).setMessage(s.name).setPositiveButton(T.t("Delete"), (d2, w2) -> {
                    l.remove(i);
                    save(l);
                    manager(a, host, after);
                }).setNegativeButton(T.t("Cancel"), null).show();
            }
        }).show();
    }

    private static EditText field(Activity a, String hint, String val, boolean code) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setText(val);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        if (code) {
            e.setTypeface(Typeface.MONOSPACE);
            e.setTextSize(13);
            e.setMinLines(6);
            e.setMaxLines(14);
            e.setGravity(Gravity.TOP | Gravity.START);
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            e.setHorizontallyScrolling(false);
        } else e.setSingleLine(true);
        return e;
    }

    static void edit(final Activity a, final Script old, final int index, final String host, final After after) {
        final EditText name = field(a, T.t("Name"), old == null ? "" : old.name, false);
        final EditText sites = field(a, T.t("Sites: * for all, or youtube.com, *.example.org"),
                old == null ? (host == null || host.isEmpty() ? "*" : host.replaceFirst("^www\\.", "")) : old.sites, false);
        final EditText code = field(a, T.t("Code"), old == null ? "" : old.code, true);
        final boolean[] css = {old != null && old.css};
        final TextView kind = Ui.text(a, 14, Ui.ACCENT, true);
        kind.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 4));
        kind.setText(T.t("Type") + ": " + (css[0] ? "CSS (style)" : "JavaScript") + "   ⇄");
        kind.setFocusable(true);
        kind.setOnClickListener(v -> {
            css[0] = !css[0];
            kind.setText(T.t("Type") + ": " + (css[0] ? "CSS (style)" : "JavaScript") + "   ⇄");
        });
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 20), Ui.dp(a, 4), Ui.dp(a, 20), 0);
        box.addView(name);
        box.addView(sites);
        box.addView(kind);
        box.addView(code);
        TextView warn = Ui.text(a, 12, Ui.DIM, false);
        warn.setText(T.t("Only add scripts you trust — a script can read everything on the sites it runs on."));
        warn.setPadding(0, Ui.dp(a, 6), 0, 0);
        box.addView(warn);
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        new UiDialog(a).setTitle(T.t(old == null ? "New script / style" : "Edit")).setView(sv)
                .setPositiveButton(T.t("Save"), (d, w) -> {
                    if (code.getText().toString().trim().isEmpty()) return;
                    List<Script> l = all();
                    Script s = new Script();
                    s.name = name.getText().toString().trim().isEmpty() ? T.t("My script") : name.getText().toString().trim();
                    s.sites = sites.getText().toString().trim().isEmpty() ? "*" : sites.getText().toString().trim();
                    s.code = code.getText().toString();
                    s.css = css[0];
                    s.early = css[0];
                    s.on = old == null || old.on;
                    if (index >= 0 && index < l.size()) l.set(index, s);
                    else l.add(s);
                    save(l);
                    UiKit.makeToast(a, "✓ " + T.t("Saved — reload the page to see it"), Toast.LENGTH_SHORT).show();
                    manager(a, host, after);
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private static void templates(final Activity a, final String host, final After after) {
        String[] n = new String[TEMPLATES.length];
        for (int i = 0; i < n.length; i++) n[i] = T.t(TEMPLATES[i][0]) + "  (" + TEMPLATES[i][2].toUpperCase(Locale.ROOT) + ")";
        new UiDialog(a).setTitle(T.t("Ready-made")).setItems(n, (d, w) -> {
            Script s = new Script();
            s.name = T.t(TEMPLATES[w][0]);
            s.sites = TEMPLATES[w][1];
            s.css = "css".equals(TEMPLATES[w][2]);
            s.early = s.css;
            s.code = TEMPLATES[w][3];
            edit(a, s, -1, host, after);                             // shown first, so the sites can be changed
        }).show();
    }

    // ---- .user.js from a link (Greasy Fork, OpenUserJS, GitHub…)

    private static void installFromLink(final Activity a, final String host, final After after) {
        final EditText e = field(a, "https://…/script.user.js", "", false);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(Ui.dp(a, 20), Ui.dp(a, 6), Ui.dp(a, 20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new UiDialog(a).setTitle(T.t("Install from a link")).setView(box).setPositiveButton(T.t("Download"), (d, w) -> {
            String u = e.getText().toString().trim();
            if (u.startsWith("http")) install(a, u, host, after);
        }).setNegativeButton(T.t("Cancel"), null).show();
    }

    static boolean isUserScript(String url) {
        return url != null && url.matches("(?i)^https?://.*\\.user\\.(js|css)(\\?.*)?$");
    }

    static void install(final Activity a, final String url, final String host, final After after) {
        UiKit.makeToast(a, T.t("Downloading the script…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String body = null, err = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(20000);
                c.setInstanceFollowRedirects(true);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] b = new byte[8192];
                    int n;
                    while ((n = in.read(b)) > 0 && bo.size() < 2_000_000) bo.write(b, 0, n);
                    body = bo.toString("UTF-8");
                }
            } catch (Exception ex) {
                err = ex.getMessage();
            }
            final String code = body, fail = err;
            MAIN.post(() -> {
                if (code == null || code.trim().isEmpty()) {
                    UiKit.makeToast(a, T.t("Couldn't download") + (fail == null ? "" : ": " + fail), Toast.LENGTH_LONG).show();
                    return;
                }
                Script s = new Script();
                s.code = code;
                s.css = url.toLowerCase(Locale.ROOT).contains(".user.css");
                s.early = s.css;
                s.name = meta(code, "name");
                if (s.name.isEmpty()) s.name = url.replaceFirst("^.*/", "").replaceFirst("\\.user\\.(js|css).*$", "");
                List<String> sites = new ArrayList<>();
                for (String k : new String[]{"match", "include", "domain"}) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?m)^\\s*//\\s*@" + k + "\\s+(\\S+)").matcher(code);
                    while (m.find()) {
                        String p = m.group(1).replaceFirst("^\\*?://", "").replaceFirst("^https?://", "").replaceFirst("/.*$", "");
                        if (p.equals("*") || p.isEmpty() || p.equals("<all_urls>")) p = "*";
                        if (!sites.contains(p)) sites.add(p);
                    }
                }
                s.sites = sites.isEmpty() ? "*" : android.text.TextUtils.join(", ", sites);
                if (code.contains("GM_") || code.contains("GM.")) {
                    UiKit.makeToast(a, T.t("Note: this script uses Tampermonkey-only features; some parts may not work"), Toast.LENGTH_LONG).show();
                }
                edit(a, s, -1, host, after);                         // shown first: you see the code and the sites
            });
        }).start();
    }

    private static String meta(String code, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?m)^\\s*//\\s*@" + key + "\\s+(.+)$").matcher(code);
        return m.find() ? m.group(1).trim() : "";
    }
}
