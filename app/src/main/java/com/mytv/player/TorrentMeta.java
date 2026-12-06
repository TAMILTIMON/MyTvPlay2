package com.mytv.player;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A .torrent file read without the torrent engine: its info hash, name, trackers and files —
 * so a .torrent link / file can be turned into a magnet link (Seedr's app connection only takes
 * magnets) and its file list shown at once. Pure Java.
 */
final class TorrentMeta {

    String hash = "";               // v1 info hash, 40 hex
    String name = "";
    final List<String> trackers = new ArrayList<>();
    final List<String> paths = new ArrayList<>();
    final List<Long> sizes = new ArrayList<>();
    /** The torrent engine's number for each file (padding files count there, but aren't listed here). */
    final List<Integer> indexes = new ArrayList<>();

    long total() {
        long t = 0;
        for (long s : sizes) t += s;
        return t;
    }

    /** magnet:?xt=urn:btih:…&dn=…&tr=… */
    String magnet() {
        StringBuilder sb = new StringBuilder("magnet:?xt=urn:btih:").append(hash);
        try {
            if (!name.isEmpty()) sb.append("&dn=").append(URLEncoder.encode(name, "UTF-8").replace("+", "%20"));
            for (int i = 0; i < Math.min(12, trackers.size()); i++)
                sb.append("&tr=").append(URLEncoder.encode(trackers.get(i), "UTF-8"));
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    /** Reads a .torrent; throws when the bytes aren't one. */
    static TorrentMeta parse(byte[] b) throws Exception {
        if (b == null || b.length < 2 || b[0] != 'd') throw new Exception(T.t("That is not a .torrent file"));
        Reader r = new Reader(b);
        Object root = r.value();
        if (!(root instanceof Dict)) throw new Exception(T.t("That is not a .torrent file"));
        Dict d = (Dict) root;
        Dict info = d.dict("info");
        if (info == null || d.infoStart < 0) throw new Exception(T.t("This .torrent has no info part"));
        TorrentMeta m = new TorrentMeta();
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(b, d.infoStart, d.infoEnd - d.infoStart);         // the hash of the exact info bytes
        m.hash = hex(sha.digest());
        m.name = info.str("name.utf-8");
        if (m.name.isEmpty()) m.name = info.str("name");
        Set<String> tr = new LinkedHashSet<>();
        String a = d.str("announce");
        if (!a.isEmpty()) tr.add(a);
        List<?> al = d.list("announce-list");
        if (al != null) for (Object tier : al) {
            if (tier instanceof List) for (Object t : (List<?>) tier) if (t instanceof byte[]) tr.add(utf8((byte[]) t));
        }
        m.trackers.addAll(tr);
        List<?> files = info.list("files");
        if (files == null) {                                         // one file
            m.paths.add(m.name);
            m.sizes.add(info.num("length"));
            m.indexes.add(0);
        } else {
            int idx = -1;
            for (Object o : files) {
                if (!(o instanceof Dict)) continue;
                idx++;
                Dict f = (Dict) o;
                List<?> p = f.list("path.utf-8");
                if (p == null) p = f.list("path");
                StringBuilder sb = new StringBuilder(m.name);
                if (p != null) for (Object part : p) if (part instanceof byte[]) sb.append('/').append(utf8((byte[]) part));
                if (f.str("attr").contains("p")) continue;            // a padding file
                m.paths.add(sb.toString());
                m.sizes.add(f.num("length"));
                m.indexes.add(idx);
            }
        }
        return m;
    }

    // ------------------------------------------------------------------ bencode

    private static final class Dict {
        final java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        int infoStart = -1, infoEnd = -1;

        Dict dict(String k) {
            Object o = map.get(k);
            return o instanceof Dict ? (Dict) o : null;
        }

        List<?> list(String k) {
            Object o = map.get(k);
            return o instanceof List ? (List<?>) o : null;
        }

        String str(String k) {
            Object o = map.get(k);
            return o instanceof byte[] ? utf8((byte[]) o) : "";
        }

        long num(String k) {
            Object o = map.get(k);
            return o instanceof Long ? (Long) o : 0;
        }
    }

    private static final class Reader {
        final byte[] b;
        int i;
        int depth;

        Reader(byte[] b) {
            this.b = b;
        }

        Object value() throws Exception {
            if (i >= b.length) throw new Exception("bad torrent");
            if (++depth > 64) throw new Exception("bad torrent");
            try {
                byte c = b[i];
                if (c == 'd') {
                    i++;
                    Dict d = new Dict();
                    while (i < b.length && b[i] != 'e') {
                        String k = utf8(bytes());
                        int start = i;
                        Object v = value();
                        if (depth == 1 && k.equals("info")) {        // top-level info: remember where its bytes are
                            d.infoStart = start;
                            d.infoEnd = i;
                        }
                        d.map.put(k, v);
                    }
                    i++;
                    return d;
                }
                if (c == 'l') {
                    i++;
                    List<Object> l = new ArrayList<>();
                    while (i < b.length && b[i] != 'e') l.add(value());
                    i++;
                    return l;
                }
                if (c == 'i') {
                    int e = indexOf('e', i);
                    long v = Long.parseLong(new String(b, i + 1, e - i - 1, Charset.forName("US-ASCII")));
                    i = e + 1;
                    return v;
                }
                if (c >= '0' && c <= '9') return bytes();
                throw new Exception("bad torrent");
            } finally {
                depth--;
            }
        }

        byte[] bytes() throws Exception {
            int colon = indexOf(':', i);
            int n = Integer.parseInt(new String(b, i, colon - i, Charset.forName("US-ASCII")));
            if (n < 0 || colon + 1 + n > b.length) throw new Exception("bad torrent");
            byte[] out = new byte[n];
            System.arraycopy(b, colon + 1, out, 0, n);
            i = colon + 1 + n;
            return out;
        }

        int indexOf(char ch, int from) throws Exception {
            for (int k = from; k < b.length && k < from + 32; k++) if (b[k] == ch) return k;
            throw new Exception("bad torrent");
        }
    }

    private static String utf8(byte[] b) {
        return new String(b, Charset.forName("UTF-8"));
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
