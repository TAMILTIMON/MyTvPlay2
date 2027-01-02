package com.mytv.player;

import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import fi.iki.elonen.NanoHTTPD;

/** Phone web page: add links, play links/magnets now, and a full remote control. */
public class WebServer extends NanoHTTPD {
    private final Context ctx;

    public WebServer(Context c, int port) {
        super(port);
        ctx = c.getApplicationContext();
        BrowserRelay.Keep.init(ctx);
    }

    @Override
    public Response serve(IHTTPSession s) {
        try {
            String uri = s.getUri();
            if (uri.startsWith("/torrent/")) return torrent(s, uri);
            if (uri.startsWith("/local/")) return local(s, uri);   // random ids, needed by the TV player
            if (uri.startsWith("/relay/")) return relay(s, uri);   // 📺 site videos through this phone (random ids)
            if (uri.startsWith("/fs/")) return phoneFiles(s, uri);  // "let the TV see this phone's videos"
            if (uri.equals("/logo.png") || uri.equals("/favicon.png")) {   // ZH Play logo for the web page
                try {
                    InputStream in = ctx.getAssets().open(uri.substring(1));
                    Response r = newChunkedResponse(Response.Status.OK, "image/png", in);
                    r.addHeader("Cache-Control", "max-age=86400");
                    return r;
                } catch (Exception e) {
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "");
                }
            }

            Map<String, String> files = new HashMap<>();
            if (Method.POST.equals(s.getMethod())) s.parseBody(files);
            @SuppressWarnings("deprecation") Map<String, String> p = s.getParms();
            // Files shared by a phone are fetched from that phone: use the address this request came from
            // (the phone's own idea of its address can be a mobile-data / VPN one the TV can't reach).
            for (String k : new String[]{"url", "urls"}) {
                String v = p.get(k);
                if (v != null && !v.isEmpty()) {
                    StringBuilder fixed = new StringBuilder();
                    for (String u : v.split("\n")) fixed.append(fixed.length() > 0 ? "\n" : "").append(phoneLink(u, s.getRemoteIpAddress()));
                    p.put(k, fixed.toString());
                }
            }

            // ---- encrypted connection with the phone (ZhCrypt) ----
            if ("/hello".equals(uri)) {
                String pub = val(p, "pub");
                if (pub.isEmpty()) return fail("no key");
                return json(ZhCrypt.hello(pub).toString());
            }
            if ("/e".equals(uri)) return encrypted(s, p);

            // ---- sign the TV in from a phone (QR code on the TV) ----
            if ("/login".equals(uri)) {
                String c = val(p, "c");
                String ip = Net.ip();
                String link = "zhplay://tvlogin?ip=" + ip + "&port=" + RemoteService.PORT + "&c=" + android.net.Uri.encode(c);
                String intent = "intent://tvlogin?ip=" + ip + "&port=" + RemoteService.PORT + "&c=" + android.net.Uri.encode(c)
                        + "#Intent;scheme=zhplay;package=" + ctx.getPackageName() + ";end";
                String html = "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
                        + "<title>ZH Play</title><style>body{font-family:sans-serif;background:#0b0f1a;color:#fff;text-align:center;padding:40px 20px}"
                        + "a{display:block;margin:18px auto;max-width:360px;padding:16px;border-radius:28px;background:#8b5cf6;color:#fff;"
                        + "text-decoration:none;font-size:18px;font-weight:bold}p{color:#bbb}</style></head><body>"
                        + "<h2>Sign in ZH Play on the TV</h2><p>Opens ZH Play on this phone, which signs the TV in with your Google account.</p>"
                        + "<a href=\"" + intent + "\">Open ZH Play</a><a style='background:#334' href=\"" + link + "\">Open (other browsers)</a>"
                        + "<p>No ZH Play on this phone? Install it first, then scan again.</p></body></html>";
                return newFixedLengthResponse(Response.Status.OK, "text/html", html);
            }
            if ("/tvlogin".equals(uri)) {
                if (!isLocal(s)) return fail("Update ZH Play on this phone — signing in now uses the encrypted connection");
                // the code from the TV's QR — or a phone already paired with the remote PIN
                if (!Auth.tvCodeOk(val(p, "c")) && !allowed(s, uri, p)) return fail("That code has expired — scan the new QR on the TV");
                String mail = val(p, "email").trim();
                if (!mail.contains("@")) return fail("Sign in on the phone first");
                Auth.signIn(mail, val(p, "name"), val(p, "photo"));
                Cloud.adopt(val(p, "fb_uid"), val(p, "fb_refresh"));      // control from anywhere, same account
                Auth.tvCodeUsed();
                Auth.refresh(ctx, true, null);
                return msg("TV signed in as " + mail);
            }

            // ---- remote PIN ----
            if ("/pair".equals(uri)) {
                if (!Pair.enabled()) return json("{\"ok\":true,\"token\":\"open\"}");
                final String pin = Pair.pin();
                Remote.MAIN.post(new Runnable() {
                    public void run() {
                        UiKit.makeToast(ctx, "📱 A phone is connecting — PIN: " + pin,
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                });
                if (val(p, "pin").isEmpty()) return fail("Enter the PIN shown on the TV");
                String tok = Pair.pair(val(p, "pin"));
                if (tok == null) return fail("Wrong PIN. Look at the TV screen.");
                // paired over plain Wi-Fi (web page, older app): a 6-hour pass instead of the lasting key
                if (!isLocal(s)) tok = ZhCrypt.issueTicket(6 * 3600 * 1000L, true);
                return json(new JSONObject().put("ok", true).put("token", tok).toString());
            }
            if (!allowed(s, uri, p)) {
                Response r = newFixedLengthResponse(Response.Status.UNAUTHORIZED, "application/json",
                        "{\"ok\":false,\"auth\":true,\"msg\":\"Enter the PIN shown on the TV\"}");
                r.addHeader("Cache-Control", "no-store");
                return r;
            }
            // a TV that must sign in (or is blocked / in maintenance) only answers status until then
            if (Auth.locked(ctx) && !"/ping".equals(uri) && !"/state".equals(uri) && !"/status".equals(uri)) {
                return fail("The TV must sign in first — scan the QR code on the TV, or tap “Sign in this TV” on your phone");
            }

            switch (uri) {
                case "/data":
                    return json(Store.toJson(100));

                case "/page": {
                    int from = 0;
                    try {
                        from = Integer.parseInt(val(p, "from"));
                    } catch (Exception ignored) {
                    }
                    return json(Store.pageJson(val(p, "playlist"), from, 200, val(p, "q")));
                }

                case "/add": {
                    String u = val(p, "url");
                    if (!Formats.looksPlayable(u)) return fail("That does not look like a link (http://, https://, magnet:, rtsp:// …)");
                    // a channel list link (m3u/pls)? add all its channels instead of the single link
                    List<Store.Item> ch = Formats.maybeList(u) ? readChannelList(u) : null;
                    if (ch != null && !ch.isEmpty()) {
                        int n = Store.addAll(val(p, "playlist"), ch);
                        Store.putStr("plsrc_" + (val(p, "playlist").isEmpty() ? "My Playlist" : val(p, "playlist")), u);
                        return json(new JSONObject().put("ok", true).put("msg", n + " channels added").toString());
                    }
                    Store.add(val(p, "playlist"), new Store.Item(val(p, "title"), u, val(p, "sub")));
                    return ok();
                }

                case "/expand": {
                    String pl = val(p, "playlist");
                    int idx = Integer.parseInt(val(p, "idx"));
                    List<Store.Item> items = Store.items(pl);
                    if (idx < 0 || idx >= items.size()) return fail("Not found");
                    List<Store.Item> ch = readChannelList(items.get(idx).u);
                    if (ch == null || ch.isEmpty()) return fail("This link is a single video, not a channel list");
                    java.util.Set<Integer> one = new java.util.HashSet<>();
                    one.add(idx);
                    Store.delMany(pl, one);
                    int n = Store.addAll(pl, ch);
                    return msg(n + " channels added");
                }

                case "/savequeue": {
                    final PlayerActivity pl = Remote.player;
                    if (pl == null) return fail("Nothing is playing on the TV");
                    List<Store.Item> q = Remote.call(new Callable<List<Store.Item>>() {
                        public List<Store.Item> call() {
                            return pl.queueCopy();
                        }
                    });
                    String name = val(p, "playlist").isEmpty() ? "IPTV" : val(p, "playlist");
                    Store.delPlaylist(name);
                    int n = Store.addAll(name, q);
                    return msg(n + " saved to playlist “" + name + "”");
                }

                case "/qsearch": {
                    final PlayerActivity pl = Remote.player;
                    if (pl == null) return json("{\"items\":[]}");
                    final String q = val(p, "q");
                    org.json.JSONArray a = Remote.call(new Callable<org.json.JSONArray>() {
                        public org.json.JSONArray call() throws Exception {
                            return pl.searchQueue(q);
                        }
                    });
                    return json(new JSONObject().put("items", a).toString());
                }

                case "/import": {
                    String text = val(p, "text");
                    String link = val(p, "link");
                    if (text.isEmpty() && !link.isEmpty()) text = Net.fetchText(link);
                    List<Store.Item> l = Store.parseM3u(text);
                    if (l.isEmpty()) return fail("No video links found in that playlist.");
                    int n = Store.addAll(val(p, "playlist"), l);
                    if (!link.isEmpty()) Store.putStr("plsrc_" + (val(p, "playlist").isEmpty() ? "My Playlist" : val(p, "playlist")), link);
                    return json("{\"ok\":true,\"added\":" + n + "}");
                }

                case "/del":
                    Store.delItem(val(p, "playlist"), Integer.parseInt(val(p, "idx")));
                    return ok();

                case "/move":
                    Store.moveItem(val(p, "playlist"), Integer.parseInt(val(p, "idx")), Integer.parseInt(val(p, "dir")));
                    return ok();

                case "/delmany": {
                    String pl = val(p, "playlist");
                    int n;
                    if ("1".equals(val(p, "all"))) {
                        n = Store.delMatching(pl, val(p, "q"), ints(val(p, "except")));
                    } else {
                        n = Store.delMany(pl, ints(val(p, "idx")));
                    }
                    return msg(n + " deleted");
                }

                case "/backup": {
                    Response r = newFixedLengthResponse(Response.Status.OK, "application/json", Backup.build(ctx));
                    r.addHeader("Content-Disposition", "attachment; filename=\"" + Backup.fileName() + "\"");
                    return r;
                }

                case "/restore": {
                    String text = val(p, "text");
                    if (text.isEmpty() && files.get("file") != null) text = new String(readFile(new File(files.get("file"))), "UTF-8");
                    if (text.isEmpty()) return fail("Choose a backup file");
                    return msg(Backup.restore(text));
                }

                case "/subsearch": {
                    org.json.JSONArray a = new org.json.JSONArray();
                    List<SubSearch.Hit> hits = SubSearch.search(val(p, "q"));
                    for (SubSearch.Hit h : hits) a.put(SubSearch.label(h));
                    return json(new JSONObject().put("ok", true).put("items", a).toString());
                }

                case "/subpick": {
                    int si = Integer.parseInt(val(p, "i"));
                    List<SubSearch.Hit> hits = SubSearch.last;
                    if (si < 0 || si >= hits.size()) return fail("Search again");
                    File f = SubSearch.download(ctx, hits.get(si));
                    return msg(command("subfile", f.getAbsolutePath(), ""));
                }

                case "/dl": {
                    if (!Formats.looksPlayable(val(p, "url"))) return fail("Paste a magnet or .torrent link");
                    int[] chosen = csvInts(val(p, "files"));               // ZH Torrent: chosen files, add paused
                    return msg(TorrentDownloads.add(ctx, val(p, "url"), chosen, "1".equals(val(p, "paused"))));
                }

                case "/dllist":
                    return json(new JSONObject().put("items", TorrentDownloads.json()).put("night", TorrentDownloads.nightOnly())
                            .put("settings", TorrentDownloads.settingsJson()).toString());

                // ---- ZH Torrent (the phone controls the TV's downloads)
                case "/dlpause":
                    TorrentDownloads.pause(val(p, "src"));
                    return msg("Paused");

                case "/dlresume":
                    TorrentDownloads.resume(val(p, "src"));
                    return msg("Resumed");

                case "/dltop":
                    TorrentDownloads.moveTop(val(p, "src"));
                    return msg("Moved to the top");

                case "/dlrecheck":
                    TorrentDownloads.recheck(val(p, "src"));
                    return msg("Checking the downloaded data…");

                case "/dlconn":
                    return json(TorrentDownloads.connections(val(p, "src")).toString());

                case "/dlboost":
                    TorrentDownloads.boost(val(p, "src"));
                    return msg("🚀 Looking for more peers…");

                case "/dlpauseall":
                    TorrentDownloads.pauseAll();
                    return msg("All paused");

                case "/dlresumeall":
                    TorrentDownloads.resumeAllPaused();
                    return msg("All resumed");

                case "/dlclear":
                    TorrentDownloads.clearFinished();
                    return msg("Finished ones removed from the list");

                case "/dlset":
                    TorrentManagerActivity.applySetting(val(p, "k"), val(p, "v"));
                    return msg("Saved");

                case "/dlsetfiles": {
                    int[] chosen = csvInts(val(p, "files"));
                    if (chosen == null) return fail("Choose at least one file");
                    TorrentDownloads.setFiles(val(p, "src"), chosen);
                    return msg("Files updated");
                }

                case "/dlfiles": {
                    List<Object[]> fl = TorrentDownloads.files(val(p, "src"));
                    JSONArray fa = new JSONArray();
                    if (fl != null) for (Object[] f : fl)
                        fa.put(new JSONObject().put("i", f[0]).put("path", f[1]).put("size", f[2]).put("done", f[3]).put("on", f[4]));
                    return json(new JSONObject().put("files", fl == null ? null : fa).toString());
                }

                case "/dlplay": {
                    String src = val(p, "src");
                    int idx;
                    try {
                        idx = Integer.parseInt(val(p, "i"));
                    } catch (Exception e) {
                        return fail("Which file?");
                    }
                    String local = TorrentDownloads.filePath(src, idx);
                    boolean complete = false;
                    List<Object[]> fl = TorrentDownloads.files(src);
                    String name = "Video";
                    if (fl != null) for (Object[] f : fl) if ((Integer) f[0] == idx) {
                        complete = (Long) f[3] >= (Long) f[2] && local != null && new File(local).length() >= (Long) f[2];
                        String fp = (String) f[1];
                        name = fp.substring(fp.lastIndexOf('/') + 1);
                    }
                    Store.Item it = new Store.Item(name, complete ? local : TorrentEngine.withFile(src, idx), "");
                    Remote.play(ctx, Collections.singletonList(it), 0);
                    return msg("Playing on the TV");
                }

                case "/dlcancel":
                    TorrentDownloads.cancel(val(p, "src"), "1".equals(val(p, "del")));
                    return msg("Removed from Downloads");

                case "/dlnight":
                    Store.putBool("dl_night", "1".equals(val(p, "v")));
                    return msg(TorrentDownloads.nightOnly() ? "Downloads only at night (1–6 AM)" : "Downloads any time");

                case "/otherallow": {
                    if (SessionWatcher.available(ctx)) return msg("Already on");
                    if ("true".equals(System.getProperty("ro.config.low_ram")) || ((android.app.ActivityManager)
                            ctx.getSystemService(Context.ACTIVITY_SERVICE)).isLowRamDevice()) {
                        return fail("This TV is a low-memory model: turn on the 🔌 Full remote (ADB) — then other apps' videos show here");
                    }
                    if (!AdbClient.enabled()) return fail("Turn on the 🔌 Full remote (ADB) first, or TV Settings > Notification access > ZH Play");
                    String e = SessionWatcher.enableViaAdb(ctx);
                    return e == null ? msg("✅ The remote now shows videos from other apps") : fail(e);
                }

                case "/ticket": {                // a short-lived pass for a plain connection (asked over the encrypted one)
                    long ttl;
                    try {
                        ttl = Long.parseLong(val(p, "ttl"));
                    } catch (Exception e) {
                        ttl = 120000;
                    }
                    return json(new JSONObject().put("ok", true).put("ticket", ZhCrypt.issueTicket(ttl, "1".equals(val(p, "multi")))).toString());
                }
                case "/seedr/login": {           // the phone signs the TV into its Seedr account
                    if (!isLocal(s)) return fail("Update ZH Play on this phone — this now uses the encrypted connection");
                    if (val(p, "access").isEmpty()) return fail("Sign in to Seedr on the phone first");
                    SeedrApi.adopt(val(p, "access"), val(p, "refresh"), val(p, "device"), val(p, "email"));
                    return msg("Seedr on the TV: signed in as " + val(p, "email"));
                }
                case "/voice": {                 // a spoken sentence: play / search / open, in the app that was named
                    String q = val(p, "q").trim();
                    if (q.isEmpty()) return fail("Say something");
                    String res = VoiceCmd.run(ctx, q);
                    boolean bad = res.startsWith("✗") || res.startsWith("Couldn't") || res.contains("not installed");
                    return bad ? fail(res.replace("✗ ", "")) : msg(res);
                }
                case "/search": {
                    String q = val(p, "q").trim(), where = val(p, "where");
                    if (q.isEmpty()) return fail("Say or type something");
                    if ("type".equals(where)) {
                        String e = Remote.type(ctx, q);
                        return e == null ? msg("Typed: " + q) : fail(e);
                    }
                    if ("tcp".equals(where)) {
                        String r = TvSearch.channel(ctx, q);
                        return r != null ? msg(r) : fail("No channel or video found for: " + q);
                    }
                    String res = "tv".equals(where) ? TvSearch.everywhere(ctx, q)
                            : "ytplay".equals(where) ? TvSearch.youtubePlay(ctx, q) : TvSearch.youtube(ctx, q);
                    return res.startsWith("Couldn't") || res.contains("not installed") ? fail(res) : msg(res);
                }

                // ---- AI helpers (the AI itself runs on the phone; the TV only shares subtitle text)
                case "/subtext": {
                    PlayerActivity pl = Remote.player;
                    if (pl == null) return fail("Nothing is playing");
                    String f = pl.currentSubFile();
                    if (f == null) return fail("No subtitle loaded — load one (or Find subtitles online) for a recap");
                    long to = pl.positionMs(), from = Math.max(0, to - parseIntOr(val(p, "ms"), 600000));
                    String text = Subs.between(Subs.parse(new String(readFile(new File(f)), "UTF-8")), from, to);
                    return json(new JSONObject().put("ok", true).put("title", pl.titleNow()).put("pos", to).put("text", text).toString());
                }

                case "/subfile": {
                    PlayerActivity pl = Remote.player;
                    if (pl == null) return fail("Nothing is playing");
                    String f = pl.currentSubFile();
                    if (f == null) return fail("No subtitle loaded — load one first (or Find subtitles online)");
                    File sf = new File(f);
                    if (sf.length() > 3_000_000) return fail("Subtitle file too big");
                    return json(new JSONObject().put("ok", true).put("name", sf.getName()).put("text", new String(readFile(sf), "UTF-8")).toString());
                }

                case "/subput": {
                    String text = val(p, "text");
                    if (text.isEmpty()) return fail("Empty subtitle");
                    File d = new File(ctx.getCacheDir(), "subs");
                    //noinspection ResultOfMethodCallIgnored
                    d.mkdirs();
                    String nm = val(p, "name").replaceAll("[^A-Za-z0-9._-]", "_");
                    File out = new File(d, (nm.isEmpty() ? "translated" : nm) + ".srt");
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(out)) {
                        o.write(text.getBytes("UTF-8"));
                    }
                    return msg(command("subfile", out.getAbsolutePath(), ""));
                }

                case "/rename":
                    return Store.renamePlaylist(val(p, "playlist"), val(p, "name")) ? msg("Renamed") : fail("Name already used");

                case "/edit": {
                    int ei = Integer.parseInt(val(p, "idx"));
                    List<Store.Item> items = Store.items(val(p, "playlist"));
                    if (ei < 0 || ei >= items.size()) return fail("Not found");
                    Store.Item old = items.get(ei);
                    Store.setItem(val(p, "playlist"), ei, new Store.Item(val(p, "title"), val(p, "url").isEmpty() ? old.u : val(p, "url"),
                            old.s, old.g, old.l));
                    return msg("Saved");
                }

                case "/refreshlist": {
                    String pl = val(p, "playlist");
                    String src = Store.getStr("plsrc_" + pl, "");
                    if (src.isEmpty()) return fail("This playlist has no link to update from");
                    List<Store.Item> ch = readChannelList(src);
                    if (ch == null || ch.isEmpty()) return fail("Could not read the list");
                    Store.replaceAll(pl, ch);
                    return msg(ch.size() + " channels updated");
                }

                case "/scan":
                    if ("remove".equals(val(p, "do"))) return msg(ChannelScanner.removeDead(val(p, "playlist")) + " removed");
                    if ("status".equals(val(p, "do"))) return msg(ChannelScanner.status());
                    return msg(ChannelScanner.start(ctx, val(p, "playlist")));

                case "/fav":
                    return msg(Store.toggleFav(val(p, "url")) ? "★ Favourite" : "☆ Removed");

                case "/delpls": {
                    java.util.List<String> names = new java.util.ArrayList<>();
                    for (String n : val(p, "names").split("\n")) if (!n.trim().isEmpty()) names.add(n.trim());
                    return msg(Store.delPlaylists(names) + " playlists deleted");
                }

                case "/delpl":
                    Store.delPlaylist(val(p, "playlist"));
                    return ok();

                case "/playlist": {
                    if (!Family.playlistAllowed(val(p, "playlist"))) return fail("🔒 Locked for the kids profile");
                    if (Family.minutesLeft() == 0) return fail("⏰ Screen time for today is used up");
                    List<Store.Item> items = Store.items(val(p, "playlist"));
                    if (items.isEmpty()) return fail("That playlist is empty");
                    int idx = 0;
                    try {
                        idx = Integer.parseInt(val(p, "idx"));
                    } catch (Exception ignored) {
                    }
                    Remote.play(ctx, items, Math.max(0, Math.min(idx, items.size() - 1)));
                    return msg("Playing on the TV");
                }

                case "/playurls": {          // a list of links (e.g. a Seedr folder), played one after another
                    if (Family.minutesLeft() == 0) return fail("⏰ Screen time for today is used up");
                    List<Store.Item> items = new java.util.ArrayList<>();
                    try {
                        org.json.JSONArray arr = new org.json.JSONArray(val(p, "items"));
                        for (int k = 0; k < arr.length(); k++) {
                            org.json.JSONObject o = arr.optJSONObject(k);
                            if (o != null && Formats.looksPlayable(o.optString("u")))
                                items.add(new Store.Item(o.optString("t"), o.optString("u"), ""));
                        }
                    } catch (Exception e) {
                        return fail("Couldn't read the list");
                    }
                    if (items.isEmpty()) return fail("Nothing to play");
                    Store.addRecent(items.get(0));
                    Remote.play(ctx, items, 0);
                    return msg(items.size() > 1 ? "Playing " + items.size() + " videos on the TV" : "Playing on the TV");
                }

                case "/play": {
                    if (Family.minutesLeft() == 0) return fail("⏰ Screen time for today is used up");
                    String u = val(p, "url");
                    if (!Formats.looksPlayable(u)) return fail("Paste a link first (http://, https://, magnet:, rtsp:// …)");
                    final Store.Item it = new Store.Item(val(p, "title"), u, val(p, "sub"));
                    Store.addRecent(it);
                    final PlayerActivity pl = Remote.player;
                    if ("queue".equals(val(p, "mode")) && pl != null) {
                        Remote.call(new Callable<Object>() {
                            @Override
                            public Object call() {
                                pl.enqueue(it);
                                return null;
                            }
                        });
                        return msg("Added to the TV queue");
                    }
                    Remote.play(ctx, Collections.singletonList(it), 0);
                    if (App.visible == 0 && !Perms.overlayOk(ctx)) {
                        return msg("Sent — if the TV doesn't start, open ZH Play on the TV once, or allow “Display over other apps” in its ⚙ Settings");
                    }
                    return msg(Formats.isTorrent(u) ? "Starting torrent on the TV… (getting info can take a minute)"
                            : "Playing on the TV");
                }

                case "/ping":
                    return json(new JSONObject().put("app", "mytvplayer").put("name", Discovery.deviceName(ctx))
                            .put("tv", Ui.isTv(ctx)).put("ip", Net.ip()).put("mac", Net.mac()).put("enc", ZhCrypt.ENABLED ? ZhCrypt.VERSION : 0)
                            .put("code", PairCode.get())  // pairing code — IP stays hidden from UI
                            .put("share", Store.getBool("share_fs", false)).toString());

                case "/livescreen": {
                    // the phone watches this TV live: it waits at its address + port with a one-time key
                    final String phone = s.getRemoteIpAddress();
                    final int port = parseIntOr(val(p, "port"), 0);
                    final String key = val(p, "key");
                    if (port <= 0 || key.isEmpty()) return fail("Missing port / key");
                    if (CastScreenService.running) CastScreenService.stop(ctx);
                    if (AdbClient.enabled()) {
                        // ADB full remote on: Android's own screenrecord through ADB — no "Start now?" question;
                        // if that can't stream on this TV, fall back to screen capture
                        final Context cx = ctx;
                        LiveAdbStreamer.start(ctx, phone, port, key, () -> LiveConsentActivity.open(cx, phone, port, key));
                        return json(new JSONObject().put("ok", true).put("live", true).put("msg", T.t("Starting the live picture…")).toString());
                    }
                    boolean started = false;
                    if (App.visible == 0 && !Perms.overlayOk(ctx) && AdbClient.enabled()) {
                        try {
                            String o = AdbClient.shell(ctx, "am start -n " + ctx.getPackageName() + "/" + LiveConsentActivity.class.getName()
                                    + " --es " + LiveConsentActivity.IP + " " + phone + " --ei " + LiveConsentActivity.PORT + " " + port
                                    + " --es " + LiveConsentActivity.KEY + " " + key.replaceAll("[^A-Za-z0-9]", "") + " 2>&1");
                            started = o != null && !o.contains("Error");
                        } catch (Exception ignored) {
                        }
                    }
                    if (!started) LiveConsentActivity.open(ctx, phone, port, key);
                    JSONObject o = new JSONObject().put("ok", true).put("live", true)
                            .put("msg", AdbClient.enabled() ? T.t("Starting the live picture…") : T.t("If the TV asks \"Start now?\", press OK once"));
                    return json(o.toString());
                }

                case "/gamepad": {                                    // 🎮 phone as a game controller
                    if ("stop".equals(val(p, "op"))) {
                        TvGamepad.stop();
                        return json("{\"ok\":true}");
                    }
                    try {
                        String m = TvGamepad.start(ctx);
                        return json("{\"ok\":true,\"mode\":\"" + m + "\",\"port\":" + TvGamepad.UDP_PORT
                                + ",\"token\":" + TvGamepad.token() + "}");
                    } catch (Exception e) {
                        return fail(String.valueOf(e.getMessage()));
                    }
                }

                case "/touch": {                                      // 👆 tap / hold / drag on the TV from the phone's live picture
                    String why = TvTouch.run(ctx, val(p, "a"), parseFloatOr(val(p, "x"), 0.5f), parseFloatOr(val(p, "y"), 0.5f),
                            parseFloatOr(val(p, "x2"), -1f), parseFloatOr(val(p, "y2"), -1f), parseIntOr(val(p, "ms"), 300));
                    return why == null ? json("{\"ok\":true}") : fail(why);
                }

                case "/livestop":
                    LiveAdbStreamer.stop();
                    if (CastScreenService.running) CastScreenService.stop(ctx);
                    return msg("Stopped");

                case "/screen.jpg": {
                    try {
                        byte[] jp = TvScreen.jpeg(ctx, Math.max(320, Math.min(1280, parseIntOr(val(p, "w"), 720))));
                        Response r = newFixedLengthResponse(Response.Status.OK, "image/jpeg", new java.io.ByteArrayInputStream(jp), jp.length);
                        r.addHeader("Cache-Control", "no-store");
                        return r;
                    } catch (Exception e) {
                        return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "text/plain", String.valueOf(e.getMessage()));
                    }
                }

                case "/power": {
                    String d = val(p, "do");
                    if ("restartapp".equals(d)) {
                        Remote.MAIN.postDelayed(() -> {
                            android.content.Intent i = new android.content.Intent(ctx, MainActivity.class)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            ctx.startActivity(i);
                            System.exit(0);
                        }, 400);
                        return msg("Restarting ZH Play…");
                    }
                    if (!AdbClient.enabled()) return fail("Power controls need the 🔌 Full remote (ADB) on the TV");
                    String e = null;
                    switch (d) {
                        case "sleep": e = AdbClient.key(ctx, 223); break;      // screen off / standby
                        case "wake": e = AdbClient.key(ctx, 224); break;
                        case "power": e = AdbClient.key(ctx, 26); break;
                        case "reboot":
                            try {
                                AdbClient.shell(ctx, "svc power reboot || reboot");
                            } catch (Exception ex) {
                                // the connection drops when the TV restarts: that's expected
                            }
                            return msg("Restarting the TV…");
                        default: return fail("Unknown power action");
                    }
                    return e == null ? msg("✅") : fail(e);
                }

                case "/sharefs":
                    Store.putBool("share_fs", "1".equals(val(p, "v")));
                    return msg(Store.getBool("share_fs", false) ? "TVs can now see this device's videos" : "Sharing off");

                case "/devices": {
                    org.json.JSONArray a = new org.json.JSONArray();
                    a.put(new JSONObject().put("name", Discovery.deviceName(ctx)).put("ip", Net.ip()).put("me", true));
                    for (Discovery.Device d : Discovery.scanBlocking(9000)) {
                        a.put(new JSONObject().put("name", d.name).put("ip", d.ip).put("me", false));
                    }
                    return json(new JSONObject().put("devices", a).toString());
                }

                case "/playmany": {
                    String[] us = val(p, "urls").split("\\n");
                    String[] ts = val(p, "titles").split("\\n");
                    List<Store.Item> items = new java.util.ArrayList<>();
                    for (int i = 0; i < us.length; i++) {
                        if (!Formats.looksPlayable(us[i].trim())) continue;
                        items.add(new Store.Item(i < ts.length ? ts[i] : "", us[i].trim(), ""));
                    }
                    if (items.isEmpty()) return fail("Nothing to play");
                    return msg(playItems(items, val(p, "mode")));
                }

                // 🖼 ZH Home wallpaper from the phone: part=bg (16:9 JPEG) / part=fg (the person, PNG with see-through)
                case "/wallpaper": {
                    String tmp = files.get("file");
                    if (tmp == null) return fail("No picture");
                    String partName = val(p, "part");
                    boolean idlePic = partName.startsWith("idle_");             // the idle clock's own picture
                    boolean fg = "fg".equals(partName) || "idle_fg".equals(partName);
                    File out = idlePic ? ZhLauncherActivity.Wall.idleFile(ctx, fg) : ZhLauncherActivity.Wall.file(ctx, fg);
                    File part = new File(out.getPath() + ".part");
                    try (InputStream in = new FileInputStream(tmp);
                         java.io.OutputStream o = new java.io.FileOutputStream(part)) {
                        byte[] b = new byte[65536];
                        int n;
                        while ((n = in.read(b)) > 0) o.write(b, 0, n);
                    }
                    if (part.length() < 64 || !ZhLauncherActivity.Wall.isImage(part)) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        return fail("That is not a picture");
                    }
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                    if (!part.renameTo(out)) return fail("Couldn't save the picture on the TV");
                    ZhLauncherActivity.Wall.changed();
                    return msg(idlePic ? (fg ? "Idle depth layer saved" : "Idle picture saved on the TV")
                            : fg ? "Depth layer saved" : "Wallpaper saved on the TV");
                }
                case "/vfx": {                                        // 🎚 Equalizer Pro for the video player, from the phone
                    if (!val(p, "spec").isEmpty()) {                  // the TV's live spectrum for the phone's curve
                        JSONObject o = new JSONObject().put("ok", true).put("playing", Remote.player != null);
                        int[] b = TvSpectrum.bands(ctx);
                        if (b != null) {
                            org.json.JSONArray a = new org.json.JSONArray();
                            for (int x : b) a.put(x);
                            o.put("spec", a);
                        } else o.put("why", TvSpectrum.why());
                        return json(o.toString());
                    }
                    if (p.containsKey("mix51") || p.containsKey("spdif")) {   // sound switches from the phone
                        String k = p.containsKey("mix51") ? "mix51" : "spdif";
                        command(k, "1".equals(val(p, k)) ? "1" : "0", "");
                    }
                    JSONObject o = new JSONObject().put("ok", true);
                    if (p.containsKey("s")) {
                        String r = TvFxSync.receive(val(p, "s"));
                        if (!"ok".equals(r)) return fail(r);
                    }
                    if (!val(p, "get").isEmpty()) o.put("state", TvFxSync.state("vfx_"));
                    // what the phone should know: is a film playing, and can effects reach its sound at all
                    o.put("playing", Remote.player != null).put("spdif", Store.getBool("spdif", false))
                            .put("mix51", Store.getBool("mix51", false));
                    return json(o.toString());
                }
                case "/wallcfg": {                                    // style · color · dim · depth · layout · clear
                    if (!val(p, "clear").isEmpty()) {
                        ZhLauncherActivity.Wall.clear(ctx);
                        return msg("Wallpaper removed");
                    }
                    if (!val(p, "idle_clear").isEmpty()) {
                        ZhLauncherActivity.Wall.clearIdle(ctx);
                        return msg("Idle picture removed — the idle clock uses the home wallpaper again");
                    }
                    if (p.containsKey("idle_depth")) {
                        boolean on = "1".equals(val(p, "idle_depth")) || "true".equals(val(p, "idle_depth"));
                        Store.putBool(ZhLauncherActivity.Wall.K_IDLE_DEPTH, on);
                        if (!on) ZhLauncherActivity.Wall.idleFile(ctx, true).delete();
                    }
                    if (p.containsKey("style")) Store.putStr(ZhLauncherActivity.Wall.K_STYLE, val(p, "style"));
                    if (p.containsKey("color")) Store.putStr(ZhLauncherActivity.Wall.K_COLOR, val(p, "color"));
                    if (p.containsKey("dim")) Store.putInt(ZhLauncherActivity.Wall.K_DIM, Math.max(0, Math.min(80, parseIntSafe(val(p, "dim")))));
                    if (p.containsKey("depth")) Store.putBool(ZhLauncherActivity.Wall.K_DEPTH, "1".equals(val(p, "depth")) || "true".equals(val(p, "depth")));
                    if (p.containsKey("layout")) {
                        String lay = val(p, "layout");
                        Store.putStr(ZhLauncherActivity.K_LAYOUT, "full".equals(lay) || "cinema".equals(lay) ? lay : "wall");
                    }
                    if (p.containsKey("lat") && p.containsKey("lon")) {      // weather place (Cinema theme), chosen on the phone
                        Store.putStr(ZhWeather.K_LAT, val(p, "lat").replaceAll("[^0-9.\\-]", ""));
                        Store.putStr(ZhWeather.K_LON, val(p, "lon").replaceAll("[^0-9.\\-]", ""));
                        Store.putStr(ZhWeather.K_CITY, val(p, "city"));
                        ZhWeather.reset();
                    }
                    if (p.containsKey("face")) Store.putInt(StandByView.K_FACE, Math.max(0, Math.min(StandByView.FACES.length - 1, parseIntSafe(val(p, "face")))));
                    if ("0".equals(val(p, "depth")) || "false".equals(val(p, "depth"))) ZhLauncherActivity.Wall.dropFg(ctx);   // no depth: old person layer goes
                    String xm = ZhHomeExtras.apply(ctx, p);          // ✨ Home extras switches from the phone
                    ZhLauncherActivity.Wall.changed();
                    JSONObject o = ZhLauncherActivity.Wall.info(ctx);
                    ZhHomeExtras.info(o);
                    o.put("ok", true).put("msg", xm != null ? xm : "ZH Home updated");
                    return json(o.toString());
                }

                case "/torrentupload":
                case "/mediaupload": {
                    String tmp = files.get("file");
                    if (tmp == null) return fail("Choose a file first");
                    String name = val(p, "file").replaceAll(".*[/\\\\]", "").replaceAll("[^A-Za-z0-9._ ()\\[\\]-]", "_");
                    boolean tor = uri.equals("/torrentupload");
                    if (tor && !name.toLowerCase().endsWith(".torrent")) name = name + ".torrent";
                    File dir = new File(tor ? ctx.getCacheDir() : bigDir(), tor ? "torrent_files" : "uploads");
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                    File out = new File(dir, name);
                    if (!new File(tmp).renameTo(out)) {
                        try (InputStream in = new FileInputStream(tmp);
                             java.io.OutputStream o = new java.io.FileOutputStream(out)) {
                            byte[] b = new byte[65536];
                            int n;
                            while ((n = in.read(b)) > 0) o.write(b, 0, n);
                        }
                    }
                    Store.Item it = new Store.Item(name, out.getAbsolutePath(), "");
                    if (!val(p, "playlist").isEmpty()) {
                        Store.add(val(p, "playlist"), it);
                        return msg("Saved to playlist " + val(p, "playlist"));
                    }
                    return msg(playItems(Collections.singletonList(it), val(p, "mode")));
                }

                case "/apps": {
                    org.json.JSONArray a = new org.json.JSONArray();
                    for (AppsHub.App ap : AppsHub.favorites(ctx)) {
                        a.put(new JSONObject().put("name", ap.name).put("pkg", ap.pkg).put("installed", ap.installed)
                                .put("icon", ap.installed ? AppsHub.iconBase64(ctx, ap.pkg) : ""));
                    }
                    return json(new JSONObject().put("apps", a).toString());
                }

                case "/launch": {
                    final String pkg = val(p, "pkg");
                    if (pkg.isEmpty()) return fail("No app chosen");
                    if (!Family.appAllowed(pkg)) return fail("🔒 Locked for the kids profile");
                    // in the background Android blocks opening other apps: ADB can always do it
                    if (App.visible == 0 && AppsHub.installed(ctx, pkg) && TvSearch.openAppAdb(ctx, pkg)) {
                        return msg("Opening " + AppsHub.label(ctx, pkg));
                    }
                    if (App.visible == 0 && !Perms.overlayOk(ctx)) {
                        return fail("Open ZH Play on the TV first, or allow “Display over other apps” in its ⚙ Settings");
                    }
                    String r = Remote.call(new Callable<String>() {
                        public String call() {
                            return AppsHub.launch(ctx, pkg);
                        }
                    });
                    return msg(r);
                }

                case "/history": {
                    org.json.JSONArray a = new org.json.JSONArray();
                    for (Store.Watch w : Store.history()) {
                        a.put(new JSONObject().put("t", w.t).put("u", w.u).put("p", w.pos).put("l", w.len)
                                .put("thumb", Thumbs.file(ctx, w.u).exists() ? Thumbs.key(w.u) : ""));
                    }
                    return json(new JSONObject().put("items", a).toString());
                }

                case "/historydel":
                    Store.removeHistory(val(p, "url"));
                    return ok();

                case "/thumb": {
                    File f = Thumbs.byKey(ctx, val(p, "k"));
                    if (!f.exists()) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "");
                    Response r = newFixedLengthResponse(Response.Status.OK, "image/jpeg", new FileInputStream(f), f.length());
                    r.addHeader("Cache-Control", "max-age=300");
                    return r;
                }

                case "/present": {
                    // the phone sends a PDF to show full screen (it stays on the phone; the TV downloads it)
                    final String pu = val(p, "url");
                    if (pu.isEmpty()) return fail("No presentation");
                    boolean started = false;
                    if (App.visible == 0 && !Perms.overlayOk(ctx) && AdbClient.enabled() && PresentShowActivity.inst == null) {
                        try {
                            String o = AdbClient.shell(ctx, "am start -n " + ctx.getPackageName() + "/" + PresentShowActivity.class.getName()
                                    + " --es url '" + pu.replace("'", "") + "' --es title '" + val(p, "title").replace("'", "") + "' 2>&1");
                            started = o != null && !o.contains("Error");
                        } catch (Exception ignored) {
                        }
                    }
                    if (!started) PresentShowActivity.open(ctx, pu, val(p, "title"));
                    return msg("Opening the presentation");
                }

                case "/presentcmd":
                    return json(PresentShowActivity.cmd(val(p, "c"), val(p, "v"), val(p, "x"), val(p, "y")).toString());

                case "/presentstate":
                    return json(PresentShowActivity.state().toString());

                case "/mirror": {
                    // a phone wants to cast its screen: open the full-screen receiver (it listens on 8091)
                    if (!MirrorActivity.open) {
                        Intent mi = new Intent(ctx, MirrorActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        boolean started = false;
                        if (App.visible == 0 && !Perms.overlayOk(ctx) && AdbClient.enabled()) {
                            try {
                                String o = AdbClient.shell(ctx, "am start -n " + ctx.getPackageName() + "/" + MirrorActivity.class.getName() + " 2>&1");
                                started = o != null && !o.contains("Error");
                            } catch (Exception ignored) {
                            }
                        }
                        if (!started) ctx.startActivity(mi);
                    }
                    return msg("Ready for the screen");
                }

                case "/browse": {
                    final String u = val(p, "url");
                    Intent bi = new Intent(ctx, BrowserActivity.class);
                    if (!u.isEmpty()) bi.putExtra(BrowserActivity.EXTRA_URL, u);
                    bi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(bi);
                    return msg(App.visible == 0 && !Perms.overlayOk(ctx)
                            ? "Sent — open ZH Play on the TV if the browser doesn't appear" : "Opening the browser on the TV");
                }

                case "/bsync":                                 // ZH Browser: bookmarks, scripts and tabs sync with the phone
                    return json(BrowserSync.handle(p).toString());

                case "/state":
                    return json(state().toString());

                case "/options":
                    return json(PlayerActivity.optionsJson().toString());

                case "/crashlog": {                            // 🐞 the TV's crash logs (phone remote)
                    String act = val(p, "act");
                    if ("save".equals(act)) CrashLog.saveNow();
                    else if ("clear".equals(act)) CrashLog.clear();
                    JSONObject cr = new JSONObject();
                    cr.put("list", CrashLog.list());
                    return json(cr.toString());
                }

                case "/boostframes":                           // 🚀 phone boost: the phone's little pictures for the LED strip
                    LedSync.boostFrames(val(p, "sid"), (int) parseLongSafe(val(p, "w"), 48), (int) parseLongSafe(val(p, "h"), 27),
                            val(p, "frames"), val(p, "ait"), val(p, "ai"));
                    return json("{\"ok\":true}");

                case "/aijob":                                 // 📱 a phone helping the TV's AI asks for a picture
                    return json(AiHub.take(val(p, "id"), val(p, "name"), parseLongSafe(val(p, "wait"), 1500)).toString());

                case "/airesult":                              // 📱 …and says what it saw
                    AiHub.result(val(p, "id"), parseLongSafe(val(p, "job"), 0), (int) parseLongSafe(val(p, "ms"), 0), val(p, "labels"));
                    return json("{\"ok\":true}");

                case "/led":                                   // 💡 just the LED strip state (the phone's LED screen)
                    return json(LedSync.stateJson("1".equals(val(p, "pic")), "1".equals(val(p, "cam"))).toString());

                case "/cmd": {
                    String c = val(p, "c");
                    String v = val(p, "v");
                    String b = val(p, "b");
                    if (c != null && c.startsWith("led")) return msg(LedSync.remote(ctx, c, v));   // 💡 LED strip from the phone
                    if (c != null && (c.startsWith("enh_") || c.equals("tv_res") || c.equals("tv_ram")))   // (incl. enh_mode)
                        return msg(VideoEnhance.remote(ctx, c, v));            // ✨ movie enhancer + TV profile from the phone
                    if ("proeq".equals(c)) {                       // the music-style equalizer for the video player, on the TV
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> PowerEqActivity.openVideo(ctx));
                        return msg(T.t("Pro equalizer opened on the TV"));
                    }
                    if ("adbsetup".equals(c)) {
                        // runs on the TV; the TV shows "Allow debugging?" the first time
                        new Thread(() -> {
                            String e = AdbClient.connect(ctx, true);
                            Store.putBool("adb_on", e == null);
                            final String m2 = e == null ? "✅ Full remote is ON" : e;
                            Remote.MAIN.post(() -> UiKit.makeToast(ctx, m2, android.widget.Toast.LENGTH_LONG).show());
                        }).start();
                        return msg("On the TV: press “Allow” (tick “Always allow”) if it asks");
                    }
                    if ("adboff".equals(c)) {
                        Store.putBool("adb_on", false);
                        return msg("Full remote (ADB) off");
                    }
                    if ("palette".equals(c)) {
                        try {
                            int pi = Integer.parseInt(v);
                            Store.putInt("pal", pi);
                            Store.putInt("c_acc", 0);
                            Store.putInt("c_acc2", 0);
                            return msg("🎨 " + Palette.NAMES[Math.max(0, Math.min(Palette.NAMES.length - 1, pi))]
                                    + " (applies when you reopen a screen)");
                        } catch (Exception e) {
                            return fail("Bad palette");
                        }
                    }
                    if ("apptheme".equals(c)) {
                        Store.putStr("theme", v);
                        return msg("TV app theme: " + v + " (applies when you reopen a screen)");
                    }
                    if ("devname".equals(c)) {
                        Store.putStr("devname", v);
                        Discovery.unregister(ctx);
                        Discovery.register(ctx);
                        return msg("Renamed to " + v);
                    }
                    if ("subadd".equals(c)) {
                        if (!Formats.looksPlayable(v)) return fail("Paste a subtitle link first");
                        File f = Net.downloadSubtitle(ctx, v);
                        c = "subfile";
                        v = f.getAbsolutePath();
                    }
                    return msg(command(c, v, b));
                }

                case "/key": {
                    String k = val(p, "k");
                    if ("home".equals(k)) {
                        Remote.openHome(ctx);
                        return ok();
                    }
                    String err = Remote.press(ctx, k);
                    return err == null ? ok() : fail(err);
                }

                case "/voicemsg": {          // 🎙 a voice message from a phone on the same Wi-Fi
                    byte[] a;
                    try {
                        a = android.util.Base64.decode(val(p, "audio"), android.util.Base64.DEFAULT);
                    } catch (Exception e) {
                        return fail("The recording didn't arrive");
                    }
                    String err = VoiceMsg.receive(ctx, val(p, "from"), 0, a);
                    return err == null ? msg("🎙 Playing on the TV") : fail(err);
                }

                case "/sticker": {            // 🌟 a sticker from a phone on the same Wi-Fi
                    byte[] img;
                    try {
                        img = android.util.Base64.decode(val(p, "img"), android.util.Base64.DEFAULT);
                    } catch (Exception e) {
                        return fail("The sticker didn't arrive");
                    }
                    String err = StickerMsg.receive(ctx, val(p, "from"), 0, img, val(p, "anim"));
                    return err == null ? msg("🌟 On the TV now") : fail(err);
                }

                case "/stickercheck":         // 🌟 a phone left a sticker in the cloud: fetch it
                    if (VoiceMsg.off()) return fail("Stickers are switched off on this TV");
                    if (Cloud.signedIn()) StickerMsg.collectWaiting(ctx);
                    return msg("🌟 On the TV now");

                case "/voicecheck":           // 🎙 a phone left a message in the cloud: fetch it
                    if (VoiceMsg.off()) return fail("Voice messages are switched off on this TV");
                    if (Cloud.signedIn()) VoiceMsg.collectWaiting(ctx);
                    return msg("🎙 Playing on the TV");

                case "/settext": {           // the phone's whole text → the TV's box (keeps both exactly the same)
                    String err = Remote.setText(ctx, val(p, "text"));
                    return err == null ? msg("✅") : fail(err);
                }

                case "/type": {
                    String err = Remote.type(ctx, val(p, "text"));
                    return err == null ? msg("✅") : fail(err);
                }

                case "/subupload": {
                    String tmp = files.get("file");
                    if (tmp == null) return fail("Choose a subtitle file first");
                    byte[] data = readFile(new File(tmp));
                    File f = Net.saveSubtitle(ctx, data, val(p, "file"));
                    return msg(command("subfile", f.getAbsolutePath(), ""));
                }

                case "/torrentstop": {
                    final TorrentEngine te = TorrentEngine.get(ctx);
                    final String h = te.currentHash();
                    new Thread(() -> {
                        if (h.isEmpty()) te.stop();
                        else te.deleteData(h);
                    }).start();
                    return msg("Torrent stopped and its data deleted");
                }

                case "/tvinfo":
                    return json(TvInfo.json(ctx).toString());

                case "/tvtest": {
                    if (TvInfo.busy()) return fail("A test is already running");
                    final String t = val(p, "t");
                    new Thread(() -> {
                        if ("disk".equals(t)) TvInfo.diskTest(ctx, null);
                        else if ("bench".equals(t)) TvInfo.benchmark(null);
                        else TvInfo.speedTest(null);
                    }).start();
                    return msg("Test started on the TV…");
                }

                case "/tvclean":
                    return msg(TvInfo.clean(ctx));

                case "/tvapps": {
                    if (!AdbClient.enabled()) return fail("Turn on the 🔌 Full remote (ADB) first");
                    org.json.JSONArray a = new org.json.JSONArray();
                    for (TvInfo.Proc pr : TvInfo.running(ctx)) {
                        a.put(new JSONObject().put("name", pr.name).put("label", AppsHub.label(ctx, pr.name.split(":")[0]))
                                .put("mem", TvInfo.gb(pr.rss)));
                    }
                    return json(new JSONObject().put("ok", true).put("apps", a).toString());
                }

                case "/tvstop":
                    return msg(TvInfo.forceStop(ctx, val(p, "name")));

                case "/torrentcache": {
                    final TorrentEngine te = TorrentEngine.get(ctx);
                    if ("clear".equals(val(p, "do")) || "all".equals(val(p, "do"))) {
                        final boolean all = "all".equals(val(p, "do"));
                        new Thread(() -> te.clearCache(all)).start();
                        return msg(all ? "All saved torrents deleted" : "Saved torrents deleted (kept movies stay)");
                    }
                    return json(new JSONObject().put("bytes", TorrentEngine.cacheBytes(ctx)).toString());
                }

                case "/":
                case "/index.html":
                    try (InputStream in = ctx.getAssets().open("index.html")) {
                        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8",
                                new String(readStream(in), "UTF-8"));
                    }

                default:
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found");
            }
        } catch (Exception e) {
            return fail(e.getMessage() == null ? String.valueOf(e) : e.getMessage());
        }
    }

    /** Phone page, ping, and streams for the player itself are open; everything else needs the PIN token. */
    /** http://<any>:8080/local/… or /fs/… (a file shared by the phone) → the same link on the sender's address. */
    static String phoneLink(String u, String sender) {
        try {
            if (sender == null || sender.isEmpty() || sender.startsWith("127.") || sender.contains(":")) return u;
            java.net.URI x = new java.net.URI(u.trim());
            String path = x.getRawPath() == null ? "" : x.getRawPath();
            if ("http".equals(x.getScheme()) && x.getPort() == RemoteService.PORT && (path.startsWith("/local/") || path.startsWith("/fs/") || path.startsWith("/relay/") || path.startsWith("/torrent/"))
                    && !sender.equals(x.getHost())) {
                return "http://" + sender + ":" + RemoteService.PORT + path + (x.getRawQuery() == null ? "" : "?" + x.getRawQuery())
                        + (x.getRawFragment() == null ? "" : "#" + x.getRawFragment());
            }
        } catch (Exception ignored) {
        }
        return u;
    }

    /** True while a decrypted request (already checked) is being answered in memory. */
    private static final ThreadLocal<Boolean> TRUSTED = new ThreadLocal<>();

    /**
     * Answers a decrypted request directly, in memory: no second HTTP call, and it keeps the phone's
     * real address (so phone-shared videos are fetched from the phone, not from the TV itself).
     */
    private Object[] inner(final IHTTPSession outer, final String method, String pathAndQuery, JSONObject q) throws Exception {
        final String path = pathAndQuery.split("\\?", 2)[0];
        final Map<String, String> parms = new HashMap<>();
        if (pathAndQuery.contains("?")) {
            for (String kv : pathAndQuery.split("\\?", 2)[1].split("&")) {
                if (kv.isEmpty()) continue;
                String[] x = kv.split("=", 2);
                parms.put(java.net.URLDecoder.decode(x[0], "UTF-8"), x.length > 1 ? java.net.URLDecoder.decode(x[1], "UTF-8") : "");
            }
        }
        if (q != null) for (java.util.Iterator<String> it = q.keys(); it.hasNext(); ) {
            String k = it.next();
            parms.put(k, q.optString(k));
        }
        final Map<String, String> headers = new HashMap<>(outer.getHeaders());
        headers.remove("x-token");
        IHTTPSession fake = new IHTTPSession() {
            public void execute() {
            }

            public CookieHandler getCookies() {
                return outer.getCookies();
            }

            public Map<String, String> getHeaders() {
                return headers;
            }

            public InputStream getInputStream() {
                return new java.io.ByteArrayInputStream(new byte[0]);
            }

            public Method getMethod() {
                return "GET".equals(method) ? Method.GET : Method.POST;
            }

            @SuppressWarnings("deprecation")
            public Map<String, String> getParms() {
                return parms;
            }

            public Map<String, java.util.List<String>> getParameters() {
                Map<String, java.util.List<String>> m = new HashMap<>();
                for (Map.Entry<String, String> e : parms.entrySet()) m.put(e.getKey(), java.util.Collections.singletonList(e.getValue()));
                return m;
            }

            public String getQueryParameterString() {
                return "";
            }

            public String getUri() {
                return path;
            }

            public void parseBody(Map<String, String> files) {
            }

            public String getRemoteIpAddress() {
                return outer.getRemoteIpAddress();          // the phone's real address
            }

            public String getRemoteHostName() {
                return outer.getRemoteHostName();
            }
        };
        TRUSTED.set(Boolean.TRUE);
        Response r;
        try {
            r = serve(fake);
        } finally {
            TRUSTED.remove();
        }
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        InputStream in = r.getData();
        if (in != null) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0 && bo.size() < 4 * 1024 * 1024) bo.write(b, 0, n);
            in.close();
        }
        return new Object[]{r.getStatus().getRequestStatus(), bo.toByteArray()};
    }

    /** From this TV itself (also: requests that arrived encrypted and were opened here). */
    private static boolean isLocal(IHTTPSession s) {
        if (Boolean.TRUE.equals(TRUSTED.get())) return true;
        String ip = s.getRemoteIpAddress();
        return "127.0.0.1".equals(ip) || "::1".equals(ip) || Net.ip().equals(ip);
    }

    /** An encrypted request: open it, check who sent it, run it here, answer encrypted. */
    private Response encrypted(IHTTPSession s, Map<String, String> p) {
        byte[] key = ZhCrypt.tvKey(s.getHeaders().get("x-zh-s"));
        if (key == null) return json("{\"ok\":false,\"rehello\":true}");
        JSONObject in;
        try {
            in = new JSONObject(ZhCrypt.tvOpen(key, val(p, "d")));
        } catch (Exception e) {
            return json("{\"ok\":false,\"rehello\":true}");
        }
        try {
            String path = in.optString("p", "/ping"), get = in.optString("g", "");
            JSONObject q = in.optJSONObject("q");
            String target = get.isEmpty() ? path : get.split("\\?")[0];
            boolean auth = !Pair.enabled() || Pair.valid(in.optString("t")) || ZhCrypt.ticketOk(in.optString("t"))
                    || (!in.optString("z").isEmpty() && Cloud.signedIn() && Cloud.uid().equals(Cloud.verify(in.optString("z"))));
            boolean open = target.equals("/ping") || target.equals("/pair") || target.equals("/");     // same as before, no extras
            if ("/tvlogin".equals(target) && q != null && Auth.tvCodeOk(q.optString("c"))) open = true;
            JSONObject out = new JSONObject();
            if (!auth && !open) {
                out.put("c", 401).put("b", "{\"ok\":false,\"auth\":true,\"msg\":\"Enter the PIN shown on the TV\"}");
            } else if (!get.isEmpty()) {
                Object[] r = inner(s, "GET", get, null);
                out.put("c", (Integer) r[0]).put("x", Fcm.b64url((byte[]) r[1]));
            } else {
                Object[] r = inner(s, "POST", path, q);
                out.put("c", (Integer) r[0]).put("b", new String((byte[]) r[1], "UTF-8"));
            }
            return json(new JSONObject().put("d", ZhCrypt.seal(key, out.toString())).toString());
        } catch (Exception e) {
            return fail("encrypted request failed");
        }
    }

    /** Runs a request on this TV's own server (loopback). → {status, body bytes} */
    private static Object[] loop(String method, String path, JSONObject q) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + RemoteService.PORT + path).openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(60000);
            c.setRequestMethod(method);
            if ("POST".equals(method)) {
                StringBuilder body = new StringBuilder();
                if (q != null) for (java.util.Iterator<String> it = q.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (body.length() > 0) body.append('&');
                    body.append(java.net.URLEncoder.encode(k, "UTF-8")).append('=').append(java.net.URLEncoder.encode(q.optString(k), "UTF-8"));
                }
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                try (java.io.OutputStream o = c.getOutputStream()) {
                    o.write(body.toString().getBytes("UTF-8"));
                }
            }
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            if (in != null) {
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0 && bo.size() < 4 * 1024 * 1024) bo.write(b, 0, n);
                in.close();
            }
            return new Object[]{code, bo.toByteArray()};
        } finally {
            c.disconnect();
        }
    }

    private boolean allowed(IHTTPSession s, String uri, Map<String, String> p) {
        if (Boolean.TRUE.equals(TRUSTED.get())) return true;       // decrypted + already checked in encrypted()
        if (!Pair.enabled()) return true;
        if (uri.equals("/") || uri.equals("/index.html") || uri.equals("/ping") || uri.equals("/favicon.ico")) return true;
        String ip = s.getRemoteIpAddress();
        if ("127.0.0.1".equals(ip) || "::1".equals(ip) || Net.ip().equals(ip)) return true;
        String t = s.getHeaders().get("x-token");
        if (t == null || t.isEmpty()) t = p.get("t");
        if (Pair.valid(t) || ZhCrypt.ticketOk(t)) return true;
        // a phone signed in with the same Google account (checked with Firebase): no PIN needed
        String z = s.getHeaders().get("x-zh-id");
        return z != null && !z.isEmpty() && Cloud.signedIn() && Cloud.uid().equals(Cloud.verify(z));
    }

    /** Downloads an .m3u/.pls link; returns its channels, or null when it is a single HLS video. */
    private List<Store.Item> readChannelList(String u) {
        try {
            String url = u.split("\\|")[0];
            String text = url.startsWith("/") ? new String(readFile(new File(url)), "UTF-8") : Net.fetchText(url);
            if (text.contains("#EXT-X-")) return null;
            return Formats.ext(url).equals("pls") ? Store.parsePls(text) : Store.parseM3u(text);
        } catch (Exception e) {
            return null;
        }
    }

    private static int parseIntOr(String v, int d) {
        try {
            return Integer.parseInt(v);
        } catch (Exception e) {
            return d;
        }
    }

    private static float parseFloatOr(String v, float d) {
        try {
            return Float.parseFloat(v);
        } catch (Exception e) {
            return d;
        }
    }

    /** Folder roots this device shares (only when "share_fs" is on). */
    private static List<File> shareRoots() {
        List<File> l = new java.util.ArrayList<>();
        l.add(android.os.Environment.getExternalStorageDirectory());
        File[] st = new File("/storage").listFiles();
        if (st != null) for (File f : st) if (!f.getName().equals("self") && !f.getName().equals("emulated")) l.add(f);
        return l;
    }

    private static boolean insideShare(File f) {
        try {
            String c = f.getCanonicalPath();
            for (File r : shareRoots()) if (c.startsWith(r.getCanonicalPath())) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    /** /fs/list?p=…  and  /fs/file/<name>?p=…  — read-only, videos / music only. */
    private Response phoneFiles(IHTTPSession s, String uri) throws Exception {
        if (!Store.getBool("share_fs", false)) return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Sharing is off");
        @SuppressWarnings("deprecation") Map<String, String> p = s.getParms();
        String path = val(p, "p");
        if (uri.startsWith("/fs/list")) {
            org.json.JSONArray dirs = new org.json.JSONArray(), fls = new org.json.JSONArray();
            if (path.isEmpty()) {
                for (File r : shareRoots()) dirs.put(new JSONObject().put("n", r.getAbsolutePath()).put("p", r.getAbsolutePath()));
            } else {
                File d = new File(path);
                if (!insideShare(d)) return fail("Not shared");
                File[] k = d.listFiles();
                if (k != null) {
                    java.util.Arrays.sort(k, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                    for (File f : k) {
                        if (f.getName().startsWith(".") || f.getName().equals("Android")) continue;
                        if (f.isDirectory()) dirs.put(new JSONObject().put("n", f.getName()).put("p", f.getAbsolutePath()));
                        else if (Formats.isMedia(f.getName()) || Formats.isSub(f.getName()))
                            fls.put(new JSONObject().put("n", f.getName()).put("p", f.getAbsolutePath()).put("s", f.length()));
                    }
                }
            }
            return json(new JSONObject().put("ok", true).put("dirs", dirs).put("files", fls).toString());
        }
        File f = new File(path);
        if (!insideShare(f) || !f.isFile()) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "");
        long size = f.length(), start = 0, end = size - 1;
        String range = s.getHeaders().get("range");
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            String rr = range.substring(6).split(",")[0];
            int dash = rr.indexOf('-');
            String a = rr.substring(0, Math.max(0, dash)).trim(), b = dash >= 0 ? rr.substring(dash + 1).trim() : "";
            if (a.isEmpty()) start = Math.max(0, size - Long.parseLong(b));
            else {
                start = Long.parseLong(a);
                if (!b.isEmpty()) end = Math.min(Long.parseLong(b), size - 1);
            }
            partial = true;
        }
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        in.getChannel().position(start);
        Response r = newFixedLengthResponse(partial ? Response.Status.PARTIAL_CONTENT : Response.Status.OK,
                Formats.mime(f.getName()), in, end - start + 1);
        r.addHeader("Accept-Ranges", "bytes");
        if (partial) r.addHeader("Content-Range", "bytes " + start + "-" + end + "/" + size);
        LocalShare.keepAwakePublic(ctx);
        return r;
    }

    private static java.util.Set<Integer> ints(String csv) {
        java.util.Set<Integer> s = new java.util.HashSet<>();
        for (String x : csv.split(",")) {
            try {
                if (!x.trim().isEmpty()) s.add(Integer.parseInt(x.trim()));
            } catch (Exception ignored) {
            }
        }
        return s;
    }

    private File bigDir() {
        File best = ctx.getCacheDir();
        File[] ext = ctx.getExternalCacheDirs();
        if (ext != null) for (File e : ext) if (e != null && e.getUsableSpace() > best.getUsableSpace()) best = e;
        return best;
    }

    private String playItems(final List<Store.Item> items, String mode) throws Exception {
        final PlayerActivity pl = Remote.player;
        if ("queue".equals(mode) && pl != null) {
            Remote.call(new Callable<Object>() {
                @Override
                public Object call() {
                    for (Store.Item it : items) pl.enqueue(it);
                    return null;
                }
            });
            return items.size() + " added to the TV queue";
        }
        if (items.size() == 1) Store.addRecent(items.get(0));
        Remote.play(ctx, items, 0);
        if (App.visible == 0 && !Perms.overlayOk(ctx)) {
            return "Sent — if the TV doesn't start, open ZH Play on the TV once, or allow “Display over other apps” in its ⚙ Settings";
        }
        return Formats.isTorrent(items.get(0).u) ? "Starting torrent on the TV… (can take a minute)" : "Playing on the TV";
    }

    /** Streams a file picked on this phone to the TV (HTTP range requests supported). */
    private Response local(IHTTPSession s, String uri) throws Exception {
        String[] parts = uri.split("/");
        if (parts.length < 3) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Bad link");
        android.net.Uri u = LocalShare.get(parts[2]);
        if (u == null) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "File no longer shared");
        String name = parts.length > 3 ? parts[3] : "";
        LocalShare.Opened probe = LocalShare.open(ctx, u, 0);
        long size = probe.size;
        String range = s.getHeaders().get("range");
        if (size <= 0 || range == null || !range.startsWith("bytes=")) {
            Response r = size > 0 ? newFixedLengthResponse(Response.Status.OK, Formats.mime(name), probe.in, size)
                    : newChunkedResponse(Response.Status.OK, Formats.mime(name), probe.in);
            r.addHeader("Accept-Ranges", "bytes");
            return r;
        }
        probe.in.close();
        String rr = range.substring(6);
        int comma = rr.indexOf(',');
        if (comma >= 0) rr = rr.substring(0, comma);
        int dash = rr.indexOf('-');
        long start = 0, end = size - 1;
        String a = rr.substring(0, Math.max(0, dash)).trim(), b = dash >= 0 ? rr.substring(dash + 1).trim() : "";
        if (a.isEmpty()) {
            if (!b.isEmpty()) start = Math.max(0, size - Long.parseLong(b));
        } else {
            start = Long.parseLong(a);
            if (!b.isEmpty()) end = Math.min(Long.parseLong(b), size - 1);
        }
        if (start >= size || start > end) {
            Response r = newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "");
            r.addHeader("Content-Range", "bytes */" + size);
            return r;
        }
        LocalShare.Opened o = LocalShare.open(ctx, u, start);
        Response r = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, Formats.mime(name), o.in, end - start + 1);
        r.addHeader("Accept-Ranges", "bytes");
        r.addHeader("Content-Range", "bytes " + start + "-" + end + "/" + size);
        return r;
    }

    /** "3,5,7" → {3,5,7}; null when empty. */
    private static int[] csvInts(String v) {
        if (v == null || v.trim().isEmpty()) return null;
        String[] parts = v.split(",");
        List<Integer> l = new ArrayList<>();
        for (String x : parts) {
            try {
                l.add(Integer.parseInt(x.trim()));
            } catch (Exception ignored) {
            }
        }
        if (l.isEmpty()) return null;
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    /** 📺 The TV reads a site's video through this phone (ZH Browser cast / Send to TV). */
    private Response relay(IHTTPSession s, String uri) {
        String host = s.getHeaders().get("host");
        String self = "http://" + (host == null || host.isEmpty() ? Net.ip() + ":" + RemoteService.PORT : host);
        BrowserRelay.Answer a = BrowserRelay.fetch(uri, s.getQueryParameterString(), s.getHeaders().get("range"), self);
        Response.Status st = a.code == 206 ? Response.Status.PARTIAL_CONTENT
                : a.code == 404 || a.code == 410 ? Response.Status.NOT_FOUND
                : a.code == 416 ? Response.Status.RANGE_NOT_SATISFIABLE
                : a.code == 401 || a.code == 403 ? Response.Status.FORBIDDEN
                : a.code >= 400 ? Response.Status.SERVICE_UNAVAILABLE : Response.Status.OK;
        Response r = a.length >= 0 ? newFixedLengthResponse(st, a.mime, a.body, a.length) : newChunkedResponse(st, a.mime, a.body);
        for (Map.Entry<String, String> h : a.headers.entrySet()) r.addHeader(h.getKey(), h.getValue());
        r.addHeader("Access-Control-Allow-Origin", "*");
        return r;
    }

    private JSONObject state() throws Exception {
        final PlayerActivity pl = Remote.player;
        JSONObject o = null;
        if (pl != null) {
            try {
                o = Remote.call(new Callable<JSONObject>() {
                    @Override
                    public JSONObject call() throws Exception {
                        return pl.state();
                    }
                });
            } catch (Exception ignored) {
            }
        }
        BgState.wake(ctx);
        if (o == null) {
            o = new JSONObject().put("player", false);
            JSONObject other = BgState.other;
            if (other != null) o.put("other", other);
        }
        o.put("otherAllowed", SessionWatcher.available(ctx));
        o.put("device", Discovery.deviceName(ctx));
        o.put("apptheme", Store.getStr("theme", "dark"));
        o.put("lang", Store.getStr("lang", "en"));
        o.put("access", TvAccess.on() || AdbClient.enabled());
        o.put("adb", AdbClient.enabled());
        o.put("scan", ChannelScanner.status());
        o.put("profile", Family.label());
        o.put("signin", Auth.locked(ctx) && !Auth.signedIn());      // TV waiting for sign-in → phone offers it
        if (Cloud.signedIn()) o.put("cloud_id", Cloud.deviceId());   // the phone remembers it for "from anywhere"
        o.put("num", BgState.num);                  // a number box (PIN…) is open → phone shows its number pad
        o.put("kbd", BgState.kbd);                  // TV keyboard open → phone shows live typing (checked in the background)
        if (BgState.kbd) o.put("kbdText", Remote.currentText());   // what's already in that box → the phone shows it to edit
        o.put("settext", true);                     // this TV understands /settext (whole-text sync)
        o.put("batch", true);                       // …and cloud bundles (the fast lane from outside home)
        o.put("voice", !VoiceMsg.off());            // 🎙 voice messages allowed on this TV
        o.put("led", LedSync.stateJson());          // 💡 LED strip panel on the phone
        o.put("enh", VideoEnhance.json(ctx));       // ✨ movie enhancer + TV profile
        o.put("aihub", AiHub.json());               // 📱 phones helping the TV's AI
        o.put("boostPos", LedSync.boostPos());      // 🚀 phone boost: where the TV is in the phone's stream
        boolean tvDark = !"light".equals(Store.getStr("theme", "dark"));
        int[] pc = Palette.resolve(tvDark);
        o.put("pal", new JSONObject().put("i", Palette.index()).put("custom", Palette.hasCustom()).put("dark", tvDark)
                .put("acc", Palette.hex(pc[0])).put("acc2", Palette.hex(pc[1])).put("acc3", Palette.hex(pc[2]))
                .put("bg", Palette.hex(pc[3])).put("bg2", Palette.hex(pc[4])).put("card", Palette.hex(pc[5]))
                .put("bar", Palette.hex(pc[6])).put("text", Palette.hex(pc[7])).put("dim", Palette.hex(pc[8])));
        PlayerActivity.putSettings(o);
        o.put("torrent", TorrentEngine.get(ctx).status());
        return o;
    }

    private String command(final String c, final String v, final String b) throws Exception {
        final PlayerActivity pl = Remote.player;
        if (pl == null) {
            String r = SessionWatcher.control(ctx, c, v);
            if (r != null) return r;
        }
        if (pl != null) {
            return Remote.call(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    return pl.command(c, v, b);
                }
            });
        }
        String r = PlayerActivity.applySetting(c, v, b);
        return r != null ? r + " (applies when a video plays)" : "Nothing is playing on the TV";
    }

    // ---------- torrent streaming with HTTP range support ----------
    private Response torrent(IHTTPSession s, String uri) throws Exception {
        String[] parts = uri.split("/");
        if (parts.length < 4) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Bad link");
        String h = parts[2];
        int idx = Integer.parseInt(parts[3]);
        String fname = parts.length > 4 ? parts[4] : "";
        TorrentEngine te = TorrentEngine.get(ctx);
        long size = te.prepare(h, idx);
        PhoneTorrent.served();                                   // 📱→📺 the TV is watching from this phone
        if (!"127.0.0.1".equals(s.getRemoteIpAddress())) BrowserRelay.Keep.touch();   // keep the phone's Wi-Fi awake
        if (size < 0) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Torrent is not active");

        String range = s.getHeaders().get("range");
        long start = 0, end = size - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            String r = range.substring(6);
            int comma = r.indexOf(',');
            if (comma >= 0) r = r.substring(0, comma);
            int dash = r.indexOf('-');
            if (dash >= 0) {
                String a = r.substring(0, dash).trim(), b = r.substring(dash + 1).trim();
                if (a.isEmpty()) {
                    if (!b.isEmpty()) start = Math.max(0, size - Long.parseLong(b));
                } else {
                    start = Long.parseLong(a);
                    if (!b.isEmpty()) end = Math.min(Long.parseLong(b), size - 1);
                }
                partial = true;
            }
        }
        if (start >= size || start > end) {
            Response r = newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "");
            r.addHeader("Content-Range", "bytes */" + size);
            return r;
        }
        long len = end - start + 1;
        InputStream in = te.stream(h, idx, start, end);
        Response r = newFixedLengthResponse(partial ? Response.Status.PARTIAL_CONTENT : Response.Status.OK,
                Formats.mime(fname), in, len);
        r.addHeader("Accept-Ranges", "bytes");
        if (partial) r.addHeader("Content-Range", "bytes " + start + "-" + end + "/" + size);
        return r;
    }

    // ---------- helpers ----------
    private static byte[] readStream(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return o.toByteArray();
    }

    private static byte[] readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            return readStream(in);
        }
    }

    private static long parseLongSafe(String v, long def) {
        try {
            return v == null || v.isEmpty() ? def : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String val(Map<String, String> p, String k) {
        String v = p.get(k);
        return v == null ? "" : v.trim();
    }

    private Response json(String s) {
        Response r = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", s);
        r.addHeader("Cache-Control", "no-store");
        return r;
    }

    private Response ok() {
        return json("{\"ok\":true}");
    }

    private Response msg(String m) {
        try {
            return json(new JSONObject().put("ok", true).put("msg", m == null ? "" : m).toString());
        } catch (Exception e) {
            return ok();
        }
    }

    private Response fail(String m) {
        try {
            return json(new JSONObject().put("ok", false).put("msg", m).toString());
        } catch (Exception e) {
            return json("{\"ok\":false}");
        }
    }

    private static int parseIntSafe(String v) {
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
