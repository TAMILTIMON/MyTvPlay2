package com.mytv.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * ⭐ Torrent playlist — movies and series saved for later. Look inside, let this phone download and the TV
 * play, let the TV download it, or send it to Seedr. Import old .torrent files from Downloads, and back
 * the whole list up to a file (it also goes into ZH Play's normal backup).
 */
public class TorrentPlaylistActivity extends Activity {
    private static final int PICK_IMPORT = 7411, PICK_EXPORT = 7412;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout list;
    private TextView count;
    private String filter = "";

    static void open(Context c) {
        Intent i = new Intent(c, TorrentPlaylistActivity.class);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** ⭐ Save a magnet / .torrent link (fetching a .torrent with the browser's cookies) — from anywhere. */
    static void save(final Activity a, final String link, final String source) {
        UiKit.makeToast(a, "⭐ " + T.t("Saving to Torrent playlist…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            try {
                String l = TorrentEngine.base(link).trim();
                TorrentPlaylist.Entry e;
                if (l.startsWith("magnet:")) {
                    e = TorrentPlaylist.add(a, l, null, source);
                    fillDetails(a, e);                                    // sizes from other users, quietly, later
                } else {
                    e = TorrentPlaylist.add(a, null, fetch(l), source);
                }
                msg = "⭐ " + T.t("Saved to Torrent playlist") + ": " + e.name;
            } catch (Exception ex) {
                msg = "⚠ " + ex.getMessage();
            }
            final String m = msg;
            new Handler(Looper.getMainLooper()).post(() -> UiKit.makeToast(a, m, Toast.LENGTH_LONG).show());
        }, "tplist-save").start();
    }

    /** A .torrent from a site (with the browser's sign-in cookies). */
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

    /** A magnet saved without sizes: ask the engine for its file list (may take a while; fine to fail). */
    private static void fillDetails(Context c, TorrentPlaylist.Entry e) {
        if (e.size > 0) return;
        try {
            long sum = 0;
            int n = 0;
            for (Object[] f : TorrentEngine.get(c).listFiles(e.magnet)) {
                sum += (Long) f[2];
                n++;
            }
            if (sum > 0) TorrentPlaylist.setDetails(e.hash, sum, n);
        } catch (Exception ignored) {
        }
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Ui.BG);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(14), dp(14), dp(14), dp(6));
        head.addView(UiKit.darkButton(this, "arrow-left", 42, false, v -> finish()), new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        tcol.setPadding(dp(12), 0, 0, 0);
        TextView t = Ui.text(this, 21, Ui.TEXT, true);
        t.setText("⭐  " + T.t("Torrent playlist"));
        count = Ui.text(this, 12, Ui.DIM, false);
        tcol.addView(t);
        tcol.addView(count);
        head.addView(tcol);
        outer.addView(head);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout acts = new LinearLayout(this);
        acts.setPadding(dp(12), dp(4), dp(12), dp(4));
        acts.addView(chip("+ " + T.t("Paste magnet"), v -> pasteMagnet()));
        acts.addView(chip("📥 " + T.t("Import .torrent / backup"), v -> pickImport()));
        acts.addView(chip("💾 " + T.t("Backup to a file"), v -> pickExport()));
        acts.addView(chip("☁ " + T.t("Open Seedr"), v -> SeedrActivity.open(this)));
        hs.addView(acts);
        outer.addView(hs);

        EditText search = new EditText(this);
        search.setHint(T.t("Search saved torrents"));
        search.setSingleLine(true);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.DIM);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b2, int c) {
            }

            public void afterTextChanged(Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.US);
                redraw();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(dp(16), dp(4), dp(16), dp(4));
        outer.addView(search, slp);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), 0, dp(16), dp(32));
        sv.addView(list);
        outer.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(outer);
        redraw();
    }

    @Override
    protected void onResume() {
        super.onResume();
        redraw();                                                         // sizes may have arrived meanwhile
    }

    private TextView chip(String label, android.view.View.OnClickListener l) {
        TextView c = Ui.text(this, 13, Ui.TEXT, true);
        c.setText(label);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(14), dp(9), dp(14), dp(9));
        c.setBackground(Ui.focusCard(this, 18));
        c.setFocusable(true);
        c.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), 0, dp(4), 0);
        c.setLayoutParams(lp);
        return c;
    }

    private void redraw() {
        if (list == null) return;
        list.removeAllViews();
        List<TorrentPlaylist.Entry> all = TorrentPlaylist.all(this);
        long sum = 0;
        for (TorrentPlaylist.Entry e : all) sum += e.size;
        count.setText(all.size() + " " + T.t("saved") + (sum > 0 ? "  ·  " + SeedrApi.fmtBytes(sum) : ""));
        if (all.isEmpty()) {
            TextView empty = Ui.text(this, 14, Ui.DIM, false);
            empty.setText(T.t("Nothing saved yet.\n\nIn ZH Browser, tap a magnet or .torrent link → ⭐ Save to Torrent playlist.\nOr import the .torrent files you already downloaded (📥 above)."));
            empty.setPadding(0, dp(30), 0, 0);
            list.addView(empty);
            return;
        }
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("d MMM yyyy", Locale.US);
        for (final TorrentPlaylist.Entry e : all) {
            if (!filter.isEmpty() && !e.name.toLowerCase(Locale.US).contains(filter) && !e.note.toLowerCase(Locale.US).contains(filter)) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackground(Ui.focusCard(this, 16));
            row.setFocusable(true);
            TextView n = Ui.text(this, 15, Ui.TEXT, true);
            n.setText(e.name);
            TextView s2 = Ui.text(this, 12, Ui.DIM, false);
            s2.setText((e.size > 0 ? SeedrApi.fmtBytes(e.size) + "  ·  " : T.t("size not known yet") + "  ·  ")
                    + (e.files > 0 ? e.files + " " + T.t("files") + "  ·  " : "")
                    + (e.hasFile ? ".torrent" : T.t("magnet")) + "  ·  " + T.t("saved") + " " + df.format(new java.util.Date(e.added))
                    + (e.note.isEmpty() ? "" : "\n" + e.note));
            row.addView(n);
            row.addView(s2);
            row.setOnClickListener(v -> menu(e));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, dp(8), 0, 0);
            list.addView(row, rlp);
        }
    }

    private void menu(final TorrentPlaylist.Entry e) {
        final boolean hasTv = !Ui.isTv(this) && !Store.getStr("last_tv", "").isEmpty();
        List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        labels.add("🔍  " + T.t("Look inside — pick episodes, see sizes"));
        acts.add(() -> peek(e));
        if (hasTv) {
            labels.add("📱→📺  " + T.t("Play on TV — this phone downloads it"));
            acts.add(() -> {
                Store.putBool("tor_phone", true);
                peek(e);
            });
        }
        labels.add("⬇  " + T.t("Download with ZH Torrent (choose files)"));
        acts.add(() -> TorrentManagerActivity.add(this, TorrentPlaylist.localLink(e)));
        labels.add("☁  " + T.t("Send to Seedr") + (e.size > 0 ? "  (" + SeedrApi.fmtBytes(e.size) + ")" : ""));
        acts.add(() -> seedr(e));
        labels.add("▶  " + T.t("Play on this device"));
        acts.add(() -> {
            List<Store.Item> one = new ArrayList<>();
            one.add(new Store.Item(e.name, TorrentPlaylist.localLink(e), ""));
            Remote.play(this, one, 0);
        });
        labels.add("📋  " + T.t("Copy magnet link"));
        acts.add(() -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("magnet", e.magnet));
                UiKit.makeToast(this, T.t("Copied"), Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {
            }
        });
        if (!e.source.isEmpty()) {
            labels.add("🌐  " + T.t("Open the page it came from"));
            acts.add(() -> startActivity(new Intent(this, BrowserActivity.class).putExtra(BrowserActivity.EXTRA_URL, e.source)));
        }
        labels.add("✏  " + T.t("Rename / add a note"));
        acts.add(() -> rename(e));
        labels.add("🗑  " + T.t("Remove from playlist"));
        acts.add(() -> new UiDialog(this).setTitle(T.t("Remove?")).setMessage(e.name)
                .setPositiveButton(T.t("Remove"), (d, w) -> {
                    TorrentPlaylist.remove(this, e.hash);
                    redraw();
                }).setNegativeButton(T.t("Cancel"), null).show());
        new UiDialog(this).setTitle(e.name).setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton(T.t("Close"), null).show();
    }

    private void peek(final TorrentPlaylist.Entry e) {
        TorrentPeek.show(this, TorrentPlaylist.localLink(e), new TorrentPeek.Host() {
            @Override
            public void playOnTv(List<String[]> items) {
                final String ip = Store.getStr("last_tv", "");
                new Thread(() -> {
                    String msg = null;
                    try {
                        for (int i = 0; i < items.size(); i++) {
                            HashMap<String, String> p = new HashMap<>();
                            p.put("url", items.get(i)[0]);
                            p.put("title", items.get(i)[1]);
                            p.put("mode", i == 0 ? "now" : "queue");
                            TvClient.post(ip, "/play", p);
                        }
                        msg = "📺 " + T.t("Sent to TV");
                    } catch (TvClient.AuthNeeded ex) {
                        msg = T.t("Open the remote and enter the TV PIN first");
                    } catch (Exception ex) {
                        msg = T.t("Cannot reach the TV");
                    }
                    final String m = msg;
                    main.post(() -> UiKit.makeToast(TorrentPlaylistActivity.this, m, Toast.LENGTH_LONG).show());
                }).start();
            }

            @Override
            public void playOnTvFromPhone(List<String[]> items) {
                PhoneTorrent.cast(TorrentPlaylistActivity.this, Store.getStr("last_tv", ""), items);
            }

            @Override
            public void playHere(String uri, String title) {
                List<Store.Item> one = new ArrayList<>();
                one.add(new Store.Item(title, uri, ""));
                Remote.play(TorrentPlaylistActivity.this, one, 0);
            }

            @Override
            public void search(String q) {
                startActivity(new Intent(TorrentPlaylistActivity.this, BrowserActivity.class)
                        .putExtra(BrowserActivity.EXTRA_URL, BrowserPrefs.searchUrl(q)));
            }

            @Override
            public void addToSeedr(String link) {
                seedr(e);
            }

            @Override
            public boolean hasTv() {
                return !Ui.isTv(TorrentPlaylistActivity.this) && !Store.getStr("last_tv", "").isEmpty();
            }
        });
    }

    private void seedr(final TorrentPlaylist.Entry e) {
        if (!SeedrApi.hasToken()) {
            SeedrActivity.open(this, e.magnet);                            // sign in once; added right after
            return;
        }
        UiKit.makeToast(this, "☁ " + T.t("Sending to Seedr…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            SeedrApi.AddResult r;
            try {
                r = SeedrApi.addMagnet(e.magnet);
            } catch (Exception ex) {
                r = new SeedrApi.AddResult();
                r.msg = "⚠ " + ex.getMessage();
            }
            final SeedrApi.AddResult fr = r;
            main.post(() -> {
                if (fr.ok) UiKit.makeToast(this, fr.msg, Toast.LENGTH_LONG).show();
                else new UiDialog(this).setTitle("☁ Seedr").setMessage(fr.msg)
                        .setPositiveButton(T.t("Open Seedr"), (d, w) -> SeedrActivity.open(this))
                        .setNegativeButton(T.t("Close"), null).show();
            });
        }).start();
    }

    private void rename(final TorrentPlaylist.Entry e) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        final EditText name = new EditText(this);
        name.setText(e.name);
        name.setSingleLine(true);
        final EditText note = new EditText(this);
        note.setHint(T.t("Note (e.g. watch with family, season 2 next)"));
        note.setText(e.note);
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.addView(name);
        box.addView(note);
        new UiDialog(this).setTitle("✏ " + T.t("Rename / note")).setView(box)
                .setPositiveButton(T.t("Save"), (d, w) -> {
                    String nn = name.getText().toString().trim();
                    if (!nn.isEmpty()) TorrentPlaylist.rename(e.hash, nn);
                    TorrentPlaylist.setNote(e.hash, note.getText().toString().trim());
                    redraw();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void pasteMagnet() {
        final EditText e = new EditText(this);
        e.setHint("magnet:?xt=…   /   https://…/file.torrent");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence c = cm.getPrimaryClip().getItemAt(0).getText();
                if (c != null && (c.toString().trim().startsWith("magnet:") || Formats.isTorrent(c.toString().trim())))
                    e.setText(c.toString().trim());
            }
        } catch (Exception ignored) {
        }
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new UiDialog(this).setTitle("⭐ " + T.t("Save a torrent")).setView(box)
                .setPositiveButton(T.t("Save"), (d, w) -> {
                    String l = e.getText().toString().trim();
                    if (l.startsWith("magnet:") || l.startsWith("http")) {
                        save(this, l, "");
                        main.postDelayed(this::redraw, 1500);
                    } else UiKit.makeToast(this, T.t("Paste a magnet link or a link to a .torrent file"), Toast.LENGTH_SHORT).show();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    // ------------------------------------------------------------------ import / backup files

    private void pickImport() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, PICK_IMPORT);
        } catch (Exception ex) {
            UiKit.makeToast(this, T.t("No file picker on this device"), Toast.LENGTH_LONG).show();
        }
    }

    private void pickExport() {
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, TorrentPlaylist.exportName());
            startActivityForResult(i, PICK_EXPORT);
        } catch (Exception ex) {
            UiKit.makeToast(this, T.t("No file picker on this device"), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == PICK_EXPORT && data.getData() != null) {
            final Uri u = data.getData();
            new Thread(() -> {
                String msg;
                try (OutputStream o = getContentResolver().openOutputStream(u)) {
                    if (o == null) throw new Exception(T.t("Can't write there"));
                    o.write(TorrentPlaylist.exportText(this).getBytes("UTF-8"));
                    msg = "💾 " + T.t("Backup saved") + " (" + TorrentPlaylist.all(this).size() + " " + T.t("torrents") + "). "
                            + T.t("On the new phone: Torrent playlist → Import.");
                } catch (Exception ex) {
                    msg = "⚠ " + ex.getMessage();
                }
                final String m = msg;
                main.post(() -> UiKit.makeToast(this, m, Toast.LENGTH_LONG).show());
            }).start();
            return;
        }
        if (req == PICK_IMPORT) {
            final List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null)
                for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            new Thread(() -> {
                int added = 0, failed = 0;
                for (Uri u : uris) {
                    try (InputStream in = getContentResolver().openInputStream(u)) {
                        if (in == null) throw new Exception("");
                        added += TorrentPlaylist.importBytes(this, readAll(in), "");
                    } catch (Exception ex) {
                        failed++;
                    }
                }
                final String m = "📥 " + added + " " + T.t("added to Torrent playlist") + (failed > 0 ? "  ·  " + failed + " " + T.t("files weren't torrents") : "");
                main.post(() -> {
                    UiKit.makeToast(this, m, Toast.LENGTH_LONG).show();
                    redraw();
                });
            }).start();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) {
            o.write(b, 0, n);
            if (o.size() > 64 * 1024 * 1024) throw new Exception("too big");
        }
        return o.toByteArray();
    }
}
