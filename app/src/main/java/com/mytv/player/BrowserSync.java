package com.mytv.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ZH Browser sync between the phone and the paired TV (same Wi-Fi, or ZH Play cloud when away — the remote's own
 * encrypted connection): bookmarks with their folders, user scripts & styles, and each other's open tabs.
 * Merging only adds — deleting a bookmark on one side doesn't delete it on the other. Passwords never leave the phone.
 */
final class BrowserSync {
    private BrowserSync() {
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ================================================================== both sides: what is shared

    static JSONObject snapshot() throws Exception {
        JSONObject o = new JSONObject();
        o.put("bookmarks", BrowserData.bookmarksJson());
        o.put("folders", new JSONArray(BrowserData.folders()));
        o.put("scripts", new JSONArray(Store.getStr(BrowserScripts.KEY, "[]")));
        JSONArray tabs = new JSONArray();
        for (String[] t : BrowserData.savedTabs()) tabs.put(new JSONObject().put("t", t[0]).put("u", t[1]));
        o.put("tabs", tabs);
        o.put("device", android.os.Build.MODEL);
        return o;
    }

    /** Adds what the other side has. Returns {bookmarks added, scripts added}. */
    static int[] merge(JSONObject o) {
        int b = 0, s = 0;
        if (o == null) return new int[]{0, 0};
        JSONArray bm = o.optJSONArray("bookmarks");
        if (bm != null) b = BrowserData.mergeBookmarks(BrowserData.bookmarksFrom(bm));
        JSONArray f = o.optJSONArray("folders");
        for (int i = 0; f != null && i < f.length(); i++) if (!f.optString(i).isEmpty()) BrowserData.addFolder(f.optString(i));
        JSONArray sc = o.optJSONArray("scripts");
        if (sc != null) {
            List<BrowserScripts.Script> mine = BrowserScripts.all();
            for (int i = 0; i < sc.length(); i++) {
                JSONObject x = sc.optJSONObject(i);
                if (x == null) continue;
                BrowserScripts.Script n = BrowserScripts.Script.from(x);
                boolean have = false;
                for (BrowserScripts.Script m : mine) if (m.name.equals(n.name) && m.code.equals(n.code)) have = true;
                if (!have) {
                    mine.add(n);
                    s++;
                }
            }
            if (s > 0) BrowserScripts.save(mine);
        }
        return new int[]{b, s};
    }

    // ================================================================== TV side: the /bsync request

    static JSONObject handle(Map<String, String> p) throws Exception {
        String act = p.get("act") == null ? "get" : p.get("act");
        JSONObject r = new JSONObject();
        if ("put".equals(act) || "both".equals(act)) {
            int[] n = merge(new JSONObject(p.get("data") == null ? "{}" : p.get("data")));
            r.put("added_bookmarks", n[0]).put("added_scripts", n[1]);
        }
        if (!"put".equals(act)) r.put("data", snapshot());
        r.put("ok", true);
        return r;
    }

    // ================================================================== phone side

    static String tv() {
        return Store.getStr("last_tv", "");
    }

    static boolean canSync() {
        return !tv().isEmpty();
    }

    interface Done {
        void done(String message, JSONObject tvData);
    }

    /** dir: "both", "put" (phone → TV), "get" (TV → phone) or "peek" (just read the TV's tabs). */
    static void run(final String dir, final Done done) {
        final String ip = tv();
        if (ip.isEmpty()) {
            done.done(T.t("Pair a TV first (Remote → Connect)"), null);
            return;
        }
        new Thread(() -> {
            String msg;
            JSONObject tvData = null;
            try {
                Map<String, String> pm = new HashMap<>();
                pm.put("act", dir);
                if ("both".equals(dir) || "put".equals(dir)) pm.put("data", snapshot().toString());
                JSONObject r = TvClient.postDirect(ip, "/bsync", pm);
                if (!r.optBoolean("ok")) throw new Exception(r.optString("msg", T.t("The TV needs the latest ZH Play")));
                int[] got = {0, 0};
                tvData = r.optJSONObject("data");
                if (("both".equals(dir) || "get".equals(dir)) && tvData != null) got = merge(tvData);
                Store.putLong("b_sync_last", System.currentTimeMillis());
                StringBuilder b = new StringBuilder("✓ ");
                if ("both".equals(dir) || "put".equals(dir)) b.append(T.t("TV got")).append(" ").append(r.optInt("added_bookmarks")).append(" ")
                        .append(T.t("bookmarks")).append(", ").append(r.optInt("added_scripts")).append(" ").append(T.t("scripts")).append(". ");
                if ("both".equals(dir) || "get".equals(dir)) b.append(T.t("Phone got")).append(" ").append(got[0]).append(" ").append(T.t("bookmarks"))
                        .append(", ").append(got[1]).append(" ").append(T.t("scripts")).append(".");
                msg = b.toString().trim();
            } catch (TvClient.AuthNeeded e) {
                msg = T.t("The TV asks for its PIN — open the Remote and connect again");
            } catch (Exception e) {
                msg = T.t("Couldn't reach the TV") + ": " + e.getMessage();
            }
            final String m = msg;
            final JSONObject d = tvData;
            MAIN.post(() -> done.done(m, d));
        }).start();
    }

    /** Quiet two-way sync when the phone's browser closes (Browser settings → Sync with TV → Automatic). */
    static void auto() {
        if (!Store.getBool("b_sync_auto", false) || !canSync()) return;
        if (System.currentTimeMillis() - Store.getLong("b_sync_last", 0) < 10 * 60_000L) return;
        run("both", (m, d) -> {
        });
    }

    interface Open {
        void url(String u);
    }

    static void panel(final Activity a, final Open open) {
        if (!canSync()) {
            UiKit.makeToast(a, T.t("Pair a TV first (Remote → Connect)"), Toast.LENGTH_LONG).show();
            return;
        }
        long last = Store.getLong("b_sync_last", 0);
        String[] items = {T.t("Sync now (both ways)"), T.t("Send phone's bookmarks & scripts to the TV"),
                T.t("Get the TV's bookmarks & scripts"), T.t("Open a TV tab on this phone"),
                T.t(Store.getBool("b_sync_auto", false) ? "Automatic sync: ON" : "Automatic sync: OFF")};
        new UiDialog(a).setTitle(T.t("Sync with TV") + (last > 0 ? "  ·  " + android.text.format.DateUtils.getRelativeTimeSpanString(last) : ""))
                .setItems(items, (d, w) -> {
                    if (w == 4) {
                        Store.putBool("b_sync_auto", !Store.getBool("b_sync_auto", false));
                        panel(a, open);
                        return;
                    }
                    if (w == 3) {
                        tvTabs(a, open);
                        return;
                    }
                    UiKit.makeToast(a, T.t("Syncing with the TV…"), Toast.LENGTH_SHORT).show();
                    run(w == 0 ? "both" : w == 1 ? "put" : "get", (m, x) -> UiKit.makeToast(a, m, Toast.LENGTH_LONG).show());
                }).setNegativeButton(T.t("Close"), null).show();
    }

    private static void tvTabs(final Activity a, final Open open) {
        UiKit.makeToast(a, T.t("Asking the TV…"), Toast.LENGTH_SHORT).show();
        run("peek", (m, data) -> {
            JSONArray t = data == null ? null : data.optJSONArray("tabs");
            if (t == null || t.length() == 0) {
                UiKit.makeToast(a, data == null ? m : T.t("No open tabs in the TV's browser"), Toast.LENGTH_LONG).show();
                return;
            }
            final List<String> urls = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (int i = 0; i < t.length(); i++) {
                JSONObject x = t.optJSONObject(i);
                if (x == null) continue;
                urls.add(x.optString("u"));
                names.add((x.optString("t").isEmpty() ? BrowserData.host(x.optString("u")) : x.optString("t")) + "\n" + BrowserData.host(x.optString("u")));
            }
            new UiDialog(a).setTitle(T.t("Tabs open on the TV")).setItems(names.toArray(new String[0]), (d, w) -> open.url(urls.get(w)))
                    .setNegativeButton(T.t("Close"), null).show();
        });
    }
}
