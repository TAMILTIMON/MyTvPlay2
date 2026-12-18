package com.mytv.player;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** History and bookmarks: site icon, title, site, time; grouped by day; search; edit / delete; open in a new tab. */
public class BrowserLibraryActivity extends AppCompatActivity {
    public static final String EXTRA_TAB = "tab", RESULT_URL = "url", RESULT_NEW_TAB = "new_tab";
    /** Opens straight into "import" or "export" (Browser settings → History & bookmarks). */
    public static final String EXTRA_ACTION = "action";
    private static final int REQ_EXPORT = 91, REQ_IMPORT = 92;
    private String folder;                                          // bookmarks: the folder shown (null = all)

    private int tab;
    private String query = "";
    // ---- history: period filter + choose several to delete
    private static final String[] PERIODS = {"All", "Today", "Yesterday", "This week", "This month", "This year", "Older"};
    private int period;
    private boolean selecting;
    private final java.util.LinkedHashSet<String> selected = new java.util.LinkedHashSet<>();
    private LinearLayout topBar, selectBar;
    private TextView selectCount;
    private LinearLayout list;
    private final Button[] tabBtns = new Button[2];

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.apply(this);
        super.onCreate(b);
        tab = getIntent().getIntExtra(EXTRA_TAB, 0);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ui.background());
        root.setPadding(dp(14), dp(14), dp(14), 0);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.roundButton(this, "arrow-left", 42, false, v -> finish()));
        TextView t = Ui.text(this, 20, Ui.TEXT, true);
        t.setText("  " + T.t("History & bookmarks"));
        top.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(UiKit.roundButton(this, "check-square", 42, false, v -> {   // choose several to delete
            if (tab != 0) {
                tab = 0;
            }
            setSelecting(true);
        }));
        View gapTop = new View(this);
        top.addView(gapTop, new LinearLayout.LayoutParams(dp(6), 1));
        top.addView(UiKit.roundButton(this, "trash", 42, false, v -> clearMenu()));
        root.addView(top);
        topBar = top;

        // selection bar (history): ✕ · N selected · Select all · Delete
        selectBar = new LinearLayout(this);
        selectBar.setGravity(Gravity.CENTER_VERTICAL);
        selectBar.setVisibility(View.GONE);
        selectBar.addView(UiKit.roundButton(this, "x", 42, false, v -> setSelecting(false)));
        selectCount = Ui.text(this, 18, Ui.TEXT, true);
        selectCount.setPadding(dp(12), 0, 0, 0);
        selectBar.addView(selectCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button all = Ui.button(this, T.t("Select all"), false);
        all.setTextSize(13);
        all.setOnClickListener(v -> selectAllShown());
        selectBar.addView(all, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        View g2 = new View(this);
        selectBar.addView(g2, new LinearLayout.LayoutParams(dp(6), 1));
        Button del = Ui.button(this, T.t("Delete"), true);
        del.setTextSize(13);
        del.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "trash", 16, Color.WHITE), null, null, null);
        del.setCompoundDrawablePadding(dp(6));
        del.setOnClickListener(v -> deleteSelected());
        selectBar.addView(del, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        root.addView(selectBar);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(0, dp(12), 0, dp(8));
        String[][] tn = {{"clock", "History"}, {"star", "Bookmarks"}};
        for (int i = 0; i < 2; i++) {
            final int k = i;
            Button bb = Ui.button(this, T.t(tn[i][1]), false);
            bb.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, tn[i][0], 18, Ui.TEXT), null, null, null);
            bb.setOnClickListener(v -> {
                tab = k;
                if (k != 0 && selecting) setSelecting(false);
                render();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1);
            lp.setMargins(dp(3), 0, dp(3), 0);
            tabs.addView(bb, lp);
            tabBtns[i] = bb;
        }
        root.addView(tabs);

        EditText q = new EditText(this);
        q.setHint(T.t("Search title or address"));
        q.setSingleLine(true);
        q.setTextColor(Ui.TEXT);
        q.setHintTextColor(Ui.DIM);
        q.setBackground(Ui.card(this, Ui.FIELD, Ui.STROKE, 18));
        q.setPadding(dp(14), dp(10), dp(14), dp(10));
        q.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "search", 18, Ui.DIM), null, null, null);
        q.setCompoundDrawablePadding(dp(8));
        q.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b2, int d) { }
            public void onTextChanged(CharSequence c, int a, int b2, int d) { }
            public void afterTextChanged(Editable e) {
                query = e.toString().trim().toLowerCase(Locale.ROOT);
                render();
            }
        });
        root.addView(q);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(8), 0, dp(30));
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        render();
        String act = getIntent().getStringExtra(EXTRA_ACTION);
        if ("export".equals(act)) exportBookmarks();
        else if ("import".equals(act)) importBookmarks();
    }

    private boolean matches(BrowserData.Entry e) {
        return query.isEmpty() || e.title.toLowerCase(Locale.ROOT).contains(query) || e.url.toLowerCase(Locale.ROOT).contains(query);
    }

    private static long dayStart(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private String dayName(long day) {
        long today = dayStart(System.currentTimeMillis());
        if (day == today) return T.t("Today");
        if (day == today - 86400000L) return T.t("Yesterday");
        return new SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(new Date(day));
    }

    // ------------------------------------------------------------------ history groups & periods

    private static long weekStart(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(dayStart(now));
        c.set(Calendar.DAY_OF_WEEK, c.getFirstDayOfWeek());
        if (c.getTimeInMillis() > now) c.add(Calendar.DAY_OF_MONTH, -7);
        return c.getTimeInMillis();
    }

    private static long monthStart(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(dayStart(now));
        c.set(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    private static long yearStart(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(dayStart(now));
        c.set(Calendar.DAY_OF_YEAR, 1);
        return c.getTimeInMillis();
    }

    /** Today · Yesterday · weekday (this week) · Last week · Earlier this month · month (this year) · year. */
    private String groupOf(long t) {
        long now = System.currentTimeMillis();
        long today = dayStart(now), week = weekStart(now), lastWeek = week - 7 * 86400000L, month = monthStart(now), year = yearStart(now);
        if (t >= today) return T.t("Today");
        if (t >= today - 86400000L) return T.t("Yesterday");
        if (t >= week) return new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(new Date(t));
        if (t >= lastWeek) return T.t("Last week");
        if (t >= month) return T.t("Earlier this month");
        if (t >= year) return new SimpleDateFormat("MMMM", Locale.getDefault()).format(new Date(t));
        return new SimpleDateFormat("yyyy", Locale.getDefault()).format(new Date(t));
    }

    /** The period chips: All · Today · Yesterday · This week · This month · This year · Older. */
    private boolean inPeriod(long t) {
        long now = System.currentTimeMillis(), today = dayStart(now);
        switch (period) {
            case 1:
                return t >= today;
            case 2:
                return t >= today - 86400000L && t < today;
            case 3:
                return t >= weekStart(now);
            case 4:
                return t >= monthStart(now);
            case 5:
                return t >= yearStart(now);
            case 6:
                return t < yearStart(now);
            default:
                return true;
        }
    }

    private List<BrowserData.Entry> shownHistory() {
        List<BrowserData.Entry> out = new ArrayList<>();
        for (BrowserData.Entry e : BrowserData.history()) if (matches(e) && inPeriod(e.time)) out.add(e);
        return out;
    }

    // ------------------------------------------------------------------ choose several

    private void setSelecting(boolean on) {
        selecting = on;
        if (!on) selected.clear();
        topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        selectBar.setVisibility(on ? View.VISIBLE : View.GONE);
        updateCount();
        render();
    }

    private void updateCount() {
        if (selectCount != null) selectCount.setText(selected.size() + " " + T.t("selected"));
    }

    private void toggle(String url) {
        if (!selected.remove(url)) selected.add(url);
        updateCount();
        render();
    }

    /** Select all shown (in this period / search); tapped again: none. */
    private void selectAllShown() {
        List<BrowserData.Entry> l = shownHistory();
        boolean allOn = !l.isEmpty();
        for (BrowserData.Entry e : l) if (!selected.contains(e.url)) allOn = false;
        if (allOn) for (BrowserData.Entry e : l) selected.remove(e.url);
        else for (BrowserData.Entry e : l) selected.add(e.url);
        updateCount();
        render();
    }

    private void deleteSelected() {
        if (selected.isEmpty()) {
            UiKit.makeToast(this, T.t("Tick the pages to delete first"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final int n = selected.size();
        new UiDialog(this).setTitle(T.t("Delete from history?"))
                .setMessage(n + " " + T.t(n == 1 ? "page" : "pages"))
                .setPositiveButton(T.t("Delete"), (d, w) -> {
                    BrowserData.deleteHistory(new ArrayList<>(selected));
                    UiKit.makeToast(this, n + " " + T.t("deleted from history"), android.widget.Toast.LENGTH_SHORT).show();
                    setSelecting(false);
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void render() {
        for (int i = 0; i < 2; i++) {
            tabBtns[i].setBackground(i == tab ? Ui.gradient(this, 18) : Ui.card(this, Ui.CARD, Ui.STROKE, 18));
            tabBtns[i].setTextColor(i == tab ? Color.WHITE : Ui.TEXT);
        }
        list.removeAllViews();
        if (tab == 0) {
            // period chips
            LinearLayout chips = new LinearLayout(this);
            chips.setPadding(0, dp(2), 0, dp(4));
            for (int i = 0; i < PERIODS.length; i++) {
                final int k = i;
                boolean on = period == i;
                TextView c = Ui.text(this, 13, on ? Color.WHITE : Ui.TEXT, on);
                c.setText(T.t(PERIODS[i]));
                c.setBackground(on ? Ui.gradient(this, 18) : Ui.card(this, Ui.CARD, Ui.STROKE, 18));
                c.setPadding(dp(14), dp(8), dp(14), dp(8));
                c.setFocusable(true);
                c.setOnClickListener(v -> {
                    period = k;
                    render();
                });
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cl.setMargins(0, 0, dp(8), 0);
                chips.addView(c, cl);
            }
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(chips);
            list.addView(hs);

            List<BrowserData.Entry> h = shownHistory();
            // count per group for the headers
            java.util.LinkedHashMap<String, List<BrowserData.Entry>> groups = new java.util.LinkedHashMap<>();
            for (BrowserData.Entry e : h) {
                String g = groupOf(e.time);
                List<BrowserData.Entry> gl = groups.get(g);
                if (gl == null) groups.put(g, gl = new ArrayList<>());
                gl.add(e);
            }
            int shown = 0;
            for (java.util.Map.Entry<String, List<BrowserData.Entry>> ge : groups.entrySet()) {
                final List<BrowserData.Entry> gl = ge.getValue();
                TextView g = Ui.text(this, 12, Ui.DIM, true);
                g.setText(ge.getKey().toUpperCase(Locale.getDefault()) + "   ·   " + gl.size());
                g.setLetterSpacing(0.08f);
                g.setPadding(dp(4), dp(14), 0, dp(6));
                if (selecting) {                                            // tap a group: tick / untick all of it
                    g.setFocusable(true);
                    g.setOnClickListener(v -> {
                        boolean allOn = true;
                        for (BrowserData.Entry e : gl) if (!selected.contains(e.url)) allOn = false;
                        for (BrowserData.Entry e : gl) {
                            if (allOn) selected.remove(e.url);
                            else selected.add(e.url);
                        }
                        updateCount();
                        render();
                    });
                }
                list.addView(g);
                for (BrowserData.Entry e : gl) {
                    String when = ge.getKey().equals(T.t("Today")) || ge.getKey().equals(T.t("Yesterday"))
                            ? new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(e.time))
                            : new SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(new Date(e.time));
                    list.addView(row(e, when, false));
                    if (++shown >= 800) break;
                }
                if (shown >= 800) break;
            }
            if (shown == 0) empty(T.t(query.isEmpty() && period == 0 ? "No history yet" : "Nothing found"));
        } else {
            List<BrowserData.Entry> bm = BrowserData.bookmarks();
            int shown = 0;
            LinearLayout acts = new LinearLayout(this);
            String[][] ab = {{"＋ " + T.t("Bookmark"), "add"}, {"＋ " + T.t("Folder"), "folder"}, {T.t("Import"), "import"}, {T.t("Export"), "export"}};
            for (String[] x : ab) {
                Button bb = Ui.button(this, x[0], false);
                bb.setTextSize(13);
                bb.setOnClickListener(v -> {
                    if ("add".equals(x[1])) edit(null);
                    else if ("folder".equals(x[1])) folderName(null);
                    else if ("import".equals(x[1])) importBookmarks();
                    else exportBookmarks();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1);
                lp.setMargins(dp(2), 0, dp(2), 0);
                acts.addView(bb, lp);
            }
            list.addView(acts);
            List<String> folders = BrowserData.folders();
            if (folder != null && !folders.contains(folder)) folder = null;
            if (!folders.isEmpty()) {
                LinearLayout chips = new LinearLayout(this);
                chips.setPadding(0, dp(10), 0, dp(4));
                List<String> names = new ArrayList<>();
                names.add(null);
                names.addAll(folders);
                for (final String f : names) {
                    int n = 0;
                    for (BrowserData.Entry e : bm) if (f == null || f.equals(e.folder)) n++;
                    boolean on = f == null ? folder == null : f.equals(folder);
                    TextView c = Ui.text(this, 13, on ? Color.WHITE : Ui.TEXT, on);
                    c.setText((f == null ? T.t("All") : f) + "  " + n);
                    c.setCompoundDrawablesWithIntrinsicBounds(f == null ? null : new UiKit.Icon(this, "folder", 15, on ? Color.WHITE : Ui.DIM), null, null, null);
                    c.setCompoundDrawablePadding(dp(6));
                    c.setBackground(on ? Ui.gradient(this, 18) : Ui.card(this, Ui.CARD, Ui.STROKE, 18));
                    c.setPadding(dp(14), dp(8), dp(14), dp(8));
                    c.setFocusable(true);
                    c.setOnClickListener(v -> {
                        folder = f;
                        render();
                    });
                    if (f != null) c.setOnLongClickListener(v -> {
                        folderMenu(f);
                        return true;
                    });
                    LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    cl.setMargins(0, 0, dp(8), 0);
                    chips.addView(c, cl);
                }
                android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
                hs.setHorizontalScrollBarEnabled(false);
                hs.addView(chips);
                list.addView(hs);
            }
            for (BrowserData.Entry e : bm) {
                if (folder != null && !folder.equals(e.folder)) continue;
                if (!matches(e)) continue;
                list.addView(row(e, "", true));
                shown++;
            }
            if (shown == 0) empty(T.t(query.isEmpty() ? "No bookmarks yet — use ☆ in the browser menu" : "Nothing found"));
        }
    }

    private void empty(String s) {
        TextView t = Ui.text(this, 14, Ui.DIM, false);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(40), 0, 0);
        list.addView(t);
    }

    /** Site icon (or a coloured letter), title, site address, time; tap = open, hold = menu. */
    private View row(final BrowserData.Entry e, String time, final boolean bookmark) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10), dp(10), dp(8), dp(10));
        r.setBackground(Ui.focusCard(this, 14));
        ImageView ic = new ImageView(this);
        Bitmap fav = BrowserData.icon(this, e.url);
        String host = BrowserData.host(e.url);
        if (fav != null) {
            ic.setImageBitmap(fav);
            ic.setBackground(Ui.card(this, Color.WHITE, 0, 10));
            ic.setPadding(dp(5), dp(5), dp(5), dp(5));
        } else {
            PhoneMedia.M fake = new PhoneMedia.M();
            fake.title = host;
            ic.setImageDrawable(PhoneMedia.placeholder(this, fake, false));
        }
        ic.setClipToOutline(true);
        ic.setScaleType(ImageView.ScaleType.FIT_CENTER);
        r.addView(ic, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, dp(6), 0);
        TextView t = Ui.text(this, 15, Ui.TEXT, true);
        t.setText(e.title == null || e.title.isEmpty() ? host : e.title);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView s = Ui.text(this, 12, Ui.DIM, false);
        s.setText(host + (time.isEmpty() ? "" : "  ·  " + time) + (e.visits > 1 ? "  ·  " + e.visits + "×" : "")
                + (bookmark && folder == null && e.folder != null && !e.folder.isEmpty() ? "  ·  " + e.folder : ""));
        s.setSingleLine(true);
        col.addView(t);
        col.addView(s);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!bookmark && selecting) {                                   // choosing several: a tick box, tap = tick
            final boolean on = selected.contains(e.url);
            ImageView box = new ImageView(this);
            box.setImageDrawable(new UiKit.Icon(this, on ? "check-square" : "square", 24, on ? Ui.ACCENT : Ui.DIM));
            box.setScaleType(ImageView.ScaleType.CENTER);
            r.addView(box, new LinearLayout.LayoutParams(dp(36), dp(36)));
            if (on) r.setBackground(Ui.card(this, Ui.CARD, Ui.ACCENT, 14));
            r.setOnClickListener(v -> toggle(e.url));
            r.setOnLongClickListener(v -> {
                toggle(e.url);
                return true;
            });
        } else {
            r.addView(UiKit.roundButton(this, "ellipsis-vertical", 36, false, v -> menu(e, bookmark)));
            r.setOnClickListener(v -> open(e.url, false));
            r.setOnLongClickListener(v -> {
                if (!bookmark) {                                       // history: hold = start choosing several
                    selected.add(e.url);
                    setSelecting(true);
                } else menu(e, bookmark);
                return true;
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(2));
        r.setLayoutParams(lp);
        return r;
    }

    @Override
    public void onBackPressed() {
        if (selecting) {                                                // Back leaves "choose several" first
            setSelecting(false);
            return;
        }
        super.onBackPressed();
    }

    private void open(String url, boolean newTab) {
        setResult(RESULT_OK, new Intent().putExtra(RESULT_URL, url).putExtra(RESULT_NEW_TAB, newTab));
        finish();
    }

    private void menu(final BrowserData.Entry e, final boolean bookmark) {
        boolean isBm = BrowserData.isBookmarked(e.url);
        List<String> items = new ArrayList<>();
        items.add("▶  " + T.t("Open"));
        items.add("⧉  " + T.t("Open in a new tab"));
        items.add("📋  " + T.t("Copy link"));
        if (bookmark) {
            items.add("✏  " + T.t("Edit"));
            items.add("🗑  " + T.t("Remove bookmark"));
            items.add(T.t("Move to folder…"));
        } else {
            items.add((isBm ? "☆  " + T.t("Remove bookmark") : "★  " + T.t("Add to bookmarks")));
            items.add("🗑  " + T.t("Delete from history"));
        }
        new UiDialog(this).setTitle(e.title).setItems(items.toArray(new String[0]), (d, w) -> {
            switch (w) {
                case 0: open(e.url, false); break;
                case 1: open(e.url, true); break;
                case 2: {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("link", e.url));
                    UiKit.makeToast(this, T.t("Copied"), android.widget.Toast.LENGTH_SHORT).show();
                    break;
                }
                case 3:
                    if (bookmark) edit(e);
                    else {
                        BrowserData.toggleBookmark(e.title, e.url);
                        render();
                    }
                    break;
                case 5:
                    if (bookmark) {
                        pickFolder(e.folder, f -> {
                            List<BrowserData.Entry> l = BrowserData.bookmarks();
                            for (BrowserData.Entry x : l) if (x.url.equals(e.url)) x.folder = f;
                            BrowserData.saveBookmarks(l);
                            render();
                        });
                        break;
                    }
                    BrowserData.deleteHistory(java.util.Collections.singletonList(e.url));
                    render();
                    break;
                default:
                    if (bookmark) BrowserData.toggleBookmark(e.title, e.url);
                    else BrowserData.deleteHistory(java.util.Collections.singletonList(e.url));
                    render();
            }
        }).show();
    }

    private void edit(final BrowserData.Entry e) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), 0);
        final EditText t = new EditText(this), u = new EditText(this);
        t.setHint(T.t("Name"));
        u.setHint("https://");
        if (e != null) {
            t.setText(e.title);
            u.setText(e.url);
        }
        box.addView(t);
        box.addView(u);
        new UiDialog(this).setTitle(T.t(e == null ? "Add a bookmark" : "Edit")).setView(box)
                .setPositiveButton(T.t("Save"), (d, w) -> {
                    String url = u.getText().toString().trim();
                    if (url.isEmpty()) return;
                    if (!url.contains("://")) url = "https://" + url;
                    List<BrowserData.Entry> l = BrowserData.bookmarks();
                    BrowserData.Entry n = new BrowserData.Entry();
                    n.title = t.getText().toString().trim().isEmpty() ? BrowserData.host(url) : t.getText().toString().trim();
                    n.url = url;
                    n.time = System.currentTimeMillis();
                    n.folder = e != null ? e.folder : (folder == null ? "" : folder);   // new ones go in the folder on screen
                    int at = 0;
                    if (e != null) for (int i = 0; i < l.size(); i++) if (l.get(i).url.equals(e.url)) {
                        l.remove(i);
                        at = i;
                        break;
                    }
                    l.add(Math.min(at, l.size()), n);
                    BrowserData.saveBookmarks(l);
                    render();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    // ------------------------------------------------------------------ folders

    private interface Pick {
        void on(String folder);
    }

    private void pickFolder(String current, final Pick p) {
        final List<String> f = BrowserData.folders();
        List<String> items = new ArrayList<>();
        items.add(T.t("No folder"));
        items.addAll(f);
        items.add("＋ " + T.t("New folder…"));
        int sel = current == null || current.isEmpty() ? 0 : f.indexOf(current) + 1;
        new UiDialog(this).setTitle(T.t("Folder")).setSingleChoiceItems(items.toArray(new String[0]), sel, (d, w) -> {
            d.dismiss();
            if (w == 0) p.on("");
            else if (w <= f.size()) p.on(f.get(w - 1));
            else folderName(null, p);
        }).show();
    }

    private void folderName(String old) {
        folderName(old, null);
    }

    private void folderName(final String old, final Pick then) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint(T.t("Folder name"));
        if (old != null) e.setText(old);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(6), dp(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new UiDialog(this).setTitle(T.t(old == null ? "New folder" : "Rename folder")).setView(box)
                .setPositiveButton(T.t("OK"), (d, w) -> {
                    String n = e.getText().toString().trim().replace("\n", " ");
                    if (n.isEmpty()) return;
                    if (old == null) BrowserData.addFolder(n);
                    else BrowserData.renameFolder(old, n);
                    if (then != null) then.on(n);
                    else if (old == null) folder = n;
                    else if (old.equals(folder)) folder = n;
                    render();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void folderMenu(final String f) {
        new UiDialog(this).setTitle(f).setItems(new String[]{T.t("Rename folder"), T.t("Delete folder (keep its bookmarks)"),
                T.t("Delete folder and its bookmarks")}, (d, w) -> {
            if (w == 0) {
                folderName(f);
                return;
            }
            if (w == 1) {
                BrowserData.deleteFolder(f, false);
                if (f.equals(folder)) folder = null;
                render();
                return;
            }
            new UiDialog(this).setTitle(T.t("Delete folder and its bookmarks?")).setMessage(f)
                    .setPositiveButton(T.t("Delete"), (d2, w2) -> {
                        BrowserData.deleteFolder(f, true);
                        if (f.equals(folder)) folder = null;
                        render();
                    }).setNegativeButton(T.t("Cancel"), null).show();
        }).show();
    }

    // ------------------------------------------------------------------ import / export (bookmarks.html: Chrome, Firefox, Edge…)

    private void exportBookmarks() {
        String name = "zh-browser-bookmarks-" + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + ".html";
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/html").putExtra(Intent.EXTRA_TITLE, name), REQ_EXPORT);
        } catch (Throwable t) {                                   // no file picker (some TVs): save in the app's folder
            try {
                java.io.File f = new java.io.File(getExternalFilesDir(null), name);
                try (java.io.OutputStream o = new java.io.FileOutputStream(f)) {
                    o.write(BrowserBookmarks.exportHtml(BrowserData.bookmarks()).getBytes("UTF-8"));
                }
                new UiDialog(this).setTitle(T.t("Bookmarks exported")).setMessage(f.getAbsolutePath())
                        .setPositiveButton(T.t("OK"), null).show();
            } catch (Exception e) {
                UiKit.makeToast(this, T.t("Couldn't export") + ": " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        }
    }

    private void importBookmarks() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/html", "application/xhtml+xml", "text/plain", "application/octet-stream"}), REQ_IMPORT);
        } catch (Throwable t) {
            UiKit.makeToast(this, T.t("No file picker on this device — import on the phone and use Sync with TV"), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == REQ_EXPORT) {
            try (java.io.OutputStream o = getContentResolver().openOutputStream(data.getData())) {
                List<BrowserData.Entry> l = BrowserData.bookmarks();
                o.write(BrowserBookmarks.exportHtml(l).getBytes("UTF-8"));
                UiKit.makeToast(this, "✓ " + l.size() + " " + T.t("bookmarks exported — open the file in Chrome, Firefox or Edge to import"),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                UiKit.makeToast(this, T.t("Couldn't export") + ": " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        } else if (req == REQ_IMPORT) {
            try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while (in != null && (n = in.read(buf)) > 0 && bo.size() < 20_000_000) bo.write(buf, 0, n);
                List<BrowserData.Entry> got = BrowserBookmarks.importHtml(bo.toString("UTF-8"));
                if (got.isEmpty()) {
                    UiKit.makeToast(this, T.t("No bookmarks in this file — choose a bookmarks .html file"), android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                int added = BrowserData.mergeBookmarks(got);
                tab = 1;
                folder = null;
                render();
                UiKit.makeToast(this, "✓ " + added + " " + T.t("bookmarks imported") + (got.size() > added ? " (" + (got.size() - added) + " " + T.t("were already there") + ")" : ""),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                UiKit.makeToast(this, T.t("Couldn't import") + ": " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        }
    }

    private void clearMenu() {
        if (tab == 1) {
            UiKit.makeToast(this, T.t("Hold a bookmark to remove it — hold a folder to rename or delete it"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String[] o = {T.t("Last hour"), T.t("Today"), T.t("Last 7 days"), T.t("Everything")};
        new UiDialog(this).setTitle(T.t("Clear history")).setItems(o, (d, w) -> {
            long now = System.currentTimeMillis();
            if (w == 0) BrowserData.clearSince(now - 3600_000L);
            else if (w == 1) BrowserData.clearSince(dayStart(now));
            else if (w == 2) BrowserData.clearSince(now - 7 * 86400_000L);
            else BrowserData.clearHistory();
            render();
        }).show();
    }
}
