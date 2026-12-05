package com.mytv.player;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 📺 Site videos on the TV "through this phone".
 *
 * Many streaming sites only answer the browser that opened the page: they check the Origin and
 * Referer headers and the site's cookies, and some hide video pieces behind a fake picture header.
 * The TV's player can't send those, so the TV shows "cannot play". Here the phone fetches the
 * stream exactly like ZH Browser does and hands it to the TV over Wi-Fi:
 *
 *   TV  →  http://phone:8080/relay/<id>/<origin>/<path>?<query>  →  phone (+ browser headers)  →  site
 *
 * HLS playlists are rewritten so every playlist, key and piece also goes through the phone.
 * Nothing here depends on the web server library; WebServer only copies the answer out.
 */
final class BrowserRelay {

    private BrowserRelay() {
    }

    /** Headers that the site expects (taken from the page that played the video). */
    private static final class Src {
        final String referer, origin, ua;
        long used = System.currentTimeMillis();

        Src(String referer, String origin, String ua) {
            this.referer = referer;
            this.origin = origin;
            this.ua = ua;
        }
    }

    /** The answer for WebServer. */
    static final class Answer {
        int code = 200;
        String mime = "application/octet-stream";
        InputStream body;
        long length = -1;                      // -1 = unknown (chunked)
        final Map<String, String> headers = new LinkedHashMap<>();
    }

    private static final Map<String, Src> SESSIONS = new LinkedHashMap<>();
    private static final long KEEP_MS = 12L * 3600 * 1000;      // a queued video can start hours later
    private static final SecureRandom RND = new SecureRandom();

    static boolean enabled() {
        return Store.getBool("b_relay", true);
    }

    /**
     * A TV link for this video that goes through the phone.
     * referer/origin: what the page sent when it loaded the video (may be null).
     */
    static String wrap(String url, String referer, String origin, String ua) {
        return wrap(Net.ip(), url, referer, origin, ua);
    }

    static String wrap(String phoneIp, String url, String referer, String origin, String ua) {
        if (url == null || !url.startsWith("http")) return url;
        if (origin == null || origin.isEmpty()) origin = originOf(referer);
        byte[] b = new byte[9];
        RND.nextBytes(b);
        String id = b64(b);
        synchronized (SESSIONS) {
            long now = System.currentTimeMillis();
            for (Iterator<Map.Entry<String, Src>> it = SESSIONS.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Src> e = it.next();
                if (now - e.getValue().used > KEEP_MS || SESSIONS.size() > 60) it.remove();
            }
            SESSIONS.put(id, new Src(referer, origin, ua));
        }
        return "http://" + phoneIp + ":" + RemoteService.PORT + relPath(id, url);
    }

    /**
     * /relay/<id>/u/<b64(full url)>/<file name>. The file name keeps the extension (.m3u8, .ts…) for
     * the TV's player; a different name there is a link relative to the encoded address (DASH pieces).
     */
    static String relPath(String id, String url) {
        return relPath(id, url, "");
    }

    /** suffix: ".ts" / ".m3u8" added for the TV's player when the site's name hides what it is. */
    static String relPath(String id, String url, String suffix) {
        return "/relay/" + id + "/u/" + b64(url.getBytes(Charset.forName("UTF-8"))) + "/" + nameOf(url) + suffix;
    }

    private static final Pattern MEDIA_EXT = Pattern.compile(".*\\.(ts|m4s|mp4|m4v|m4a|aac|mp3|ac3|ec3|webm|mkv|vtt|srt|key|cmfv|cmfa|fmp4)$",
            Pattern.CASE_INSENSITIVE);

    static String nameOf(String url) {
        String p = pathOf(url);
        String n = p.substring(p.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        if (n.length() > 60) n = n.substring(n.length() - 60);
        return n.isEmpty() ? "v" : n;
    }

    /** The site's address for a relay path (decoded path from the web server), or null. */
    static String target(String uri, String query, String[] idOut) {
        if (uri == null || !uri.startsWith("/relay/")) return null;
        String[] p = uri.substring(7).split("/", 4);           // id, "u", token, rest
        if (p.length < 3 || !"u".equals(p[1])) return null;
        String full;
        try {
            full = new String(unb64(p[2]), Charset.forName("UTF-8"));
        } catch (Exception e) {
            return null;
        }
        if (!full.startsWith("http")) return null;
        if (idOut != null) idOut[0] = p[0];
        String rest = p.length > 3 ? p[3] : "";
        String own = nameOf(full);
        if (rest.isEmpty() || rest.equals(own) || rest.equals(own + ".ts") || rest.equals(own + ".m3u8"))
            return full;                                                         // the address itself (its own query kept)
        String ref = rest.replace(" ", "%20") + (query == null || query.isEmpty() ? "" : "?" + query);
        return resolve(full, ref);                                               // relative to it
    }

    /**
     * Fetch one relay address for the TV.
     * path: the request path; query: the raw query or null;
     * range: the TV's Range header or null; self: "http://phone:8080" as the TV reached it.
     */
    static Answer fetch(String rawPath, String query, String range, String self) {
        String[] id = new String[1];
        String target = target(rawPath, query, id);
        Src src;
        synchronized (SESSIONS) {
            src = target == null ? null : SESSIONS.get(id[0]);
            if (src != null) src.used = System.currentTimeMillis();
        }
        if (src == null) return text(404, "This link has expired. Send the video from the phone again.");
        if (range != null && range.replace(" ", "").equalsIgnoreCase("bytes=0-")) range = null;   // "from the start" = the whole thing
        Keep.touch();
        HttpURLConnection c = null;
        try {
            String url = target;
            int code = 0;
            for (int hop = 0; hop < 6; hop++) {                       // follow redirects (also http ↔ https)
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", src.ua == null || src.ua.isEmpty() ? Net.UA : src.ua);
                c.setRequestProperty("Accept", "*/*");
                c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
                if (src.referer != null && !src.referer.isEmpty()) c.setRequestProperty("Referer", src.referer);
                if (src.origin != null && !src.origin.isEmpty()) c.setRequestProperty("Origin", src.origin);
                String ck = cookies(url);
                if (ck != null && !ck.isEmpty()) c.setRequestProperty("Cookie", ck);
                if (range != null && !range.isEmpty()) c.setRequestProperty("Range", range);
                code = c.getResponseCode();
                if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                    url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                    c.disconnect();
                    continue;
                }
                break;
            }
            Answer ans = new Answer();
            ans.code = code;
            String type = c.getContentType() == null ? "" : c.getContentType();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) in = new ByteArrayInputStream(new byte[0]);
            PushbackInputStream pin = new PushbackInputStream(in, 4096);
            byte[] head = new byte[4096];
            int n = readUpTo(pin, head);
            if (n > 0) pin.unread(head, 0, n);
            String lp = pathOf(url).toLowerCase(Locale.US);
            boolean playlist = code < 400 && (type.toLowerCase(Locale.US).contains("mpegurl") || lp.endsWith(".m3u8")
                    || startsWithText(head, n, "#EXTM3U"));
            if (playlist) {
                byte[] all = readAll(pin, 8 * 1024 * 1024);
                c.disconnect();
                String out = rewrite(new String(all, Charset.forName("UTF-8")), url, id[0], self);
                byte[] ob = out.getBytes(Charset.forName("UTF-8"));
                ans.code = 200;
                ans.mime = "application/vnd.apple.mpegurl";
                ans.body = new ByteArrayInputStream(ob);
                ans.length = ob.length;
                ans.headers.put("Cache-Control", "no-cache");
                return ans;
            }
            ans.mime = type.isEmpty() ? Formats.mime(lp) : type;
            // a video piece hidden behind a fake picture header (some sites do this to stop downloaders)
            int skip = code == 200 ? fakeHeader(head, n) : 0;           // a 200 answer always starts at byte 0
            if (skip > 0) {
                long s = 0;
                while (s < skip) {
                    long k = pin.skip(skip - s);
                    if (k <= 0) break;
                    s += k;
                }
                ans.mime = "video/mp2t";
                ans.body = pin;
                long len = lengthOf(c);
                ans.length = len > skip ? len - skip : -1;
                return ans;
            }
            ans.body = pin;
            ans.length = lengthOf(c);
            for (String h : new String[]{"Content-Range", "Accept-Ranges", "Last-Modified", "ETag"}) {
                String v = c.getHeaderField(h);
                if (v != null) ans.headers.put(h, v);
            }
            if (code == 200 && !ans.headers.containsKey("Accept-Ranges")) ans.headers.put("Accept-Ranges", "bytes");
            return ans;
        } catch (Exception e) {
            if (c != null) c.disconnect();
            return text(502, "The site didn't answer: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ HLS playlist rewrite

    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");

    static String rewrite(String body, String base, String id, String self) {
        StringBuilder sb = new StringBuilder(body.length() + 1024);
        String prevTag = "";
        for (String line : body.split("\r?\n", -1)) {
            String t = line.trim();
            if (t.startsWith("#EXTINF") || t.startsWith("#EXT-X-STREAM-INF")) prevTag = t;
            if (t.isEmpty()) {
                sb.append(line).append('\n');
            } else if (t.startsWith("#")) {
                Matcher m = URI_ATTR.matcher(line);
                StringBuffer o = new StringBuffer();
                while (m.find()) {
                    String v = m.group(1);
                    String r = v.startsWith("data:") || v.startsWith("skd:") ? v
                            : link(resolve(base, v), id, self, line.startsWith("#EXT-X-MEDIA") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF") ? ".m3u8" : null);
                    m.appendReplacement(o, Matcher.quoteReplacement("URI=\"" + r + "\""));
                }
                m.appendTail(o);
                sb.append(o).append('\n');
            } else {
                String suffix = prevTag.startsWith("#EXT-X-STREAM-INF") ? ".m3u8" : prevTag.startsWith("#EXTINF") ? ".ts" : null;
                sb.append(link(resolve(base, t), id, self, suffix)).append('\n');
                prevTag = "";
            }
        }
        return sb.toString();
    }

    private static String link(String abs, String id, String self, String want) {
        if (abs == null || !abs.startsWith("http")) return abs;
        String n = nameOf(abs);
        String suffix = "";
        if (".m3u8".equals(want) && !n.toLowerCase(Locale.US).endsWith(".m3u8")) suffix = ".m3u8";
        else if (".ts".equals(want) && !MEDIA_EXT.matcher(n).matches()) suffix = ".ts";        // e.g. pieces named .png / .jpg / .html
        return self + relPath(id, abs, suffix);
    }

    static String resolve(String base, String ref) {
        try {
            return new URL(new URL(base), ref).toString();
        } catch (Exception e) {
            return ref;
        }
    }

    // ------------------------------------------------------------------ helpers

    /** PNG / JPEG / GIF / BMP bytes in front of MPEG-TS: where the real video starts, or 0. */
    static int fakeHeader(byte[] b, int n) {
        if (n < 8) return 0;
        boolean img = (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                || (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8
                || b[0] == 'G' && b[1] == 'I' && b[2] == 'F'
                || b[0] == 'B' && b[1] == 'M';
        if (!img) return 0;
        for (int i = 1; i + 188 * 2 < n; i++) {
            if (b[i] == 0x47 && b[i + 188] == 0x47 && b[i + 376] == 0x47) return i;
        }
        return 0;
    }

    private static boolean startsWithText(byte[] b, int n, String s) {
        int i = 0;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) i = 3;   // BOM
        while (i < n && (b[i] == ' ' || b[i] == '\r' || b[i] == '\n' || b[i] == '\t')) i++;
        if (n - i < s.length()) return false;
        for (int k = 0; k < s.length(); k++) if (b[i + k] != s.charAt(k)) return false;
        return true;
    }

    private static int readUpTo(InputStream in, byte[] buf) throws IOException {
        int n = 0;
        while (n < buf.length) {
            int r = in.read(buf, n, buf.length - n);
            if (r < 0) break;
            n += r;
        }
        return n;
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int r;
        while ((r = in.read(b)) > 0) {
            o.write(b, 0, r);
            if (o.size() > max) break;
        }
        in.close();
        return o.toByteArray();
    }

    private static long lengthOf(HttpURLConnection c) {
        try {
            String v = c.getHeaderField("Content-Length");
            return v == null ? -1 : Long.parseLong(v.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static String pathOf(String url) {
        try {
            String p = new URL(url).getPath();
            return p == null ? "" : p;
        } catch (Exception e) {
            return "";
        }
    }

    static String originOf(String u) {
        try {
            if (u == null || !u.startsWith("http")) return null;
            URL x = new URL(u);
            return x.getProtocol() + "://" + x.getHost() + (x.getPort() > 0 && x.getPort() != x.getDefaultPort() ? ":" + x.getPort() : "");
        } catch (Exception e) {
            return null;
        }
    }

    private static String cookies(String url) {
        try {
            return android.webkit.CookieManager.getInstance().getCookie(url);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Answer text(int code, String msg) {
        Answer a = new Answer();
        a.code = code;
        a.mime = "text/plain";
        byte[] b = msg.getBytes(Charset.forName("UTF-8"));
        a.body = new ByteArrayInputStream(b);
        a.length = b.length;
        return a;
    }

    static String b64(byte[] b) {
        return android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    }

    static byte[] unb64(String s) {
        return android.util.Base64.decode(s, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    }

    // ------------------------------------------------------------------ keep the phone's Wi-Fi awake while the TV reads

    static final class Keep {
        private static android.net.wifi.WifiManager.WifiLock wifi;
        private static android.os.PowerManager.WakeLock cpu;
        private static volatile long last;
        private static Context app;

        static void init(Context c) {
            if (app == null && c != null) app = c.getApplicationContext();
        }

        static synchronized void touch() {
            last = System.currentTimeMillis();
            if (app == null || (wifi != null && wifi.isHeld())) return;
            try {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifi = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zh:relay");
                    wifi.setReferenceCounted(false);
                    wifi.acquire();
                }
                android.os.PowerManager pm = (android.os.PowerManager) app.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    cpu = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "zh:relay");
                    cpu.setReferenceCounted(false);
                    cpu.acquire(4 * 3600 * 1000L);
                }
            } catch (Throwable ignored) {
            }
            watch();
        }

        private static void watch() {
            new Thread(() -> {                                   // let go after 90 s with no requests
                try {
                    while (System.currentTimeMillis() - last < 90000) Thread.sleep(15000);
                } catch (InterruptedException ignored) {
                }
                release();
            }, "zh-relay-keep").start();
        }

        private static synchronized void release() {
            if (System.currentTimeMillis() - last < 90000) {     // the TV asked again meanwhile
                watch();
                return;
            }
            try {
                if (wifi != null && wifi.isHeld()) wifi.release();
                if (cpu != null && cpu.isHeld()) cpu.release();
            } catch (Throwable ignored) {
            }
            wifi = null;
            cpu = null;
        }
    }
}
