package com.mytv.player;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;
import org.libtorrent4j.FileStorage;
import org.libtorrent4j.Priority;
import org.libtorrent4j.SessionHandle;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SessionParams;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.TorrentFlags;
import org.libtorrent4j.TorrentHandle;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.TorrentStatus;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Streams magnet links / .torrent files: downloads pieces in order and serves the
 * video to the player through http://127.0.0.1:8080/torrent/... while it downloads.
 * Only one torrent is active at a time; its data is deleted when you stop it.
 */
public final class TorrentEngine {
    private static TorrentEngine inst;

    public static synchronized TorrentEngine get(Context c) {
        if (inst == null) inst = new TorrentEngine(c.getApplicationContext());
        return inst;
    }

    private final Context ctx;
    private SessionManager session;
    private volatile TorrentHandle handle;
    private volatile TorrentInfo info;
    private volatile String hash = "";
    private volatile int activeFile = -1;

    // ---- Save data while streaming (like VLC): download only a window ahead of what is being watched,
    // not the whole file. Pieces wanted by open streams are counted; a jump releases the old window.
    static boolean saver() {
        return Store.getBool("t_saver", true);
    }

    private final java.util.HashMap<Integer, Integer> wanted = new java.util.HashMap<>();

    /** Nothing is downloaded until a stream asks, except the file's start and end (players read both first). */
    private void applySaver(TorrentHandle th, TorrentInfo ti, int file) {
        if (!saver()) return;
        try {
            FileStorage fs = ti.files();
            int pl = ti.pieceLength();
            long off = fs.fileOffset(file), size = fs.fileSize(file);
            int first = (int) (off / pl), last = (int) Math.min(ti.numPieces() - 1, (off + Math.max(0, size - 1)) / pl);
            th.prioritizePieces(Priority.array(Priority.IGNORE, ti.numPieces()));
            synchronized (wanted) {
                wanted.clear();
            }
            for (int p = first; p <= Math.min(last, first + 3); p++) th.piecePriority(p, Priority.TOP_PRIORITY);
            for (int p = Math.max(first, last - 1); p <= last; p++) th.piecePriority(p, Priority.TOP_PRIORITY);
        } catch (Throwable ignored) {
        }
    }

    /** True when every byte of this file of the streaming torrent is downloaded. */
    public boolean fileComplete(String h, int file) {
        try {
            TorrentHandle th = handle;
            TorrentInfo ti = info;
            if (th == null || ti == null || !hash.equals(h) || file < 0 || file >= ti.files().numFiles()) return false;
            return th.fileProgress()[file] >= ti.files().fileSize(file);
        } catch (Throwable e) {
            return false;
        }
    }

    void want(TorrentHandle th, int piece, int deadline) {
        synchronized (wanted) {
            Integer n = wanted.get(piece);
            wanted.put(piece, n == null ? 1 : n + 1);
        }
        if (th.havePiece(piece)) return;
        if (saver()) th.piecePriority(piece, Priority.TOP_PRIORITY);
        th.setPieceDeadline(piece, deadline);
    }

    void unwant(TorrentHandle th, int piece) {
        boolean free;
        synchronized (wanted) {
            Integer n = wanted.get(piece);
            int left = n == null ? 0 : n - 1;
            if (left <= 0) wanted.remove(piece);
            else wanted.put(piece, left);
            free = left <= 0;
        }
        if (!free || th.havePiece(piece)) return;
        try {
            th.resetPieceDeadline(piece);
            if (saver()) th.piecePriority(piece, Priority.IGNORE);   // jumped away: stop fetching it
        } catch (Throwable ignored) {
        }
    }
    private volatile String state = "idle";
    private volatile String name = "";
    private volatile int openToken = 0;

    private TorrentEngine(Context c) {
        ctx = c;
    }

    SessionManager sessionForDownloads() {
        return session();
    }

    File folder() {
        return baseDir();
    }

    private synchronized SessionManager session() {
        if (session == null) {
            SettingsPack sp = new SettingsPack();
            sp.connectionsLimit(200);
            sp.activeDownloads(3);
            tune(sp);                                                // find peers even when the internet provider blocks some
            SessionManager s = new SessionManager(false);
            s.addListener(new org.libtorrent4j.AlertListener() {
                public int[] types() {
                    return new int[]{org.libtorrent4j.alerts.AlertType.SAVE_RESUME_DATA.swig()};
                }

                public void alert(org.libtorrent4j.alerts.Alert<?> a) {
                    try {
                        org.libtorrent4j.alerts.SaveResumeDataAlert ra = (org.libtorrent4j.alerts.SaveResumeDataAlert) a;
                        String h = ra.handle().infoHash().toHex();
                        byte[] data = org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(ra.params());
                        try (java.io.FileOutputStream o = new java.io.FileOutputStream(resumeFile(h))) {
                            o.write(data);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        resumeSaved.countDown();
                    }
                }
            });
            s.start(new SessionParams(sp));
            session = s;
            // save progress notes every minute (survives crashes / power cuts)
            new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(60000);
                        TorrentHandle th = handle;
                        if (th != null && th.isValid()) th.saveResumeData();
                    } catch (Throwable ignored) {
                    }
                }
            }, "resume-saver").start();
        }
        return session;
    }

    /**
     * The engine's network settings — like BitTorrent / µTorrent, not a blank pack:
     * several DHT entry points (by name AND by address: internet providers often block the names),
     * every way of finding peers on, all trackers asked at once, encrypted connections preferred
     * (some providers slow down plain torrent traffic). By name through reflection: nothing breaks if a
     * name is missing in this engine version.
     */
    static void tune(SettingsPack sp) {
        setS(sp, "dht_bootstrap_nodes", "dht.libtorrent.org:25401,router.bittorrent.com:6881,router.utorrent.com:6881,"
                + "dht.transmissionbt.com:6881,dht.aelitis.com:6881,router.silotis.us:6881,"
                + "185.157.221.247:25401,67.215.246.10:6881,82.221.103.244:6881,87.98.162.88:6881,212.129.33.59:6881");
        setB(sp, "enable_dht", true);
        setB(sp, "enable_lsd", true);                                 // other ZH devices / PCs on the same Wi-Fi
        setB(sp, "enable_upnp", true);
        setB(sp, "enable_natpmp", true);
        setB(sp, "enable_outgoing_utp", true);
        setB(sp, "enable_incoming_utp", true);
        setB(sp, "announce_to_all_trackers", true);                   // don't wait for one tracker after another
        setB(sp, "announce_to_all_tiers", true);
        setB(sp, "prefer_rc4", true);                                 // encrypted: harder to slow down
        setI(sp, "out_enc_policy", 1);                                // pe_enabled
        setI(sp, "in_enc_policy", 1);
        setI(sp, "allowed_enc_level", 3);                             // plaintext or RC4 — whatever the peer can
        setI(sp, "alert_mask", 1 | 2 | 4 | 8 | 16 | 32 | 64 | 256 | 512 | 1024 | 2048);   // errors, peers, storage, trackers, DHT, stats
        setI(sp, "max_failcount", 2);
        setI(sp, "min_reconnect_time", 10);
        setI(sp, "peer_connect_timeout", 10);
        setI(sp, "torrent_connect_boost", 30);                        // connect to many peers right away
        setI(sp, "connection_speed", 50);
    }

    private static int code(String kind, String name) throws Exception {
        Class<?> c = Class.forName("org.libtorrent4j.swig.settings_pack$" + kind);
        Object v = c.getField(name).get(null);
        return (Integer) v.getClass().getMethod("swigValue").invoke(v);
    }

    private static void setS(SettingsPack sp, String name, String v) {
        try {
            sp.getClass().getMethod("setString", int.class, String.class).invoke(sp, code("string_types", name), v);
        } catch (Throwable ignored) {
        }
    }

    private static void setB(SettingsPack sp, String name, boolean v) {
        try {
            sp.getClass().getMethod("setBoolean", int.class, boolean.class).invoke(sp, code("bool_types", name), v);
        } catch (Throwable ignored) {
        }
    }

    private static void setI(SettingsPack sp, String name, int v) {
        try {
            sp.getClass().getMethod("setInteger", int.class, int.class).invoke(sp, code("int_types", name), v);
        } catch (Throwable ignored) {
        }
    }

    private volatile java.util.concurrent.CountDownLatch resumeSaved = new java.util.concurrent.CountDownLatch(0);

    File resumeFile(String h) {
        return new File(baseDir(), h + ".resume");
    }

    /** Asks the engine to write its progress notes and waits a moment for them. */
    private void saveResumeNow(TorrentHandle th) {
        try {
            resumeSaved = new java.util.concurrent.CountDownLatch(1);
            th.flushCache();
            th.saveResumeData();
            resumeSaved.await(3, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable ignored) {
        }
    }

    // ---------- finished files: played straight from storage, no torrent at all
    /** Full path of a torrent file that is completely downloaded, or null. */
    public String completePath(String h, int idx) {
        if (h == null) return null;
        TorrentHandle th = handle;
        TorrentInfo ti = info;
        if (th != null && ti != null && h.equals(hash)) {
            try {
                long[] prog = th.fileProgress();
                long size = ti.files().fileSize(idx);
                if (idx < prog.length && size > 0 && prog[idx] >= size) {
                    th.flushCache();
                    String path = ti.files().filePath(idx, th.savePath());
                    Store.putStr("tdone_" + h + "_" + idx, path + "|" + size);
                    Store.putBool("tkeep_" + h, Store.getBool("tkeep_" + h, false));
                    return path;
                }
            } catch (Throwable ignored) {
            }
        }
        String rec = Store.getStr("tdone_" + h + "_" + idx, "");
        if (rec.isEmpty()) return null;
        int bar = rec.lastIndexOf('|');
        File f = new File(rec.substring(0, bar));
        try {
            if (f.isFile() && f.length() == Long.parseLong(rec.substring(bar + 1))) return f.getAbsolutePath();
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Folder with the most free space (USB drives / SD cards are used when available). */
    private File baseDir() {
        File best = ctx.getCacheDir();
        long free = best.getUsableSpace();
        File[] dirs = ctx.getExternalCacheDirs();
        if (dirs != null) {
            for (File d : dirs) {
                if (d == null) continue;
                long f = d.getUsableSpace();
                if (f > free) {
                    free = f;
                    best = d;
                }
            }
        }
        File out = new File(best, "torrents");
        //noinspection ResultOfMethodCallIgnored
        out.mkdirs();
        return out;
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Removes leftovers from an earlier run. */
    /** Keeps the cache: deletes data not marked "keep" after 7 days, or oldest first when space is low. */
    public static void cleanupAsync(final Context c) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Store.init(c);
                for (File t : roots(c)) {
                    File[] kids = t.listFiles();
                    if (kids == null) continue;
                    List<File> dirs = new ArrayList<>();
                    for (File k : kids) {
                        if (!k.isDirectory()) continue;
                        if (inst != null && k.getName().equals(inst.hash)) continue;
                        if (Store.getBool("tkeep_" + k.getName(), false)) continue;
                        dirs.add(k);
                    }
                    Collections.sort(dirs, new Comparator<File>() {
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(), b.lastModified());
                        }
                    });
                    long week = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
                    for (File d : dirs) {
                        boolean old = d.lastModified() < week;
                        boolean lowSpace = t.getUsableSpace() < 2L * 1024 * 1024 * 1024;
                        if (old || lowSpace) {
                            deleteTree(d);
                            //noinspection ResultOfMethodCallIgnored
                            new File(t, d.getName() + ".torrent").delete();
                        }
                    }
                }
            }
        }).start();
    }

    private static List<File> roots(Context c) {
        List<File> out = new ArrayList<>();
        List<File> base = new ArrayList<>();
        base.add(c.getCacheDir());
        File[] ext = c.getExternalCacheDirs();
        if (ext != null) for (File e : ext) if (e != null) base.add(e);
        for (File r : base) {
            File t = new File(r, "torrents");
            if (t.exists()) out.add(t);
        }
        return out;
    }

    private static long size(File f) {
        if (f.isFile()) return f.length();
        long n = 0;
        File[] k = f.listFiles();
        if (k != null) for (File x : k) n += size(x);
        return n;
    }

    /** Bytes used by saved torrents. */
    public static long cacheBytes(Context c) {
        long n = 0;
        for (File t : roots(c)) n += size(t);
        return n;
    }

    /** Deletes saved torrent data (optionally also the movies you chose to keep). */
    public void clearCache(boolean alsoKept) {
        stop();
        for (File t : roots(ctx)) {
            File[] kids = t.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                String h = k.getName().replace(".torrent", "");
                if (!alsoKept && Store.getBool("tkeep_" + h, false)) continue;
                deleteTree(k);
                if (alsoKept) Store.putBool("tkeep_" + h, false);
            }
        }
    }

    /** Deletes one torrent's saved data. */
    public void deleteData(String h) {
        synchronized (this) {
            if (h.equals(hash)) {
                openToken++;
                stopInternal(true);
            }
        }
        for (File t : roots(ctx)) {
            deleteTree(new File(t, h));
            //noinspection ResultOfMethodCallIgnored
            new File(t, h + ".torrent").delete();
            //noinspection ResultOfMethodCallIgnored
            new File(t, h + ".resume").delete();
        }
        Store.putBool("tkeep_" + h, false);
        for (int i = 0; i < 200; i++) Store.putStr("tdone_" + h + "_" + i, "");
    }

    /** Marks a torrent as "keep" and adds its file to the Downloads playlist (plays offline). */
    public void keep(String h, int file, String title, String streamUrl) {
        Store.putBool("tkeep_" + h, true);
        String path = null;
        TorrentHandle th = handle;
        TorrentInfo ti = info;
        if (th != null && ti != null && h.equals(hash)) {
            try {
                long[] prog = th.fileProgress();
                if (file < prog.length && prog[file] >= ti.files().fileSize(file)) {
                    path = ti.files().filePath(file, th.savePath());
                }
            } catch (Throwable ignored) {
            }
        }
        if (path == null) path = completePath(h, file);
        if (path != null) Store.putStr("tlocal_" + path, h + "|" + file);
        Store.add("Downloads", new Store.Item(title, path != null ? path : streamUrl, ""));
    }

    /**
     * Gets the torrent info and starts it. Blocks (up to ~2 minutes for magnets), so call it
     * from a background thread. Returns one playable item per video/audio file.
     */
    // ------------------------------------------------------------------ one file of a torrent
    /** "magnet:…#zhfile=2" = only file 2 of that torrent (in playlists, "send to TV", …). */
    public static final String FILE_MARK = "#zhfile=";

    // ---- top public trackers: UDP + HTTP, refreshed from ngosang/trackerslist ----
    // More trackers = more peers found = faster download start. These are stable, high-uptime trackers.
    private static final String[] BOOST_TRACKERS = {
        "udp://open.tracker.cl:1337/announce",
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://open.stealth.si:80/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.empire-js.us:1337/announce",
        "udp://movies.zsw.ca:6969/announce",
        "udp://tracker.birkenwald.de:6969/announce",
        "https://tracker.gbitt.info:443/announce",
        "https://tracker.tamersunion.org:443/announce",
        "https://opentracker.i2p.rocks:443/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://bt.ktrackers.com:6666/announce"
    };

    /**
     * Appends the current best-ranked public trackers (auto-updated daily) to a magnet link.
     * Delegates to TrackerList which fetches, probes and ranks trackers automatically.
     */
    public static String boostMagnet(android.content.Context ctx, String magnet) {
        return TrackerList.boostMagnet(ctx, magnet);
    }

    /** Convenience overload — context-free version uses the hardcoded fallback list only. */
    public static String boostMagnet(String magnet) {
        if (magnet == null || !magnet.startsWith("magnet:")) return magnet;
        StringBuilder sb = new StringBuilder(magnet);
        for (String tr : BOOST_TRACKERS) {
            String enc = android.net.Uri.encode(tr);
            if (!magnet.contains(enc) && !magnet.contains(tr)) sb.append("&tr=").append(enc);
        }
        return sb.toString();
    }

    public static String base(String uri) {
        if (uri == null) return "";
        int k = uri.indexOf(FILE_MARK);
        return k < 0 ? uri : uri.substring(0, k);
    }

    public static int chosenFile(String uri) {
        int k = uri == null ? -1 : uri.indexOf(FILE_MARK);
        if (k < 0) return -1;
        try {
            return Integer.parseInt(uri.substring(k + FILE_MARK.length()).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    public static String withFile(String uri, int file) {
        return base(uri) + FILE_MARK + file;
    }

    private volatile int preferFile = -1;

    /** Opens a torrent; with "#zhfile=N" only that file is returned (and downloaded first). */
    public List<Store.Item> open(String uri) throws Exception {
        int only = chosenFile(uri);
        preferFile = only;
        List<Store.Item> all = openAll(base(uri));
        if (only < 0) return all;
        for (Store.Item it : all) if (it.u.contains("/" + only + "/")) {
            List<Store.Item> one = new ArrayList<>();
            one.add(it);
            return one;
        }
        return all;
    }

    /** The files of a torrent (index, name, size, is video/song) — only the info, nothing is downloaded. */
    public List<Object[]> listFiles(String uri) throws Exception {
        uri = base(uri).trim();
        SessionManager s = session();
        File dir = baseDir();
        String key = "tmeta_" + Integer.toHexString(uri.hashCode());
        File saved = new File(Store.getStr(key, "/nonexistent"));
        TorrentInfo ti;
        if (saved.exists()) ti = new TorrentInfo(saved);
        else {
            byte[] data;
            if (uri.toLowerCase(Locale.US).startsWith("magnet:")) {
                data = s.fetchMagnet(uri, 120, dir);
                if (data == null) throw new Exception("Could not get the torrent info (no peers found). Try again later.");
            } else if (uri.startsWith("/")) {
                ti = new TorrentInfo(new File(uri));
                data = null;
            } else data = Net.fetch(uri, 20_000_000).data;
            if (data != null) {
                ti = TorrentInfo.bdecode(data);
                try {
                    File mf = new File(dir, ti.infoHash().toHex() + ".torrent");
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(mf)) {
                        o.write(data);
                    }
                    Store.putStr(key, mf.getAbsolutePath());   // playing it later needs no second fetch
                } catch (Exception ignored) {
                }
            } else ti = new TorrentInfo(new File(uri));
        }
        final FileStorage fs = ti.files();
        List<Object[]> out = new ArrayList<>();
        for (int i = 0; i < fs.numFiles(); i++) {
            if (fs.padFileAt(i)) continue;
            String n = fs.fileName(i);
            out.add(new Object[]{i, fs.filePath(i), fs.fileSize(i), Formats.isVideo(n) || Formats.isAudio(n)});
        }
        Collections.sort(out, (a, b) -> ((String) a[1]).compareToIgnoreCase((String) b[1]));
        return out;
    }

    private List<Store.Item> openAll(String uri) throws Exception {
        if (!Auth.featureOn("torrents")) throw new Exception("Torrents are switched off by the admin");
        final int token;
        synchronized (this) {
            if (handle != null && uri.trim().equals(activeUri) && activeItems != null) {
                return new ArrayList<>(activeItems);   // already running: no restart, no re-download
            }
            stopInternal(false);
            token = ++openToken;
            state = "Getting torrent info…";
            name = Formats.titleFromUrl(uri);
        }
        SessionManager s = session();
        File dir = baseDir();
        TorrentInfo ti;
        String key = "tmeta_" + Integer.toHexString(uri.trim().hashCode());
        File saved = new File(Store.getStr(key, "/nonexistent"));
        byte[] meta = null;
        if (saved.exists()) {
            state = "Opening saved torrent…";
            ti = new TorrentInfo(saved);                 // cached: no internet needed for the info
        } else if (uri.trim().toLowerCase(Locale.US).startsWith("magnet:")) {
            byte[] data = s.fetchMagnet(uri.trim(), 120, dir);
            if (data == null) throw new Exception("Could not get the torrent info (no peers found). Try again later or use another link.");
            ti = TorrentInfo.bdecode(data);
            meta = data;
        } else if (uri.trim().startsWith("/")) {
            ti = new TorrentInfo(new File(uri.trim()));
        } else {
            meta = Net.fetch(uri.trim(), 20_000_000).data;
            ti = TorrentInfo.bdecode(meta);
        }
        final String hx = ti.infoHash().toHex();
        if (meta != null) {
            try {
                File mf = new File(dir, hx + ".torrent");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(mf)) {
                    o.write(meta);
                }
                Store.putStr(key, mf.getAbsolutePath());
            } catch (Exception ignored) {
            }
        }
        File tdir = new File(dir, hx);
        //noinspection ResultOfMethodCallIgnored
        tdir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        tdir.setLastModified(System.currentTimeMillis());
        if (token != openToken) throw new Exception("Cancelled");

        final FileStorage fs = ti.files();
        List<Integer> media = new ArrayList<>();
        int biggest = -1;
        long biggestSize = -1;
        for (int i = 0; i < fs.numFiles(); i++) {
            if (fs.padFileAt(i)) continue;
            String n = fs.fileName(i);
            if (Formats.isVideo(n) || Formats.isAudio(n)) media.add(i);
            if (fs.fileSize(i) > biggestSize) {
                biggestSize = fs.fileSize(i);
                biggest = i;
            }
        }
        if (media.isEmpty() && biggest >= 0) media.add(biggest);
        if (media.isEmpty()) throw new Exception("This torrent has no files");
        Collections.sort(media, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return fs.filePath(a).compareToIgnoreCase(fs.filePath(b));
            }
        });
        final int want = Store.getInt("quality", 0);   // 0 = best, else 1080/720/480/360
        if (want > 0 && media.size() > 1) {
            int best = -1, bestScore = Integer.MAX_VALUE;
            for (int i = 0; i < media.size(); i++) {
                int q = qualityOf(fs.fileName(media.get(i)));
                if (q <= 0) continue;
                int score = q <= want ? want - q : 10000 + q;   // closest at or below the limit
                if (score < bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
            if (best > 0) media.add(0, media.remove(best));
        }
        int pf = preferFile;
        if (pf >= 0 && media.contains(pf)) {               // the file the user picked: download it first
            media.remove(Integer.valueOf(pf));
            media.add(0, pf);
        }

        Priority[] pr = Priority.array(Priority.IGNORE, fs.numFiles());
        pr[media.get(0)] = Priority.DEFAULT;
        state = "Checking saved data…";
        File rf = resumeFile(hx);
        s.download(ti, tdir, rf.isFile() ? rf : null, pr, null, TorrentFlags.SEQUENTIAL_DOWNLOAD);

        TorrentHandle th = null;
        for (int k = 0; k < 150 && th == null; k++) {
            TorrentHandle h = s.find(ti.infoHash());
            if (h != null && h.isValid()) th = h;
            else Thread.sleep(100);
        }
        if (th == null) throw new Exception("Could not start the torrent");
        th.unsetFlags(TorrentFlags.AUTO_MANAGED);
        th.resume();

        String h = hx;
        if (!uri.trim().startsWith("/") || !uri.contains("/cache/")) Store.putStr("torsrc_" + h, uri.trim());
        else {
            // keep a copy of uploaded .torrent files so "Continue watching" can restart them
            try {
                File keep = new File(ctx.getFilesDir(), "torrent_files");
                //noinspection ResultOfMethodCallIgnored
                keep.mkdirs();
                File dst = new File(keep, h + ".torrent");
                java.nio.channels.FileChannel in = new java.io.FileInputStream(uri.trim()).getChannel();
                java.nio.channels.FileChannel out = new java.io.FileOutputStream(dst).getChannel();
                out.transferFrom(in, 0, in.size());
                in.close();
                out.close();
                Store.putStr("torsrc_" + h, dst.getAbsolutePath());
            } catch (Exception ignored) {
            }
        }
        synchronized (this) {
            if (token != openToken) {
                s.remove(th);
                throw new Exception("Cancelled");
            }
            handle = th;
            info = ti;
            hash = h;
            activeFile = media.get(0);
            applySaver(th, ti, activeFile);
            name = ti.name();
            state = "Downloading";
        }

        List<Store.Item> out = new ArrayList<>();
        for (int idx : media) {
            String fn = fs.fileName(idx);
            String sz = String.format(Locale.US, "  · %.1f GB", fs.fileSize(idx) / 1073741824.0);
            out.add(new Store.Item(fn + (media.size() > 1 ? sz : ""), "http://127.0.0.1:" + RemoteService.PORT + "/torrent/" + h + "/" + idx + "/"
                    + Uri.encode(fn), ""));
        }
        synchronized (this) {
            activeUri = uri.trim();
            activeItems = new ArrayList<>(out);
        }
        return out;
    }

    private volatile String activeUri = null;
    private volatile List<Store.Item> activeItems = null;

    /** 2160/1080/720/480/360 from a file name, or 0. */
    static int qualityOf(String n) {
        String l = n.toLowerCase(Locale.US);
        if (l.contains("2160") || l.contains("4k")) return 2160;
        if (l.contains("1080")) return 1080;
        if (l.contains("720")) return 720;
        if (l.contains("576") || l.contains("540")) return 576;
        if (l.contains("480")) return 480;
        if (l.contains("360")) return 360;
        return 0;
    }

    /** Stops downloading but KEEPS the data (so playing again needs no internet). */
    public synchronized void stop() {
        openToken++;
        stopInternal(false);
    }

    public void stopAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                stop();
            }
        }).start();
    }

    private void stopInternal(boolean deleteFiles) {
        TorrentHandle th = handle;
        if (th != null && TorrentDownloads.has(hash) && !deleteFiles) th = null;   // keep downloading for later
        activeUri = null;
        activeItems = null;
        handle = null;
        info = null;
        hash = "";
        activeFile = -1;
        state = "idle";
        if (th != null && session != null) {
            if (!deleteFiles) saveResumeNow(th);
            try {
                if (deleteFiles) session.remove(th, SessionHandle.DELETE_FILES);
                else session.remove(th);
            } catch (Throwable ignored) {
            }
        }
    }

    /** The file being downloaded now (-1 = none). */
    public int activeFile() {
        return handle == null ? -1 : activeFile;
    }

        public String currentHash() {
        return hash == null ? "" : hash;
    }

    public boolean isActiveHash(String h) {
        return handle != null && hash.equals(h);
    }

    public boolean isActive() {
        return handle != null;
    }

    /** Makes the requested file the one being downloaded. Returns its size, or -1. */
    public synchronized long prepare(String h, int file) {
        TorrentHandle th = handle;
        TorrentInfo ti = info;
        if (th == null || ti == null || !hash.equals(h)) return -1;
        FileStorage fs = ti.files();
        if (file < 0 || file >= fs.numFiles()) return -1;
        if (file != activeFile) {
            Priority[] pr = Priority.array(Priority.IGNORE, fs.numFiles());
            pr[file] = Priority.DEFAULT;
            th.prioritizeFiles(pr);
            th.clearPieceDeadlines();
            activeFile = file;
            applySaver(th, ti, file);
        }
        return fs.fileSize(file);
    }

    public InputStream stream(String h, int file, long from, long to) throws IOException {
        TorrentHandle th = handle;
        TorrentInfo ti = info;
        if (th == null || ti == null || !hash.equals(h)) throw new IOException("Torrent is not active");
        FileStorage fs = ti.files();
        String path = fs.filePath(file, th.savePath());
        return new PieceStream(th, path, fs.fileOffset(file), fs.fileSize(file), ti.pieceLength(),
                ti.numPieces(), from, to);
    }

    private final class PieceStream extends InputStream {
        private final TorrentHandle th;
        private final String path;
        private final long fileOffset, fileSize;
        private final int pieceLen, lastPiece;
        private final long end;
        private long pos;
        private RandomAccessFile raf;
        private volatile boolean closed;
        private int lastPrioritized = -1;

        PieceStream(TorrentHandle th, String path, long fileOffset, long fileSize, int pieceLen, int numPieces,
                    long from, long to) {
            this.th = th;
            this.path = path;
            this.fileOffset = fileOffset;
            this.fileSize = fileSize;
            this.pieceLen = pieceLen;
            this.lastPiece = (int) Math.min(numPieces - 1, (fileOffset + Math.max(0, fileSize - 1)) / pieceLen);
            this.pos = from;
            this.end = to;
        }

        private final java.util.LinkedHashSet<Integer> mine = new java.util.LinkedHashSet<>();

        private void prioritize(int piece) {
            // read-ahead window of ~32 MB (at least 8 pieces) with rising deadlines
            int window = Math.max(8, (32 * 1024 * 1024) / Math.max(1, pieceLen));
            java.util.HashSet<Integer> now = new java.util.HashSet<>();
            for (int k = 0; k < window; k++) {
                int p = piece + k;
                if (p > lastPiece) break;
                now.add(p);
                if (mine.add(p)) want(th, p, 300 + k * 250);
                else if (!th.havePiece(p)) th.setPieceDeadline(p, 300 + k * 250);
            }
            // pieces of this stream's old window that are no longer ahead of it (a jump): let them go
            java.util.Iterator<Integer> it = mine.iterator();
            while (it.hasNext()) {
                int p = it.next();
                if (!now.contains(p)) {
                    it.remove();
                    unwant(th, p);
                }
            }
            lastPrioritized = piece;
        }

        private void waitFor(int piece) throws IOException {
            if (piece != lastPrioritized) prioritize(piece);
            long lastPush = System.currentTimeMillis();
            while (!th.havePiece(piece)) {
                if (closed || handle != th) throw new IOException("Torrent stopped");
                if (System.currentTimeMillis() - lastPush > 3000) {
                    prioritize(piece);
                    lastPush = System.currentTimeMillis();
                }
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    throw new IOException("Interrupted");
                }
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xff);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (closed) throw new IOException("closed");
            if (pos > end || pos >= fileSize) return -1;
            if (len == 0) return 0;
            long abs = fileOffset + pos;
            int piece = (int) (abs / pieceLen);
            waitFor(piece);
            long pieceEnd = (long) (piece + 1) * pieceLen;
            int n = (int) Math.min(len, Math.min(pieceEnd - abs, end - pos + 1));
            for (int tries = 0; ; tries++) {
                try {
                    if (raf == null) raf = new RandomAccessFile(path, "r");
                    raf.seek(pos);
                    int r = raf.read(b, off, n);
                    if (r > 0) {
                        pos += r;
                        return r;
                    }
                } catch (IOException e) {
                    if (tries > 150) throw e;
                    if (raf != null) {
                        try {
                            raf.close();
                        } catch (IOException ignored) {
                        }
                        raf = null;
                    }
                }
                if (tries > 150) throw new IOException("Could not read torrent data");
                if (tries == 3 || tries % 30 == 29) {
                    try {
                        th.flushCache();   // piece is downloaded but still in memory: write it out
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    throw new IOException("Interrupted");
                }
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed) for (int p : mine) unwant(th, p);   // the player left this spot: stop fetching it
            mine.clear();
            closed = true;
            if (raf != null) raf.close();
        }
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            TorrentHandle th = handle;
            o.put("active", th != null);
            o.put("name", name);
            o.put("state", state);
            if (th != null && th.isValid()) {
                TorrentStatus st = th.status();
                if (st.state() == TorrentStatus.State.CHECKING_FILES) o.put("state", "Checking saved data…");
                o.put("peers", st.numPeers());
                o.put("seeds", st.numSeeds());
                o.put("speed", st.downloadPayloadRate());
                o.put("progress", Math.round(st.progress() * 1000) / 10.0);
            }
        } catch (Exception ignored) {
        }
        return o;
    }

    public String shortStatus() {
        TorrentHandle th = handle;
        if (th == null) return state.equals("idle") ? "" : state;
        try {
            TorrentStatus st = th.status();
            if (st.state() == TorrentStatus.State.CHECKING_FILES) {
                return String.format(Locale.US, "Checking saved data… %.0f%%", st.progress() * 100f);
            }
            return String.format(Locale.US, "Torrent: %d peers · %.1f MB/s · %.1f%%",
                    st.numPeers(), st.downloadPayloadRate() / 1048576f, st.progress() * 100f);
        } catch (Exception e) {
            return "Torrent";
        }
    }
}
