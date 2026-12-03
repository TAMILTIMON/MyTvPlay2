package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ZH Browser convenience: recently closed tabs, tab groups, open links in apps, images / data saver, night light.
 */
final class BrowserExtras {
    private BrowserExtras() {
    }

    // ================================================================== recently closed tabs

    static void closed(String title, String url) {
        if (url == null || !url.startsWith("http")) return;
        try {
            JSONArray a = new JSONArray(Store.getStr("b_closed", "[]")), out = new JSONArray();
            out.put(new JSONObject().put("t", title == null || title.isEmpty() ? url : title).put("u", url).put("w", System.currentTimeMillis()));
            for (int i = 0; i < a.length() && out.length() < 25; i++) {
                if (!a.getJSONObject(i).optString("u").equals(url)) out.put(a.getJSONObject(i));
            }
            Store.putStr("b_closed", out.toString());
        } catch (Exception ignored) {
        }
    }

    /** [title, url] newest first. */
    static List<String[]> closedList() {
        List<String[]> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Store.getStr("b_closed", "[]"));
            for (int i = 0; i < a.length(); i++) l.add(new String[]{a.getJSONObject(i).optString("t"), a.getJSONObject(i).optString("u")});
        } catch (Exception ignored) {
        }
        return l;
    }

    static void forgetClosed(String url) {
        try {
            JSONArray a = new JSONArray(Store.getStr("b_closed", "[]")), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).optString("u").equals(url)) out.put(a.getJSONObject(i));
            Store.putStr("b_closed", out.toString());
        } catch (Exception ignored) {
        }
    }

    interface Open {
        void url(String u);
    }

    static void recentlyClosed(final Activity a, final Open open) {
        final List<String[]> l = closedList();
        if (l.isEmpty()) {
            UiKit.makeToast(a, T.t("No recently closed tabs"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String[] n = new String[l.size()];
        for (int i = 0; i < n.length; i++) n[i] = l.get(i)[0] + "\n" + BrowserData.host(l.get(i)[1]);
        new UiDialog(a).setTitle(T.t("Recently closed tabs")).setItems(n, (d, w) -> {
            forgetClosed(l.get(w)[1]);
            open.url(l.get(w)[1]);
        }).setNeutralButton(T.t("Clear list"), (d, w) -> Store.putStr("b_closed", "[]"))
                .setNegativeButton(T.t("Close"), null).show();
    }

    // ================================================================== tab groups

    static final int[] GROUP_COLORS = {0xFF7C5CFF, 0xFF22C55E, 0xFFF59E0B, 0xFFEF4444, 0xFF06B6D4, 0xFFEC4899, 0xFF84CC16, 0xFF3B82F6};

    static int groupColor(String g) {
        return g == null ? 0 : GROUP_COLORS[(g.hashCode() & 0x7fffffff) % GROUP_COLORS.length];
    }

    // ================================================================== open links in apps

    static final int APPS_ASK = 0, APPS_ALWAYS = 1, APPS_NEVER = 2;

    static int appsMode() {
        return Store.getInt("b_apps", APPS_ASK);
    }

    private static Set<String> browsers;
    private static final Map<String, String[]> appCache = new HashMap<>();

    /** The installed app (not a browser) that opens this link: {package, app name}, or null. */
    static String[] appFor(Context c, String url) {
        if (url == null || !url.startsWith("http")) return null;
        String host = BrowserData.host(url);
        if (appCache.containsKey(host)) return appCache.get(host);
        String[] r = null;
        try {
            PackageManager pm = c.getPackageManager();
            if (browsers == null) {
                browsers = new HashSet<>();
                for (ResolveInfo ri : pm.queryIntentActivities(view("https://zhplay-check.example/"), 0)) browsers.add(ri.activityInfo.packageName);
            }
            for (ResolveInfo ri : pm.queryIntentActivities(view(url), 0)) {
                String p = ri.activityInfo.packageName;
                if (browsers.contains(p) || p.equals(c.getPackageName())) continue;
                r = new String[]{p, String.valueOf(ri.loadLabel(pm))};
                break;
            }
        } catch (Throwable ignored) {
        }
        appCache.put(host, r);
        return r;
    }

    static Intent view(String url) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
    }

    static boolean openInApp(Activity a, String url, String pkg) {
        try {
            a.startActivity(view(url).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ================================================================== images / data saver

    static final int IMG_SHOW = 0, IMG_MOBILE = 1, IMG_BLOCK = 2;

    static int imagesMode() {
        return Store.getInt("b_img", IMG_SHOW);
    }

    static boolean dataSaver() {
        return Store.getBool("b_saver", false);
    }

    static boolean onMobileData(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean blockImages(Context c) {
        int m = imagesMode();
        return m == IMG_BLOCK || ((m == IMG_MOBILE || dataSaver()) && onMobileData(c));
    }

    static String imagesLabel() {
        return T.t(new String[]{"Always show", "Block on mobile data", "Never load"}[Math.max(0, Math.min(2, imagesMode()))]);
    }

    // ================================================================== night light

    static boolean nightOn() {
        return Store.getBool("b_night", false);
    }

    static int nightLevel() {
        return Store.getInt("b_night_lvl", 30);         // 10 … 60 %
    }

    private static final Map<Activity, ColorDrawable> NIGHT = new HashMap<>();

    /** A warm amber layer over the whole browser screen (it doesn't catch touches). */
    static void applyNight(final Activity a) {
        final View decor = a.getWindow().getDecorView();
        ColorDrawable d = NIGHT.get(a);
        if (!nightOn()) {
            if (d != null) {
                decor.getOverlay().remove(d);
                NIGHT.remove(a);
            }
            return;
        }
        int alpha = Math.round(Math.max(10, Math.min(60, nightLevel())) * 2.55f);
        if (d == null) {
            d = new ColorDrawable();
            NIGHT.put(a, d);
            final ColorDrawable fd = d;
            decor.getOverlay().add(d);
            decor.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fd.setBounds(0, 0, r - l, b - t));
        }
        d.setColor((alpha << 24) | 0xFF8A00);
        d.setBounds(0, 0, Math.max(decor.getWidth(), 1), Math.max(decor.getHeight(), 1));
        decor.invalidate();
    }

    static void forget(Activity a) {
        NIGHT.remove(a);
    }

    static void nightDialog(final Activity a) {
        nightDialog(a, null);
    }

    static void nightDialog(final Activity a, final Runnable after) {
        final int[] lv = {10, 20, 30, 40, 50, 60};
        String[] n = new String[lv.length + 1];
        n[0] = T.t("Off");
        int sel = 0;
        for (int i = 0; i < lv.length; i++) {
            n[i + 1] = T.t("Warm") + " " + lv[i] + " %";
            if (nightOn() && nightLevel() == lv[i]) sel = i + 1;
        }
        new UiDialog(a).setTitle(T.t("Night light")).setSingleChoiceItems(n, sel, (d, w) -> {
            d.dismiss();
            Store.putBool("b_night", w > 0);
            if (w > 0) Store.putInt("b_night_lvl", lv[w - 1]);
            applyNight(a);
            if (after != null) after.run();
        }).setNegativeButton(T.t("Close"), null).show();
    }
}
