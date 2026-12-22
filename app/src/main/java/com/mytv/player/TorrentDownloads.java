package com.mytv.player;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.libtorrent4j.FileStorage;
import org.libtorrent4j.Priority;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.TorrentFlags;
import org.libtorrent4j.TorrentHandle;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.TorrentStatus;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ⬇ ZH Torrent — the torrent manager (also "Download for later"): full downloads in the background,
 * uTorrent-style. Only the files you choose, a queue (N at a time), pause / resume, speed limits,
 * Wi-Fi only, night only (1–6 AM), keep sharing after finishing (up to a ratio), force recheck.
 * Finished videos go to the "Downloads" playlist. Works on the phone and on the TV (the phone can
 * see and control the TV's list).
 */
public final class TorrentDownloads {
    private TorrentDownloads() {
    }

    public static final class Dl {
        public String src, name = "Torrent", hash = "", state = "Waiting";
        public float progress;
        public long rate;
        public boolean done;
        TorrentHandle th;
        // ---- ZH Torrent
        public boolean paused;                 // the user paused it
        public int[] files;                    // chosen file numbers (null = every video / audio / subtitle)
        public long added, size, doneBytes, up, uploaded, eta = -1;
        public int peers, seeds;
        public String error = "";
        boolean seeding;                       // finished, still sharing
        long lastBoost;                        // 🚀 last time more peers were looked for
        boolean needMeta;                      // a magnet added like BitTorrent does: info still coming from peers
        long metaSince;

        /** Downloading / Seeding / Finished / Paused / Queued / Waiting — for the filter tabs. */
        public String kind() {
            if (seeding) return "Seeding";
            if (done) return "Finished";
            if (paused) return "Paused";
            if (th != null) return "Downloading";
            return "Queued";
        }
    }

    private static final Map<String, Dl> list = new LinkedHashMap<>();   // by source link, in queue order
    private static Context app;
    private static boolean started;
    private static volatile long totalDown, totalUp;

    public static synchronized boolean has(String hash) {
        if (hash == null || hash.isEmpty()) return false;
        for (Dl d : list.values()) if (hash.equals(d.hash) && (!d.done || d.seeding)) return true;
        return false;
    }

    // ------------------------------------------------------------------ settings

    public static boolean nightOnly() {
        return Store.getBool("dl_night", false);
    }

    /** How many download at the same time (the rest wait in the queue). */
    public static int maxActive() {
        return Math.max(1, Math.min(10, Store.getInt("dl_max", 2)));
    }

    /** KB/s, 0 = no limit. */
    public static int downLimitKb() {
        return Math.max(0, Store.getInt("dl_down_kb", 0));
    }

    public static int upLimitKb() {
        return Math.max(0, Store.getInt("dl_up_kb", 0));
    }

    /** Only on Wi-Fi / Ethernet (never on mobile data). */
    public static boolean wifiOnly() {
        return Store.getBool("dl_wifi", false);
    }

    /** Keep sharing after it finishes, until uploaded = ratio × size. */
    public static boolean seedAfter() {
        return Store.getBool("dl_seed", false);
    }

    public static float seedRatio() {
        try {
            return Math.max(0.1f, Float.parseFloat(Store.getStr("dl_seed_ratio", "1.0")));
        } catch (Exception e) {
            return 1f;
        }
    }

    /** 🚀 Find peers faster: the best public trackers (fresh list, daily) + asking again when few peers. */
    public static boolean boostOn() {
        return Store.getBool("dl_boost", true);
    }

    public static long speedDown() {
        return totalDown;
    }

    public static long speedUp() {
        return totalUp;
    }

    /** Free space where torrents are saved. */
    public static long freeSpace(Context c) {
        try {
            return TorrentEngine.get(c).folder().getUsableSpace();
        } catch (Exception e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ list

    private static void save() {
        JSONArray a = new JSONArray();
        synchronized (TorrentDownloads.class) {
            for (Dl d : list.values()) {
                try {
                    JSONObject o = new JSONObject().put("src", d.src).put("name", d.name).put("hash", d.hash).put("done", d.done)
                            .put("paused", d.paused).put("added", d.added).put("size", d.size).put("doneBytes", d.doneBytes)
                            .put("uploaded", d.uploaded);
                    if (d.files != null) {
                        JSONArray f = new JSONArray();
                        for (int x : d.files) f.put(x);
                        o.put("files", f);
                    }
                    a.put(o);
                } catch (Exception ignored) {
                }
            }
        }
        Store.putStr("dl_list", a.toString());
    }

    /** Called when the app starts: re-adds unfinished downloads and starts the checker. */
    public static synchronized void resumeAll(Context c) {
        if (started) return;
        started = true;
        app = c.getApplicationContext();
        try {
            JSONArray a = new JSONArray(Store.getStr("dl_list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Dl d = new Dl();
                d.src = o.optString("src");
                d.name = o.optString("name");
                d.hash = o.optString("hash");
                d.done = o.optBoolean("done");
                d.paused = o.optBoolean("paused");
                d.added = o.optLong("added");
                d.size = o.optLong("size");
                d.doneBytes = o.optLong("doneBytes");
                d.uploaded = o.optLong("uploaded");
                JSONArray f = o.optJSONArray("files");
                if (f != null) {
                    d.files = new int[f.length()];
                    for (int k = 0; k < f.length(); k++) d.files[k] = f.optInt(k);
                }
                if (d.done) d.progress = 1f;
                d.state = d.done ? "Done" : d.paused ? "Paused" : "Waiting";
                list.put(d.src, d);
            }
        } catch (Exception ignored) {
        }
        new Thread(TorrentDownloads::loop, "zh-torrent").start();
    }

    public static String add(Context c, String src) {
        return add(c, src, null, false);
    }

    /** Add a magnet / .torrent link or file; files = chosen file numbers (null = every video). */
    public static String add(Context c, String src, int[] files, boolean paused) {
        resumeAll(c);
        synchronized (TorrentDownloads.class) {
            Dl old = list.get(src);
            if (old != null && !old.done) {
                if (files != null) setFiles(src, files);
                return "Already in ZH Torrent";
            }
            Dl d = new Dl();
            d.src = src;
            d.name = src.startsWith("magnet:") && !TorrentPeek.dn(src).isEmpty() ? TorrentPeek.dn(src) : Formats.titleFromUrl(src);
            d.files = files;
            d.paused = paused;
            d.added = System.currentTimeMillis();
            d.state = paused ? "Paused" : "Waiting";
            list.remove(src);
            list.put(src, d);
        }
        save();
        return "⬇ Added to ZH Torrent" + (paused ? " (paused)" : nightOnly() ? " (downloads at night, 1–6 AM)" : "");
    }

    public static synchronized void cancel(String src, boolean deleteData) {
        Dl d = list.remove(src);
        if (d != null) {
            try {
                if (deleteData && !d.hash.isEmpty()) TorrentEngine.get(app).deleteData(d.hash);
                else if (d.th != null) TorrentEngine.get(app).sessionForDownloads().remove(d.th);
            } catch (Exception ignored) {
            }
            d.th = null;
        }
        save();
    }

    public static synchronized List<Dl> all() {
        return new ArrayList<>(list.values());
    }

    public static synchronized Dl get(String src) {
        return list.get(src);
    }

    public static synchronized void pause(String src) {
        Dl d = list.get(src);
        if (d == null) return;
        d.paused = true;
        d.state = "Paused";
        try {
            if (d.th != null && d.th.isValid()) d.th.pause();
        } catch (Throwable ignored) {
        }
        save();
    }

    public static synchronized void resume(String src) {
        Dl d = list.get(src);
        if (d == null) return;
        d.paused = false;
        d.error = "";
        d.state = "Waiting";
        save();
    }

    public static void pauseAll() {
        for (Dl d : all()) if (!d.done || d.seeding) pause(d.src);
    }

    public static void resumeAllPaused() {
        for (Dl d : all()) if (d.paused) resume(d.src);
    }

    /** First in the queue (starts before the others). */
    public static synchronized void moveTop(String src) {
        Dl d = list.remove(src);
        if (d == null) return;
        LinkedHashMap<String, Dl> n = new LinkedHashMap<>();
        n.put(src, d);
        n.putAll(list);
        list.clear();
        list.putAll(n);
        save();
    }

    /** Remove finished ones from the list (files stay). */
    public static synchronized void clearFinished() {
        List<String> gone = new ArrayList<>();
        for (Dl d : list.values()) if (d.done && !d.seeding) gone.add(d.src);
        for (String s : gone) list.remove(s);
        save();
    }

    /** Choose which files download (also for one that is already running or finished). */
    public static synchronized void setFiles(String src, int[] files) {
        Dl d = list.get(src);
        if (d == null) return;
        d.files = files;
        if (d.th != null && d.th.isValid()) {
            try {
                Priority[] pr = priorities(d.th.torrentFile().files(), files);
                d.th.prioritizeFiles(pr);
            } catch (Throwable ignored) {
            }
        }
        if (d.done) {                                            // more files chosen after finishing: go on
            d.done = false;
            d.seeding = false;
            d.state = "Waiting";
        }
        save();
    }

    // ------------------------------------------------------------------ magnets the BitTorrent way

    /**
     * Adds a magnet straight into the session and keeps it there (like BitTorrent / µTorrent): it stays
     * connected and collects peers until the info arrives — no 2-minute try that starts from zero again.
     * Peers and trackers can be watched meanwhile (🔌 Connections). False = not possible here (old way then).
     */
    private static boolean addMagnetLive(Dl d, SessionManager s, File dir) {
        String hex = TorrentPlaylist.btih(d.src);
        if (hex.isEmpty()) return false;
        try {
            File tdir = new File(dir, hex);
            //noinspection ResultOfMethodCallIgnored
            tdir.mkdirs();
            Object h = Class.forName("org.libtorrent4j.Sha1Hash").getConstructor(String.class).newInstance(hex);
            java.lang.reflect.Method find = s.getClass().getMethod("find", h.getClass());
            TorrentHandle th = (TorrentHandle) find.invoke(s, h);
            if (th == null || !th.isValid()) {
                String m = boostOn() ? TrackerList.boostMagnet(app, d.src) : d.src;
                boolean added = false;
                for (java.lang.reflect.Method mm : s.getClass().getMethods()) {
                    if (!mm.getName().equals("download")) continue;
                    Class<?>[] pt = mm.getParameterTypes();
                    if (pt.length == 3 && pt[0] == String.class && pt[1] == File.class) {
                        mm.invoke(s, m, tdir, pt[2].getConstructor().newInstance());
                        added = true;
                        break;
                    }
                    if (pt.length == 2 && pt[0] == String.class && pt[1] == File.class) {
                        mm.invoke(s, m, tdir);
                        added = true;
                        break;
                    }
                }
                if (!added) return false;
                for (int k = 0; k < 100 && (th == null || !th.isValid()); k++) {
                    Thread.sleep(100);
                    th = (TorrentHandle) find.invoke(s, h);
                }
            }
            if (th == null || !th.isValid()) return false;
            th.unsetFlags(TorrentFlags.AUTO_MANAGED);
            th.resume();
            d.hash = hex;
            d.th = th;
            d.needMeta = true;
            d.metaSince = System.currentTimeMillis();
            d.error = "";
            d.state = "Finding peers…";
            Store.putBool("tkeep_" + hex, true);
            if (boostOn()) boostNow(d);
            save();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The info came in: save it, choose the files, go on downloading. False = still waiting. */
    private static boolean metadataStep(Dl d) {
        TorrentInfo ti = null;
        try {
            ti = d.th.torrentFile();
        } catch (Throwable ignored) {
        }
        if (ti == null) {
            int peers = 0, seeds = 0;
            try {
                TorrentStatus st = d.th.status();
                peers = st.numPeers();
                seeds = st.numSeeds();
            } catch (Throwable ignored) {
            }
            d.peers = peers;
            d.seeds = seeds;
            long mins = (System.currentTimeMillis() - d.metaSince) / 60000;
            long nodes = dhtNodes();
            d.state = (peers == 0 ? "Finding peers…" : "Getting torrent info from " + peers + " peers…")
                    + " · DHT " + nodes + " nodes" + (mins > 0 ? " · " + mins + " min" : "");
            if (peers == 0 && nodes == 0 && mins >= 3)                 // nothing at all for 3 minutes: the network blocks it
                d.state = "No connection to the torrent network (" + mins + " min) — your internet provider may block torrents."
                        + " Try: TV/phone Settings → Private DNS = dns.google, or a VPN";
            if (boostOn() && peers < 5 && System.currentTimeMillis() - d.lastBoost > 90 * 1000L) boostNow(d);
            return false;
        }
        try {                                                     // keep the info: restarts open it at once
            Object data = TorrentInfo.class.getMethod("bencode").invoke(ti);
            if (data instanceof byte[]) {
                File mf = new File(TorrentEngine.get(app).folder(), d.hash + ".torrent");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(mf)) {
                    o.write((byte[]) data);
                }
                Store.putStr("tmeta_" + Integer.toHexString(d.src.trim().hashCode()), mf.getAbsolutePath());
            }
        } catch (Throwable ignored) {
        }
        try {
            FileStorage fs = ti.files();
            Priority[] pr = priorities(fs, d.files);
            d.th.prioritizeFiles(pr);
            long want = 0;
            for (int i = 0; i < fs.numFiles(); i++) if (pr[i] != Priority.IGNORE) want += fs.fileSize(i);
            d.size = want;
            d.name = ti.name();
        } catch (Throwable ignored) {
        }
        d.needMeta = false;
        save();
        return true;
    }

    /** How many DHT computers the session knows (0 for long = the network blocks torrent traffic). */
    static long dhtNodes() {
        try {
            return num(TorrentEngine.get(app).sessionForDownloads(), "dhtNodes");
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ 🔌 connections (what is connected)

    /** Network, trackers and peers of one torrent — so you can see whether anything is connected. */
    public static JSONObject connections(String src) {
        JSONObject o = new JSONObject();
        try {
            o.put("dht", dhtNodes());
            o.put("net", netType());
            o.put("boost", boostOn());
            Dl d = get(src);
            if (d == null) return o.put("stage", "Not in the list");
            o.put("stage", d.th == null ? (d.paused ? "Paused" : d.done ? "Finished" : d.state) : d.needMeta ? "Getting torrent info" : d.state);
            TorrentHandle th = d.th;
            if (th == null || !th.isValid()) return o.put("started", false);
            o.put("started", true);
            try {
                TorrentStatus st = th.status();
                o.put("peers", st.numPeers()).put("seeds", st.numSeeds()).put("down", st.downloadPayloadRate())
                        .put("up", num(st, "uploadPayloadRate"));
            } catch (Throwable ignored) {
            }
            JSONArray tr = new JSONArray();
            Object list = get(th, "trackers");
            if (list instanceof Iterable) for (Object e : (Iterable<?>) list) {
                JSONObject t = new JSONObject().put("url", String.valueOf(get(e, "url")));
                Object ep = null;
                Object eps = get(e, "endpoints");
                if (eps instanceof java.util.List && !((java.util.List<?>) eps).isEmpty()) ep = ((java.util.List<?>) eps).get(0);
                Object ih = ep == null ? null : first(ep, "infohashV1", "infoHashV1", "v1");
                Object src2 = ih != null ? ih : ep;
                if (src2 != null) {
                    Object working = first(src2, "isWorking", "working");
                    Object updating = first(src2, "updating", "isUpdating");
                    Object fails = first(src2, "fails");
                    Object msg = first(src2, "message");
                    Object sc = first(src2, "scrapeComplete");
                    Object si = first(src2, "scrapeIncomplete");
                    String status = Boolean.TRUE.equals(updating) ? "asking…"
                            : Boolean.TRUE.equals(working) ? "working"
                            : fails instanceof Number && ((Number) fails).intValue() > 0 ? "failed" : "waiting";
                    t.put("status", status);
                    if (msg != null && !String.valueOf(msg).isEmpty()) t.put("msg", String.valueOf(msg));
                    if (sc instanceof Number && ((Number) sc).intValue() >= 0) t.put("seeds", ((Number) sc).intValue());
                    if (si instanceof Number && ((Number) si).intValue() >= 0) t.put("leechers", ((Number) si).intValue());
                } else t.put("status", "waiting");
                tr.put(t);
            }
            o.put("trackers", tr);
            JSONArray pa = new JSONArray();
            Object peers = get(th, "peerInfo");
            if (peers instanceof Iterable) for (Object pi : (Iterable<?>) peers) {
                JSONObject p = new JSONObject();
                p.put("ip", String.valueOf(first(pi, "ip", "address")));
                Object client = first(pi, "client");
                if (client != null) p.put("client", String.valueOf(client));
                Object dn = first(pi, "downSpeed", "payloadDownSpeed");
                Object upv = first(pi, "upSpeed", "payloadUpSpeed");
                Object pr = first(pi, "progress");
                if (dn instanceof Number) p.put("down", ((Number) dn).longValue());
                if (upv instanceof Number) p.put("up", ((Number) upv).longValue());
                if (pr instanceof Number) p.put("progress", ((Number) pr).floatValue());
                pa.put(p);
                if (pa.length() >= 60) break;
            }
            o.put("peerList", pa);
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static String netType() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "";
            //noinspection deprecation
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            if (ni == null || !ni.isConnected()) return "No internet";
            return cm.isActiveNetworkMetered() ? "Mobile data" : "Wi-Fi";
        } catch (Throwable t) {
            return "";
        }
    }

    private static Object get(Object o, String m) {
        try {
            return o.getClass().getMethod(m).invoke(o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object first(Object o, String... names) {
        for (String n : names) {
            Object v = get(o, n);
            if (v != null) return v;
        }
        return null;
    }

    /** 🚀 The user's "Boost" button: more trackers and ask everyone again, right now. */
    public static synchronized void boost(String src) {
        Dl d = list.get(src);
        if (d == null) return;
        if (d.th == null) {                                  // not started yet: start it now, first in line
            d.paused = false;
            moveTop(src);
            return;
        }
        boostNow(d);
    }

    /**
     * Adds the best public trackers to a running torrent and asks the trackers and the DHT for peers again.
     * Engine calls by name: nothing breaks if this engine version names them differently.
     */
    static void boostNow(Dl d) {
        d.lastBoost = System.currentTimeMillis();
        TorrentHandle th = d.th;
        if (th == null || app == null) return;
        try {
            Class<?> ae = Class.forName("org.libtorrent4j.AnnounceEntry");
            java.lang.reflect.Constructor<?> mk = ae.getConstructor(String.class);
            int n = 0;
            for (String tr : TrackerList.get(app)) {
                call(th, "addTracker", mk.newInstance(tr));
                if (++n >= 40) break;
            }
        } catch (Throwable ignored) {
        }
        call(th, "forceReannounce");
        call(th, "forceDHTAnnounce");
    }

    /** "Look inside" fetched the info with a boosted magnet: let the plain link find it too (no second wait). */
    public static void aliasMeta(String fetchedWith, String plain) {
        if (fetchedWith == null || plain == null || fetchedWith.equals(plain)) return;
        String v = Store.getStr("tmeta_" + Integer.toHexString(fetchedWith.trim().hashCode()), "");
        if (!v.isEmpty() && new File(v).exists()) Store.putStr("tmeta_" + Integer.toHexString(plain.trim().hashCode()), v);
    }

    /** Check the downloaded data again (after moving / a crash). */
    public static synchronized void recheck(String src) {
        Dl d = list.get(src);
        if (d == null || d.th == null) return;
        call(d.th, "forceRecheck");
        d.state = "Checking saved data…";
    }

    /** Files of a torrent: {number, path, size, bytes done, chosen}. Null while its info isn't known yet. */
    public static List<Object[]> files(String src) {
        Dl d = get(src);
        if (d == null) return null;
        try {
            TorrentInfo ti = null;
            long[] prog = null;
            TorrentHandle th = d.th;
            if (th != null && th.isValid()) {
                ti = th.torrentFile();
                prog = th.fileProgress();
            }
            if (ti == null) {
                File saved = savedMeta(d.src);
                if (saved == null) return null;
                ti = new TorrentInfo(saved);
            }
            FileStorage fs = ti.files();
            Priority[] pr = priorities(fs, d.files);
            List<Object[]> out = new ArrayList<>();
            for (int i = 0; i < fs.numFiles(); i++) {
                if (fs.padFileAt(i)) continue;
                long done = prog != null && i < prog.length ? prog[i] : (d.done && pr[i] != Priority.IGNORE ? fs.fileSize(i) : 0);
                out.add(new Object[]{i, fs.filePath(i), fs.fileSize(i), done, pr[i] != Priority.IGNORE});
            }
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Full path of a file of this torrent on storage (it may still be downloading), or null. */
    public static String filePath(String src, int idx) {
        Dl d = get(src);
        if (d == null) return null;
        try {
            if (d.th != null && d.th.isValid()) return d.th.torrentFile().files().filePath(idx, d.th.savePath());
            File saved = savedMeta(d.src);
            if (saved == null || d.hash.isEmpty()) return null;
            TorrentInfo ti = new TorrentInfo(saved);
            return ti.files().filePath(idx, new File(TorrentEngine.get(app).folder(), d.hash).getAbsolutePath());
        } catch (Throwable e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the checker

    private static boolean allowedNow() {
        return nightOk() && networkOk();
    }

    private static boolean nightOk() {
        if (!nightOnly()) return true;
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return h >= 1 && h < 6;
    }

    private static boolean networkOk() {
        if (!wifiOnly() || app == null) return true;
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && !cm.isActiveNetworkMetered();
        } catch (Throwable t) {
            return true;
        }
    }

    private static String waitReason() {
        if (!nightOk()) return "Waiting for night (1–6 AM)";
        if (!networkOk()) return "Waiting for Wi-Fi";
        return "Waiting";
    }

    private static void loop() {
        while (true) {
            try {
                Thread.sleep(3000);
                boolean ok = allowedNow();
                int slots = maxActive(), running = 0;
                long down = 0, upAll = 0;
                List<Dl> active = new ArrayList<>();
                for (Dl d : all()) {
                    // ---- finished and sharing
                    if (d.done) {
                        if (d.seeding) seedStep(d, ok);
                        if (d.seeding && d.th != null) {
                            upAll += d.up;
                            active.add(d);
                        }
                        continue;
                    }
                    if (d.paused) {
                        holdPaused(d);
                        continue;
                    }
                    if (!ok) {
                        if (d.th != null && d.th.isValid()) d.th.pause();
                        d.state = waitReason();
                        d.rate = 0;
                        d.up = 0;
                        continue;
                    }
                    if (running >= slots) {                      // queued behind the ones above
                        if (d.th != null && d.th.isValid()) d.th.pause();
                        d.state = "Queued";
                        d.rate = 0;
                        d.up = 0;
                        continue;
                    }
                    running++;
                    if (d.th == null) {
                        startOne(d);
                        continue;
                    }
                    if (!d.th.isValid()) {
                        d.th = null;
                        continue;
                    }
                    d.th.resume();
                    if (d.needMeta && !metadataStep(d)) {               // still getting the info from peers
                        active.add(d);
                        continue;
                    }
                    TorrentStatus st = d.th.status();
                    d.progress = st.progress();
                    d.rate = st.downloadPayloadRate();
                    d.up = num(st, "uploadPayloadRate");
                    d.peers = st.numPeers();
                    d.seeds = st.numSeeds();
                    long wanted = num(st, "totalWanted"), got = num(st, "totalWantedDone");
                    if (wanted > 0) {
                        d.size = wanted;
                        d.doneBytes = got;
                    }
                    d.eta = d.rate > 0 && wanted > got ? (wanted - got) / d.rate : -1;
                    if (boostOn() && d.peers < 15 && System.currentTimeMillis() - d.lastBoost > 4 * 60 * 1000L) boostNow(d);
                    down += d.rate;
                    upAll += d.up;
                    active.add(d);
                    d.state = st.state() == TorrentStatus.State.CHECKING_FILES ? "Checking saved data…"
                            : String.format(Locale.US, "%.1f%% · %.1f MB/s · %d peers", d.progress * 100, d.rate / 1048576f, st.numPeers());
                    if (!d.needMeta && (st.isFinished() || d.progress >= 0.999f)) finish(d);
                }
                totalDown = down;
                totalUp = upAll;
                keepAwake(!active.isEmpty());
                applyLimits(active);
                TorrentNotify.update(app, all(), down, upAll);
            } catch (Throwable ignored) {
            }
        }
    }

    private static android.os.PowerManager.WakeLock wake;
    private static android.net.wifi.WifiManager.WifiLock wifiLock;

    /** While something downloads: CPU and Wi-Fi stay on (a sleeping screen doesn't stop the download). */
    private static void keepAwake(boolean on) {
        try {
            if (on) {
                if (wake == null) {
                    android.os.PowerManager pm = (android.os.PowerManager) app.getSystemService(Context.POWER_SERVICE);
                    wake = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "zhplay:torrent");
                    wake.setReferenceCounted(false);
                }
                wake.acquire(10 * 60 * 1000L);                          // renewed every loop (3 s), never stuck on
                if (wifiLock == null) {
                    android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        //noinspection deprecation
                        wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zhplay:torrent");
                        wifiLock.setReferenceCounted(false);
                    }
                }
                if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
            } else {
                if (wake != null && wake.isHeld()) wake.release();
                if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void holdPaused(Dl d) {
        try {
            if (d.th != null && d.th.isValid()) d.th.pause();
        } catch (Throwable ignored) {
        }
        d.state = "Paused";
        d.rate = 0;
        d.up = 0;
    }

    /** Speed limits shared between the running torrents (KB/s → bytes/s, 0 = none). */
    private static void applyLimits(List<Dl> active) {
        if (active.isEmpty()) return;
        int dn = downLimitKb() * 1024 / active.size(), upl = upLimitKb() * 1024 / active.size();
        for (Dl d : active) {
            if (d.th == null) continue;
            call(d.th, "setDownloadLimit", dn <= 0 ? -1 : dn);
            call(d.th, "setUploadLimit", upl <= 0 ? -1 : upl);
        }
    }

    private static void seedStep(Dl d, boolean ok) {
        try {
            if (d.th == null || !d.th.isValid() || d.paused || !ok) {
                if (d.th != null && d.th.isValid()) d.th.pause();
                d.state = d.paused ? "Paused (finished)" : "Done";
                d.up = 0;
                if (d.th == null) d.seeding = false;
                return;
            }
            d.th.resume();
            TorrentStatus st = d.th.status();
            d.up = num(st, "uploadPayloadRate");
            d.uploaded = Math.max(d.uploaded, num(st, "allTimeUpload"));
            d.peers = st.numPeers();
            float ratio = d.size > 0 ? (float) d.uploaded / d.size : 0;
            d.state = String.format(Locale.US, "Sharing · ratio %.2f / %.1f · ↑ %.0f KB/s", ratio, seedRatio(), d.up / 1024f);
            if (!seedAfter() || ratio >= seedRatio()) stopSharing(d);
        } catch (Throwable ignored) {
        }
    }

    private static void stopSharing(Dl d) {
        try {
            if (d.th != null) TorrentEngine.get(app).sessionForDownloads().remove(d.th);   // keep the files
        } catch (Throwable ignored) {
        }
        d.th = null;
        d.seeding = false;
        d.up = 0;
        d.state = "Done";
        save();
    }

    private static File savedMeta(String src) {
        File saved = new File(Store.getStr("tmeta_" + Integer.toHexString(src.trim().hashCode()), "/nonexistent"));
        return saved.exists() ? saved : null;
    }

    /** The chosen files, or every video / audio / subtitle when nothing was chosen. */
    private static Priority[] priorities(FileStorage fs, int[] files) {
        Priority[] pr = Priority.array(Priority.IGNORE, fs.numFiles());
        if (files != null && files.length > 0) {
            for (int x : files) if (x >= 0 && x < pr.length) pr[x] = Priority.DEFAULT;
            return pr;
        }
        boolean any = false;
        for (int i = 0; i < fs.numFiles(); i++) {
            String n = fs.fileName(i);
            if (Formats.isVideo(n) || Formats.isAudio(n) || Formats.isSub(n)) {
                pr[i] = Priority.DEFAULT;
                any = true;
            }
        }
        if (!any) for (int i = 0; i < pr.length; i++) pr[i] = Priority.DEFAULT;   // no known video inside: take everything
        return pr;
    }

    private static void startOne(Dl d) {
        try {
            d.state = "Getting torrent info…";
            TorrentEngine te = TorrentEngine.get(app);
            SessionManager s = te.sessionForDownloads();
            File dir = te.folder();
            String key = "tmeta_" + Integer.toHexString(d.src.trim().hashCode());
            File saved = new File(Store.getStr(key, "/nonexistent"));
            TorrentInfo ti;
            if (!saved.exists() && d.src.startsWith("magnet:") && addMagnetLive(d, s, dir)) return;   // like BitTorrent
            if (saved.exists()) ti = new TorrentInfo(saved);
            else if (d.src.startsWith("magnet:")) {
                String m = boostOn() ? TrackerList.boostMagnet(app, d.src) : d.src;   // more trackers = info sooner
                byte[] data = s.fetchMagnet(m, 120, dir);
                if (data == null) {
                    d.state = "No peers yet — will retry";
                    return;
                }
                ti = TorrentInfo.bdecode(data);
                File mf = new File(dir, ti.infoHash().toHex() + ".torrent");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(mf)) {
                    o.write(data);
                }
                Store.putStr(key, mf.getAbsolutePath());
            } else if (d.src.startsWith("/")) {
                ti = new TorrentInfo(new File(d.src));
                Store.putStr(key, d.src);
            } else {
                byte[] data = Net.fetch(d.src, 20_000_000).data;
                ti = TorrentInfo.bdecode(data);
                File mf = new File(dir, ti.infoHash().toHex() + ".torrent");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(mf)) {
                    o.write(data);
                }
                Store.putStr(key, mf.getAbsolutePath());
            }
            d.hash = ti.infoHash().toHex();
            d.name = ti.name();
            Store.putBool("tkeep_" + d.hash, true);      // never auto-delete downloads
            FileStorage fs = ti.files();
            Priority[] pr = priorities(fs, d.files);
            long want = 0;
            for (int i = 0; i < fs.numFiles(); i++) if (pr[i] != Priority.IGNORE) want += fs.fileSize(i);
            d.size = want;
            File tdir = new File(dir, d.hash);
            //noinspection ResultOfMethodCallIgnored
            tdir.mkdirs();
            TorrentHandle th = s.find(ti.infoHash());
            if (th == null || !th.isValid()) {
                s.download(ti, tdir, null, pr, null, new org.libtorrent4j.swig.torrent_flags_t());
                for (int k = 0; k < 100 && (th == null || !th.isValid()); k++) {
                    Thread.sleep(100);
                    th = s.find(ti.infoHash());
                }
            } else th.prioritizeFiles(pr);
            if (th == null) return;
            th.unsetFlags(TorrentFlags.AUTO_MANAGED);
            th.resume();
            d.th = th;
            d.error = "";
            if (boostOn()) boostNow(d);
            save();
        } catch (Exception e) {
            d.error = String.valueOf(e.getMessage());
            d.state = "Error: " + e.getMessage() + " — will retry";
        }
    }

    private static void finish(Dl d) {
        d.done = true;
        d.progress = 1f;
        d.state = "Done";
        d.rate = 0;
        d.eta = -1;
        if (d.size > 0) d.doneBytes = d.size;
        try {
            TorrentInfo ti = d.th.torrentFile();
            FileStorage fs = ti.files();
            Priority[] pr = priorities(fs, d.files);
            for (int i = 0; i < fs.numFiles(); i++) {
                if (pr[i] == Priority.IGNORE) continue;
                String n = fs.fileName(i);
                if (Formats.isVideo(n) || Formats.isAudio(n)) {
                    Store.add("Downloads", new Store.Item(n, fs.filePath(i, d.th.savePath()), ""));
                }
            }
            if (seedAfter()) d.seeding = true;                    // keep sharing up to the ratio
            else {
                TorrentEngine.get(app).sessionForDownloads().remove(d.th);   // stop sharing, keep the files
                d.th = null;
            }
        } catch (Exception ignored) {
            d.th = null;
        }
        save();
        TorrentNotify.finished(app, d.name);
        Remote.MAIN.post(() -> UiKit.makeToast(app, "✅ Downloaded: " + d.name + " — see the Downloads playlist",
                android.widget.Toast.LENGTH_LONG).show());
    }

    // ------------------------------------------------------------------ for the phone remote

    public static JSONArray json() {
        JSONArray a = new JSONArray();
        for (Dl d : all()) {
            try {
                a.put(new JSONObject().put("src", d.src).put("name", d.name).put("state", d.state)
                        .put("progress", Math.round(d.progress * 1000) / 10.0).put("done", d.done)
                        .put("paused", d.paused).put("kind", d.kind()).put("size", d.size).put("doneBytes", d.doneBytes)
                        .put("down", d.rate).put("up", d.up).put("peers", d.peers).put("seeds", d.seeds).put("eta", d.eta)
                        .put("added", d.added).put("hash", d.hash));
            } catch (Exception ignored) {
            }
        }
        return a;
    }

    /** The settings, for the phone remote. */
    public static JSONObject settingsJson() throws Exception {
        return new JSONObject().put("night", nightOnly()).put("max", maxActive()).put("down", downLimitKb()).put("up", upLimitKb())
                .put("wifi", wifiOnly()).put("seed", seedAfter()).put("ratio", seedRatio()).put("boost", boostOn())
                .put("dht", app == null ? 0 : dhtNodes())
                .put("free", app == null ? -1 : freeSpace(app)).put("speedDown", totalDown).put("speedUp", totalUp);
    }

    // ------------------------------------------------------------------ helpers

    /** A number from the engine's status by method name (0 if this engine version calls it differently). */
    static long num(Object o, String method) {
        try {
            Object v = o.getClass().getMethod(method).invoke(o);
            return v instanceof Number ? ((Number) v).longValue() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Call an engine method by name; quietly nothing if this engine version doesn't have it. */
    static void call(Object o, String method, Object... args) {
        try {
            for (java.lang.reflect.Method m : o.getClass().getMethods()) {
                if (!m.getName().equals(method) || m.getParameterTypes().length != args.length) continue;
                m.invoke(o, args);
                return;
            }
        } catch (Throwable ignored) {
        }
    }
}
