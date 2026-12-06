package com.mytv.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 🔍 Look inside a magnet / .torrent before adding it: every file with its size, the total, and how much
 * room your Seedr has. Seedr only adds a torrent as a whole, so when a season pack doesn't fit, each
 * episode can be played on the TV straight from the torrent (ZH Play's own torrent engine downloads
 * just that file), or ZH Browser searches for a torrent with only that episode — which Seedr can add.
 */
final class TorrentPeek {

    interface Host {
        /** Play these (torrent link with a file choice, title) on the TV: first now, the rest queued. */
        void playOnTv(List<String[]> items);

        /** 📱→📺 This phone downloads them, the TV plays from the phone. */
        void playOnTvFromPhone(List<String[]> items);

        /** Play on this device. */
        void playHere(String uri, String title);

        /** Open a web search in a new tab. */
        void search(String query);

        /** Add the whole torrent to Seedr. */
        void addToSeedr(String link);

        boolean hasTv();
    }

    private static final class FileRow {
        int index;
        String path, name;
        long size;
        boolean media;
    }

    private TorrentPeek() {
    }

    static void show(final Activity a, final String rawLink, final Host host) {
        final Handler main = new Handler(Looper.getMainLooper());
        final String link = TorrentEngine.base(rawLink).trim();
        final boolean magnet = link.toLowerCase(Locale.US).startsWith("magnet:");
        TextView wait = Ui.text(a, 14, Ui.DIM, false);
        wait.setPadding(Ui.dp(a, 22), Ui.dp(a, 10), Ui.dp(a, 22), Ui.dp(a, 6));
        wait.setText(magnet ? T.t("Asking other users for the file list… (a magnet can take up to 2 minutes)")
                : T.t("Reading the .torrent file…"));
        final boolean[] cancelled = {false};
        final android.app.Dialog waitDlg = new UiDialog(a).setTitle("🔍 " + T.t("Look inside"))
                .setView(wait).setNegativeButton(T.t("Cancel"), (d, w) -> cancelled[0] = true).create();
        waitDlg.setOnDismissListener(d -> cancelled[0] = true);
        waitDlg.show();
        new Thread(() -> {
            String err = null, name = "", magnetLink = link, here = link;
            List<FileRow> rows = new ArrayList<>();
            try {
                if (magnet) {
                    String boosted = TorrentDownloads.boostOn() ? TrackerList.boostMagnet(a, link) : link;   // 🚀 info sooner
                    List<Object[]> got = TorrentEngine.get(a).listFiles(boosted);
                    TorrentDownloads.aliasMeta(boosted, link);              // later opens of the plain link: no wait
                    for (Object[] f : got) {
                        FileRow r = new FileRow();
                        r.index = (Integer) f[0];
                        r.path = (String) f[1];
                        r.size = (Long) f[2];
                        r.media = (Boolean) f[3];
                        rows.add(r);
                    }
                    name = dn(link);
                } else {                                         // .torrent link / saved file: read it here (no peers needed)
                    byte[] data;
                    if (link.startsWith("/")) data = readFile(new java.io.File(link));
                    else data = Net.fetch(link, 8 * 1024 * 1024).data;
                    TorrentMeta m = TorrentMeta.parse(data);
                    name = m.name;
                    magnetLink = m.magnet();                     // the TV takes the magnet (it can't read this phone's files)
                    if (link.startsWith("/")) here = link;
                    else {                                       // keep a copy: playing on this phone needs no peers for the info
                        java.io.File f = new java.io.File(a.getCacheDir(), "peek_" + m.hash + ".torrent");
                        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
                            o.write(data);
                        }
                        here = f.getAbsolutePath();
                    }
                    for (int i = 0; i < m.paths.size(); i++) {
                        FileRow r = new FileRow();
                        r.index = m.indexes.get(i);
                        r.path = m.paths.get(i);
                        r.size = m.sizes.get(i);
                        String n = r.path.substring(r.path.lastIndexOf('/') + 1);
                        r.media = Formats.isVideo(n) || Formats.isAudio(n);
                        rows.add(r);
                    }
                    java.util.Collections.sort(rows, (x, y) -> x.path.compareToIgnoreCase(y.path));
                }
                for (FileRow r : rows) r.name = r.path.substring(r.path.lastIndexOf('/') + 1);
            } catch (Exception e) {
                err = e.getMessage();
            }
            long free = -1, total = -1;
            if (err == null && SeedrApi.hasToken()) {
                try {
                    SeedrApi.AccountInfo ac = SeedrApi.getAccount();
                    if (ac.spaceTotal > 0) {
                        total = ac.spaceTotal;
                        free = Math.max(0, ac.spaceTotal - ac.spaceUsed);
                    }
                } catch (Exception ignored) {
                }
            }
            final String fErr = err, fName = name, fMagnet = magnetLink, fHere = here;
            final long fFree = free, fTotal = total;
            main.post(() -> {
                if (cancelled[0] || a.isFinishing()) return;
                try {
                    waitDlg.setOnDismissListener(null);
                    waitDlg.dismiss();
                } catch (Exception ignored) {
                }
                if (fErr != null) {
                    new UiDialog(a).setTitle("🔍 " + T.t("Look inside")).setMessage(T.t("Couldn't get the file list") + ":\n" + fErr)
                            .setPositiveButton(T.t("OK"), null).show();
                    return;
                }
                list(a, host, fHere, fMagnet, fName, rows, fFree, fTotal);
            });
        }, "torrent-peek").start();
    }

    /** link: what this device opens (a saved .torrent when there is one); tvLink: the magnet, for the TV. */
    private static void list(final Activity a, final Host host, final String link, final String tvLink, String name,
                             final List<FileRow> rows, final long free, final long seedrTotal) {
        long all = 0;
        for (FileRow r : rows) all += r.size;
        final long sum = all;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 18);
        box.setPadding(p, Ui.dp(a, 4), p, 0);

        TextView head = Ui.text(a, 14, Ui.TEXT, true);
        head.setText((name.isEmpty() ? "" : name + "\n") + rows.size() + " " + T.t("files") + "  ·  " + SeedrApi.fmtBytes(sum) + " " + T.t("in all"));
        box.addView(head);

        TextView seedr = Ui.text(a, 13, Ui.DIM, false);
        seedr.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 4));
        final boolean fits = free >= 0 && sum <= free;
        if (free < 0) {
            seedr.setText(SeedrApi.hasToken() ? T.t("Couldn't read your Seedr space right now.")
                    : T.t("Sign in to Seedr (ZH Seedr) to see if it fits."));
        } else if (fits) {
            seedr.setText("✓ " + T.t("Fits in your Seedr") + ": " + SeedrApi.fmtBytes(free) + " " + T.t("free of") + " " + SeedrApi.fmtBytes(seedrTotal));
            seedr.setTextColor(0xFF4CC38A);
        } else {
            seedr.setText("✗ " + T.t("Too big for your Seedr") + ": " + T.t("needs") + " " + SeedrApi.fmtBytes(sum) + ", "
                    + SeedrApi.fmtBytes(free) + " " + T.t("free") + ".\n"
                    + T.t("Seedr only adds a torrent as a whole (it can't take some files of it). Tick episodes to play them on the TV straight from the torrent, or tap one to find a torrent with just that episode."));
            seedr.setTextColor(0xFFE0A050);
        }
        box.addView(seedr);

        final TextView picked = Ui.text(a, 13, Ui.TEXT, false);
        picked.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));
        final List<CheckBox> checks = new ArrayList<>();
        final Runnable update = () -> {
            long s = 0;
            int n = 0;
            for (int i = 0; i < rows.size(); i++) if (checks.get(i).isChecked()) {
                s += rows.get(i).size;
                n++;
            }
            picked.setText(n == 0 ? T.t("Tick episodes to play them in order") : n + " " + T.t("ticked") + "  ·  " + SeedrApi.fmtBytes(s)
                    + (free >= 0 ? "  ·  " + (s <= free ? T.t("would fit in Seedr as separate torrents") : T.t("more than your Seedr space")) : ""));
        };

        LinearLayout listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        for (final FileRow r : rows) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(a, 2), 0, Ui.dp(a, 2));
            CheckBox cb = new CheckBox(a);
            cb.setEnabled(r.media);
            cb.setOnCheckedChangeListener((v, on) -> update.run());
            checks.add(cb);
            row.addView(cb);
            TextView t = Ui.text(a, 13, r.media ? Ui.TEXT : Ui.DIM, false);
            t.setText(r.name + "\n" + SeedrApi.fmtBytes(r.size));
            t.setFocusable(true);
            t.setPadding(Ui.dp(a, 4), Ui.dp(a, 6), 0, Ui.dp(a, 6));
            t.setOnClickListener(v -> fileMenu(a, host, link, tvLink, r));
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            listBox.addView(row);
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(listBox);
        box.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(a, 300)));
        box.addView(picked);
        update.run();
        final CheckBox viaPhone = new CheckBox(a);
        viaPhone.setText(T.t("📱 This phone downloads, the TV just plays (no Seedr, no space limit but the phone's)"));
        viaPhone.setTextSize(13);
        viaPhone.setTextColor(Ui.TEXT);
        viaPhone.setChecked(Store.getBool("tor_phone", true));
        viaPhone.setOnCheckedChangeListener((v, on) -> Store.putBool("tor_phone", on));
        if (host.hasTv()) box.addView(viaPhone);

        UiDialog d = new UiDialog(a);
        d.setTitle("🔍 " + T.t("Look inside")).setView(box)
                .setPositiveButton(host.hasTv() ? "📺 " + T.t("Play ticked on TV") : "▶ " + T.t("Play ticked"), (x, y) -> {
                    List<String[]> items = new ArrayList<>(), tvItems = new ArrayList<>();
                    for (int i = 0; i < rows.size(); i++) if (checks.get(i).isChecked()) {
                        items.add(new String[]{TorrentEngine.withFile(link, rows.get(i).index), rows.get(i).name});
                        tvItems.add(new String[]{TorrentEngine.withFile(tvLink, rows.get(i).index), rows.get(i).name});
                    }
                    if (items.isEmpty()) {
                        UiKit.makeToast(a, T.t("Tick one or more episodes first"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (host.hasTv() && viaPhone.isChecked()) host.playOnTvFromPhone(items);
                    else if (host.hasTv()) host.playOnTv(tvItems);
                    else host.playHere(items.get(0)[0], items.get(0)[1]);
                })
                .setNeutralButton(fits || free < 0 ? "☁ " + T.t("Add all to Seedr") : T.t("Free up Seedr space"), (x, y) -> {
                    if (fits || free < 0) host.addToSeedr(link);
                    else SeedrActivity.open(a);
                })
                .setNegativeButton(T.t("Close"), null).show();
    }

    private static void fileMenu(final Activity a, final Host host, final String link, final String tvLink, final FileRow r) {
        final String uri = TorrentEngine.withFile(link, r.index);
        final String tvUri = TorrentEngine.withFile(tvLink, r.index);
        final String q = episodeQuery(r.name);
        List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (r.media && host.hasTv()) {
            final List<String[]> one = new ArrayList<>();
            one.add(new String[]{uri, r.name});
            labels.add("📱→📺  " + T.t("Play on TV — this phone downloads it"));
            acts.add(() -> host.playOnTvFromPhone(one));
            labels.add("📺  " + T.t("Play on TV — the TV downloads it"));
            acts.add(() -> {
                List<String[]> tvOne = new ArrayList<>();
                tvOne.add(new String[]{tvUri, r.name});
                host.playOnTv(tvOne);
            });
        }
        if (r.media) {
            labels.add("▶  " + T.t("Play on this device"));
            acts.add(() -> host.playHere(uri, r.name));
        }
        labels.add("🔎  " + T.t("Find a torrent with only this") + "  (" + q + ")");
        acts.add(() -> host.search(q));
        labels.add("📋  " + T.t("Copy file name"));
        acts.add(() -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Activity.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("name", r.name));
                UiKit.makeToast(a, T.t("Copied"), Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {
            }
        });
        new UiDialog(a).setTitle(r.name + "  ·  " + SeedrApi.fmtBytes(r.size))
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton(T.t("Back"), null).show();
    }

    private static final Pattern EP = Pattern.compile("(?i)^(.*?)[ ._\\-\\[(]*((?:S\\d{1,2}[ ._]?E\\d{1,3})|(?:\\b\\d{1,2}x\\d{2,3}\\b)|(?:\\bE[Pp]?\\.?\\s?\\d{1,3}\\b))");

    /** "Show.Name.S01E05.1080p.mkv" → "Show Name S01E05 magnet". Pure Java. */
    static String episodeQuery(String file) {
        String n = file;
        int dot = n.lastIndexOf('.');
        if (dot > 0 && n.length() - dot <= 5) n = n.substring(0, dot);
        Matcher m = EP.matcher(n);
        String q;
        if (m.find() && !m.group(1).trim().isEmpty()) {
            q = clean(m.group(1)) + " " + m.group(2).replaceAll("[ ._]", "").toUpperCase(Locale.US);
        } else {
            q = clean(n);
        }
        return q.trim() + " magnet";
    }

    private static String clean(String s) {
        return s.replaceAll("\\[[^\\]]*\\]", " ").replaceAll("[._]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static byte[] readFile(java.io.File f) throws Exception {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    /** The name in a magnet link (dn=), or "". */
    static String dn(String magnet) {
        int k = magnet.indexOf("dn=");
        if (k < 0) return "";
        int e = magnet.indexOf('&', k);
        try {
            return java.net.URLDecoder.decode(magnet.substring(k + 3, e < 0 ? magnet.length() : e), "UTF-8");
        } catch (Exception ex) {
            return "";
        }
    }
}
