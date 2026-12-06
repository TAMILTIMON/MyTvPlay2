package com.mytv.player;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ⭐ Torrent playlist: movies / series saved for later, kept inside ZH Play (not lost in Downloads).
 * Each entry keeps its magnet link and, when there is one, the .torrent file itself (so its files open
 * instantly, even when nobody shares it right now). Later: look inside, download on the phone and play on
 * the TV, let the TV download it, or send it to Seedr. Goes with ZH Play's backup, and has its own
 * export / import file to take it to a new phone.
 */
final class TorrentPlaylist {
    private TorrentPlaylist() {
    }

    static final class Entry {
        String hash = "", name = "", magnet = "", source = "", note = "";
        long size, added;
        int files;
        boolean hasFile;

        JSONObject json() throws Exception {
            return new JSONObject().put("hash", hash).put("name", name).put("magnet", magnet).put("source", source)
                    .put("note", note).put("size", size).put("added", added).put("files", files).put("hasFile", hasFile);
        }

        static Entry of(JSONObject o) {
            Entry e = new Entry();
            e.hash = o.optString("hash");
            e.name = o.optString("name");
            e.magnet = o.optString("magnet");
            e.source = o.optString("source");
            e.note = o.optString("note");
            e.size = o.optLong("size");
            e.added = o.optLong("added");
            e.files = o.optInt("files");
            e.hasFile = o.optBoolean("hasFile");
            return e;
        }
    }

    private static Context app;
    private static List<Entry> cache;

    static void init(Context c) {
        if (app == null && c != null) app = c.getApplicationContext();
    }

    private static File dir() {
        File d = new File(app.getFilesDir(), "torrent_playlist");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** The saved .torrent of an entry (or null). */
    static File torrentFile(Entry e) {
        File f = new File(dir(), e.hash + ".torrent");
        return e.hasFile && f.isFile() ? f : null;
    }

    /** What to open / send: the saved .torrent here on this device, else the magnet. */
    static String localLink(Entry e) {
        File f = torrentFile(e);
        return f != null ? f.getAbsolutePath() : e.magnet;
    }

    static synchronized List<Entry> all(Context c) {
        init(c);
        if (cache == null) {
            cache = new ArrayList<>();
            try {
                File f = new File(dir(), "index.json");
                if (f.isFile()) {
                    JSONArray a = new JSONArray(new String(read(f), Charset.forName("UTF-8")));
                    for (int i = 0; i < a.length(); i++) cache.add(Entry.of(a.getJSONObject(i)));
                }
            } catch (Exception ignored) {
            }
        }
        return new ArrayList<>(cache);
    }

    private static synchronized void save() {
        try {
            JSONArray a = new JSONArray();
            for (Entry e : cache) a.put(e.json());
            File tmp = new File(dir(), "index.json.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(a.toString().getBytes(Charset.forName("UTF-8")));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(new File(dir(), "index.json"));                // never a half-written list
        } catch (Exception ignored) {
        }
    }

    static synchronized Entry find(Context c, String hash) {
        for (Entry e : all(c)) if (e.hash.equalsIgnoreCase(hash)) return e;
        return null;
    }

    /**
     * Save a magnet link or .torrent contents. Returns the entry (an existing one is updated, never doubled).
     * torrent may be null for a magnet.
     */
    static synchronized Entry add(Context c, String magnet, byte[] torrent, String source) throws Exception {
        init(c);
        all(c);
        Entry e = new Entry();
        if (torrent != null) {
            TorrentMeta m = TorrentMeta.parse(torrent);
            e.hash = m.hash;
            e.name = m.name;
            e.magnet = m.magnet();
            e.size = m.total();
            e.files = m.paths.size();
            e.hasFile = true;
            try (FileOutputStream o = new FileOutputStream(new File(dir(), m.hash + ".torrent"))) {
                o.write(torrent);
            }
        } else {
            if (magnet == null || !magnet.startsWith("magnet:")) throw new Exception(T.t("Not a magnet link"));
            e.hash = btih(magnet);
            if (e.hash.isEmpty()) throw new Exception(T.t("This magnet link has no torrent ID"));
            e.name = TorrentPeek.dn(magnet);
            e.magnet = magnet;
        }
        if (e.name.isEmpty()) e.name = "Torrent " + e.hash.substring(0, 8);
        e.source = source == null ? "" : source;
        e.added = System.currentTimeMillis();
        for (int i = 0; i < cache.size(); i++) {
            Entry old = cache.get(i);
            if (old.hash.equalsIgnoreCase(e.hash)) {                     // already saved: keep the best of both
                if (!e.hasFile && old.hasFile) {
                    e.hasFile = true;
                    e.size = old.size;
                    e.files = old.files;
                    e.magnet = old.magnet;
                    e.name = old.name;
                }
                if (e.size == 0) e.size = old.size;
                if (e.files == 0) e.files = old.files;
                if (e.note.isEmpty()) e.note = old.note;
                if (e.source.isEmpty()) e.source = old.source;
                e.added = old.added;
                cache.set(i, e);
                save();
                return e;
            }
        }
        cache.add(0, e);
        save();
        return e;
    }

    /** A magnet saved without its file list: the sizes once the engine has fetched them. */
    static synchronized void setDetails(String hash, long size, int files) {
        if (cache == null) return;
        for (Entry e : cache) if (e.hash.equalsIgnoreCase(hash)) {
            e.size = size;
            e.files = files;
        }
        save();
    }

    static synchronized void rename(String hash, String name) {
        if (cache == null) return;
        for (Entry e : cache) if (e.hash.equalsIgnoreCase(hash)) e.name = name;
        save();
    }

    static synchronized void setNote(String hash, String note) {
        if (cache == null) return;
        for (Entry e : cache) if (e.hash.equalsIgnoreCase(hash)) e.note = note == null ? "" : note;
        save();
    }

    static synchronized void remove(Context c, String hash) {
        all(c);
        for (int i = cache.size() - 1; i >= 0; i--) if (cache.get(i).hash.equalsIgnoreCase(hash)) cache.remove(i);
        //noinspection ResultOfMethodCallIgnored
        new File(dir(), hash.toLowerCase(Locale.US) + ".torrent").delete();
        save();
    }

    // ------------------------------------------------------------------ backup

    /** Everything, .torrent files included (base64), as one JSON array — for backups. */
    static JSONArray toJson(Context c) throws Exception {
        JSONArray a = new JSONArray();
        for (Entry e : all(c)) {
            JSONObject o = e.json();
            File f = torrentFile(e);
            if (f != null) o.put("torrent", android.util.Base64.encodeToString(read(f), android.util.Base64.NO_WRAP));
            a.put(o);
        }
        return a;
    }

    /** A backup's list put back (merged; nothing already saved is lost). Returns how many came in. */
    static int fromJson(Context c, JSONArray a) {
        int n = 0;
        for (int i = a.length() - 1; i >= 0; i--) {                     // oldest first: the list keeps its order
            try {
                JSONObject o = a.getJSONObject(i);
                String t = o.optString("torrent", "");
                byte[] data = t.isEmpty() ? null : android.util.Base64.decode(t, android.util.Base64.NO_WRAP);
                Entry e = add(c, o.optString("magnet"), data, o.optString("source"));
                synchronized (TorrentPlaylist.class) {
                    if (!o.optString("name").isEmpty()) e.name = o.optString("name");
                    e.note = o.optString("note", e.note);
                    if (o.optLong("added") > 0) e.added = o.optLong("added");
                    if (e.size == 0) e.size = o.optLong("size");
                    if (e.files == 0) e.files = o.optInt("files");
                    save();
                }
                n++;
            } catch (Exception ignored) {
            }
        }
        return n;
    }

    /** The playlist's own export file. */
    static String exportText(Context c) throws Exception {
        return new JSONObject().put("app", "zhplay-torrent-playlist").put("v", 1).put("time", System.currentTimeMillis())
                .put("items", toJson(c)).toString();
    }

    /**
     * Import a file: a torrent-playlist export, a full ZH Play backup (its torrents part), or a .torrent.
     * Returns how many were added.
     */
    static int importBytes(Context c, byte[] data, String source) throws Exception {
        if (data.length > 0 && data[0] == 'd') {                        // a .torrent file
            add(c, null, data, source);
            return 1;
        }
        String s = new String(data, Charset.forName("UTF-8")).trim();
        if (s.startsWith("magnet:")) {                                   // a text file of magnet links
            int n = 0;
            for (String line : s.split("\\s+")) if (line.startsWith("magnet:")) {
                add(c, line, null, source);
                n++;
            }
            return n;
        }
        JSONObject o = new JSONObject(s);
        if (o.has("items")) return fromJson(c, o.getJSONArray("items"));
        if (o.has("torrents")) return fromJson(c, o.getJSONArray("torrents"));
        throw new Exception(T.t("This isn't a torrent playlist or ZH Play backup"));
    }

    static String exportName() {
        return "ZHPlay-torrents-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new java.util.Date()) + ".json";
    }

    // ------------------------------------------------------------------ helpers

    /** The v1 torrent ID of a magnet link as 40 hex (base32 IDs converted), or "". Pure Java. */
    static String btih(String magnet) {
        int k = magnet.toLowerCase(Locale.US).indexOf("xt=urn:btih:");
        if (k < 0) return "";
        String v = magnet.substring(k + 12);
        int amp = v.indexOf('&');
        if (amp >= 0) v = v.substring(0, amp);
        v = v.trim();
        if (v.length() == 40) return v.toLowerCase(Locale.US);
        if (v.length() == 32) {                                          // base32
            String al = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
            StringBuilder hex = new StringBuilder();
            long buf = 0;
            int bits = 0;
            for (char ch : v.toUpperCase(Locale.US).toCharArray()) {
                int x = al.indexOf(ch);
                if (x < 0) return "";
                buf = (buf << 5) | x;
                bits += 5;
                while (bits >= 8) {
                    hex.append(String.format("%02x", (buf >> (bits - 8)) & 0xFF));
                    bits -= 8;
                }
            }
            return hex.toString();
        }
        return "";
    }

    private static byte[] read(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }
}
