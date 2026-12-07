package com.mytv.player;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * ⬇ ZH Torrent — a torrent manager like BitTorrent / µTorrent: add magnets and .torrent files, choose the
 * files, queue, pause / resume, speed limits, Wi-Fi / night only, keep sharing, play while downloading,
 * play on the TV. On the phone it can also show and control the TV's downloads.
 */
public class TorrentManagerActivity extends Activity {
    private static final int PICK_TORRENT = 7511;
    private static final String[] FILTERS = {"All", "Downloading", "Finished", "Paused", "Queued", "Seeding"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout list, filterRow, deviceRow;
    private TextView stats;
    private String filter = "All";
    private boolean onTv;                       // showing the TV's list (phone only)
    private JSONArray items = new JSONArray();
    private JSONObject settings = new JSONObject();
    private boolean alive, busy;

    static void open(Context c) {
        Intent i = new Intent(c, TorrentManagerActivity.class);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** Open with the add screen for this magnet / .torrent link (choose files next). */
    static void add(Context c, String link) {
        Intent i = new Intent(c, TorrentManagerActivity.class).putExtra("add", link);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private String tvIp() {
        return Store.getStr("last_tv", "");
    }

    private boolean hasTv() {
        return !Ui.isTv(this) && !tvIp().isEmpty();
    }

    // ------------------------------------------------------------------ screen

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        Shortcuts.labelTask(this);
        TorrentDownloads.resumeAll(this);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Ui.BG);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(14), dp(14), dp(14), dp(6));
        head.addView(UiKit.darkButton(this, "arrow-left", 42, false, v -> finish()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        tcol.setPadding(dp(12), 0, dp(8), 0);
        TextView t = Ui.text(this, 21, Ui.TEXT, true);
        t.setText("ZH Torrent");
        stats = Ui.text(this, 12, Ui.DIM, false);
        tcol.addView(t);
        tcol.addView(stats);
        head.addView(tcol, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(UiKit.darkButton(this, "plus", 42, true, v -> addDialog(null)), new LinearLayout.LayoutParams(dp(42), dp(42)));
        View g = new View(this);
        head.addView(g, new LinearLayout.LayoutParams(dp(6), 1));
        head.addView(UiKit.darkButton(this, "ellipsis-vertical", 42, false, v -> moreMenu()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        outer.addView(head);

        deviceRow = new LinearLayout(this);
        deviceRow.setPadding(dp(12), dp(2), dp(12), dp(2));
        outer.addView(deviceRow);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        filterRow = new LinearLayout(this);
        filterRow.setPadding(dp(12), dp(4), dp(12), dp(4));
        hs.addView(filterRow);
        outer.addView(hs);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), 0, dp(16), dp(32));
        sv.addView(list);
        outer.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(outer);

        String add = getIntent() == null ? null : getIntent().getStringExtra("add");
        if (add != null && !add.isEmpty()) {                               // from ZH Browser / the playlist: straight to the files
            if (add.startsWith("/")) {
                new Thread(() -> {
                    try {
                        final byte[] data = readAll(new FileInputStream(add));
                        main.post(() -> resolve(add, data));
                    } catch (Exception ex) {
                        main.post(() -> addDialog(null));
                    }
                }).start();
            } else if (add.startsWith("magnet:") || add.startsWith("http")) resolve(add, null);
            else addDialog(add);
        }
        drawChips();
    }

    @Override
    protected void onResume() {
        super.onResume();
        alive = true;
        tick();
    }

    @Override
    protected void onPause() {
        super.onPause();
        alive = false;
    }

    /** Refresh every 1.5 s while the screen is open. */
    private void tick() {
        if (!alive) return;
        load();
        main.postDelayed(this::tick, 1500);
    }

    private void load() {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            JSONArray a;
            JSONObject s;
            String err = null;
            try {
                if (onTv) {
                    JSONObject r = TvClient.post(tvIp(), "/dllist", new HashMap<String, String>());
                    a = r.optJSONArray("items");
                    s = r.optJSONObject("settings");
                    if (a == null) a = new JSONArray();
                    if (s == null) s = new JSONObject().put("night", r.optBoolean("night"));
                } else {
                    a = TorrentDownloads.json();
                    s = TorrentDownloads.settingsJson();
                }
            } catch (TvClient.AuthNeeded e) {
                a = new JSONArray();
                s = new JSONObject();
                err = T.t("Open the remote and enter the TV PIN first");
            } catch (Exception e) {
                a = new JSONArray();
                s = new JSONObject();
                err = onTv ? T.t("Cannot reach the TV") : e.getMessage();
            }
            final JSONArray fa = a;
            final JSONObject fs = s;
            final String fe = err;
            main.post(() -> {
                busy = false;
                items = fa;
                settings = fs;
                draw(fe);
            });
        }, "zh-torrent-ui").start();
    }

    private TextView chip(String label, boolean on, View.OnClickListener l) {
        TextView c = Ui.text(this, 13, on ? 0xFFFFFFFF : Ui.TEXT, true);
        c.setText(label);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(14), dp(8), dp(14), dp(8));
        if (on) c.setBackground(Ui.card(this, Ui.ACCENT, Ui.ACCENT, 18));
        else c.setBackground(Ui.focusCard(this, 18));
        c.setFocusable(true);
        c.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), 0, dp(4), 0);
        c.setLayoutParams(lp);
        return c;
    }

    private void drawChips() {
        deviceRow.removeAllViews();
        if (hasTv()) {
            deviceRow.addView(chip("📱 " + T.t("This phone"), !onTv, v -> {
                onTv = false;
                drawChips();
                load();
            }));
            deviceRow.addView(chip("📺 " + T.t("TV"), onTv, v -> {
                onTv = true;
                drawChips();
                load();
            }));
        }
        filterRow.removeAllViews();
        for (final String f : FILTERS) filterRow.addView(chip(T.t(f) + countFor(f), f.equals(filter), v -> {
            filter = f;
            drawChips();
            draw(null);
        }));
    }

    private String countFor(String f) {
        int n = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o != null && matches(o, f)) n++;
        }
        return n == 0 ? "" : " " + n;
    }

    private static boolean matches(JSONObject o, String f) {
        if (f.equals("All")) return true;
        String k = o.optString("kind", o.optBoolean("done") ? "Finished" : "Downloading");
        return k.equals(f);
    }

    private void draw(String err) {
        if (list == null) return;
        long down = settings.optLong("speedDown"), up = settings.optLong("speedUp"), free = settings.optLong("free", -1);
        stats.setText((onTv ? "TV  ·  " : "") + "↓ " + SeedrApi.fmtBytes(down) + "/s   ↑ " + SeedrApi.fmtBytes(up) + "/s"
                + (free >= 0 ? "   ·   " + SeedrApi.fmtBytes(free) + " " + T.t("free") : "")
                + (settings.optBoolean("night") ? "   ·   " + T.t("Night only") : "") + (settings.optBoolean("wifi") ? "   ·   " + T.t("Wi-Fi only") : "")
                + (settings.has("dht") ? "   ·   DHT " + settings.optLong("dht") : ""));
        list.removeAllViews();
        if (err != null) {
            TextView e = Ui.text(this, 14, 0xFFE0A050, false);
            e.setText(err);
            e.setPadding(0, dp(20), 0, 0);
            list.addView(e);
            return;
        }
        int shown = 0;
        for (int i = 0; i < items.length(); i++) {
            final JSONObject o = items.optJSONObject(i);
            if (o == null || !matches(o, filter)) continue;
            list.addView(row(o));
            shown++;
        }
        if (shown == 0) {
            TextView e = Ui.text(this, 14, Ui.DIM, false);
            e.setText(items.length() == 0 ? T.t("No torrents yet.\n\nTap + to add a magnet link or a .torrent file, or in ZH Browser tap a magnet → ⬇ Download with ZH Torrent.")
                    : T.t("Nothing here — try another tab."));
            e.setPadding(0, dp(30), 0, 0);
            list.addView(e);
        }
        // keep the tab counts fresh without rebuilding the whole screen too often
        for (int i = 0; i < filterRow.getChildCount() && i < FILTERS.length; i++)
            ((TextView) filterRow.getChildAt(i)).setText(T.t(FILTERS[i]) + countFor(FILTERS[i]));
    }

    private View row(final JSONObject o) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackground(Ui.focusCard(this, 16));
        row.setFocusable(true);
        String kind = o.optString("kind");
        TextView n = Ui.text(this, 15, Ui.TEXT, true);
        n.setText(icon(kind) + "  " + o.optString("name"));
        n.setMaxLines(2);
        row.addView(n);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(1000);
        pb.setProgress((int) Math.round(o.optDouble("progress") * 10));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, dp(8));
        plp.setMargins(0, dp(8), 0, dp(6));
        row.addView(pb, plp);
        TextView s = Ui.text(this, 12, Ui.DIM, false);
        StringBuilder sb = new StringBuilder();
        long size = o.optLong("size"), done = o.optLong("doneBytes");
        sb.append(String.format(Locale.US, "%.1f%%", o.optDouble("progress")));
        if (size > 0) sb.append("  ·  ").append(SeedrApi.fmtBytes(done)).append(" / ").append(SeedrApi.fmtBytes(size));
        if ("Downloading".equals(kind)) {
            sb.append("  ·  ↓ ").append(SeedrApi.fmtBytes(o.optLong("down"))).append("/s  ↑ ").append(SeedrApi.fmtBytes(o.optLong("up"))).append("/s");
            sb.append("\n").append(o.optInt("peers")).append(" ").append(T.t("peers")).append(" (").append(o.optInt("seeds")).append(" ").append(T.t("seeds")).append(")");
            long eta = o.optLong("eta", -1);
            if (eta > 0) sb.append("  ·  ").append(eta(eta)).append(" ").append(T.t("left"));
        } else {
            sb.append("\n").append(o.optString("state"));
        }
        s.setText(sb.toString());
        row.addView(s);
        row.setOnClickListener(v -> itemMenu(o));
        row.setOnLongClickListener(v -> {                                  // long-press: pause / resume at once
            boolean paused = o.optBoolean("paused");
            act(paused ? "/dlresume" : "/dlpause", o.optString("src"), null);
            return true;
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, dp(8), 0, 0);
        row.setLayoutParams(rlp);
        return row;
    }

    private static String icon(String kind) {
        switch (kind) {
            case "Downloading":
                return "⬇";
            case "Finished":
                return "✅";
            case "Paused":
                return "⏸";
            case "Seeding":
                return "⬆";
            default:
                return "⏳";
        }
    }

    private static String eta(long s) {
        if (s >= 86400) return (s / 86400) + "d " + (s % 86400 / 3600) + "h";
        if (s >= 3600) return (s / 3600) + "h " + (s % 3600 / 60) + "m";
        if (s >= 60) return (s / 60) + "m";
        return s + "s";
    }

    // ------------------------------------------------------------------ actions (here or on the TV)

    /** A command for one torrent, on this device or on the TV. extra may be null. */
    private void act(final String path, final String src, final HashMap<String, String> extra) {
        new Thread(() -> {
            String msg = null;
            try {
                if (onTv) {
                    HashMap<String, String> p = extra == null ? new HashMap<>() : extra;
                    if (src != null) p.put("src", src);
                    msg = TvClient.post(tvIp(), path, p).optString("msg", null);
                } else {
                    switch (path) {
                        case "/dlpause":
                            TorrentDownloads.pause(src);
                            break;
                        case "/dlresume":
                            TorrentDownloads.resume(src);
                            break;
                        case "/dltop":
                            TorrentDownloads.moveTop(src);
                            break;
                        case "/dlrecheck":
                            TorrentDownloads.recheck(src);
                            msg = T.t("Checking the downloaded data…");
                            break;
                        case "/dlboost":
                            TorrentDownloads.boost(src);
                            msg = "🚀 " + T.t("Looking for more peers…");
                            break;
                        case "/dlpauseall":
                            TorrentDownloads.pauseAll();
                            break;
                        case "/dlresumeall":
                            TorrentDownloads.resumeAllPaused();
                            break;
                        case "/dlclear":
                            TorrentDownloads.clearFinished();
                            break;
                        case "/dlcancel":
                            TorrentDownloads.cancel(src, extra != null && "1".equals(extra.get("del")));
                            break;
                        default:
                            break;
                    }
                }
            } catch (TvClient.AuthNeeded e) {
                msg = T.t("Open the remote and enter the TV PIN first");
            } catch (Exception e) {
                msg = T.t("Cannot reach the TV");
            }
            final String m = msg;
            main.post(() -> {
                if (m != null && !m.isEmpty()) UiKit.makeToast(this, m, Toast.LENGTH_SHORT).show();
                load();
            });
        }).start();
    }

    private void itemMenu(final JSONObject o) {
        final String src = o.optString("src");
        final boolean paused = o.optBoolean("paused"), done = o.optBoolean("done");
        List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        labels.add(paused ? "▶  " + T.t("Resume") : "⏸  " + T.t("Pause"));
        acts.add(() -> act(paused ? "/dlresume" : "/dlpause", src, null));
        labels.add("▶  " + (onTv ? T.t("Play on the TV") : T.t("Play (also while downloading)")));
        acts.add(() -> filesDialog(o, true));
        if (!onTv && hasTv()) {
            labels.add("📱→📺  " + T.t("Play on TV from this phone"));
            acts.add(() -> filesDialog(o, false));
        }
        labels.add("🔌  " + T.t("Connections — peers, trackers, DHT"));
        acts.add(() -> connections(o));
        if (!done) {
            labels.add("🚀  " + T.t("Boost — find more peers now"));
            acts.add(() -> act("/dlboost", src, null));
        }
        labels.add("📂  " + T.t("Files — choose what downloads"));
        acts.add(() -> filesDialog(o, null));
        labels.add("⬆  " + T.t("Move to top of the queue"));
        acts.add(() -> act("/dltop", src, null));
        labels.add("🔁  " + T.t("Force recheck"));
        acts.add(() -> act("/dlrecheck", src, null));
        if (!onTv && done) {
            labels.add("💾  " + T.t("Save to the phone's Download folder"));
            acts.add(() -> exportFiles(src));
        }
        labels.add("ℹ  " + T.t("Details"));
        acts.add(() -> details(o));
        labels.add("📋  " + T.t("Copy link"));
        acts.add(() -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("torrent", src));
                UiKit.makeToast(this, T.t("Copied"), Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {
            }
        });
        if (src.startsWith("magnet:") || src.startsWith("http")) {
            labels.add("⭐  " + T.t("Save to Torrent playlist"));
            acts.add(() -> TorrentPlaylistActivity.save(this, src, ""));
        }
        labels.add("🗑  " + T.t("Remove (keep the files)"));
        acts.add(() -> act("/dlcancel", src, null));
        labels.add("🗑  " + T.t("Remove and delete the files"));
        acts.add(() -> new UiDialog(this).setTitle(T.t("Delete the downloaded files?")).setMessage(o.optString("name"))
                .setPositiveButton(T.t("Delete"), (d, w) -> {
                    HashMap<String, String> p = new HashMap<>();
                    p.put("del", "1");
                    act("/dlcancel", src, p);
                }).setNegativeButton(T.t("Cancel"), null).show());
        new UiDialog(this).setTitle(o.optString("name")).setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton(T.t("Close"), null).show();
    }

    /** 🔌 What is connected: the network (DHT), each tracker, each peer — refreshed every 2 s. */
    private void connections(final JSONObject o) {
        final String src = o.optString("src");
        final TextView body = Ui.text(this, 13, Ui.TEXT, false);
        body.setPadding(dp(20), dp(6), dp(20), dp(6));
        body.setTextIsSelectable(true);
        body.setText(T.t("Checking…"));
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        final boolean[] open = {true};
        final android.app.Dialog d = new UiDialog(this).setTitle("🔌 " + o.optString("name")).setView(sv)
                .setPositiveButton("🚀 " + T.t("Boost now"), (x, y) -> act("/dlboost", src, null))
                .setNegativeButton(T.t("Close"), null).create();
        d.setOnDismissListener(x -> open[0] = false);
        d.show();
        final Runnable[] tickR = new Runnable[1];
        tickR[0] = () -> {
            if (!open[0] || isFinishing()) return;
            new Thread(() -> {
                JSONObject c;
                try {
                    if (onTv) {
                        HashMap<String, String> p = new HashMap<>();
                        p.put("src", src);
                        c = TvClient.post(tvIp(), "/dlconn", p);
                    } else c = TorrentDownloads.connections(src);
                } catch (Exception e) {
                    c = new JSONObject();
                }
                final String text = connText(c);
                main.post(() -> {
                    if (!open[0]) return;
                    body.setText(text);
                    main.postDelayed(tickR[0], 2000);
                });
            }).start();
        };
        tickR[0].run();
    }

    /** The report in plain words. */
    static String connText(JSONObject c) {
        StringBuilder sb = new StringBuilder();
        long dht = c.optLong("dht");
        sb.append("NETWORK\n");
        sb.append(dht >= 50 ? "✓ " : dht > 0 ? "● " : "✕ ").append(T.t("DHT (finds peers without trackers)")).append(": ").append(dht).append(" ").append(T.t("nodes")).append('\n');
        if (dht == 0) sb.append("   ").append(T.t("0 for minutes = this network blocks torrent traffic (UDP). Try other Wi-Fi / mobile data, or a VPN.")).append('\n');
        if (!c.optString("net").isEmpty()) sb.append(T.t("Connection")).append(": ").append(c.optString("net")).append('\n');
        sb.append(T.t("Boost")).append(": ").append(T.t(c.optBoolean("boost", true) ? "On" : "Off")).append("\n\n");
        sb.append("THIS TORRENT\n").append(c.optString("stage")).append('\n');
        if (!c.optBoolean("started")) {
            sb.append(T.t("Not connected yet (waiting in the queue, paused, or starting)."));
            return sb.toString();
        }
        int peers = c.optInt("peers"), seeds = c.optInt("seeds");
        sb.append(peers > 0 ? "✓ " : "○ ").append(peers).append(" ").append(T.t("peers connected")).append(" (").append(seeds).append(" ").append(T.t("seeds")).append(")");
        sb.append("   ↓ ").append(SeedrApi.fmtBytes(c.optLong("down"))).append("/s  ↑ ").append(SeedrApi.fmtBytes(c.optLong("up"))).append("/s\n\n");
        JSONArray tr = c.optJSONArray("trackers");
        int working = 0, failed = 0, total = tr == null ? 0 : tr.length(), swarm = 0;
        if (tr != null) for (int i = 0; i < tr.length(); i++) {
            JSONObject t = tr.optJSONObject(i);
            if (t == null) continue;
            if ("working".equals(t.optString("status"))) working++;
            if ("failed".equals(t.optString("status"))) failed++;
            swarm = Math.max(swarm, t.optInt("seeds", 0));
        }
        sb.append("TRACKERS  ").append(working).append(" ").append(T.t("working")).append(" · ").append(failed).append(" ").append(T.t("failed")).append(" · ").append(total).append(" ").append(T.t("in all"));
        if (swarm > 0) sb.append("\n").append(T.t("Trackers report up to")).append(" ").append(swarm).append(" ").append(T.t("seeds for this torrent"));
        sb.append('\n');
        if (tr != null) for (int i = 0; i < tr.length() && i < 25; i++) {
            JSONObject t = tr.optJSONObject(i);
            if (t == null) continue;
            String st = t.optString("status");
            sb.append("working".equals(st) ? "✓  " : "failed".equals(st) ? "✕  " : "asking…".equals(st) ? "●  " : "○  ");
            String url = t.optString("url");
            sb.append(url.replaceAll("^[a-z]+://", "").replaceAll("/announce.*$", ""));
            if (t.has("seeds")) sb.append("  ·  ").append(t.optInt("seeds")).append(" ").append(T.t("seeds")).append(" / ").append(t.optInt("leechers")).append(" ").append(T.t("peers"));
            if (t.has("msg") && "failed".equals(st)) sb.append("  (").append(t.optString("msg")).append(")");
            sb.append('\n');
        }
        JSONArray pl = c.optJSONArray("peerList");
        sb.append("\nPEERS  ").append(pl == null ? 0 : pl.length()).append('\n');
        if (pl != null) for (int i = 0; i < pl.length() && i < 40; i++) {
            JSONObject p = pl.optJSONObject(i);
            if (p == null) continue;
            sb.append("•  ").append(p.optString("ip"));
            if (!p.optString("client").isEmpty()) sb.append("  ").append(p.optString("client"));
            sb.append("  ↓ ").append(SeedrApi.fmtBytes(p.optLong("down"))).append("/s");
            if (p.has("progress")) sb.append(String.format(Locale.US, "  · %.0f%%", p.optDouble("progress") * 100));
            sb.append('\n');
        }
        if (peers == 0 && dht > 0) sb.append("\n").append(T.t("No peers yet. If it stays 0 with trackers ✅ working and reporting 0 seeds, nobody is sharing this torrent right now — try another upload of the same movie."));
        return sb.toString();
    }

    private void details(JSONObject o) {
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("d MMM yyyy, h:mm a", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append(T.t("Status")).append(": ").append(o.optString("state")).append('\n');
        sb.append(T.t("Size")).append(": ").append(SeedrApi.fmtBytes(o.optLong("size"))).append('\n');
        sb.append(T.t("Downloaded")).append(": ").append(SeedrApi.fmtBytes(o.optLong("doneBytes")))
                .append(String.format(Locale.US, " (%.1f%%)", o.optDouble("progress"))).append('\n');
        sb.append(T.t("Speed")).append(": ↓ ").append(SeedrApi.fmtBytes(o.optLong("down"))).append("/s  ↑ ")
                .append(SeedrApi.fmtBytes(o.optLong("up"))).append("/s\n");
        sb.append(T.t("Peers")).append(": ").append(o.optInt("peers")).append("  ·  ").append(T.t("Seeds")).append(": ").append(o.optInt("seeds")).append('\n');
        if (o.optLong("added") > 0) sb.append(T.t("Added")).append(": ").append(df.format(new java.util.Date(o.optLong("added")))).append('\n');
        if (!o.optString("hash").isEmpty()) sb.append(T.t("Hash")).append(": ").append(o.optString("hash")).append('\n');
        sb.append(T.t("On")).append(": ").append(onTv ? "TV" : T.t("this device"));
        new UiDialog(this).setTitle("ℹ " + o.optString("name")).setMessage(sb.toString()).setPositiveButton(T.t("OK"), null).show();
    }

    /**
     * The files of a torrent. play = true: tap one to play (here, or on the TV in TV mode);
     * play = false: tap one to play on the TV from this phone; play = null: choose what downloads.
     */
    private void filesDialog(final JSONObject o, final Boolean play) {
        final String src = o.optString("src");
        new Thread(() -> {
            List<Object[]> files = null;
            String err = null;
            try {
                if (onTv) {
                    HashMap<String, String> p = new HashMap<>();
                    p.put("src", src);
                    JSONObject r = TvClient.post(tvIp(), "/dlfiles", p);
                    JSONArray a = r.optJSONArray("files");
                    if (a != null) {
                        files = new ArrayList<>();
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject f = a.getJSONObject(i);
                            files.add(new Object[]{f.optInt("i"), f.optString("path"), f.optLong("size"), f.optLong("done"), f.optBoolean("on")});
                        }
                    }
                } else files = TorrentDownloads.files(src);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final List<Object[]> fl = files;
            final String fe = err;
            main.post(() -> {
                if (fl == null) {
                    UiKit.makeToast(this, fe != null ? fe : T.t("The file list comes once the torrent info is in (a moment after it starts)"), Toast.LENGTH_LONG).show();
                    return;
                }
                if (play == null) chooseFiles(o, fl);
                else pickToPlay(o, fl, play);
            });
        }).start();
    }

    private void pickToPlay(final JSONObject o, final List<Object[]> files, final boolean here) {
        final List<Object[]> media = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Object[] f : files) {
            String path = (String) f[1];
            String n = path.substring(path.lastIndexOf('/') + 1);
            if (!(Formats.isVideo(n) || Formats.isAudio(n)) || !(Boolean) f[4]) continue;
            media.add(f);
            long size = (Long) f[2], done = (Long) f[3];
            names.add(n + "\n" + (size > 0 ? Math.min(100, done * 100 / size) + "% · " : "") + SeedrApi.fmtBytes(size));
        }
        if (media.isEmpty()) {
            UiKit.makeToast(this, T.t("No video chosen in this torrent"), Toast.LENGTH_LONG).show();
            return;
        }
        final String src = o.optString("src");
        new UiDialog(this).setTitle("▶ " + T.t("Play which file?")).setItems(names.toArray(new String[0]), (d, w) -> {
            Object[] f = media.get(w);
            int idx = (Integer) f[0];
            String path = (String) f[1];
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (onTv) {
                HashMap<String, String> p = new HashMap<>();
                p.put("i", String.valueOf(idx));
                act("/dlplay", src, p);
            } else if (here) {
                String local = TorrentDownloads.filePath(src, idx);
                boolean complete = local != null && new File(local).length() >= (Long) f[2] && (Long) f[3] >= (Long) f[2];
                List<Store.Item> one = new ArrayList<>();
                one.add(new Store.Item(name, complete ? local : TorrentEngine.withFile(src, idx), ""));
                Remote.play(this, one, 0);                                     // finished: from storage; else streams
            } else {
                List<String[]> one = new ArrayList<>();
                one.add(new String[]{TorrentEngine.withFile(src, idx), name});
                PhoneTorrent.cast(this, tvIp(), one);
            }
        }).setNegativeButton(T.t("Back"), null).show();
    }

    private void chooseFiles(final JSONObject o, final List<Object[]> files) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(4), dp(18), 0);
        final TextView sum = Ui.text(this, 13, Ui.TEXT, false);
        final List<CheckBox> checks = new ArrayList<>();
        final Runnable upd = () -> {
            long s = 0;
            int n = 0;
            for (int i = 0; i < files.size(); i++) if (checks.get(i).isChecked()) {
                s += (Long) files.get(i)[2];
                n++;
            }
            sum.setText(n + " " + T.t("chosen") + "  ·  " + SeedrApi.fmtBytes(s));
        };
        LinearLayout lb = new LinearLayout(this);
        lb.setOrientation(LinearLayout.VERTICAL);
        for (Object[] f : files) {
            CheckBox cb = new ZhCheck(this);
            String path = (String) f[1];
            long size = (Long) f[2], done = (Long) f[3];
            cb.setText(path.substring(path.lastIndexOf('/') + 1) + "\n" + SeedrApi.fmtBytes(size)
                    + (size > 0 && done > 0 ? "  ·  " + Math.min(100, done * 100 / size) + "%" : ""));
            cb.setTextColor(Ui.TEXT);
            cb.setTextSize(13);
            cb.setChecked((Boolean) f[4]);
            cb.setOnCheckedChangeListener((v, on) -> upd.run());
            checks.add(cb);
            lb.addView(cb);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(lb);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(320)));
        box.addView(sum);
        upd.run();
        new UiDialog(this).setTitle("📂 " + o.optString("name")).setView(box)
                .setPositiveButton(T.t("Apply"), (d, w) -> {
                    StringBuilder csv = new StringBuilder();
                    List<Integer> on = new ArrayList<>();
                    for (int i = 0; i < files.size(); i++) if (checks.get(i).isChecked()) {
                        int idx = (Integer) files.get(i)[0];
                        on.add(idx);
                        if (csv.length() > 0) csv.append(',');
                        csv.append(idx);
                    }
                    if (on.isEmpty()) {
                        UiKit.makeToast(this, T.t("Choose at least one file"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (onTv) {
                        HashMap<String, String> p = new HashMap<>();
                        p.put("files", csv.toString());
                        act("/dlsetfiles", o.optString("src"), p);
                    } else {
                        int[] arr = new int[on.size()];
                        for (int i = 0; i < arr.length; i++) arr[i] = on.get(i);
                        TorrentDownloads.setFiles(o.optString("src"), arr);
                        load();
                    }
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    // ------------------------------------------------------------------ ⋮ menu & settings

    private void moreMenu() {
        String[] labels = {
                "⏸  " + T.t("Pause all"),
                "▶  " + T.t("Resume all"),
                "🧹  " + T.t("Remove finished from the list (files stay)"),
                "⚙  " + T.t("Settings — speed, queue, Wi-Fi, night, sharing"),
                "⭐  " + T.t("Torrent playlist (saved for later)"),
                "☁  " + T.t("Open Seedr")
        };
        new UiDialog(this).setTitle("ZH Torrent").setItems(labels, (d, w) -> {
            if (w == 0) act("/dlpauseall", null, null);
            else if (w == 1) act("/dlresumeall", null, null);
            else if (w == 2) act("/dlclear", null, null);
            else if (w == 3) settingsDialog();
            else if (w == 4) TorrentPlaylistActivity.open(this);
            else SeedrActivity.open(this);
        }).setNegativeButton(T.t("Close"), null).show();
    }

    private void settingsDialog() {
        final JSONObject s = settings;
        final int[] maxes = {1, 2, 3, 4, 5};
        final int[] downs = {0, 256, 512, 1024, 2048, 5120};
        final int[] ups = {0, 32, 64, 128, 256, 1024};
        final float[] ratios = {0.5f, 1f, 1.5f, 2f};
        String[] labels = {
                "⬇  " + T.t("Download at the same time") + ": " + s.optInt("max", 2),
                "🐢  " + T.t("Download speed limit") + ": " + kb(s.optInt("down")),
                "⬆  " + T.t("Upload speed limit") + ": " + kb(s.optInt("up")),
                "📶  " + T.t("Wi-Fi only (never mobile data)") + ": " + onOff(s.optBoolean("wifi")),
                "🌙  " + T.t("Only at night (1–6 AM)") + ": " + onOff(s.optBoolean("night")),
                "🤝  " + T.t("Keep sharing after it finishes") + ": " + onOff(s.optBoolean("seed")),
                "⚖  " + T.t("Share until ratio") + ": " + s.optDouble("ratio", 1.0),
                "🚀  " + T.t("Boost — best trackers, ask again when few peers") + ": " + onOff(s.optBoolean("boost", true))
        };
        new UiDialog(this).setTitle("⚙ ZH Torrent" + (onTv ? " · TV" : "")).setItems(labels, (d, w) -> {
            switch (w) {
                case 0:
                    pick(T.t("Download at the same time"), new String[]{"1", "2", "3", "4", "5"}, i -> setOne("max", String.valueOf(maxes[i])));
                    break;
                case 1: {
                    String[] l = new String[downs.length];
                    for (int i = 0; i < l.length; i++) l[i] = kb(downs[i]);
                    pick(T.t("Download speed limit"), l, i -> setOne("down", String.valueOf(downs[i])));
                    break;
                }
                case 2: {
                    String[] l = new String[ups.length];
                    for (int i = 0; i < l.length; i++) l[i] = kb(ups[i]);
                    pick(T.t("Upload speed limit"), l, i -> setOne("up", String.valueOf(ups[i])));
                    break;
                }
                case 3:
                    setOne("wifi", s.optBoolean("wifi") ? "0" : "1");
                    break;
                case 4:
                    setOne("night", s.optBoolean("night") ? "0" : "1");
                    break;
                case 5:
                    setOne("seed", s.optBoolean("seed") ? "0" : "1");
                    break;
                case 7:
                    setOne("boost", s.optBoolean("boost", true) ? "0" : "1");
                    break;
                default:
                    pick(T.t("Share until ratio"), new String[]{"0.5", "1.0", "1.5", "2.0"}, i -> setOne("ratio", String.valueOf(ratios[i])));
            }
        }).setNegativeButton(T.t("Close"), null).show();
    }

    private interface IntCb {
        void run(int i);
    }

    private void pick(String title, String[] options, IntCb cb) {
        new UiDialog(this).setTitle(title).setItems(options, (d, w) -> cb.run(w)).setNegativeButton(T.t("Cancel"), null).show();
    }

    private static String kb(int v) {
        if (v <= 0) return T.t("No limit");
        return v >= 1024 ? (v / 1024) + " MB/s" : v + " KB/s";
    }

    private static String onOff(boolean b) {
        return T.t(b ? "On" : "Off");
    }

    /** One setting, here or on the TV. */
    private void setOne(final String k, final String v) {
        if (onTv) {
            HashMap<String, String> p = new HashMap<>();
            p.put("k", k);
            p.put("v", v);
            act("/dlset", null, p);
        } else {
            applySetting(k, v);
            load();
        }
        main.postDelayed(this::settingsDialog, 400);
    }

    /** Shared with WebServer /dlset. */
    static void applySetting(String k, String v) {
        switch (k) {
            case "max":
                Store.putInt("dl_max", parse(v, 2));
                break;
            case "down":
                Store.putInt("dl_down_kb", parse(v, 0));
                break;
            case "up":
                Store.putInt("dl_up_kb", parse(v, 0));
                break;
            case "wifi":
                Store.putBool("dl_wifi", "1".equals(v));
                break;
            case "night":
                Store.putBool("dl_night", "1".equals(v));
                break;
            case "seed":
                Store.putBool("dl_seed", "1".equals(v));
                break;
            case "ratio":
                Store.putStr("dl_seed_ratio", v);
                break;
            case "boost":
                Store.putBool("dl_boost", "1".equals(v));
                break;
            default:
                break;
        }
    }

    private static int parse(String v, int d) {
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return d;
        }
    }

    // ------------------------------------------------------------------ adding

    /** + : paste a magnet / .torrent link, pick a .torrent file, or one from the Torrent playlist. */
    private void addDialog(String prefill) {
        final EditText e = new EditText(this);
        e.setHint("magnet:?xt=…   /   https://…/file.torrent");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (prefill != null) e.setText(prefill);
        else {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence c = cm.getPrimaryClip().getItemAt(0).getText();
                    if (c != null && (c.toString().trim().startsWith("magnet:") || Formats.isTorrent(c.toString().trim())))
                        e.setText(c.toString().trim());
                }
            } catch (Exception ignored) {
            }
        }
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new UiDialog(this).setTitle("⬇ " + T.t("Add torrent")).setView(box)
                .setPositiveButton(T.t("Next"), (d, w) -> {
                    String l = e.getText().toString().trim();
                    if (l.startsWith("magnet:") || l.startsWith("http")) resolve(l, null);
                    else UiKit.makeToast(this, T.t("Paste a magnet link or a link to a .torrent file"), Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton(T.t("Pick .torrent file"), (d, w) -> pickTorrent())
                .setNegativeButton(T.t("From Torrent playlist"), (d, w) -> fromPlaylist()).show();
    }

    private void fromPlaylist() {
        final List<TorrentPlaylist.Entry> all = TorrentPlaylist.all(this);
        if (all.isEmpty()) {
            UiKit.makeToast(this, T.t("Your Torrent playlist is empty"), Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++)
            names[i] = all.get(i).name + (all.get(i).size > 0 ? "\n" + SeedrApi.fmtBytes(all.get(i).size) : "");
        new UiDialog(this).setTitle("⭐ " + T.t("Torrent playlist")).setItems(names, (d, w) -> {
            TorrentPlaylist.Entry en = all.get(w);
            File f = TorrentPlaylist.torrentFile(en);
            if (f != null) {
                try {
                    resolve(f.getAbsolutePath(), readAll(new FileInputStream(f)));
                } catch (Exception ex) {
                    resolve(en.magnet, null);
                }
            } else resolve(en.magnet, null);
        }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void pickTorrent() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/x-bittorrent", "application/octet-stream"});
            startActivityForResult(i, PICK_TORRENT);
        } catch (Exception ex) {
            UiKit.makeToast(this, T.t("No file picker on this device"), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_TORRENT || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri u = data.getData();
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                if (in == null) throw new Exception(T.t("Can't open that .torrent file"));
                final byte[] b = readAll(in);
                main.post(() -> resolve(null, b));
            } catch (Exception ex) {
                final String m = ex.getMessage();
                main.post(() -> UiKit.makeToast(this, "⚠ " + m, Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /**
     * Work out the files: a .torrent at once; a magnet asks other users first (up to 2 min — or add it
     * straight away with every video). link = what to add (magnet / http / local path), data = .torrent bytes or null.
     */
    private void resolve(final String link, final byte[] data) {
        final TextView wait = Ui.text(this, 14, Ui.DIM, false);
        wait.setPadding(dp(22), dp(10), dp(22), dp(6));
        wait.setText(data != null || (link != null && !link.startsWith("magnet:")) ? T.t("Reading the torrent…")
                : T.t("Asking other users for the file list… (up to 2 minutes)"));
        final boolean[] cancelled = {false};
        final android.app.Dialog dlg = new UiDialog(this).setTitle("⬇ " + T.t("Add torrent")).setView(wait)
                .setPositiveButton(T.t("Add now — all videos"), (d, w) -> {
                    cancelled[0] = true;
                    if (link != null) finalAdd(link, link.startsWith("magnet:") ? link : null, null, false);
                })
                .setNegativeButton(T.t("Cancel"), (d, w) -> cancelled[0] = true).create();
        dlg.show();
        new Thread(() -> {
            String err = null, name = "", here = link, magnet = link;
            List<Object[]> files = new ArrayList<>();
            try {
                byte[] b = data;
                if (b == null && link != null && link.startsWith("http")) b = fetch(link);
                if (b != null) {
                    TorrentMeta m = TorrentMeta.parse(b);
                    name = m.name;
                    magnet = m.magnet();
                    File keep = new File(new File(getFilesDir(), "torrents"), m.hash + ".torrent");
                    //noinspection ResultOfMethodCallIgnored
                    keep.getParentFile().mkdirs();
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(keep)) {
                        o.write(b);
                    }
                    here = keep.getAbsolutePath();                        // this device: no waiting for peers
                    for (int i = 0; i < m.paths.size(); i++) {
                        String p = m.paths.get(i);
                        String n = p.substring(p.lastIndexOf('/') + 1);
                        files.add(new Object[]{m.indexes.get(i), p, m.sizes.get(i), 0L, Formats.isVideo(n) || Formats.isAudio(n) || Formats.isSub(n)});
                    }
                } else {
                    name = TorrentPeek.dn(link);
                    String boosted = TorrentDownloads.boostOn() ? TrackerList.boostMagnet(this, link) : link;   // 🚀 info sooner
                    for (Object[] f : TorrentEngine.get(this).listFiles(boosted))
                        files.add(new Object[]{f[0], f[1], f[2], 0L, f[3]});
                    TorrentDownloads.aliasMeta(boosted, link);
                }
            } catch (Exception ex) {
                err = ex.getMessage();
            }
            final String fe = err, fName = name, fHere = here, fMagnet = magnet;
            main.post(() -> {
                if (cancelled[0] || isFinishing()) return;
                try {
                    dlg.dismiss();
                } catch (Exception ignored) {
                }
                if (fe != null) {
                    new UiDialog(this).setTitle("⬇ " + T.t("Add torrent")).setMessage(T.t("Couldn't get the file list") + ":\n" + fe)
                            .setPositiveButton(T.t("Add anyway — all videos"), (d, w) -> finalAdd(fHere, fMagnet, null, false))
                            .setNegativeButton(T.t("Cancel"), null).show();
                    return;
                }
                addChoose(fHere, fMagnet, fName, files);
            });
        }, "zh-torrent-add").start();
    }

    /** Choose files, start now or paused, and (phone with a TV) where it downloads. */
    private void addChoose(final String here, final String magnet, String name, final List<Object[]> files) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(4), dp(18), 0);
        TextView head = Ui.text(this, 14, Ui.TEXT, true);
        head.setText(name);
        box.addView(head);
        final TextView sum = Ui.text(this, 13, Ui.TEXT, false);
        final long free = TorrentDownloads.freeSpace(this);
        final List<CheckBox> checks = new ArrayList<>();
        final Runnable upd = () -> {
            long s = 0;
            int n = 0;
            for (int i = 0; i < files.size(); i++) if (checks.get(i).isChecked()) {
                s += (Long) files.get(i)[2];
                n++;
            }
            sum.setText(n + " " + T.t("chosen") + "  ·  " + SeedrApi.fmtBytes(s)
                    + (free >= 0 ? "  ·  " + SeedrApi.fmtBytes(free) + " " + T.t("free on this phone") + (s > free ? "  ⚠ " + T.t("not enough space") : "") : ""));
        };
        LinearLayout lb = new LinearLayout(this);
        lb.setOrientation(LinearLayout.VERTICAL);
        for (Object[] f : files) {
            CheckBox cb = new ZhCheck(this);
            String p = (String) f[1];
            cb.setText(p.substring(p.lastIndexOf('/') + 1) + "\n" + SeedrApi.fmtBytes((Long) f[2]));
            cb.setTextColor(Ui.TEXT);
            cb.setTextSize(13);
            cb.setChecked((Boolean) f[4]);
            cb.setOnCheckedChangeListener((v, on) -> upd.run());
            checks.add(cb);
            lb.addView(cb);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(lb);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(260)));
        box.addView(sum);
        final CheckBox paused = new ZhCheck(this);
        paused.setText(T.t("Add paused (start it later)"));
        paused.setTextColor(Ui.TEXT);
        box.addView(paused);
        final CheckBox toTv = new ZhCheck(this);
        toTv.setText(T.t("Download on the TV instead of this phone"));
        toTv.setTextColor(Ui.TEXT);
        toTv.setChecked(onTv);
        if (hasTv()) box.addView(toTv);
        upd.run();
        new UiDialog(this).setTitle("⬇ " + T.t("Choose files")).setView(box)
                .setPositiveButton(T.t("Add"), (d, w) -> {
                    List<Integer> on = new ArrayList<>();
                    for (int i = 0; i < files.size(); i++) if (checks.get(i).isChecked()) on.add((Integer) files.get(i)[0]);
                    if (on.isEmpty()) {
                        UiKit.makeToast(this, T.t("Choose at least one file"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int[] arr = new int[on.size()];
                    for (int i = 0; i < arr.length; i++) arr[i] = on.get(i);
                    if (hasTv() && toTv.isChecked()) {
                        onTv = true;
                        drawChips();
                    }
                    finalAdd(here, magnet, arr, paused.isChecked());
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    /** here = what this device opens; magnet = what the TV gets (it can't read this phone's files). */
    private void finalAdd(final String here, final String magnet, final int[] files, final boolean paused) {
        if (onTv) {
            final String url = magnet != null && magnet.startsWith("magnet:") ? magnet : here;
            if (url == null || url.startsWith("/")) {
                UiKit.makeToast(this, T.t("The TV needs a magnet or web link"), Toast.LENGTH_LONG).show();
                return;
            }
            HashMap<String, String> p = new HashMap<>();
            p.put("url", url);
            if (files != null) {
                StringBuilder csv = new StringBuilder();
                for (int x : files) {
                    if (csv.length() > 0) csv.append(',');
                    csv.append(x);
                }
                p.put("files", csv.toString());
            }
            if (paused) p.put("paused", "1");
            act("/dl", null, p);
        } else {
            UiKit.makeToast(this, TorrentDownloads.add(this, here, files, paused), Toast.LENGTH_LONG).show();
            load();
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Finished files → the phone's public Download/ZH Torrent folder (to use them in other apps). */
    private void exportFiles(final String src) {
        new Thread(() -> {
            int n = 0;
            String err = null;
            List<Object[]> files = TorrentDownloads.files(src);
            if (files != null) for (Object[] f : files) {
                if (!(Boolean) f[4]) continue;
                String local = TorrentDownloads.filePath(src, (Integer) f[0]);
                if (local == null || !new File(local).isFile()) continue;
                try {
                    copyToDownloads(new File(local));
                    n++;
                } catch (Exception ex) {
                    err = ex.getMessage();
                }
            }
            final String m = n > 0 ? "💾 " + n + " " + T.t("files saved to Download/ZH Torrent") : "⚠ " + (err != null ? err : T.t("Nothing to save yet"));
            main.post(() -> UiKit.makeToast(this, m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void copyToDownloads(File f) throws Exception {
        OutputStream out;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, f.getName());
            v.put(MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/ZH Torrent");
            Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new Exception(T.t("Cannot write to Downloads"));
            out = getContentResolver().openOutputStream(u);
        } else {
            File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "ZH Torrent");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            out = new java.io.FileOutputStream(new File(dir, f.getName()));
        }
        if (out == null) throw new Exception(T.t("Cannot write to Downloads"));
        try (InputStream in = new FileInputStream(f); OutputStream o = out) {
            byte[] b = new byte[65536];
            int r;
            while ((r = in.read(b)) > 0) o.write(b, 0, r);
        }
    }

    private static byte[] fetch(String url) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", Net.UA);
        try {
            String ck = android.webkit.CookieManager.getInstance().getCookie(url);
            if (ck != null && !ck.isEmpty()) c.setRequestProperty("Cookie", ck);
        } catch (Throwable ignored) {
        }
        try (InputStream in = c.getInputStream()) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = i.read(b)) > 0) {
                o.write(b, 0, n);
                if (o.size() > 16 * 1024 * 1024) throw new Exception("too big");
            }
            return o.toByteArray();
        }
    }
}
