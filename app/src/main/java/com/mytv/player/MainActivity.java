package com.mytv.player;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;

/** Home screen: on a TV it is the player home; on a phone it opens the remote app first. */
public class MainActivity extends AppCompatActivity {
    public static final String EXTRA_PLAYER_HOME = "player_home";

    private TextView header, info;
    private LinearLayout appsRow, watchRow;
    private TextView watchLabel;
    private android.widget.HorizontalScrollView watchScroll;
    private int watchSeen = -1;

    private void buildWatch() {
        if (watchRow == null) return;
        watchSeen = Store.version;
        watchRow.removeAllViews();
        List<Store.Watch> h = Store.history();
        int vis = h.isEmpty() ? View.GONE : View.VISIBLE;
        watchLabel.setVisibility(vis);
        watchScroll.setVisibility(vis);
        boolean tv = Ui.isTv(this);
        int w = Ui.dp(this, tv ? 208 : 156), ht = w * 9 / 16;
        if (h.size() > 12) h = h.subList(0, 12);
        for (final Store.Watch x : h) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
            card.setBackground(Ui.focusCard(this, 18));
            card.setFocusable(true);
            card.setClickable(true);
            if (tv) card.setOnFocusChangeListener((v, f) -> v.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f).setDuration(120).start());
            android.widget.FrameLayout pic = new android.widget.FrameLayout(this);
            java.io.File tf = Thumbs.file(this, x.u);
            if (tf.exists()) {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageURI(android.net.Uri.fromFile(tf));
                iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                pic.addView(iv, new android.widget.FrameLayout.LayoutParams(w, ht));
            } else {
                TextView ph = Ui.text(this, 30, 0xFFFFFFFF, true);
                ph.setText("▶");
                ph.setGravity(Gravity.CENTER);
                ph.setBackground(Ui.gradient(this, 12));
                pic.addView(ph, new android.widget.FrameLayout.LayoutParams(w, ht));
            }
            View bar = new View(this);
            bar.setBackground(Ui.gradient(this, 2));
            int pw = x.len > 0 ? (int) (w * Math.min(1f, (float) x.pos / x.len)) : 0;
            pic.addView(bar, new android.widget.FrameLayout.LayoutParams(Math.max(1, pw), Ui.dp(this, 4), Gravity.BOTTOM));
            card.addView(pic, new LinearLayout.LayoutParams(w, ht));
            TextView n = Ui.text(this, 14, Ui.TEXT, true);
            n.setText(x.t);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            n.setPadding(0, Ui.dp(this, 6), 0, 0);
            card.addView(n, new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView left = Ui.text(this, 12, Ui.DIM, false);
            long mins = Math.max(1, (x.len - x.pos) / 60000);
            left.setText(mins + " " + T.t("min left"));
            card.addView(left);
            card.setOnClickListener(v -> {
                List<Store.Item> one = new ArrayList<>();
                one.add(new Store.Item(x.t, x.u, ""));
                Remote.play(this, one, 0);
            });
            card.setOnLongClickListener(v -> {
                new UiDialog(this).setTitle(x.t)
                        .setItems(new String[]{T.t("Remove from Continue watching")}, (d, wh) -> {
                            Store.removeHistory(x.u);
                            buildWatch();
                        }).show();
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, Ui.dp(this, 12), 0);
            watchRow.addView(card, lp);
        }
    }
    private final List<String> rows = new ArrayList<>();
    private final List<Runnable> actions = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private ListView listView;
    private String current = null;
    private static boolean askedProfile;
    private String filter = "";

    private interface OnDelete {
        void run(boolean[] checked);
    }

    /** Multi-select dialog with a "Select all" button that doesn't close the dialog. */
    private void multiSelect(String title, final String[] names, final OnDelete onDelete) {
        final boolean[] checked = new boolean[names.length];
        final androidx.appcompat.app.AlertDialog d = new UiDialog(this).setTitle(title)
                .setMultiChoiceItems(names, checked, (dd, w, on) -> checked[w] = on)
                .setNeutralButton(T.t("Select all"), null)
                .setPositiveButton(T.t("Delete"), null)
                .setNegativeButton(T.t("Cancel"), null).create();
        d.setOnShowListener(x -> {
            d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
                boolean all = true;
                for (boolean c : checked) all &= c;
                for (int i = 0; i < checked.length; i++) {
                    checked[i] = !all;
                    d.getListView().setItemChecked(i, !all);
                }
                ((android.widget.Button) v).setText(!all ? T.t("Select none")
                        : T.t("Select all"));
            });
            d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                int n = 0;
                for (boolean c : checked) if (c) n++;
                if (n == 0) {
                    UiKit.makeToast(this,T.t("Nothing selected"),
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                final int count = n;
                new UiDialog(this)
                        .setTitle(T.t("Delete ") + count + T.t("?"))
                        .setMessage(T.t("This cannot be undone."))
                        .setPositiveButton(T.t("Delete"), (a, b) -> {
                            d.dismiss();
                            onDelete.run(checked);
                        })
                        .setNegativeButton(T.t("Cancel"), null).show();
            });
        });
        d.show();
    }

    private void deletePlaylists() {
        final List<String> names = Store.names();
        String[] labels = new String[names.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = names.get(i) + "   ·   " + Store.count(names.get(i));
        multiSelect(T.t("Delete playlists"), labels, checked -> {
            List<String> del = new ArrayList<>();
            for (int i = 0; i < checked.length; i++) if (checked[i]) del.add(names.get(i));
            int n = Store.delPlaylists(del);
            UiKit.makeToast(this, n + T.t(" deleted"), android.widget.Toast.LENGTH_SHORT).show();
            refresh();
        });
    }

    private void deleteItems() {
        final String pl = current;
        final List<Store.Item> items = Store.items(pl);
        final List<Integer> idx = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        String fl = filter.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < items.size(); i++) {
            if (!fl.isEmpty() && !items.get(i).t.toLowerCase(java.util.Locale.ROOT).contains(fl)) continue;
            idx.add(i);
            labels.add(items.get(i).t);
        }
        multiSelect(T.t("Select to delete · ") + idx.size(), labels.toArray(new String[0]), checked -> {
            java.util.Set<Integer> del = new java.util.HashSet<>();
            for (int i = 0; i < checked.length; i++) if (checked[i]) del.add(idx.get(i));
            int n = Store.delMany(pl, del);
            filter = "";
            UiKit.makeToast(this, n + T.t(" deleted"), android.widget.Toast.LENGTH_SHORT).show();
            refresh();
        });
    }

    private final java.util.HashMap<Integer, Integer> rowItem = new java.util.HashMap<>();

    /** Long-press (or hold OK) on a channel / video: edit, favourite, move, delete. */
    private void editItem(final String pl, final int i) {
        final List<Store.Item> items = Store.items(pl);
        if (i >= items.size()) return;
        final Store.Item it = items.get(i);
        String[] acts = {"✏ " + T.t("Edit name / link"), (Store.isFav(it.u) ? "☆ " : "★ ") + T.t("Favourite"),
                "⬆ " + T.t("Move up"), "🗑 " + T.t("Delete")};
        new UiDialog(this).setTitle(it.t).setItems(acts, (d, w) -> {
            if (w == 0) {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), 0);
                final android.widget.EditText t = new android.widget.EditText(this);
                t.setText(it.t);
                final android.widget.EditText u = new android.widget.EditText(this);
                u.setText(it.u);
                box.addView(t);
                box.addView(u);
                new UiDialog(this).setTitle(T.t("Edit name / link")).setView(box)
                        .setPositiveButton(T.t("Save"), (d2, w2) -> {
                            Store.setItem(pl, i, new Store.Item(t.getText().toString(), u.getText().toString(), it.s, it.g, it.l));
                            refresh();
                        }).setNegativeButton(T.t("Cancel"), null).show();
            } else if (w == 1) {
                Store.toggleFav(it.u);
                refresh();
            } else if (w == 2) {
                Store.moveItem(pl, i, -1);
                refresh();
            } else {
                Store.delItem(pl, i);
                refresh();
            }
        }).show();
    }

    private void downloadsDialog() {
        final List<TorrentDownloads.Dl> l = TorrentDownloads.all();
        String[] n = new String[l.size()];
        for (int i = 0; i < n.length; i++) n[i] = (l.get(i).done ? "✅ " : "⬇ ") + l.get(i).name + "\n     " + l.get(i).state;
        new UiDialog(this).setTitle("⬇ " + T.t("Downloads"))
                .setItems(n, (d, w) -> {
                    final TorrentDownloads.Dl x = l.get(w);
                    new UiDialog(this).setTitle(x.name)
                            .setItems(new String[]{"🗑 " + T.t("Remove from list (keep files)"), "🗑 " + T.t("Remove and delete files")},
                                    (d2, w2) -> {
                                        TorrentDownloads.cancel(x.src, w2 == 1);
                                        refresh();
                                    }).show();
                })
                .setNeutralButton(T.t("Downloads") + " · " + T.t("night only") + ": " + T.t(TorrentDownloads.nightOnly() ? "On" : "Off"),
                        (d, w) -> Store.putBool("dl_night", !TorrentDownloads.nightOnly()))
                .setPositiveButton(T.t("Close"), null).show();
    }

    private void askFilter() {
        if (!filter.isEmpty()) {
            filter = "";
            refresh();
            return;
        }
        final android.widget.EditText e = new android.widget.EditText(this);
        e.setSingleLine(true);
        e.setHint(T.t("Channel / video name"));
        new UiDialog(this).setTitle("🔍").setView(e)
                .setPositiveButton(T.t("Search"), (d, w) -> {
                    filter = e.getText().toString().trim();
                    refresh();
                }).show();
    }
    private int seen = -1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (Store.version != seen) {
                refresh();
                if (watchSeen != Store.version) buildWatch();
            }
            updateInfo();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.apply(this);
        super.onCreate(savedInstanceState);
        RemoteService.start(this);
        if (!Ui.isTv(this) && !getIntent().getBooleanExtra(EXTRA_PLAYER_HOME, false) && savedInstanceState == null) {
            startActivity(new Intent(this, ConnectActivity.class));
            finish();
            return;
        }
        int pad = Ui.dp(this, Ui.isTv(this) ? 48 : 16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ui.background());
        root.setPadding(pad, Ui.dp(this, 28), pad, Ui.dp(this, 16));

        // top bar: logo · title … theme · settings (corner)
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.logoBadge(this, 54, false), new LinearLayout.LayoutParams(Ui.dp(this, 54), Ui.dp(this, 54)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 14), 0, 0, 0);
        header = Ui.text(this, 26, Ui.TEXT, true);
        TextView sub = Ui.text(this, 13, Ui.DIM, false);
        sub.setText(Discovery.deviceName(this));
        titles.addView(header);
        titles.addView(sub);
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        boolean narrow = getResources().getConfiguration().screenWidthDp < 600;
        Button theme = Ui.button(this, narrow ? (Ui.dark() ? "☀" : "🌙") : Ui.dark() ? "☀ " + T.t("Light") : "🌙 " + T.t("Dark"), false);
        theme.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Store.putStr("theme", Ui.dark() ? "light" : "dark");
                recreate();
            }
        });
        Button prof = Ui.button(this, narrow ? "👨" : "👨 " + Family.current().optString("name"), false);
        prof.setOnClickListener(v -> Family.choose(this, this::recreate));
        top.addView(prof);
        top.addView(theme);
        Button gear = Ui.button(this, narrow ? "⚙" : T.t("⚙ Settings"), true);
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                SettingsDialog.show(MainActivity.this);
            }
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.setMargins(Ui.dp(this, 10), 0, 0, 0);
        top.addView(gear, glp);
        root.addView(top);

        info = Ui.text(this, 14, Ui.DIM, false);
        info.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        info.setBackground(Ui.card(this, Ui.CARD, Ui.STROKE, 14));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMargins(0, Ui.dp(this, 18), 0, Ui.dp(this, 14));
        root.addView(info, ilp);

        // ---- Continue watching
        watchLabel = Ui.text(this, 12, Ui.DIM, true);
        watchLabel.setText(T.t("CONTINUE WATCHING"));
        watchLabel.setLetterSpacing(0.18f);
        watchLabel.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 8));
        root.addView(watchLabel);
        watchScroll = new android.widget.HorizontalScrollView(this);
        watchScroll.setHorizontalScrollBarEnabled(false);
        watchScroll.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        watchScroll.setClipToPadding(false);
        watchRow = new LinearLayout(this);
        watchScroll.addView(watchRow);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.setMargins(0, 0, 0, Ui.dp(this, 12));
        root.addView(watchScroll, wlp);

        // ---- Apps hub: Netflix, JioHotstar, Spotify, SonyLIV … in one place
        TextView appsLabel = Ui.text(this, 12, Ui.DIM, true);
        appsLabel.setText(T.t("APPS"));
        appsLabel.setLetterSpacing(0.18f);
        appsLabel.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 8));
        root.addView(appsLabel);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        appsRow = new LinearLayout(this);
        hs.addView(appsRow);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(0, 0, 0, Ui.dp(this, 14));
        root.addView(hs, alp);

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setSelector(Ui.listSelector(this));
        listView.setDrawSelectorOnTop(true);
        listView.setClipToPadding(false);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, rows) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                UiKit.iconize(t, Ui.ACCENT);
                t.setTextSize(Ui.isTv(MainActivity.this) ? 21 : 17);
                t.setTextColor(Ui.TEXT);
                t.setPadding(Ui.dp(MainActivity.this, 20), Ui.dp(MainActivity.this, 16),
                        Ui.dp(MainActivity.this, 20), Ui.dp(MainActivity.this, 16));
                if (convertView == null) t.setBackground(Ui.card(MainActivity.this, Ui.CARD, Ui.STROKE, 16));
                return t;
            }
        };
        listView.setAdapter(adapter);
        listView.setDividerHeight(Ui.dp(this, 8));
        listView.setDivider(new android.graphics.drawable.ColorDrawable(0x00000000));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            Integer it = rowItem.get(position);
            if (it == null || current == null) return false;
            editItem(current, it);
            return true;
        });
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < actions.size() && actions.get(position) != null) actions.get(position).run();
        });
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        listView.requestFocus();
        UiKit.splash(this);
        refresh();
        updateInfo();
        Perms.firstRun(this);
        Updater.check(this, true);
        if (!askedProfile && Family.profiles().size() > 1 && Ui.isTv(this)) {
            askedProfile = true;
            Family.choose(this, this::recreate);
        }
        final String crash = Store.getStr("lastcrash", "");
        if (!crash.isEmpty()) {
            Store.putStr("lastcrash", "");
            new UiDialog(this).setTitle("⚠ The app closed unexpectedly last time")
                    .setMessage("Please send this to the developer:\n\n" + crash.substring(0, Math.min(900, crash.length())))
                    .setPositiveButton("OK", null)
                    .setNegativeButton(T.t("Crash logs"), (d, w) -> CrashLogActivity.open(this))
                    .setNeutralButton("Copy", (d, w) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", crash));
                    }).show();
        }
    }

    private void buildApps() {
        if (appsRow == null) return;
        appsRow.removeAllViews();
        boolean tv = Ui.isTv(this);
        for (final AppsHub.App a : AppsHub.favorites(this)) {
            if (!Family.appAllowed(a.pkg) && Family.isKids() && Store.getBool("kids_hide", true)) continue;
            addTile((Family.appAllowed(a.pkg) ? "" : "🔒 ") + a.name, AppsHub.icon(this, a.pkg), tv, v -> {
                Family.Ok go = () -> {
                    String m = AppsHub.launch(this, a.pkg);
                    if (!a.installed) UiKit.makeToast(this, m, android.widget.Toast.LENGTH_LONG).show();
                };
                if (Family.appAllowed(a.pkg)) go.run();
                else Family.askPin(this, T.t("This app is locked for the kids profile."), go);
            });
        }
        addTile("＋ Apps", null, tv, v -> editApps());
    }

    private void addTile(String name, android.graphics.drawable.Drawable icon, boolean tv, View.OnClickListener l) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 8));
        t.setBackground(Ui.focusCard(this, 18));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(l);
        if (tv) t.setOnFocusChangeListener((v, f) -> v.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f).setDuration(120).start());
        int iw = Ui.dp(this, tv ? 128 : 56), ih = Ui.dp(this, tv ? 72 : 56);
        if (icon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setImageDrawable(icon);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            t.addView(iv, new LinearLayout.LayoutParams(iw, ih));
        } else {
            TextView plus = Ui.text(this, 28, 0xFFFFFFFF, true);
            plus.setText("＋");
            plus.setGravity(Gravity.CENTER);
            plus.setBackground(Ui.gradient(this, 14));
            t.addView(plus, new LinearLayout.LayoutParams(iw, ih));
            name = T.t("Add apps");
        }
        TextView n = Ui.text(this, 13, Ui.TEXT, false);
        n.setText(name);
        n.setSingleLine(true);
        n.setGravity(Gravity.CENTER);
        n.setPadding(0, Ui.dp(this, 6), 0, 0);
        t.addView(n, new LinearLayout.LayoutParams(iw, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, Ui.dp(this, 12), 0);
        appsRow.addView(t, lp);
    }

    private void editApps() {
        final List<AppsHub.App> all = AppsHub.choices(this);
        final List<String> chosen = new ArrayList<>();
        for (AppsHub.App f : AppsHub.favorites(this)) chosen.add(f.pkg);
        String[] names = new String[all.size()];
        boolean[] checked = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) {
            AppsHub.App a = all.get(i);
            names[i] = a.name + (a.installed ? "" : T.t("   (not installed – tap tile to get it)"));
            checked[i] = chosen.contains(a.pkg);
        }
        new UiDialog(this).setTitle(T.t("Apps on the home screen"))
                .setMultiChoiceItems(names, checked, (d, w, on) -> {
                    String p = all.get(w).pkg;
                    if (on && !chosen.contains(p)) chosen.add(p);
                    if (!on) chosen.remove(p);
                })
                .setPositiveButton(T.t("Save"), (d, w) -> {
                    AppsHub.saveFavorites(chosen);
                    buildApps();
                })
                .setNegativeButton(T.t("Cancel"), null).show();
    }

    private void updateInfo() {
        if (info == null) return;
        StringBuilder sb = new StringBuilder();
        if (Pair.enabled()) sb.append("🔐  PIN ").append(Pair.pin()).append("   ·   ");
        if (RemoteService.error != null) sb.append(RemoteService.error);
        else sb.append("📱  ").append(T.t("On your phone: ZH Play → Pair with code")).append("   ")
                .append(PairCode.formatted(PairCode.get()));
        info.setText(UiKit.noEmoji(sb.toString()));
    }

    private void refresh() {
        seen = Store.version;
        rows.clear();
        actions.clear();
        rowItem.clear();
        if (current == null) {
            header.setText("ZH Play");
            if (Ui.isTv(this) && !Perms.overlayOk(this)) {
                rows.add(T.t("🔓   Allow the phone to start videos when this app is closed  (recommended)"));
                actions.add(() -> Perms.openOverlaySettings(this));
            }
            rows.add("✨   " + T.t("All features") + "  ·  " + T.t("whiteboard, DJ, song editor, music, VPN, updates…"));
            actions.add(() -> startActivity(new Intent(this, FeaturesActivity.class)));
            rows.add("💡   " + T.t("LED strip") + "  ·  " + T.t("lights follow the movie & sound"));
            actions.add(() -> LedActivity.open(this));
            rows.add("🌐   " + T.t("Browser · search the web & play links"));
            actions.add(() -> startActivity(new Intent(this, BrowserActivity.class)));
            if (Ui.isTv(this) && !Perms.accessOk(this)) {
                rows.add("🎮   " + T.t("Control the whole TV from the phone") + "  (" + T.t("recommended") + ")");
                actions.add(() -> Perms.openAccessSettings(this));
            }
            {                                                   // ⬇ ZH Torrent (the downloads, uTorrent-style)
                int act = 0;
                for (TorrentDownloads.Dl d : TorrentDownloads.all()) if (!d.done) act++;
                rows.add("⬇   ZH Torrent  ·  " + (act > 0 ? act + " " + T.t("active") : T.t("torrent downloads")));
                actions.add(() -> TorrentManagerActivity.open(this));
            }
            rows.add("📊   " + T.t("My TV") + "  ·  " + T.t("storage, memory, speed test"));
            actions.add(() -> startActivity(new Intent(this, TvInfoActivity.class)));
            rows.add(T.t("📁   Local files  ·  USB drive / storage"));
            actions.add(() -> startActivity(new Intent(this, FileBrowserActivity.class)));
            if (!Ui.isTv(this)) {
                rows.add(T.t("📱   Remote control a TV"));
                actions.add(() -> startActivity(new Intent(this, ConnectActivity.class)));
                // 🎮 the phone as a game controller: your TV over Wi-Fi, or any TV / PC / tablet over Bluetooth
                rows.add("🎮   " + T.t("Gamepad") + "  ·  " + T.t("play games on the TV, PC or tablet"));
                actions.add(() -> {
                    String tv = Store.getStr("last_tv", "");
                    GamepadActivity.open(this, tv.isEmpty() || tv.startsWith("cloud:") ? null : tv);
                });
            }
            rows.add("🎬   " + T.t("Library") + "  ·  " + T.t("movie posters, watched ✓, sort & filter"));
            actions.add(() -> startActivity(new Intent(this, LibraryActivity.class)));
            int unread = InboxActivity.unread();
            boolean liveNow = "live".equals(Broadcast.phase(Broadcast.current()));
            rows.add("🔔   " + T.t("Notifications") + "  ·  " + (liveNow ? "🔴 " + T.t("LIVE now")
                    : unread > 0 ? unread + " " + T.t("new") : T.t("announcements & live")));
            actions.add(() -> InboxActivity.open(this));
            if (Auth.featureOn("seedr")) {
                rows.add("☁   Seedr  ·  " + T.t("your cloud videos — play on the TV"));
                actions.add(() -> SeedrActivity.open(this));
            }
            rows.add("🖧   " + T.t("Network folders") + "  ·  PC / NAS (SMB, DLNA)");
            actions.add(() -> startActivity(new Intent(this, NetworkActivity.class)));
            rows.add("💾   " + T.t("SD Card & USB") + "  ·  " + T.t("browse, copy, move, delete"));
            actions.add(() -> StorageActivity.open(this));
            rows.add("⚙   " + T.t("Device mode") + "  ·  " + T.t(Ui.isTv(this) ? "TV" : "Phone") + "  (" + T.t("change") + ")");
            actions.add(() -> Ui.chooseDeviceMode(this));
            int left = Family.minutesLeft();
            if (left >= 0) {
                rows.add("⏰   " + Family.label() + " · " + left + " " + T.t("min left today"));
                actions.add(() -> Family.choose(this, this::recreate));
            }
            for (final String n : Store.names()) {
                if (!Family.playlistAllowed(n)) continue;
                rows.add((Store.RECENT.equals(n) ? "🕘   " : "🎵   ") + n + "   ·   " + Store.count(n));
                actions.add(() -> {
                    current = n;
                    refresh();
                });
            }
            if (!Store.names().isEmpty()) {
                rows.add("🗑   " + T.t("Select & delete playlists…"));
                actions.add(this::deletePlaylists);
            }
            if (Store.names().isEmpty()) {
                rows.add(T.t("No playlists yet — add videos, links, magnets or .torrent files from your phone."));
                actions.add(null);
            }
        } else {
            if (!Store.names().contains(current)) {
                current = null;
                refresh();
                return;
            }
            header.setText(current);
            final List<Store.Item> items = Store.items(current);
            final String pl = current;
            if (!items.isEmpty()) {
                String st = ChannelScanner.status();
                rows.add("🩺   " + (ChannelScanner.hasResult(pl) ? T.t("Remove channels that don't work") + " · " + ChannelScanner.dead.get()
                        : ChannelScanner.running && pl.equals(ChannelScanner.playlist) ? st : T.t("Check channels (find ones that don't work)")));
                actions.add(() -> {
                    if (ChannelScanner.hasResult(pl)) {
                        int n = ChannelScanner.removeDead(pl);
                        UiKit.makeToast(this, n + " " + T.t("removed"), android.widget.Toast.LENGTH_LONG).show();
                    } else {
                        UiKit.makeToast(this, ChannelScanner.start(this, pl), android.widget.Toast.LENGTH_LONG).show();
                    }
                    refresh();
                });
            }
            if (!Store.getStr("plsrc_" + pl, "").isEmpty()) {
                rows.add("🔄   " + T.t("Update channels from link"));
                actions.add(() -> {
                    UiKit.makeToast(this, "…", android.widget.Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        String msg;
                        try {
                            List<Store.Item> ch = Store.parseM3u(Net.fetchText(Store.getStr("plsrc_" + pl, "")));
                            if (ch.isEmpty()) msg = T.t("No channel found");
                            else {
                                Store.replaceAll(pl, ch);
                                msg = ch.size() + " " + T.t("channels updated");
                            }
                        } catch (Exception e) {
                            msg = T.t("Cannot reach the TV").replace("TV", "link");
                        }
                        final String m2 = msg;
                        runOnUiThread(() -> UiKit.makeToast(this, m2, android.widget.Toast.LENGTH_LONG).show());
                    }).start();
                });
            }
            rows.add("✏   " + T.t("Rename playlist"));
            actions.add(() -> {
                final android.widget.EditText e = new android.widget.EditText(this);
                e.setText(pl);
                e.setSingleLine(true);
                new UiDialog(this).setTitle(T.t("Rename playlist")).setView(e)
                        .setPositiveButton(T.t("Save"), (d, w) -> {
                            if (Store.renamePlaylist(pl, e.getText().toString())) current = e.getText().toString().trim();
                            refresh();
                        }).setNegativeButton(T.t("Cancel"), null).show();
            });
            if (!items.isEmpty()) {
                rows.add("🔍   " + T.t("Search channel / name") + (filter.isEmpty() ? "" : "  “" + filter + "”  ✕") + "   ·   " + items.size());
                actions.add(this::askFilter);
                rows.add("🗑   " + T.t("Select & delete…") + (filter.isEmpty() ? "" : "  (" + T.t("search results") + ")"));
                actions.add(this::deleteItems);
            }
            String fl = filter.toLowerCase(java.util.Locale.ROOT);
            for (int i = 0; i < items.size(); i++) {
                if (!fl.isEmpty() && !items.get(i).t.toLowerCase(java.util.Locale.ROOT).contains(fl)) continue;
                final int idx = i;
                rowItem.put(rows.size(), i);
                rows.add((Store.isWatched(items.get(i).u) ? "✓ " : "") + (Formats.isTorrent(items.get(i).u) ? "🧲   " : Store.isFav(items.get(i).u) ? "★   " : "▶   ") + items.get(i).t
                        + (items.get(i).g.isEmpty() ? "" : "   · " + items.get(i).g));
                actions.add(() -> Remote.play(this, Store.items(current), idx));
            }
            if (items.isEmpty()) {
                rows.add(T.t("This playlist is empty."));
                actions.add(null);
            }
        }
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Auth.showMessage(this);                                  // the admin's note from access.json
        if (Auth.NOTICE.equals(Auth.state(this)) && !Auth.noticeShown) {    // 1 day to sign in
            Auth.noticeShown = true;
            AuthActivity.open(this);
        }
        buildApps();
        buildWatch();
        refresh();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    @Override
    public void onBackPressed() {
        if (current != null) {
            current = null;
            filter = "";
            refresh();
        } else {
            super.onBackPressed();
        }
    }
}
