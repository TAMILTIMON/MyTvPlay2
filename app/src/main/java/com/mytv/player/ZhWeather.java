package com.mytv.player;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * ZH Home weather: Open-Meteo (free, no key). The place is chosen on the phone (TV wallpaper → Weather city);
 * the TV never shows the place name. Fetched at most every 30 minutes, only while ZH Home is on screen.
 */
final class ZhWeather {
    private ZhWeather() {
    }

    static final String K_LAT = "zh_wx_lat", K_LON = "zh_wx_lon", K_CITY = "zh_wx_city";

    static volatile boolean have;
    static volatile int temp, code;
    static volatile boolean day = true;
    static volatile String sunrise = "", sunset = "";
    private static volatile long fetchedAt;
    private static volatile boolean busy;

    static boolean placeSet() {
        return !Store.getStr(K_LAT, "").isEmpty() && !Store.getStr(K_LON, "").isEmpty();
    }

    /** Refreshes in the background (if due), then runs done on the main thread. */
    static void refresh(final Runnable done) {
        if (!placeSet() || busy || System.currentTimeMillis() - fetchedAt < 30 * 60 * 1000L) return;
        busy = true;
        new Thread(() -> {
            try {
                String u = "https://api.open-meteo.com/v1/forecast?latitude=" + Store.getStr(K_LAT, "") + "&longitude=" + Store.getStr(K_LON, "")
                        + "&current=temperature_2m,weather_code,is_day&daily=sunrise,sunset&timezone=auto&forecast_days=1";
                JSONObject o = new JSONObject(new String(Net.fetch(u, 200_000).data, "UTF-8"));
                JSONObject c = o.getJSONObject("current");
                temp = (int) Math.round(c.getDouble("temperature_2m"));
                code = c.optInt("weather_code");
                day = c.optInt("is_day", 1) == 1;
                JSONObject d = o.optJSONObject("daily");
                if (d != null) {
                    JSONArray sr = d.optJSONArray("sunrise"), ss = d.optJSONArray("sunset");
                    sunrise = sr != null && sr.length() > 0 ? hm(sr.optString(0)) : "";
                    sunset = ss != null && ss.length() > 0 ? hm(ss.optString(0)) : "";
                }
                have = true;
                fetchedAt = System.currentTimeMillis();
                if (done != null) Remote.MAIN.post(done);
            } catch (Throwable ignored) {
                fetchedAt = System.currentTimeMillis() - 25 * 60 * 1000L;     // try again in about 5 minutes
            } finally {
                busy = false;
            }
        }).start();
    }

    /** Place changed on the phone: fetch again at once. */
    static void reset() {
        have = false;
        fetchedAt = 0;
    }

    private static String hm(String iso) {
        int t = iso.indexOf('T');
        return t >= 0 && iso.length() >= t + 6 ? iso.substring(t + 1, t + 6) : "";
    }

    /** WMO weather code → icon. */
    static String icon() {
        int c = code;
        if (c == 0) return day ? "sun" : "moon";
        if (c <= 2) return day ? "cloud-sun" : "cloud";
        if (c == 3) return "cloud";
        if (c == 45 || c == 48) return "cloud-fog";
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return "cloud-snow";
        if (c >= 95) return "cloud-lightning";
        return "cloud-rain";
    }

    static String words() {
        int c = code;
        if (c == 0) return T.t("Clear");
        if (c <= 2) return T.t("Partly cloudy");
        if (c == 3) return T.t("Cloudy");
        if (c == 45 || c == 48) return T.t("Fog");
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return T.t("Snow");
        if (c >= 95) return T.t("Storm");
        if (c >= 51 && c <= 57) return T.t("Drizzle");
        return T.t("Rain");
    }
}
