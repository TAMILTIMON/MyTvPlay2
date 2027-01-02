package com.mytv.player;

import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;
import org.json.JSONObject;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class PlayerActivity extends AppCompatActivity {
    public static final String EXTRA_HANDOFF = "handoff";
    public static final String EXTRA_PLAYLIST = "playlist";
    public static final String EXTRA_INDEX = "index";

    // ---------- choices (shared with the phone page) ----------
    static final String[] ASPECT_VALUES = {"", "16:9", "4:3", "21:9", "235:100", "239:100", "185:100", "2:1",
            "16:10", "5:4", "1:1", "3:2", "32:9"};
    static final String[] ASPECT_NAMES = {T.t("Auto (from video)"), "16:9", "4:3", "21:9 (ultrawide)",
            "2.35:1 (CinemaScope)", "2.39:1 (anamorphic)", "1.85:1 (widescreen film)", "2:1 (18:9)", "16:10",
            "5:4", "1:1 (square)", "3:2", "32:9"};
    static final String[] FIT_NAMES = {T.t("Best fit (whole picture)"), T.t("Fill screen (zoom, no black bars)"),
            T.t("Stretch to full screen"), T.t("Original size")};

    static final int[] ZOOM_VALUES = {100, 104, 132, 134, 133, 110, 120, 125, 150, 175, 200};
    static final String[] ZOOM_NAMES = {"100% (no zoom)", "104% – crop bars of 1.85:1 film",
            "132% – crop bars of 21:9 / 2.35:1 film", "134% – crop bars of 2.39:1 film",
            "133% – crop side bars of 4:3 video", "110%", "120%", "125%", "150%", "175%", "200%"};
    static final int[] SUB_SIZES = {24, 20, 16, 12, 9};
    static final String[] SUB_SIZE_NAMES = {T.t("Tiny"), T.t("Small"), T.t("Normal"), T.t("Large"), T.t("Huge")};
    static final String[] ENC_VALUES = {"", "UTF-8", "Windows-1252", "Windows-1256", "Windows-1251",
            "Windows-1250", "ISO-8859-9", "ISO-8859-7", "Windows-1255", "GB18030", "Big5", "Shift_JIS", "EUC-KR"};
    static final String[] ENC_NAMES = {T.t("Automatic"), "UTF-8", "Western (Windows-1252)", "Arabic (Windows-1256)",
            "Cyrillic (Windows-1251)", "Central European (Windows-1250)", "Turkish (ISO-8859-9)",
            "Greek (ISO-8859-7)", "Hebrew (Windows-1255)", "Chinese simplified (GB18030)",
            "Chinese traditional (Big5)", "Japanese (Shift_JIS)", "Korean (EUC-KR)"};
    static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 3f, 4f};
    static final int[] CACHES = {500, 1000, 2000, 5000, 10000, 20000};
    static final int[] SLEEPS = {0, 15, 30, 45, 60, 90, 120, -1};
    static final int[] VOLS = {25, 50, 75, 100, 125, 150, 175, 200};
    static final String[] DEFAULT_PRESETS = {"Flat", "Classical", "Club", "Dance", "Full bass",
            "Full bass and treble", "Full treble", "Headphones", "Large Hall", "Live", "Party", "Pop", "Reggae",
            "Rock", "Ska", "Soft", "Soft rock", "Techno"};
    static final float[] DEFAULT_FREQS = {60, 170, 310, 600, 1000, 3000, 6000, 12000, 14000, 16000};

    static volatile String[] PRESETS;
    /** The movie's Android audio session (0: none) — the TV's live spectrum for the phone listens to it. */
    static volatile int fxSessionNow;
    static volatile float[] BAND_FREQS;

    // ---------- engine ----------
    private LibVLC libVLC;
    private MediaPlayer mp;
    private boolean viewsAttached;
    private ParcelFileDescriptor pfd;

    // ---------- UI ----------
    private FrameLayout root;
    private VLCVideoLayout videoLayout;
    private LinearLayout panel;
    private TextView titleView, timeView, infoView, osdView, loadingView;
    private ProgressBar progress;
    private boolean overlayVisible;

    // ---------- state ----------
    private ArrayList<Store.Item> queue = new ArrayList<>();
    private int index = -1;
    private final ArrayList<String> addedSubs = new ArrayList<>();
    private int volume = 100;
    private boolean muted;
    private float rate = 1f;
    private long subDelayMs = 0;
    private long sleepAt = 0;
    private boolean sleepAfterItem;
    private boolean torrentUsed;
    private int resolveToken = 0;
    private int pendingAudio = Integer.MIN_VALUE, pendingSpu = Integer.MIN_VALUE;
    private long seekTarget = -1, seekAt = 0;
    private long lastSave = 0;
    private boolean ended;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable hideOverlay = new Runnable() {
        @Override
        public void run() {
            if (mp != null && !mp.isPlaying()) return; // keep it visible while paused
            hideOverlayNow();
        }
    };
    private final Runnable hideOsd = new Runnable() {
        @Override
        public void run() {
            osdView.setVisibility(View.GONE);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            onTick();
            handler.postDelayed(this, 500);
        }
    };

    // =====================================================================
    // Lifecycle
    // =====================================================================
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.apply(this);
        setTheme(R.style.PlayerTheme);
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();
        buildUi();
        applyRotation();
        volume = Store.getInt("vol", 100);
        try {
            createEngine();
        } catch (Throwable t) {
            UiKit.makeToast(this, "Could not start the video engine: " + t, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Remote.player = this;
        VideoEnhance.newSession();
        if (DeviceProfile.ramGb(this) <= 1) freeMemory();           // 1 GB TV: give the movie as much memory as possible
        startSession();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        savePosition();
        handleIntent(intent);
    }

    private void handleIntent(Intent in) {
        // phone: a song opened from a file manager / WhatsApp → the music player (background play, lock screen)
        if (!Ui.isTv(this) && Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) {
            Uri u = in.getData();
            String type = in.getType() == null ? "" : in.getType();
            String name = "content".equals(u.getScheme()) ? LocalShare.displayName(this, u) : String.valueOf(u.getLastPathSegment());
            if ((type.startsWith("audio/") || Formats.isAudio(name)) && !"http".equals(u.getScheme()) && !"https".equals(u.getScheme())) {
                PhoneMedia.M m = new PhoneMedia.M();
                m.uri = u;
                m.title = name == null ? "Audio" : name.replaceAll("\\.[^.]+$", "");
                m.sub = "";
                m.folder = "";
                List<PhoneMedia.M> one = new ArrayList<>();
                one.add(m);
                MusicService.play(this, one, 0);
                startActivity(new Intent(this, MusicActivity.class));
                finish();
                return;
            }
        }
        ArrayList<Store.Item> list = null;
        int start = in.getIntExtra(EXTRA_INDEX, 0);
        if (in.getBooleanExtra(EXTRA_HANDOFF, false)) {
            list = Remote.takeHandoff();
        } else if (in.getStringExtra(EXTRA_PLAYLIST) != null) {
            list = new ArrayList<>(Store.items(in.getStringExtra(EXTRA_PLAYLIST)));
        } else if (in.getData() != null) {
            Uri u = in.getData();
            String title = in.getStringExtra("title");
            if ("content".equals(u.getScheme()) && ("application/x-bittorrent".equals(in.getType())
                    || LocalShare.displayName(this, u).toLowerCase(Locale.US).endsWith(".torrent"))) {
                File tf = copyToCache(u, LocalShare.displayName(this, u));
                if (tf != null) u = Uri.fromFile(tf);
            }
            String url = "file".equals(u.getScheme()) ? u.getPath() : u.toString();
            Store.Item it = new Store.Item(title, url, "");
            if (!"content".equals(u.getScheme())) Store.addRecent(it);
            list = new ArrayList<>();
            list.add(it);
            start = 0;
        }
        if (list == null || list.isEmpty()) {
            if (queue.isEmpty()) finish();
            return;
        }
        queue = list;
        if (start < 0 || start >= queue.size()) start = 0;
        playIndex(start, true);
    }

    private File copyToCache(Uri u, String name) {
        try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
            File dir = new File(getCacheDir(), "torrent_files");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            if (!name.toLowerCase(Locale.US).endsWith(".torrent")) name = name + ".torrent";
            File f = new File(dir, name.replaceAll("[^A-Za-z0-9._ -]", "_"));
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
                byte[] b = new byte[16384];
                int n;
                while (in != null && (n = in.read(b)) > 0) o.write(b, 0, n);
            }
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (mp != null && !viewsAttached) {
            attachVideo();
            applyFit();
        }
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        CrashLog.alive("player", true);                          // 🐞 if the app dies now: "closed while playing"
    }

    @Override
    protected void onPause() {
        grabResumeThumb();                                       // the picture for Continue watching on ZH Home
        super.onPause();
        CrashLog.alive("player", false);
    }

    /** The frame on screen now → Continue watching picture (torrents too; nothing re-opens the video). */
    private void grabResumeThumb() {
        try {
            final Store.Item it = current();
            if (mp == null || it == null || ended || audioOnly || !viewsAttached) return;
            long pos = mp.getTime(), len = mp.getLength();
            if (len <= 60000 || pos <= 5000 || pos > len - Math.max(15000, len / 50)) return;
            final String url = it.u;
            final android.content.Context app = getApplicationContext();
            android.view.TextureView tv = findTexture(videoLayout);
            if (tv != null && tv.isAvailable()) {
                Thumbs.save(app, url, tv.getBitmap(640, 360));
                return;
            }
            android.view.SurfaceView sv = findSurface(videoLayout);
            if (android.os.Build.VERSION.SDK_INT >= 24 && sv != null && sv.getHolder().getSurface().isValid()) {
                final android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(640, 360, android.graphics.Bitmap.Config.ARGB_8888);
                android.view.PixelCopy.request(sv, bm, res -> {
                    if (res == android.view.PixelCopy.SUCCESS) Thumbs.save(app, url, bm);
                    else bm.recycle();
                }, handler);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(tick);
        savePosition();
        if (mp != null) {
            if (!audioOnly) mp.pause();      // audio-only keeps playing with the screen off / app in background
            if (viewsAttached) {
                detachVideo();
                viewsAttached = false;
            }
        }
    }

    @Override
    protected void onDestroy() {
        LedSync.setVideo(null);
        super.onDestroy();
        previewEx.execute(() -> {
            if (mmr != null) try {
                mmr.release();
            } catch (Exception ignored) {
            }
        });
        previewEx.shutdown();
        if (msess != null) try {
            msess.release();
        } catch (Throwable ignored) {
        }
        handler.removeCallbacksAndMessages(null);
        if (Remote.player == this) Remote.player = null;
        ZhAudioFocus.gone("player");
        resolveToken++;
        releaseEngine();
        if (torrentUsed && isFinishing() && Remote.player == null) TorrentEngine.get(this).stopAsync();
    }

    private void hideSystemUi() {
        ZhFullscreen.cutout(this, true);                             // fill the strip beside a punch-hole camera too
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    // =====================================================================
    // UI
    // =====================================================================
    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(float sp, int color) {
        TextView t = new ZhText(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setShadowLayer(4, 0, 0, Color.BLACK);
        return t;
    }

    private LinearLayout topBar;
    private ImageView playBtn;
    private ImageView gearBtn;

    private ImageView repeatBtn, shuffleBtn, unlockBtn;
    private boolean locked;
    private final java.util.Random rng = new java.util.Random();
    private final Runnable hideUnlock = new Runnable() {
        public void run() {
            if (unlockBtn != null) unlockBtn.setVisibility(View.GONE);
        }
    };

    private void flashUnlock() {
        unlockBtn.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideUnlock);
        handler.postDelayed(hideUnlock, 3000);
        osd(T.t("Screen locked — tap 🔓 to unlock"));
    }

    private int repeatMode() {
        return Store.getInt("repeat", 0);
    }

    private boolean shuffleOn() {
        return Store.getBool("shuffle", false);
    }

    private void updateModeButtons() {
        if (repeatBtn == null) return;
        int rm = repeatMode();
        UiKit.setIcon(this, repeatBtn, rm == 1 ? "repeat-1" : "repeat", 21, Color.WHITE);
        repeatBtn.setAlpha(rm == 0 ? 0.45f : 1f);
        shuffleBtn.setAlpha(shuffleOn() ? 1f : 0.45f);
    }

    private String repeatName() {
        int rm = repeatMode();
        return T.t(rm == 1 ? "One" : rm == 2 ? "All" : "Off");
    }

    /** Phones: 0 = auto rotate, 1 = landscape (default), 2 = portrait. */
    private void applyRotation() {
        if (Ui.isTv(this)) return;
        int m = Store.getInt("rotate", 1);
        setRequestedOrientation(m == 0 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                : m == 2 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private int randomOther() {
        if (queue.size() < 2) return index;
        int n;
        do n = rng.nextInt(queue.size()); while (n == index);
        return n;
    }

    private static final String[][] CTL_ICON = {{"⏮", "skip-back"}, {"↺", "rotate-ccw"}, {"⏯", "play"}, {"↻", "rotate-cw"},
            {"⏭", "skip-forward"}, {"📺", "list-video"}, {"🔊", "volume-2"}, {"💬", "captions"}, {"⛶", "monitor"},
            {"🎚", "sliders-horizontal"}, {"🔁", "repeat"}, {"🔀", "shuffle"}, {"☰", "menu"}, {"⌂", "house"},
            {"⚙", "settings"}, {"🔄", "refresh-cw"}, {"🔒", "lock"}, {"📡", "cast"}};

    /** Phone: hand the video (and the rest of the list) over to the TV at the same second. */
    private void playOnTv() {
        if (queue.isEmpty() || index < 0) return;
        final List<Store.Item> items = new ArrayList<>(queue);
        final int i = index;
        final long at = mp == null ? 0 : Math.max(0, mp.getTime());
        if (mp != null) mp.pause();
        savePosition();
        osd(T.t("Sending to the TV…"));
        new Thread(() -> {
            final String r = PhoneMedia.sendToTv(this, items, i, at);
            handler.post(() -> {
                UiKit.makeToast(this, r, android.widget.Toast.LENGTH_LONG).show();
                if (r.equals(T.t("Playing on the TV"))) finish();
                else if (mp != null) mp.play();
            });
        }).start();
    }

    /** Round Lucide button on the player overlay. */
    private ImageView ctl(LinearLayout row, String label, float size, boolean primary, View.OnClickListener l) {
        String ic = "circle-play";
        for (String[] m : CTL_ICON) if (m[0].equals(label)) ic = m[1];
        ImageView b = UiKit.darkButton(this, ic, Math.round(size), primary, l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(size), dp(size));
        lp.setMargins(dp(7), 0, dp(7), 0);
        row.addView(b, lp);
        return b;
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClipChildren(true);

        videoLayout = new VLCVideoLayout(this);
        root.addView(videoLayout, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        buildAudioView();
        dimView = new View(this);
        dimView.setBackgroundColor(Color.BLACK);
        dimView.setAlpha(0f);
        dimView.setFocusable(false);
        root.addView(dimView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        applyBrightnessLayer();
        // tap anywhere (phones) = show / hide controls
        View touch = new View(this);
        touch.setOnTouchListener(this::onGesture);
        touch.setFocusable(false);
        root.addView(touch, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        loadingView = text(20, Color.WHITE);
        loadingView.setGravity(Gravity.CENTER);
        loadingView.setPadding(dp(28), dp(16), dp(28), dp(16));
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(0xB30E0A1C);
        lbg.setStroke(dp(1), 0x40A78BFA);
        lbg.setCornerRadius(dp(18));
        loadingView.setBackground(lbg);
        loadingView.setVisibility(View.GONE);
        root.addView(loadingView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // ---- top bar: title + info + ⚙ in the corner
        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(36), dp(22), dp(28), dp(36));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCC000000, 0x00000000}));
        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        // Marquee scrolling title (like YouTube/Netflix for long titles)
        titleView = text(20, Color.WHITE);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        titleView.setMarqueeRepeatLimit(-1);               // scroll forever
        titleView.setSelected(true);                       // starts the marquee
        titleView.setHorizontallyScrolling(true);
        tcol.addView(titleView);
        infoView = text(13, 0xCCFFFFFF);
        infoView.setPadding(0, dp(2), 0, 0);
        tcol.addView(infoView);
        topBar.addView(tcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!Ui.isTv(this)) {
            ctl(topBar, "🔄", 52, false, v -> command("rotate", "", ""));
            ctl(topBar, "🔒", 52, false, v -> command("lock", "1", ""));
            ctl(topBar, "📡", 52, false, v -> playOnTv());   // continue this video on the TV
        }
        ctl(topBar, "⌂", 52, false, new View.OnClickListener() {
            public void onClick(View v) {
                Ui.goHome(PlayerActivity.this, true);
            }
        });
        gearBtn = ctl(topBar, "⚙", 52, false, new View.OnClickListener() {
            public void onClick(View v) {
                showMenu();
            }
        });
        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        osdView = text(19, Color.WHITE);
        osdView.setPadding(dp(20), dp(10), dp(20), dp(10));
        GradientDrawable obg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xE6000000 | (Ui.ACCENT & 0xFFFFFF), 0xE6000000 | (Ui.ACCENT2 & 0xFFFFFF)});
        obg.setCornerRadius(dp(22));
        osdView.setBackground(obg);
        osdView.setVisibility(View.GONE);
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        olp.setMargins(dp(32), dp(96), dp(32), 0);
        root.addView(osdView, olp);

        unlockBtn = UiKit.darkButton(this, "lock", 64, true, null);
        unlockBtn.setOnClickListener(v -> command("lock", "0", ""));
        unlockBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams ulp = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.START | Gravity.CENTER_VERTICAL);
        ulp.setMargins(dp(28), 0, 0, 0);
        root.addView(unlockBtn, ulp);

        chip = Ui.button(this, "⏩", true);
        chip.setTextSize(16);
        chip.setVisibility(View.GONE);
        chip.setOnClickListener(v -> chipAction());
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(50), Gravity.BOTTOM | Gravity.END);
        clp.setMargins(0, 0, dp(48), dp(140));
        root.addView(chip, clp);

        // ---- Netflix / YouTube style bottom overlay: no visible box, just gradients ----
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, 0, 0, dp(12));
        panel.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xF2000000, 0xCC000000, 0x00000000}));

        // timeline row: [elapsed] ———●——————— [remaining]
        LinearLayout trow = new LinearLayout(this);
        trow.setGravity(Gravity.CENTER_VERTICAL);
        trow.setPadding(dp(16), 0, dp(16), 0);
        timeView = text(13, 0xFFFFFFFF);
        timeView.setTypeface(Typeface.MONOSPACE);
        trow.addView(timeView);                          // left: elapsed
        timeline = new SeekBar(this);
        timeline.setMax(1000);
        timeline.setProgressDrawable(progressDrawable());
        // small resting thumb; grows to 24 dp when dragging (set in onStartTrackingTouch)
        timeline.setThumb(thumbDrawable(false));
        timeline.setSplitTrack(false);
        timeline.setPadding(0, 0, 0, 0);
        timeline.setFocusable(true);
        timeline.setOnFocusChangeListener((v, f) -> {
            timeline.setThumb(thumbDrawable(f));
            timeline.setProgressTintList(f ? android.content.res.ColorStateList.valueOf(Ui.ACCENT2) : null);
        });
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int v, boolean user) {
                if (!user || mp == null) return;
                long len = mp.getLength();
                if (len <= 0) return;
                long target = len * v / 1000;
                timeView.setText(UiKit.noEmoji("⏩ " + Net.fmtTime(target) + " / " + Net.fmtTime(len)));
                showPreview(target);
                timelineMoved = System.currentTimeMillis();
                handler.removeCallbacks(hideOverlay);
                handler.postDelayed(hideOverlay, 6000);
                if (!timelineDragging) {
                    // remote ◀ ▶ on the bar: seek after a short pause
                    handler.removeCallbacks(timelineSeek);
                    handler.postDelayed(timelineSeek, 650);
                }
            }

            public void onStartTrackingTouch(SeekBar sb) {
                timelineDragging = true;
                sb.setThumb(thumbDrawable(true));
                handler.removeCallbacks(hideOverlay);
                handler.removeCallbacks(timelineSeek);
            }

            public void onStopTrackingTouch(SeekBar sb) {
                timelineDragging = false;
                sb.setThumb(thumbDrawable(false));
                handler.removeCallbacks(timelineSeek);
                timelineSeek.run();                      // exactly one seek when the finger lifts
                handler.postDelayed(hideOverlay, 5000);
            }
        });
        progress = timeline;
        // 48dp touch target; visible ~5–6 dp track (not a hairline)
        timeline.setMinimumHeight(dp(48));
        LinearLayout.LayoutParams tlp2 = new LinearLayout.LayoutParams(0, dp(48), 1);
        tlp2.setMargins(0, -dp(4), 0, -dp(4));   // negative margin so time text centres nicely
        trow.addView(timeline, tlp2);
        TextView remView = text(13, 0xFFFFFFFF);
        remView.setTypeface(Typeface.MONOSPACE);
        remView.setTag("rem");
        trow.addView(remView);
        LinearLayout.LayoutParams trowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trowLp.setMargins(0, dp(4), 0, dp(0));
        panel.addView(trow, trowLp);

        // Primary: ⏮  ↺10  ▶  ↻10  ⏭   (centred, large)
        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        ctl(btns, "⏮", 48, false, v -> { prev(); showOverlay(); });
        ctlLabel(btns, "↺", 48, false, v -> seekBy(-10000), "10");
        playBtn = ctl(btns, "⏯", 72, true, v -> togglePause());
        ctlLabel(btns, "↻", 48, false, v -> seekBy(10000), "10");
        ctl(btns, "⏭", 48, false, v -> { next(); showOverlay(); });
        LinearLayout.LayoutParams bmlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bmlp.gravity = Gravity.CENTER_HORIZONTAL;
        bmlp.setMargins(dp(16), dp(2), dp(16), 0);
        panel.addView(btns, bmlp);

        // Secondary: Queue · Audio · Subs · Fit · EQ · Repeat · Shuffle · Menu  (small, scrollable)
        LinearLayout sec = new LinearLayout(this);
        sec.setGravity(Gravity.CENTER_VERTICAL);
        ctl(sec, "📺", 40, false, v -> menuQueue());
        ctl(sec, "🔊", 40, false, v -> menuAudio());
        ctl(sec, "💬", 40, false, v -> menuSubs());
        ctl(sec, "⛶", 40, false, v -> menuFit());
        ctl(sec, "🎚", 40, false, v -> menuEq());
        repeatBtn = ctl(sec, "🔁", 40, false, v -> command("repeat", "", ""));
        shuffleBtn = ctl(sec, "🔀", 40, false, v -> command("shuffle", "", ""));
        ctl(sec, "☰", 40, false, v -> showMenu());
        updateModeButtons();
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hs.addView(sec);
        LinearLayout.LayoutParams hslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hslp.setMargins(dp(12), dp(2), dp(12), 0);
        panel.addView(hs, hslp);

        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(panel, panelLp);
        setContentView(root);
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l != or - ol || b - t != ob - ot) applyPicture();
            }
        });
    }

    /** Thumb: small visible accent dot at rest; larger glowing dot when focused/dragging. */
    private android.graphics.drawable.Drawable thumbDrawable(boolean big) {
        if (!big) {
            // at rest: small solid accent dot so the timeline is always easy to see
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(Ui.ACCENT);
            d.setStroke(dp(1), Color.WHITE);
            d.setSize(dp(14), dp(14));
            return d;
        }
        // dragging: solid white dot with accent ring + outer glow
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Color.WHITE);
        dot.setStroke(dp(2), Ui.ACCENT);
        dot.setSize(dp(20), dp(20));
        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.OVAL);
        glow.setColor(0x44FFFFFF);
        glow.setSize(dp(34), dp(34));
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{glow, dot});
        int off = dp(7);
        ld.setLayerInset(1, off, off, off, off);
        return ld;
    }

    /** Icon button with a tiny sub-label (used for ↺10 / ↻10). */
    private ImageView ctlLabel(LinearLayout row, String label, float size, boolean primary, View.OnClickListener l, String sub) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView b = ctl(col, label, size, primary, l);
        TextView t = text(10, 0xAAFFFFFF);
        t.setText(sub);
        t.setGravity(Gravity.CENTER);
        col.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), 0, dp(2), 0);
        row.addView(col, lp);
        return b;
    }

    private android.graphics.drawable.Drawable progressDrawable() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x55FFFFFF);          // a bit stronger so the track is visible on dark video
        bg.setCornerRadius(dp(4));
        GradientDrawable fg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Ui.ACCENT, Ui.ACCENT2});
        fg.setCornerRadius(dp(4));
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(fg,
                Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{bg, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        // ~6 dp visible track inside the 48 dp touch area
        int v2 = dp(21);   // (48 - 6) / 2 ≈ 21
        ld.setLayerInset(0, 0, v2, 0, v2);
        ld.setLayerInset(1, 0, v2, 0, v2);
        return ld;
    }

    // ---- MX / VLC style gestures: left = brightness, right = volume (to 200%), sideways = seek, double tap = ±10 s
    private float gx, gy, gStartLevel;
    private int gMode; // 0 none, 1 brightness, 2 volume, 3 seek
    private long gDownAt, lastTapAt;
    private float lastTapX;
    private long gSeekBase, gSeekTarget;
    private final Runnable singleTap = new Runnable() {
        public void run() {
            if (overlayVisible) hideOverlayNow();
            else showOverlay();
        }
    };

    private float brightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b < 0) {
            try {
                b = android.provider.Settings.System.getInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
            } catch (Exception e) {
                b = 0.5f;
            }
        }
        return b;
    }

    private void setBrightness(float b) {
        b = Math.max(0.01f, Math.min(1f, b));
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = b;
        getWindow().setAttributes(lp);
        osd("☀  " + Math.round(b * 100) + "%   " + meter(b));
    }

    /** 0..100 = phone volume, 100..200 = extra boost in the player (like VLC). */
    private float volumeLevel() {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        if (cur >= max && volume > 100) return volume;
        return max == 0 ? 100 : 100f * cur / max;
    }

    private void setVolumeLevel(float lvl) {
        lvl = Math.max(0, Math.min(200, lvl));
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        if (lvl <= 100) {
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(lvl / 100f * max), 0);
            if (volume != 100) command("vol", "100", "");
        } else {
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, max, 0);
            int v = Math.round(lvl / 5f) * 5;
            if (v != volume) {
                volume = v;
                Store.putInt("vol", v);
                muted = false;
                applyAudio();
            }
        }
        osd((lvl > 100 ? "🔊 BOOST  " : "🔊  ") + Math.round(lvl) + "%   " + meter(lvl / 200f));
    }

    private static String meter(float f) {
        int n = Math.round(Math.max(0, Math.min(1, f)) * 12);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 12; i++) b.append(i < n ? '▮' : '▯');
        return b.toString();
    }

    private boolean onGesture(View v, android.view.MotionEvent e) {
        if (locked) {
            if (e.getAction() == android.view.MotionEvent.ACTION_UP) flashUnlock();
            return true;
        }
        int w = v.getWidth(), h = v.getHeight();
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                gx = e.getX();
                gy = e.getY();
                gMode = 0;
                gDownAt = System.currentTimeMillis();
                return true;
            case android.view.MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - gx, dy = e.getY() - gy;
                if (gMode == 0) {
                    if (Math.abs(dy) > dp(24) && Math.abs(dy) > Math.abs(dx) * 1.3f) {
                        gMode = gx < w / 2f ? 1 : 2;
                        gStartLevel = gMode == 1 ? brightness() : volumeLevel();
                        handler.removeCallbacks(singleTap);
                    } else if (Math.abs(dx) > dp(32) && Math.abs(dx) > Math.abs(dy) * 1.3f && mp != null
                            && mp.isSeekable() && mp.getLength() > 0) {
                        gMode = 3;
                        gSeekBase = Math.max(0, mp.getTime());
                        handler.removeCallbacks(singleTap);
                    }
                }
                float frac = -dy / Math.max(1, h * 0.8f);
                if (gMode == 1) setBrightness(gStartLevel + frac);
                else if (gMode == 2) setVolumeLevel(gStartLevel + frac * 200f);
                else if (gMode == 3) {
                    // full screen width = 3 minutes, or 1/10 of the movie for long ones
                    long span = Math.max(180000, mp.getLength() / 10);
                    gSeekTarget = Math.max(0, Math.min(mp.getLength() - 1000, gSeekBase + (long) (dx / w * span)));
                    long diff = gSeekTarget - gSeekBase;
                    showPreview(gSeekTarget);
                    osd((diff >= 0 ? "⏩ +" : "⏪ −") + Net.fmtTime(Math.abs(diff)) + "   →  " + Net.fmtTime(gSeekTarget)
                            + " / " + Net.fmtTime(mp.getLength()));
                }
                return true;
            }
            case android.view.MotionEvent.ACTION_UP: {
                if (gMode == 3) {
                    seekTo(gSeekTarget);
                } else if (gMode == 0 && System.currentTimeMillis() - gDownAt < 300) {
                    long now = System.currentTimeMillis();
                    if (now - lastTapAt < 300 && Math.abs(e.getX() - lastTapX) < dp(80)) {
                        // double tap: left third back 10 s, right third forward 10 s, middle play/pause
                        handler.removeCallbacks(singleTap);
                        lastTapAt = 0;
                        if (e.getX() < w / 3f) seekBy(-10000);
                        else if (e.getX() > w * 2 / 3f) seekBy(10000);
                        else togglePause();
                    } else {
                        lastTapAt = now;
                        lastTapX = e.getX();
                        handler.removeCallbacks(singleTap);
                        handler.postDelayed(singleTap, 280);
                    }
                }
                gMode = 0;
                return true;
            }
            default:
                return true;
        }
    }

    private SeekBar timeline;
    private boolean timelineDragging;
    private long timelineMoved;
    private final Runnable timelineSeek = new Runnable() {
        public void run() {
            if (mp == null || timeline == null) return;
            long len = mp.getLength();
            if (len > 0) seekTo(len * timeline.getProgress() / 1000);
            timelineMoved = System.currentTimeMillis();
        }
    };

    private long lastBack = 0;
    private int brightPending = 100;
    private final Runnable brightApply = new Runnable() {
        public void run() {
            command("bright", String.valueOf(brightPending), "");
        }
    };

    private static boolean isPlayerKey(int c) {
        return c == KeyEvent.KEYCODE_BACK || c == KeyEvent.KEYCODE_MEDIA_REWIND || c == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || c == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD || c == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD
                || c == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD || c == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD
                || c == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || c == KeyEvent.KEYCODE_DPAD_CENTER;
    }

    private View dimView;
    private boolean lastBoost;
    private boolean textureOut;                    // video drawn into a TextureView (only for the brightness boost)
    private boolean swHintShown;

    private boolean wantTexture() {
        if (uhdActive) return false;          // 4K: straight to the screen (a TextureView would cut it to 1080p and lose HDR)
        return Store.getInt("bright", 100) > 100 || VideoEnhance.needsTexture();   // ✨ the enhancer's colour matrix too
    }

    // ===================================================================== 4K / UHD
    /** The playing video is 4K (or wider than 1080p): video chip decoding, direct output, 4K screen mode, bigger buffer. */
    private boolean uhdActive;
    private int uhdRestarts;
    private String uhdShownFor = "";

    /** 4K mode: Auto (default) — or Off. */
    static boolean uhdAuto() {
        return Store.getInt("uhd", 0) == 0;
    }

    /** The name says 4K: 2160p / 4K / UHD. */
    static boolean uhdHint(String u) {
        if (u == null) return false;
        String l = Uri.decode(u).toLowerCase(Locale.US);
        return l.contains("2160") || l.matches(".*[^a-z0-9]4k[^a-z0-9].*") || l.contains("uhd");
    }

    /** The biggest screen mode this TV has (physical height), e.g. 2160 for a 4K TV. */
    private int screenMaxHeight() {
        try {
            int mx = 0;
            for (android.view.Display.Mode md : getWindowManager().getDefaultDisplay().getSupportedModes())
                mx = Math.max(mx, Math.min(md.getPhysicalWidth(), md.getPhysicalHeight()));
            return mx;
        } catch (Throwable e) {
            return 0;
        }
    }

    private boolean screenHdr() {
        try {
            android.view.Display.HdrCapabilities c = getWindowManager().getDefaultDisplay().getHdrCapabilities();
            return c != null && c.getSupportedHdrTypes() != null && c.getSupportedHdrTypes().length > 0;
        } catch (Throwable e) {
            return false;
        }
    }

    /** A short note the first time a 4K video plays. */
    private void uhdNote(Store.Item it, int h) {
        if (it == null || it.u.equals(uhdShownFor)) return;
        uhdShownFor = it.u;
        int sm = screenMaxHeight();
        String q = h >= 2000 ? "4K" : h + "p";
        String msg = q + " · " + T.t("video chip decoding, direct picture");
        if (sm > 0 && sm < 2000) msg += " · " + T.t("this screen shows it at") + " " + sm + "p";
        else if (screenHdr()) msg += " · HDR";
        if (Store.getInt("bright", 100) > 100 || VideoEnhance.needsTexture()) msg += "\n" + T.t("Brightness boost / picture style paused for 4K");
        osd(msg);
    }

    /** Hooks the video to the screen: a SurfaceView normally (fastest, like VLC), a TextureView for the boost. */
    private void attachVideo() {
        upOut = wantUpscale();
        textureOut = !upOut && wantTexture();
        if (upOut) {                                   // 🔍 1080p → 4K on the graphics chip
            int[] buf = upBuffer();
            up = new ZhUpscaler(this, upLevel(), upListener);
            if (!up.attach(mp, videoLayout, buf[0], buf[1])) {
                up = null;
                upOut = false;
                upGaveUp = true;
                textureOut = wantTexture();
                osd(T.t("Upscaler not available on this TV — the TV upscales instead"));
            }
        }
        if (!upOut) mp.attachViews(videoLayout, null, true, textureOut);
        viewsAttached = true;
        LedSync.setVideo(up != null ? up.view() : videoLayout);   // 💡 the LED strip can follow this video's colours
        if (LedSync.movieOn()) LedSync.apply(this);
        handler.postDelayed(this::applyBoost, 400);
    }

    // ===================================================================== 🔍 upscaler (1080p → 4K)
    private ZhUpscaler up;
    private boolean upOut;
    private static boolean upGaveUp;                  // the graphics chip was too slow: the TV upscales (until the setting changes)
    private String upShownFor = "";
    private static final String[] UP_NAMES = {"TV's own processor", "ZH Light", "ZH Balanced", "ZH Max"};

    /** 0 = the TV upscales (its own picture processor) · 1 Light · 2 Balanced · 3 Max (graphics chip). */
    static int upLevel() {
        return Store.getInt("upscale", 0);
    }

    /** Upscale here: a 4K TV, a video that is not 4K already, the graphics path not given up for this session. */
    private boolean wantUpscale() {
        return upLevel() > 0 && !upGaveUp && !uhdActive && android.os.Build.VERSION.SDK_INT >= 21 && screenMaxHeight() >= 2000;
    }

    private boolean outChanged() {
        boolean u = wantUpscale();
        return u != upOut || (!u && textureOut != wantTexture());
    }

    private void detachVideo() {
        if (up != null) {
            up.detach();
            up = null;
            upOut = false;
        } else if (mp != null) mp.detachViews();
    }

    /** The 4K picture size: the TV's biggest screen mode (landscape). */
    private int[] upBuffer() {
        int bw = 3840, bh = 2160;
        try {
            int area = 0;
            for (android.view.Display.Mode md : getWindowManager().getDefaultDisplay().getSupportedModes()) {
                int w = Math.max(md.getPhysicalWidth(), md.getPhysicalHeight()), h = Math.min(md.getPhysicalWidth(), md.getPhysicalHeight());
                if (w * h > area) {
                    area = w * h;
                    bw = w;
                    bh = h;
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{bw, bh};
    }

    private final ZhUpscaler.Listener upListener = new ZhUpscaler.Listener() {
        @Override
        public void tooSlow() {
            upGaveUp = true;
            osd(T.t("Upscaler: this TV's graphics chip is too slow for this movie — the TV upscales instead"));
            switchVideoOutput();
        }

        @Override
        public void levelChanged(int level) {
            osd(T.t("Upscaler lowered to") + " " + T.t(UP_NAMES[Math.max(1, Math.min(3, level))]) + " " + T.t("(smooth playback first)"));
        }
    };

    /** The video's size is known: tell the upscaler (size, frame rate) and say what it does. */
    private void upscaleVideoKnown(IMedia.VideoTrack v, Store.Item it) {
        if (up == null || v == null) return;
        float fps = v.frameRateNum > 0 && v.frameRateDen > 0 ? (float) v.frameRateNum / v.frameRateDen : 0;
        up.setVideo(v.width, v.height, fps);
        applyPicture();
        applyBoost();
        if (it != null && !it.u.equals(upShownFor)) {
            upShownFor = it.u;
            int[] b = upBuffer();
            osd(String.format(Locale.US, "%dp → %dp · %s", v.height, b[1], T.t(UP_NAMES[up.level()])));
        }
    }

    /** Brightness crossed 100%: swap the video output in place (no reload, no software decoding). */
    private void switchVideoOutput() {
        if (mp == null || !viewsAttached) return;
        if (outChanged()) {
            detachVideo();
            attachVideo();
            handler.postDelayed(this::applyFit, 300);
        } else {
            applyBoost();
        }
    }

    /** 100..150%: brighten on the GPU with a colour matrix on the video's TextureView. */
    private void applyBoost() {
        if (up != null) {                                    // upscaler: styles + boost in its own pass, at 4K
            android.graphics.ColorMatrix cm0 = VideoEnhance.matrix(Store.getInt("bright", 100));
            up.setColour(cm0 == null ? null : cm0.getArray());
            return;
        }
        android.view.TextureView tv = findTexture(videoLayout);
        if (tv == null) return;
        // brightness boost + ✨ movie enhancer (style by genre, smart scene adjust) — one colour matrix on the graphics chip
        android.graphics.ColorMatrix cm = VideoEnhance.matrix(Store.getInt("bright", 100));
        if (cm == null) {
            tv.setLayerPaint(null);
            return;
        }
        android.graphics.Paint p = new android.graphics.Paint();
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        tv.setLayerPaint(p);
    }

    // ===================================================================== ✨ movie enhancer

    private String enhKey = "";                    // the VLC filters the playing video was started with
    private String enhUrl = "";
    private int enhRestarts, enhLostPrev = -1, enhShownPrev = -1;
    private long enhLastStats;
    private android.graphics.Bitmap enhBmp;
    private int[] enhPx;

    /** Settings changed (menu, phone remote): picture output, colour matrix and — if needed — the filters. */
    void enhanceChanged() {
        if (mp == null) return;
        switchVideoOutput();
        applyBoost();
        Store.Item it = current();
        if (it == null) return;
        int vh = Store.getInt("vh_" + Thumbs.key(it.u), 0);
        String key = VideoEnhance.filterKey(this, vh, Store.getInt("hw", 0) == 1);
        if (!key.equals(enhKey) && mp.getLength() > 0) {             // the filters changed: continue where we are
            enhRestarts = 0;
            startMedia(it, Math.max(0, mp.getTime()), new ArrayList<>(addedSubs));
        }
    }

    /** The video's size is known (Vout): remember it; start again once if this video should get other filters. */
    private void enhanceVideoKnown() {
        try {
            Store.Item it = current();
            if (it == null || mp == null) return;
            IMedia.Track t = mp.getCurrentVideoTrack();
            if (!(t instanceof IMedia.VideoTrack)) return;
            int h = ((IMedia.VideoTrack) t).height;
            if (h <= 0) return;
            String k = "vh_" + Thumbs.key(it.u);
            if (Store.getInt(k, 0) != h) Store.putInt(k, h);
            if (uhdAuto() && h >= 1440 && !uhdActive && uhdRestarts < 1 && !channelMode()) {   // 4K found: open it the 4K way
                uhdRestarts++;
                enhRestarts = 1;
                final long at0 = Math.max(0, mp.getTime());
                final List<String> subs0 = new ArrayList<>(addedSubs);
                handler.post(() -> startMedia(it, at0, subs0));
                return;
            }
            if (uhdActive && h < 1440) uhdActive = false;               // the name said 4K, the video isn't
            upscaleVideoKnown((IMedia.VideoTrack) t, it);
            if (uhdActive) uhdNote(it, h);
            applyAfr();                                                 // screen mode: 4K and / or the video's frame rate
            String want = VideoEnhance.filterKey(this, h, Store.getInt("hw", 0) == 1 && !uhdActive);
            if (!want.equals(enhKey) && enhRestarts < 1 && !channelMode()) {
                enhRestarts++;
                final long at = Math.max(0, mp.getTime());
                final List<String> subs = new ArrayList<>(addedSubs);
                handler.post(() -> startMedia(it, at, subs));
            }
        } catch (Throwable ignored) {
        }
    }

    /** Every tick: smart scene adjust (tiny picture → slow changes) and the stutter guard. */
    private void enhanceTick() {
        if (mp == null || !VideoEnhance.on() || !mp.isPlaying()) return;
        if ((VideoEnhance.sceneOn() || VideoEnhance.style() == VideoEnhance.MOOD) && textureOut) {
            android.view.TextureView tv = findTexture(videoLayout);
            if (tv != null && tv.isAvailable()) {
                try {
                    if (enhBmp == null) enhBmp = android.graphics.Bitmap.createBitmap(32, 18, android.graphics.Bitmap.Config.ARGB_8888);
                    if (enhPx == null) enhPx = new int[32 * 18];
                    tv.getBitmap(enhBmp);                             // reused: no new memory
                    enhBmp.getPixels(enhPx, 0, 32, 0, 0, 32, 18);
                    VideoEnhance.analyze(enhPx);
                } catch (Throwable ignored) {
                }
            }
            if (VideoEnhance.step(0.5f)) applyBoost();
        }
        long now = System.currentTimeMillis();
        if (enhKey.isEmpty() || enhKey.equals("s0|d0") || now - enhLastStats < 5000) return;
        enhLastStats = now;
        try {                                                         // lost frames? (VLC's statistics, read safely)
            Object m = mp.getClass().getMethod("getMedia").invoke(mp);
            if (m == null) return;
            Object st = m.getClass().getMethod("getStats").invoke(m);
            try {
                m.getClass().getMethod("release").invoke(m);
            } catch (Throwable ignored) {
            }
            if (st == null) return;
            int lost = st.getClass().getField("lostPictures").getInt(st), shown = st.getClass().getField("displayedPictures").getInt(st);
            if (enhLostPrev >= 0 && shown > enhShownPrev) {
                int dl = lost - enhLostPrev, ds = shown - enhShownPrev;
                if (ds > 0 && dl > Math.max(6, ds * 0.12f)) {               // more than ~12 % lost: too heavy for this TV
                    Store.Item it = current();
                    int vh = it == null ? 0 : Store.getInt("vh_" + Thumbs.key(it.u), 0);
                    if (it != null && VideoEnhance.stepDown(this, vh)) {
                        osd("✨ " + T.t("Enhancer lowered — the TV was dropping frames"));
                        enhLostPrev = -1;
                        startMedia(it, Math.max(0, mp.getTime()), new ArrayList<>(addedSubs));
                        return;
                    }
                }
            }
            enhLostPrev = lost;
            enhShownPrev = shown;
        } catch (Throwable ignored) {
        }
    }

    /** Frees what other screens keep in memory (pictures, album art) — for the movie. */
    private void freeMemory() {
        try {
            ImageLoader.trim();
            PhoneMedia.trim();
        } catch (Throwable ignored) {
        }
        System.gc();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && level < TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_MODERATE) {
            freeMemory();                                            // Android is short of memory: the movie first
            LedAi.memoryLow();
            if (enhBmp != null) {
                enhBmp.recycle();
                enhBmp = null;
            }
        }
    }

    /** Menu → 🎨 Picture mode: a quick colour choice (Standard · Vivid · Enhanced · Cinema · Auto by mood & emotions). */
    private void menuPictureMode() {
        String[] n = new String[VideoEnhance.MODES.length + 1];
        for (int i = 0; i < VideoEnhance.MODES.length; i++) n[i] = T.t(VideoEnhance.MODES[i]);
        n[VideoEnhance.MODES.length] = T.t("More styles & settings…");
        choose(T.t("Picture mode"), n, Math.max(0, VideoEnhance.mode()), new IntCb() {
            public void on(int i) {
                if (i == VideoEnhance.MODES.length) {
                    menuEnhance();
                    return;
                }
                VideoEnhance.setMode(PlayerActivity.this, i);
                osd("🎨 " + T.t("Picture mode") + ": " + VideoEnhance.modeLabel());
            }
        });
    }

    /** Menu → Movie enhancer. */
    private void menuEnhance() {
        Store.Item it = current();
        int vh = it == null ? 0 : Store.getInt("vh_" + Thumbs.key(it.u), 0);
        boolean sw = Store.getInt("hw", 0) == 1;
        final String[] items = {
                T.t("Movie enhancer") + ": " + T.t(VideoEnhance.on() ? "On" : "Off"),
                T.t("Picture style") + ": " + VideoEnhance.styleLabel(),
                T.t("Smart scene adjust (dark / bright / grey scenes)") + ": " + T.t(Store.getBool("enh_scene", true) ? "On" : "Off"),
                T.t("Crispness") + ": " + T.t(VideoEnhance.SHARP[Math.min(4, VideoEnhance.sharp())]),
                T.t("Noise reduction (SD videos)") + ": " + T.t(VideoEnhance.denoise() ? "On" : "Off"),
                T.t("TV profile") + ": " + DeviceProfile.label(this),
                T.t("Now") + ": " + (vh > 0 ? vh + "p · " : "") + VideoEnhance.filterLabel(this, vh, sw)};
        new UiDialog(this).setTitle("✨ " + T.t("Movie enhancer")).setItems(items, (d, w) -> {
            switch (w) {
                case 0:
                    VideoEnhance.remote(this, "enh_on", VideoEnhance.on() ? "0" : "1");
                    menuEnhance();
                    break;
                case 1: {
                    String[] n = new String[VideoEnhance.STYLES.length];
                    for (int i = 0; i < n.length; i++) n[i] = T.t(VideoEnhance.STYLES[i]);
                    choose(T.t("Picture style"), n, VideoEnhance.style(), new IntCb() {
                        public void on(int i) {
                            VideoEnhance.remote(PlayerActivity.this, "enh_style", String.valueOf(i));
                            if (!VideoEnhance.on()) VideoEnhance.remote(PlayerActivity.this, "enh_on", "1");
                        }
                    });
                    break;
                }
                case 2:
                    VideoEnhance.remote(this, "enh_scene", Store.getBool("enh_scene", true) ? "0" : "1");
                    menuEnhance();
                    break;
                case 3: {
                    String[] n = new String[VideoEnhance.SHARP.length];
                    for (int i = 0; i < n.length; i++) n[i] = T.t(VideoEnhance.SHARP[i]);
                    choose(T.t("Crispness"), n, VideoEnhance.sharp(), new IntCb() {
                        public void on(int i) {
                            VideoEnhance.remote(PlayerActivity.this, "enh_sharp", String.valueOf(i));
                        }
                    });
                    break;
                }
                case 4:
                    VideoEnhance.remote(this, "enh_denoise", VideoEnhance.denoise() ? "0" : "1");
                    menuEnhance();
                    break;
                case 5:
                    DeviceProfile.dialog(this, this::enhanceChanged);
                    break;
                default:
                    if (!sw) UiKit.makeToast(this, T.t("Crispness and noise reduction need the Software decoder: Menu → Decoder & buffer"), Toast.LENGTH_LONG).show();
                    break;
            }
        }).show();
    }

    private static android.view.TextureView findTexture(View v) {
        if (v instanceof android.view.TextureView) return (android.view.TextureView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.TextureView t = findTexture(g.getChildAt(i));
                if (t != null) return t;
            }
        }
        return null;
    }

    /** 10..100% = dim the picture with a dark layer (works on every TV); 100..150% = VLC brighten filter. */
    private void applyBrightnessLayer() {
        int b = Store.getInt("bright", 100);
        lastBoost = b > 100;
        if (dimView != null) dimView.setAlpha(b >= 100 ? 0f : Math.min(0.9f, (100 - b) / 100f));
    }

    private boolean controlsFocused() {
        View f = getCurrentFocus();
        return overlayVisible && (f instanceof Button || f instanceof ImageView || f instanceof SeekBar);
    }

    private void hideOverlayNow() {
        handler.removeCallbacks(hideOverlay);
        panel.setVisibility(View.GONE);
        topBar.setVisibility(View.GONE);
        overlayVisible = false;
        View f = getCurrentFocus();
        if (f != null) f.clearFocus();
        root.requestFocus();
    }

    private void showOverlay() {
        if (locked) return;
        panel.setVisibility(View.VISIBLE);
        topBar.setVisibility(View.VISIBLE);
        overlayVisible = true;
        updateOverlay();
        handler.removeCallbacks(hideOverlay);
        handler.postDelayed(hideOverlay, controlsFocused() ? 9000 : 5000);
    }

    private void osd(String msg) {
        osdView.setText(UiKit.noEmoji(msg));
        osdView.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOsd);
        handler.postDelayed(hideOsd, 2500);
    }

    private void showLoading(String msg) {
        loadingView.setText(UiKit.noEmoji(msg));
        loadingView.setVisibility(View.VISIBLE);
    }

    private void hideLoading() {
        loadingView.setVisibility(View.GONE);
    }

    private int trackCacheAge = 0;
    private String audioName = "", subName = "";

    private void updateOverlay() {
        if (mp == null) return;
        long t = mp.getTime(), len = mp.getLength();
        timeView.setText(len > 0 ? Net.fmtTime(t) : "--:--");
        View remV = panel.findViewWithTag("rem");
        if (remV instanceof TextView) ((TextView) remV).setText(len > 0 ? "-" + Net.fmtTime(len - t) + (mp.isPlaying() ? "" : T.t("   ❚❚ Paused")) : "");
        if (!timelineDragging && System.currentTimeMillis() - timelineMoved > 1500) {
            progress.setProgress(len > 0 ? (int) (1000 * Math.max(0, t) / len) : 0);
            if (len > 0) timeline.setKeyProgressIncrement(Math.max(1, (int) (10000L * 1000 / len))); // ◀ ▶ = 10 s
        }
        UiKit.setIcon(this, playBtn, mp.isPlaying() ? "pause" : "play", 28, Color.WHITE);
        StringBuilder sb = new StringBuilder();
        if (queue.size() > 1) sb.append(index + 1).append('/').append(queue.size()).append("   ");
        if (trackCacheAge++ % 4 == 0) {
            audioName = trackName(mp.getAudioTracks(), mp.getAudioTrack());
            subName = trackName(mp.getSpuTracks(), mp.getSpuTrack());
        }
        sb.append(T.t("Audio: ")).append(audioName);
        sb.append("   ·   ").append(T.t("Subtitles: ")).append(subName);
        sb.append(T.t("   Vol ")).append(muted ? "muted" : volume + "%");
        if (rate != 1f) sb.append("   ").append(fmtRate(rate));
        if (sleepAt > 0 || sleepAfterItem) sb.append(T.t("   Sleep ")).append(sleepLabel());
        String ts = torrentUsed ? TorrentEngine.get(this).shortStatus() : "";
        if (!ts.isEmpty()) sb.append("\n").append(ts);
        infoView.setText(sb.toString());
    }

    // ---- media session: Google Assistant ("pause", "next", "rewind 30 seconds") and remote media keys
    private android.media.session.MediaSession msess;
    private String sessTitle = "";
    private long sessLen = -1;

    private void startSession() {
        try {
            msess = new android.media.session.MediaSession(this, "ZHPlayPlayer");
            msess.setCallback(new android.media.session.MediaSession.Callback() {
                public void onPlay() { if (mp != null) mp.play(); }
                public void onPause() { if (mp != null) mp.pause(); }
                public void onSkipToNext() { next(); }
                public void onSkipToPrevious() { prev(); }
                public void onStop() { finish(); }
                public void onSeekTo(long p) { seekTo(p); }
                public void onFastForward() { seekBy(30000); }
                public void onRewind() { seekBy(-30000); }
            });
            msess.setActive(true);
        } catch (Throwable ignored) {
            msess = null;
        }
    }

    private void updateSession() {
        if (msess == null || mp == null) return;
        try {
            int st = mp.isPlaying() ? android.media.session.PlaybackState.STATE_PLAYING
                    : loadingView.getVisibility() == View.VISIBLE ? android.media.session.PlaybackState.STATE_BUFFERING
                    : android.media.session.PlaybackState.STATE_PAUSED;
            msess.setPlaybackState(new android.media.session.PlaybackState.Builder()
                    .setState(st, Math.max(0, mp.getTime()), rate)
                    .setActions(android.media.session.PlaybackState.ACTION_PLAY | android.media.session.PlaybackState.ACTION_PAUSE
                            | android.media.session.PlaybackState.ACTION_PLAY_PAUSE | android.media.session.PlaybackState.ACTION_SEEK_TO
                            | android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT | android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | android.media.session.PlaybackState.ACTION_FAST_FORWARD | android.media.session.PlaybackState.ACTION_REWIND
                            | android.media.session.PlaybackState.ACTION_STOP).build());
            Store.Item it = current();
            String t = it == null ? "" : it.t;
            long len = Math.max(0, mp.getLength());
            if (!t.equals(sessTitle) || len != sessLen) {
                sessTitle = t;
                sessLen = len;
                msess.setMetadata(new android.media.MediaMetadata.Builder()
                        .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, t)
                        .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "ZH Play")
                        .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, len).build());
            }
        } catch (Throwable ignored) {
        }
    }

    private int tickN = 0;

    // ---- "Skip intro" and "Next episode in …" (Netflix style)
    private Button chip;
    private int chipMode = 0;          // 0 hidden, 1 skip intro, 2 next episode, 3 remember the intro?
    private boolean skipDone;
    private int nextShownFor = -1;
    private String introKey;           // the series this episode belongs to ("" = a movie)
    private boolean internalSeek;      // a jump made by ZH Play itself (skip intro…), not by the viewer
    private long seekFrom = -1, lastUserSeekAt, learnFrom, learnTo, learnUntil;

    /** The series of what's playing now ("" when it's not an episode). */
    private String introKey() {
        if (introKey == null) {
            Store.Item it = current();
            String name = it == null ? "" : (it.t != null && !it.t.isEmpty() ? it.t : it.u);
            introKey = Intro.seriesKey(name, queue.size() > 1);
            if (introKey.isEmpty() && it != null && it.t != null && !it.t.isEmpty()) introKey = Intro.seriesKey(it.u, queue.size() > 1);
        }
        return introKey;
    }

    private void updateChip() {
        if (chip == null || mp == null) return;
        int mode = 0;
        long t = mp.getTime(), len = mp.getLength();
        if (!channelMode() && len > 10 * 60000 && mp.isPlaying() && !locked) {
            long[] in = Intro.on() ? Intro.get(introKey()) : null;
            if (!skipDone && in != null && t >= in[0] - 1000 && t < in[1] - 3000) {
                if (Intro.auto()) {                         // skip by itself
                    skipDone = true;
                    internalSeek = true;
                    seekTo(in[1]);
                    internalSeek = false;
                    osd(T.t("Intro skipped"));
                } else mode = 1;
            } else if (System.currentTimeMillis() < learnUntil) mode = 3;
            else if (index + 1 < queue.size() && len - t < 16000 && len - t > 0) mode = 2;
        }
        if (mode == 2) chip.setText(UiKit.noEmoji(T.t("Next") + ": " + queue.get(index + 1).t + "  ·  " + Math.max(1, (len - t) / 1000) + " s  ·  OK"));
        else if (mode == 1) chip.setText(UiKit.noEmoji(T.t("Skip intro") + "  ·  OK"));
        else if (mode == 3) chip.setText(UiKit.noEmoji(T.t("Remember as this series' intro") + "  ·  OK"));
        if (mode != chipMode) {
            chipMode = mode;
            chip.setVisibility(mode == 0 ? View.GONE : View.VISIBLE);
        }
    }

    private void chipAction() {
        if (chipMode == 1) {
            skipDone = true;
            long[] in = Intro.get(introKey());
            internalSeek = true;
            if (in != null) seekTo(in[1]);
            internalSeek = false;
        } else if (chipMode == 2) next();
        else if (chipMode == 3) {
            Intro.set(introKey(), learnFrom, learnTo);
            learnUntil = 0;
            osd(T.t("Intro saved") + ": " + Net.fmtTime(learnFrom) + " – " + Net.fmtTime(learnTo) + "  ·  " + T.t("Skip intro will appear in every episode"));
        }
        chipMode = 0;
        chip.setVisibility(View.GONE);
    }

    /**
     * The viewer jumped forward early in an episode of a series with no intro saved yet (e.g. 0:40 → 2:05):
     * offer to remember that jump as the intro of this series.
     */
    private void maybeLearnIntro(long from, long to) {
        if (internalSeek || from < 0 || channelMode() || !Intro.on()) return;
        String k = introKey();
        if (k.isEmpty() || Intro.get(k) != null) return;
        long d = to - from;
        if (from > 6 * 60000 || d < 20000 || d > 240000) return;
        learnFrom = Math.max(0, from - 1000);
        learnTo = to;
        learnUntil = System.currentTimeMillis() + 9000;
    }

    /** ⏩ Skip-intro settings for this series (TV menu). */
    private void menuIntro() {
        final String k = introKey();
        long[] in = Intro.get(k);
        final List<String> l = new ArrayList<>();
        final List<Runnable> a = new ArrayList<>();
        l.add(T.t("Skip intro") + ": " + T.t(Intro.on() ? "On" : "Off"));
        a.add(() -> command("introon", Intro.on() ? "0" : "1", ""));
        l.add(T.t("Skip automatically (no button)") + ": " + T.t(Intro.auto() ? "On" : "Off"));
        a.add(() -> command("introauto", Intro.auto() ? "0" : "1", ""));
        if (!k.isEmpty()) {
            l.add(T.t("This series") + ": " + k + "  ·  " + (in == null ? T.t("no intro saved") : Net.fmtTime(in[0]) + " – " + Net.fmtTime(in[1])));
            a.add(() -> { });
            l.add(T.t("Intro starts here") + " (" + Net.fmtTime(mp.getTime()) + ")");
            a.add(() -> command("introstart", "", ""));
            l.add(T.t("Intro ends here") + " (" + Net.fmtTime(mp.getTime()) + ")");
            a.add(() -> command("introend", "", ""));
            if (in != null) {
                l.add(T.t("Forget this series' intro"));
                a.add(() -> command("introclear", "", ""));
            }
        } else {
            l.add(T.t("This doesn't look like a series episode (no S01E02 / Episode 3 in the name) — no intro here"));
            a.add(() -> { });
        }
        new UiDialog(this).setTitle(T.t("Skip intro"))
                .setItems(l.toArray(new String[0]), (d, w) -> a.get(w).run()).show();
    }

    /** Go to an exact time (TV menu): type 1:23:45, 23:45 or 45 (minutes). */
    private void menuGoTo() {
        final android.widget.EditText e = new android.widget.EditText(this);
        e.setHint("1:23:45  ·  23:45  ·  45 (min)");
        e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_DATETIME | android.text.InputType.TYPE_DATETIME_VARIATION_TIME);
        e.setTextSize(24);
        e.setGravity(Gravity.CENTER);
        new UiDialog(this).setTitle(T.t("Go to time") + "  (" + Net.fmtTime(mp.getTime()) + " / " + Net.fmtTime(mp.getLength()) + ")")
                .setView(e)
                .setPositiveButton(T.t("Go"), (d, w) -> {
                    long ms = Intro.parseTime(e.getText().toString());
                    if (ms < 0) osd(T.t("Type a time like 1:23:45 or 23:45"));
                    else command("seek", String.valueOf(ms), "");
                })
                .setNegativeButton(T.t("Cancel"), null).show();
        e.requestFocus();
    }

    private void onTick() {
        tickN++;
        updateChip();
        enhanceTick();                                               // ✨ movie enhancer
        if (mp != null) {                                            // 🚀 phone boost: the LED strip follows the phone's pictures
            Store.Item ci = current();
            LedSync.playerTime(mp.getTime(), ci != null && ci.u.contains("/zhboost/"));
        }
        if (mp != null && mp.getLength() > 0) LedScenes.progress(mp.getTime() / (float) mp.getLength());   // end credits (LED strip)
        if (tickN % 2 == 0) updateAudioView();
        if (mp != null && mp.isPlaying()) {
            long tnow = mp.getTime();
            if (tnow > 0) lastGoodTime = tnow;
        }
        if (tickN % 10 == 0 && !switchedLocal && mp != null && current() != null && torrentHash(current().u) != null) {
            final Store.Item cur = current();
            Store.Item loc = localForTorrent(cur);
            if (loc != null) {
                switchedLocal = true;
                final long at = Math.max(0, mp.getTime());
                final List<String> subs = new ArrayList<>(addedSubs);
                queue.set(index, loc);
                osd(T.t("Download finished — now playing from storage (smooth)"));
                startMedia(loc, at, subs);
                switchedLocal = true;
            }
        }
        if (tickN % 2 == 0) updateSession();
        if (overlayVisible && tickN % 2 == 0) updateOverlay();
        if (loadingView.getVisibility() == View.VISIBLE && torrentUsed && mp != null && !mp.isPlaying()) {
            String ts = TorrentEngine.get(this).shortStatus();
            CharSequence cur = loadingView.getText();
            String base = cur.toString().split("\n")[0];
            if (!ts.isEmpty()) loadingView.setText(base + "\n" + ts);
        }
        if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
            sleepAt = 0;
            UiKit.makeToast(this, T.t("Sleep timer: stopped"), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (System.currentTimeMillis() - lastSave > 15000) {
            periodicSave = true;
            savePosition();
            periodicSave = false;
        }
        if (mp != null && mp.isPlaying()) {
            Family.tick(0.5f);
            if (Family.minutesLeft() == 0 && !timesUpShown) {
                timesUpShown = true;
                mp.pause();
                new UiDialog(this).setTitle("⏰ " + T.t("Time's up for today"))
                        .setMessage(T.t("The daily screen time for this profile is used up."))
                        .setCancelable(false)
                        .setPositiveButton("🔒 " + T.t("Parents: +30 min"), (d, w) -> Family.askPin(this, "", () -> {
                            Family.addBonus(30);
                            timesUpShown = false;
                            mp.play();
                        }))
                        .setNegativeButton(T.t("Close"), (d, w) -> finish()).show();
            }
        }
    }

    // =====================================================================
    // Engine
    // =====================================================================
    private void createEngine() {
        ArrayList<String> o = new ArrayList<>();
        o.add("--network-caching=" + Store.getInt("cache", 2000));
        o.add("--http-reconnect");
        o.add("--avcodec-skiploopfilter=1");      // VLC for Android's default: keeps software-decoded HD smooth
        o.add("--audio-time-stretch");
        boolean mix51 = Store.getBool("mix51", false);
        // Dolby / DTS sent as-is to the TV / soundbar (HDMI ARC). Not with the 5.1 → 2.1 mix: that needs the sound decoded here.
        if (Store.getBool("spdif", false) && !mix51) o.add("--spdif");
        List<String> af = new ArrayList<>();
        if (mix51) {
            // 🔊 5.1 → 2.1 boost. VLC folds 5.1 into stereo but DROPS the LFE (bass) channel and keeps the voice at -3 dB,
            // so 5.1 films sound thin and quiet next to stereo ones. Here the LFE is first added into the centre
            // channel (remap, not scaled down), so the fold gives both speakers the bass and the dialogue; a gentle
            // compressor with make-up gain then brings the level up to a stereo film's. Stereo films pass unchanged.
            af.add("remap");
            o.add("--aout-remap-channel-lfe=1");                  // 1 = centre
            o.add("--no-aout-remap-normalize");
        }
        int dl = dialogLevel();
        if (dl > 0) {
            // clear dialogue: loud music / fights squeezed, quiet voices lifted (works all the time while On)
            int[] thr = {0, -20, -24, -28}, ratio = {0, 3, 6, 10}, gain = {0, 6, 10, 14};
            af.add("compressor");
            o.add("--compressor-rms-peak=0.2");
            o.add("--compressor-attack=20");
            o.add("--compressor-release=120");
            o.add("--compressor-threshold=" + thr[dl]);
            o.add("--compressor-ratio=" + ratio[dl]);
            o.add("--compressor-knee=4");
            o.add("--compressor-makeup-gain=" + gain[dl]);
        } else if (mix51) {
            af.add("compressor");                                 // louder without clipping (dialogue level unchanged)
            o.add("--compressor-rms-peak=0.2");
            o.add("--compressor-attack=15");
            o.add("--compressor-release=150");
            o.add("--compressor-threshold=-18");
            o.add("--compressor-ratio=3");
            o.add("--compressor-knee=6");
            o.add("--compressor-makeup-gain=8");
        }
        if (Store.getBool("level", false)) {
            // same loudness between channels / videos
            af.add("normvol");
            o.add("--norm-buff-size=20");
            o.add("--norm-max-level=1.5");
        }
        if (!af.isEmpty()) o.add("--audio-filter=" + android.text.TextUtils.join(":", af));
        int q = Store.getInt("quality", 0);
        if (q > 0) {
            o.add("--preferred-resolution=" + q);   // HLS / DASH / IPTV: pick this quality or lower
            o.add("--adaptive-maxheight=" + q);
        }
        o.add("--freetype-rel-fontsize=" + Store.getInt("subsize", 16));
        o.add("--freetype-color=16777215");
        if (Store.getBool("subbg", false)) {
            o.add("--freetype-background-color=0");
            o.add("--freetype-background-opacity=170");
        } else {
            o.add("--freetype-background-opacity=0");
        }
        String enc = Store.getStr("subenc", "");
        if (!enc.isEmpty()) o.add("--subsdec-encoding=" + enc);
        // the video equalizer (same as the music one) works on this sound session
        int fxSession = 0;
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null && android.os.Build.VERSION.SDK_INT >= 21) fxSession = am.generateAudioSessionId();
        } catch (Throwable ignored) {
        }
        if (fxSession > 0) o.add("--audiotrack-session-id=" + fxSession);
        try {
            libVLC = new LibVLC(this, o);
        } catch (Throwable t) {                                   // an engine without that option: as before
            libVLC = null;
            if (mix51) {                                          // this VLC has no channel remapper: plain fold
                o.remove("--aout-remap-channel-lfe=1");
                o.remove("--no-aout-remap-normalize");
                for (int i = 0; i < o.size(); i++) {
                    String x = o.get(i);
                    if (!x.startsWith("--audio-filter=")) continue;
                    String rest = x.substring(15).replace("remap:", "").replace("remap", "");
                    if (rest.isEmpty()) o.remove(i);
                    else o.set(i, "--audio-filter=" + rest);
                    break;
                }
                try {
                    libVLC = new LibVLC(this, o);
                } catch (Throwable ignored) {
                }
            }
            if (libVLC == null) {
                if (fxSession > 0) {
                    o.remove("--audiotrack-session-id=" + fxSession);
                    fxSession = 0;
                }
                libVLC = new LibVLC(this, o);
            }
        }
        fxSessionNow = fxSession;
        // Equalizer Pro's bands go through VLC's equalizer (every TV), Android effects do the rest
        FxEngine.videoBandsInVlc = true;
        FxEngine.onVideoChange = () -> handler.post(this::applyEq);
        if (fxSession > 0) MusicFx.VIDEO.attach(fxSession);
        mp = new MediaPlayer(libVLC);
        mp.setEventListener(events);
        attachVideo();
        loadEqInfo();
        if (Store.getBool("eq_pending", false)) {
            Store.putBool("eq_pending", false);
            int p = Store.getInt("eq_preset", -1);
            if (p >= 0) loadPreset(p);
        }
        applyFit();
        applyZoom();
    }

    private void releaseEngine() {
        if (mp != null) {
            try {
                mp.setEventListener(null);
                mp.stop();
                if (viewsAttached) detachVideo();
                mp.release();
            } catch (Throwable ignored) {
            }
            mp = null;
            viewsAttached = false;
        }
        if (libVLC != null) {
            try {
                libVLC.release();
            } catch (Throwable ignored) {
            }
            libVLC = null;
        }
        MusicFx.VIDEO.release();
        FxEngine.onVideoChange = null;
        FxEngine.videoBandsInVlc = false;
        fxSessionNow = 0;
        closePfd();
    }

    /** Re-creates the engine (needed for subtitle style / buffer changes) and continues where it was. */
    private void restartEngine() {
        if (mp == null) return;
        long t = mp.getTime();
        int a = mp.getAudioTrack(), s = mp.getSpuTrack();
        ArrayList<String> subs = new ArrayList<>(addedSubs);
        long sd = subDelayMs;
        releaseEngine();
        createEngine();
        if (current() == null) return;
        startMedia(current(), Math.max(0, t), subs);
        subDelayMs = sd;
        pendingAudio = a;
        pendingSpu = s;
    }

    private void reloadCurrent() {
        if (mp == null || current() == null) return;
        long t = mp.getTime();
        int a = mp.getAudioTrack(), s = mp.getSpuTrack();
        ArrayList<String> subs = new ArrayList<>(addedSubs);
        long sd = subDelayMs;
        startMedia(current(), Math.max(0, t), subs);
        subDelayMs = sd;
        pendingAudio = a;
        pendingSpu = s;
    }

    private static void loadEqInfo() {
        if (PRESETS != null) return;
        try {
            int n = MediaPlayer.Equalizer.getPresetCount();
            String[] p = new String[n];
            for (int i = 0; i < n; i++) p[i] = MediaPlayer.Equalizer.getPresetName(i);
            int b = MediaPlayer.Equalizer.getBandCount();
            float[] f = new float[b];
            for (int i = 0; i < b; i++) f[i] = MediaPlayer.Equalizer.getBandFrequency(i);
            BAND_FREQS = f;
            PRESETS = p;
        } catch (Throwable ignored) {
        }
    }

    private Store.Item current() {
        return index >= 0 && index < queue.size() ? queue.get(index) : null;
    }

    static String dialogName(int l) {
        return T.t(l == 1 ? "Light boost" : l == 2 ? "Medium boost" : l == 3 ? "Strong boost" : "Off");
    }

    // ---- audio: spinning disc with the cover (instead of a black screen)
    private FrameLayout audioView;
    private ImageView avArt;
    private TextView avTitle, avSub;
    private android.animation.ObjectAnimator avSpin;
    private String avFor = "";

    private void buildAudioView() {
        audioView = new FrameLayout(this);
        audioView.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{(Ui.ACCENT & 0x00FFFFFF) | 0xCC000000, 0xFF120A1E, 0xFF07050C}));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int short_ = Math.min(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels);
        int ring = Math.min((int) (short_ * 0.62f), dp(320));
        FrameLayout disc = new FrameLayout(this);
        View r = new View(this);
        GradientDrawable rg = new GradientDrawable();
        rg.setShape(GradientDrawable.OVAL);
        rg.setColor(0x14FFFFFF);
        rg.setStroke(dp(1), 0x40FFFFFF);
        r.setBackground(rg);
        disc.addView(r, new FrameLayout.LayoutParams(ring, ring, Gravity.CENTER));
        avArt = new ImageView(this);
        avArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ab = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.ACCENT, Ui.ACCENT2});
        ab.setShape(GradientDrawable.OVAL);
        avArt.setBackground(ab);
        avArt.setClipToOutline(true);
        avArt.setElevation(dp(12));
        int a = (int) (ring * 0.66f);
        disc.addView(avArt, new FrameLayout.LayoutParams(a, a, Gravity.CENTER));
        col.addView(disc, new LinearLayout.LayoutParams(ring, ring));
        avTitle = text(24, Color.WHITE);
        avTitle.setTypeface(avTitle.getTypeface(), android.graphics.Typeface.BOLD);
        avTitle.setGravity(Gravity.CENTER);
        avTitle.setMaxLines(2);
        avTitle.setPadding(dp(24), dp(22), dp(24), 0);
        avSub = text(14, 0xB3FFFFFF);
        avSub.setGravity(Gravity.CENTER);
        col.addView(avTitle);
        col.addView(avSub);
        audioView.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        audioView.setVisibility(View.GONE);
        root.addView(audioView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        avSpin = android.animation.ObjectAnimator.ofFloat(avArt, "rotation", 0f, 360f);
        avSpin.setDuration(24000);
        avSpin.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        avSpin.setInterpolator(new android.view.animation.LinearInterpolator());
    }

    /** Shows the disc for songs (by name, or when the file has no picture at all). */
    private void updateAudioView() {
        if (audioView == null || mp == null) return;
        Store.Item it = current();
        boolean audioItem = it != null && (Formats.isAudio(it.u) || Formats.isAudio(it.t)
                || (mp.isPlaying() && mp.getLength() > 0 && mp.getVideoTracksCount() == 0 && mp.getTime() > 1500));
        if (audioOnly) audioItem = true;
        audioView.setVisibility(audioItem ? View.VISIBLE : View.GONE);
        if (audioItem && !Ui.isTv(this) && getRequestedOrientation() != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
        if (!audioItem) {
            if (avSpin.isRunning()) avSpin.pause();
            return;
        }
        if (mp.isPlaying()) {
            if (!avSpin.isStarted()) avSpin.start();
            else avSpin.resume();
        } else if (avSpin.isRunning()) avSpin.pause();
        if (it != null && !it.u.equals(avFor)) {
            avFor = it.u;
            avTitle.setText(it.t.replaceAll("\\.[a-zA-Z0-9]{2,4}$", ""));
            avSub.setText(it.g);
            avArt.setImageDrawable(new UiKit.Icon(this, "list-music", 64, Color.WHITE));
            final String u = it.u;
            new Thread(() -> {
                android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
                try {
                    if (u.startsWith("content://")) r.setDataSource(this, Uri.parse(u));
                    else if (u.startsWith("/")) r.setDataSource(u);
                    else return;
                    byte[] pic = r.getEmbeddedPicture();
                    final String artist = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
                    final android.graphics.Bitmap bm = pic == null ? null : android.graphics.BitmapFactory.decodeByteArray(pic, 0, pic.length);
                    handler.post(() -> {
                        if (!u.equals(avFor)) return;
                        if (bm != null) avArt.setImageBitmap(bm);
                        if (artist != null && !artist.isEmpty()) avSub.setText(artist);
                    });
                } catch (Throwable ignored) {
                } finally {
                    try {
                        r.release();
                    } catch (Throwable ignored) {
                    }
                }
            }).start();
        }
    }

    private boolean timesUpShown;

    // ---- bookmarks inside a video
    private void addBookmark() {
        Store.Item it = current();
        if (it == null || mp == null) return;
        long t = Math.max(0, mp.getTime());
        Store.addBookmark(it.u, t, Net.fmtTime(t));
        osd("🔖 " + T.t("Bookmark saved") + " · " + Net.fmtTime(t));
    }

    private void menuBookmarks() {
        final Store.Item it = current();
        if (it == null) return;
        final JSONArray a = Store.bookmarks(it.u);
        String[] n = new String[a.length()];
        for (int i = 0; i < n.length; i++) n[i] = "⏱ " + Net.fmtTime(a.optJSONObject(i).optLong("t"));
        new UiDialog(this).setTitle("🔖 " + T.t("Bookmarks")).setItems(n, (d, w) -> {
            final long t = a.optJSONObject(w).optLong("t");
            new UiDialog(this).setTitle("⏱ " + Net.fmtTime(t))
                    .setItems(new String[]{"▶ " + T.t("Jump here"), "🗑 " + T.t("Delete")}, (d2, w2) -> {
                        if (w2 == 0) seekTo(t);
                        else Store.delBookmark(it.u, w);
                    }).show();
        }).show();
    }

    // ---- screenshot of the current frame (USB drive, else Pictures/ZH Play)
    private android.view.SurfaceView findSurface(View v) {
        if (v instanceof android.view.SurfaceView && v.getWidth() > 0) return (android.view.SurfaceView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                android.view.SurfaceView s2 = findSurface(((ViewGroup) v).getChildAt(i));
                if (s2 != null) return s2;
            }
        }
        return null;
    }

    private void screenshot() {
        if (mp == null || current() == null) return;
        android.view.SurfaceView sv = findSurface(videoLayout);
        if (android.os.Build.VERSION.SDK_INT >= 24 && sv != null) {
            try {
                final android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(sv.getWidth(), sv.getHeight(),
                        android.graphics.Bitmap.Config.ARGB_8888);
                android.view.PixelCopy.request(sv, bm, res -> {
                    if (res == android.view.PixelCopy.SUCCESS) saveShot(bm);
                    else shotFromFile();
                }, handler);
                return;
            } catch (Throwable ignored) {
            }
        }
        shotFromFile();
    }

    private void shotFromFile() {
        final Store.Item it = current();
        final long t = Math.max(0, mp.getTime());
        if (it == null || !previewable(it.u)) {
            osd("📸 " + T.t("Screenshot is not possible for this video"));
            return;
        }
        new Thread(() -> {
            android.media.MediaMetadataRetriever r2 = new android.media.MediaMetadataRetriever();
            try {
                setSource(r2, it.u);
                android.graphics.Bitmap b = r2.getFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST);
                if (b != null) saveShot(b);
                else handler.post(() -> osd("📸 " + T.t("Screenshot is not possible for this video")));
            } catch (Exception e) {
                handler.post(() -> osd("📸 " + e.getMessage()));
            } finally {
                try {
                    r2.release();
                } catch (Exception ignored) {
                }
            }
        }).start();
    }

    private void saveShot(final android.graphics.Bitmap bm) {
        new Thread(() -> {
            String name = "ZHPlay_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date()) + ".jpg";
            String where = null;
            try {
                java.io.File[] st = new java.io.File("/storage").listFiles();
                if (st != null) for (java.io.File f : st) {
                    if (f.getName().equals("self") || f.getName().equals("emulated") || !f.canWrite()) continue;
                    java.io.File d = new java.io.File(f, "ZH Play Screenshots");
                    //noinspection ResultOfMethodCallIgnored
                    d.mkdirs();
                    java.io.File out = new java.io.File(d, name);
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(out)) {
                        bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, o);
                    }
                    where = out.getAbsolutePath();
                    break;
                }
                if (where == null && android.os.Build.VERSION.SDK_INT >= 29) {
                    android.content.ContentValues cv = new android.content.ContentValues();
                    cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
                    cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ZH Play");
                    Uri u = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (u != null) try (java.io.OutputStream o = getContentResolver().openOutputStream(u)) {
                        bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, o);
                        where = "Pictures/ZH Play/" + name;
                    }
                }
                if (where == null) {
                    java.io.File d = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);
                    java.io.File out = new java.io.File(d, name);
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(out)) {
                        bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, o);
                    }
                    where = out.getAbsolutePath();
                }
            } catch (Exception e) {
                where = "error: " + e.getMessage();
            }
            final String w = where;
            handler.post(() -> osd("📸 " + w));
        }).start();
    }

    // ---- audio only: picture off, sound keeps playing (also in the background)
    private boolean audioOnly;
    private int savedVideoTrack = Integer.MIN_VALUE;
    private TextView aoLabel;

    private void setAudioOnly(boolean on) {
        if (mp == null) return;
        audioOnly = on;
        if (on) {
            int vt = mp.getVideoTrack();
            if (vt >= 0) savedVideoTrack = vt;
            mp.setVideoTrack(-1);
            dimView.setAlpha(1f);
        } else {
            int vt = savedVideoTrack;
            if (vt < 0) {
                MediaPlayer.TrackDescription[] ts = mp.getVideoTracks();
                if (ts != null) for (MediaPlayer.TrackDescription d : ts) if (d.id >= 0) { vt = d.id; break; }
            }
            if (vt >= 0) mp.setVideoTrack(vt);
            applyBrightnessLayer();
        }
        if (aoLabel == null) {
            aoLabel = text(22, Color.WHITE);
            aoLabel.setGravity(Gravity.CENTER);
            aoLabel.setText(UiKit.noEmoji("🎵  " + T.t("Audio only") + "\n" + T.t("☰ menu → Audio only = show the picture")));
            root.addView(aoLabel, 2, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        }
        aoLabel.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    // ---- auto frame-rate: switch the TV to the video's frame rate (24p, 25p, 50p…)
    private void applyAfr() {
        if (mp == null || android.os.Build.VERSION.SDK_INT < 23) return;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        boolean afr = Store.getBool("afr", false) && !channelMode();
        boolean want4k = uhdActive || upOut;                            // 4K video, or the upscaler drawing 4K
        if (!afr && !want4k) {
            if (lp.preferredDisplayModeId != 0) {
                lp.preferredDisplayModeId = 0;
                getWindow().setAttributes(lp);
            }
            return;
        }
        try {
            IMedia.Track t = mp.getCurrentVideoTrack();
            if (!(t instanceof IMedia.VideoTrack)) return;
            IMedia.VideoTrack v = (IMedia.VideoTrack) t;
            float fps = v.frameRateNum > 0 && v.frameRateDen > 0 ? (float) v.frameRateNum / v.frameRateDen : 0;
            android.view.Display d = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode cur = d.getMode(), best = null;
            // resolution: 4K video on a 4K TV whose screen runs at 1080p → the 4K mode; otherwise stay
            int wantW = cur.getPhysicalWidth(), wantH = cur.getPhysicalHeight();
            if (want4k && Math.min(wantW, wantH) < 2000) {
                for (android.view.Display.Mode md : d.getSupportedModes())
                    if (Math.min(md.getPhysicalWidth(), md.getPhysicalHeight()) >= 2000) {
                        wantW = md.getPhysicalWidth();
                        wantH = md.getPhysicalHeight();
                        break;
                    }
            }
            int bestMult = 99;
            float bestDiff = 1e9f;
            for (android.view.Display.Mode md : d.getSupportedModes()) {
                if (md.getPhysicalWidth() != wantW || md.getPhysicalHeight() != wantH) continue;
                if (afr && fps > 0) {                                   // the video's frame rate (24p → 24 / 48 Hz…)
                    float mult = md.getRefreshRate() / fps;
                    int k = Math.round(mult);
                    if (k < 1 || Math.abs(mult - k) > 0.01f * k) continue;
                    if (k < bestMult) {
                        bestMult = k;
                        best = md;
                    }
                } else {                                                // same refresh rate as now, just the resolution
                    float diff = Math.abs(md.getRefreshRate() - cur.getRefreshRate());
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        best = md;
                    }
                }
            }
            if (best == null && afr && (wantW != cur.getPhysicalWidth())) {   // 4K without a matching rate: 4K at any rate
                for (android.view.Display.Mode md : d.getSupportedModes())
                    if (md.getPhysicalWidth() == wantW && md.getPhysicalHeight() == wantH
                            && (best == null || Math.abs(md.getRefreshRate() - cur.getRefreshRate()) < Math.abs(best.getRefreshRate() - cur.getRefreshRate())))
                        best = md;
            }
            if (best != null && best.getModeId() != cur.getModeId()) {
                lp.preferredDisplayModeId = best.getModeId();
                getWindow().setAttributes(lp);
                osd(String.format(Locale.US, "%s%dp · %.2f Hz", afr && fps > 0 ? String.format(Locale.US, "%.3f fps → ", fps) : "",
                        Math.min(best.getPhysicalWidth(), best.getPhysicalHeight()), best.getRefreshRate()));
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- preview pictures while seeking
    private LinearLayout previewBox;
    private android.widget.ImageView previewImg;
    private TextView previewTime;
    private final java.util.concurrent.ExecutorService previewEx = java.util.concurrent.Executors.newSingleThreadExecutor();
    private android.media.MediaMetadataRetriever mmr;
    private String mmrUrl;
    private volatile long previewWant = -1;
    private volatile boolean previewBusy;
    private final Runnable previewHide = () -> {
        if (previewBox != null) previewBox.setVisibility(View.GONE);
    };

    private static boolean previewable(String u) {
        return u.startsWith("/");          // local files only — a preview of a stream competes with playback
    }

    private static void setSource(android.media.MediaMetadataRetriever m, String u) {
        if (u.startsWith("/")) m.setDataSource(u);
        else {
            java.util.HashMap<String, String> h = new java.util.HashMap<>();
            h.put("User-Agent", Net.UA);
            m.setDataSource(u.split("\\|")[0], h);
        }
    }

    private void showPreview(final long ms) {
        final Store.Item it = current();
        if (it == null || !previewable(it.u) || mp == null || mp.getLength() <= 0) return;
        if (previewBox == null) {
            previewBox = new LinearLayout(this);
            previewBox.setOrientation(LinearLayout.VERTICAL);
            previewBox.setGravity(Gravity.CENTER);
            previewBox.setPadding(dp(4), dp(4), dp(4), dp(4));
            GradientDrawable g = new GradientDrawable();
            g.setColor(0xE6000000);
            g.setStroke(dp(2), Ui.ACCENT);
            g.setCornerRadius(dp(10));
            previewBox.setBackground(g);
            previewImg = new android.widget.ImageView(this);
            previewImg.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            previewBox.addView(previewImg, new LinearLayout.LayoutParams(dp(224), dp(126)));
            previewTime = text(15, Color.WHITE);
            previewBox.addView(previewTime);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.setMargins(0, 0, 0, dp(200));
            root.addView(previewBox, lp);
        }
        previewBox.setVisibility(View.VISIBLE);
        previewTime.setText(Net.fmtTime(ms));
        handler.removeCallbacks(previewHide);
        handler.postDelayed(previewHide, 1800);
        previewWant = ms;
        if (previewBusy) return;
        previewBusy = true;
        final String url = it.u;
        previewEx.execute(() -> {
            while (true) {
                long want = previewWant;
                try {
                    if (!url.equals(mmrUrl)) {
                        if (mmr != null) mmr.release();
                        mmr = new android.media.MediaMetadataRetriever();
                        setSource(mmr, url);
                        mmrUrl = url;
                    }
                    android.graphics.Bitmap b = mmr.getFrameAtTime(want * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (b != null) {
                        final android.graphics.Bitmap sb = android.graphics.Bitmap.createScaledBitmap(b, 320,
                                Math.max(1, 320 * b.getHeight() / Math.max(1, b.getWidth())), true);
                        handler.post(() -> previewImg.setImageBitmap(sb));
                    }
                } catch (Throwable e) {
                    mmrUrl = null;
                }
                if (previewWant == want) {
                    previewBusy = false;
                    return;
                }
            }
        });
    }

    private int prevIndex = -1;

    private void lastChannel() {
        if (prevIndex >= 0 && prevIndex < queue.size() && prevIndex != index) playIndex(prevIndex, true);
        else osd(T.t("No previous channel"));
    }

    private void playIndex(int i, boolean resume) {
        if (i < 0 || i >= queue.size() || mp == null) return;
        if (i != index && index >= 0) prevIndex = index;
        if (queue.size() > 20) Store.addRecentChannel(queue.get(i).u);
        skipDone = false;
        nextShownFor = -1;
        introKey = null;
        learnUntil = 0;
        savePosition();
        index = i;
        Store.Item it = queue.get(i);
        if (!channelMode()) {                               // 💡 LED strip AI: find this movie's genre (once, kept)
            try {
                LedGenre.movieStarted(it.t != null && !it.t.isEmpty() ? it.t : it.u, it.u);
            } catch (Throwable ignored) {
            }
        }
        if (Formats.isTorrent(it.u)) {
            resolveTorrent(i);
            return;
        }
        if (Formats.maybeList(it.u) && !checkedStreams.contains(it.u)) {
            expandList(i);
            return;
        }
        Store.Item loc = localForTorrent(it);
        if (loc != null) {
            queue.set(i, loc);
            long st = resume ? Store.pos(loc.u) : 0;
            startMedia(loc, st < 5000 ? 0 : st, null);
            return;
        }
        String th = torrentHash(it.u);
        if (th != null && !TorrentEngine.get(this).isActiveHash(th)) {
            String src = Store.getStr("torsrc_" + th, "");
            if (src.isEmpty()) {
                onPlayError(T.t("This torrent has ended. Play its magnet link again."));
                return;
            }
            reopenTorrent(i, src, it.u);
            return;
        }
        long start = resume ? Store.pos(it.u) : 0;
        if (start < 5000) start = 0;
        startMedia(it, start, null);
    }

    /** The admin ended the broadcast this player is showing. */
    public void broadcastEnded() {
        Store.Item it = current();
        if (it != null && Broadcast.fromBroadcast(it.t) && Broadcast.isBroadcastUrl(it.u) && !Broadcast.liveUrl(it.u)) {
            ZhPopup.message(this, "■", T.t("The broadcast has ended"), T.t("Thanks for watching!"));
            if (mp != null) mp.stop();
            handler.postDelayed(this::finish, 3500);
        }
    }

    private void startMedia(Store.Item it, long startMs, List<String> keepSubs) {
        if (it != null && Broadcast.fromBroadcast(it.t) && Broadcast.isBroadcastUrl(it.u) && !Broadcast.liveUrl(it.u)) {
            // an ended broadcast (e.g. from an old list): it may only be watched while it is live
            Store.removeRecent(it.u);
            Store.removeHistory(it.u);
            UiKit.makeToast(this, "■ " + T.t("This broadcast has ended"), android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Store.Item loc = localForTorrent(it);
        if (loc != null) {
            if (index >= 0 && index < queue.size() && queue.get(index) == it) queue.set(index, loc);
            it = loc;
        }
        switchedLocal = false;
        lastGoodTime = startMs;
        resolveToken++;
        ended = false;
        closePfd();
        addedSubs.clear();
        subDelayMs = 0;
        pendingAudio = Integer.MIN_VALUE;
        pendingSpu = Integer.MIN_VALUE;
        if (it.u.contains("127.0.0.1:" + RemoteService.PORT + "/torrent/")) torrentUsed = true;
        Media m;
        try {
            m = buildMedia(it.u);
        } catch (Exception e) {
            onPlayError(T.t("Cannot open: ") + e.getMessage());
            return;
        }
        if (startMs > 0) m.addOption(String.format(Locale.US, ":start-time=%.2f", startMs / 1000.0));
        if (!it.u.equals(enhUrl)) uhdRestarts = 0;
        int knownH = Store.getInt("vh_" + Thumbs.key(it.u), 0);
        uhdActive = uhdAuto() && !channelMode() && (knownH >= 1440 || (knownH == 0 && uhdHint(it.u)));
        if (uhdActive) {
            m.setHWDecoderEnabled(true, false);                     // 4K: only the TV's video chip can decode it
            if (it.u.startsWith("http") && !it.u.contains("/torrent/"))
                m.addOption(":network-caching=" + Math.max(Store.getInt("cache", 2000), 6000));   // 40–80 Mbps needs a deeper buffer
            m.addOption(":file-caching=2000");
        } else if (Store.getInt("hw", 0) == 1) m.setHWDecoderEnabled(false, false);
        if (it.u.contains(":" + RemoteService.PORT + "/torrent/")) m.addOption(":network-caching=" + (uhdActive ? 12000 : 8000));   // (also from a phone)
        {                                                            // ✨ crispness / noise reduction (software decoder only)
            if (!it.u.equals(enhUrl)) {
                enhUrl = it.u;
                enhRestarts = 0;
            }
            int vh = Store.getInt("vh_" + Thumbs.key(it.u), 0);
            boolean sw = Store.getInt("hw", 0) == 1 && !uhdActive;      // 4K: no CPU filters (they'd force software decoding)
            if (!it.u.contains("/zhboost/"))                         // (a phone boost stream is enhanced on the phone)
                for (String op : VideoEnhance.mediaOptions(this, vh, sw)) m.addOption(op);
            enhKey = VideoEnhance.filterKey(this, vh, sw);
            enhLostPrev = -1;
        }
        // brighter than normal is done on the GPU (applyBoost) — the video chip keeps decoding,
        // so 1080p / HEVC stays smooth (VLC's software filter used to switch decoding to the CPU)
        if (it.u.startsWith("http")) {
            String ua = Net.UA, ref = null;
            int bar = it.u.indexOf('|');
            if (bar > 0) {
                for (String kv : it.u.substring(bar + 1).split("&")) {
                    int eq = kv.indexOf('=');
                    if (eq < 0) continue;
                    String k = kv.substring(0, eq).trim().toLowerCase(Locale.US), v = Uri.decode(kv.substring(eq + 1));
                    if (k.equals("referer") || k.equals("referrer")) ref = v;
                    if (k.equals("user-agent")) ua = v;
                }
            }
            m.addOption(":http-user-agent=" + ua);
            if (ref != null) m.addOption(":http-referrer=" + ref);
        }
        if (viewsAttached && outChanged()) {                         // 4K ↔ normal ↔ upscaler: the right picture output first
            detachVideo();
            attachVideo();
        }
        mp.setMedia(m);
        m.release();
        if (keepSubs != null) for (String s : keepSubs) addSubtitle(s, false);
        if (!it.s.isEmpty()) loadSubtitleAsync(it.s);
        mp.play();
        applyAudio();
        titleView.setText(it.t);
        showLoading(startMs > 0 ? T.t("Resuming at ") + Net.fmtTime(startMs) + "…" : T.t("Opening…"));
        showOverlay();
    }

    private Media buildMedia(String url) throws Exception {
        if (url.startsWith("http") && url.indexOf('|') > 0) url = url.substring(0, url.indexOf('|'));
        if (url.startsWith("/")) return new Media(libVLC, url);
        Uri u = Uri.parse(url);
        if ("content".equals(u.getScheme())) {
            pfd = getContentResolver().openFileDescriptor(u, "r");
            if (pfd == null) throw new Exception("file not available");
            return new Media(libVLC, Uri.parse("fd://" + pfd.getFd()));
        }
        return new Media(libVLC, u);
    }

    private void closePfd() {
        if (pfd != null) {
            try {
                pfd.close();
            } catch (Exception ignored) {
            }
            pfd = null;
        }
    }

    private final java.util.HashSet<String> checkedStreams = new java.util.HashSet<>();

    /** Many channels in the list = IPTV: don't auto-skip or close when a channel fails. */
    private boolean channelMode() {
        return queue.size() > 20;
    }

    /**
     * An .m3u/.m3u8/.pls link: if it is a normal HLS video stream, play it; if it is a
     * channel list (like iptv-org), open all its channels as the playlist.
     */
    private void expandList(final int i) {
        final Store.Item it = queue.get(i);
        final int token = ++resolveToken;
        if (mp != null) mp.stop();
        titleView.setText(it.t);
        showLoading(T.t("Reading the list…"));
        showOverlay();
        new Thread(new Runnable() {
            public void run() {
                List<Store.Item> items = null;
                try {
                    String url = it.u.split("\\|")[0];
                    String text;
                    if (url.startsWith("/")) {
                        java.io.File f = new java.io.File(url);
                        byte[] b = new byte[(int) Math.min(f.length(), 40_000_000)];
                        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                            int off = 0, r;
                            while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) off += r;
                        }
                        text = new String(b, "UTF-8");
                    } else {
                        text = Net.fetchText(url);
                    }
                    boolean hls = text.contains("#EXT-X-");
                    if (!hls) {
                        items = Formats.ext(url).equals("pls") ? Store.parsePls(text) : Store.parseM3u(text);
                    }
                } catch (Exception ignored) {
                    // could not read it ourselves: let the engine try
                }
                final List<Store.Item> found = items;
                handler.post(new Runnable() {
                    public void run() {
                        if (token != resolveToken || isFinishing() || i >= queue.size()) return;
                        if (found == null || found.isEmpty()) {
                            checkedStreams.add(it.u);
                            playIndex(i, true);
                            return;
                        }
                        for (Store.Item x : found) checkedStreams.add(x.u);
                        queue.remove(i);
                        queue.addAll(i, found);
                        osd(found.size() + T.t(" channels · OK or 📺 = channel list"));
                        playIndex(i, true);
                    }
                });
            }
        }).start();
    }

    private static String torrentHash(String u) {
        String mark = "127.0.0.1:" + RemoteService.PORT + "/torrent/";
        int k = u.indexOf(mark);
        if (k < 0) return null;
        String rest = u.substring(k + mark.length());
        int s = rest.indexOf('/');
        return s > 0 ? rest.substring(0, s) : null;
    }

    private static int torrentFile(String u) {
        try {
            String rest = u.substring(u.indexOf("/torrent/") + 9);
            return Integer.parseInt(rest.split("/")[1]);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * A torrent file that is completely downloaded → the same item but playing straight from storage
     * (smooth like any downloaded movie; no peers, no re-check). Keeps the resume position.
     */
    private Store.Item localForTorrent(Store.Item it) {
        String th = it == null ? null : torrentHash(it.u);
        if (th == null) return null;
        String path = TorrentEngine.get(this).completePath(th, torrentFile(it.u));
        if (path == null) return null;
        Store.putStr("tlocal_" + path, th + "|" + torrentFile(it.u));
        long pos = Store.pos(it.u);
        if (pos > Store.pos(path)) Store.setPos(path, pos);
        Store.removeHistory(it.u);
        return new Store.Item(it.t, path, it.s, it.g, it.l);
    }

    /** Torrent hash of an item, also for a finished torrent now playing from storage. */
    private static String hashOf(String u) {
        String h = torrentHash(u);
        if (h != null) return h;
        String loc = Store.getStr("tlocal_" + u, "");
        return loc.isEmpty() ? null : loc.split("\\|")[0];
    }

    private boolean switchedLocal;
    private long lastGoodTime;
    private int earlyEnds;
    private int streamRetries;
    private boolean periodicSave;                  // the every-15-s save during playback (no stream thumbnails then)                     // reconnects after a stream error (reset once it plays again)

    /** Restarts a finished torrent and jumps to the same file (used by "Continue watching"). */
    private void reopenTorrent(final int i, final String src, final String streamUrl) {
        final int token = ++resolveToken;
        torrentUsed = true;
        if (mp != null) mp.stop();
        titleView.setText(queue.get(i).t);
        showLoading(T.t("Restarting torrent…"));
        showOverlay();
        new Thread(new Runnable() {
            public void run() {
                try {
                    final List<Store.Item> files = TorrentEngine.get(PlayerActivity.this).open(src);
                    handler.post(new Runnable() {
                        public void run() {
                            if (token != resolveToken || isFinishing() || i >= queue.size()) return;
                            int at = 0;
                            for (int k = 0; k < files.size(); k++) if (files.get(k).u.equals(streamUrl)) at = k;
                            queue.remove(i);
                            queue.addAll(i, files);
                            playIndex(i + at, true);
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        public void run() {
                            if (token == resolveToken) onPlayError("Torrent: " + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void resolveTorrent(final int i) {
        final Store.Item it = queue.get(i);
        final int token = ++resolveToken;
        torrentUsed = true;
        if (mp != null) mp.stop();
        titleView.setText(it.t);
        showLoading("Getting torrent info…\n(this can take up to a minute)");
        showOverlay();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Store.Item> files = TorrentEngine.get(PlayerActivity.this).open(it.u);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (token != resolveToken || isFinishing() || i >= queue.size()) return;
                            queue.remove(i);
                            queue.addAll(i, files);
                            if (files.size() > 1) osd(files.size() + T.t(" videos in this torrent"));
                            playIndex(i, true);
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (token != resolveToken) return;
                            onPlayError("Torrent: " + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private int torrentRetries = 0;

    private void onPlayError(String msg) {
        Store.Item cur = current();
        if (cur != null && torrentHash(cur.u) != null && torrentRetries < 3 && mp != null) {
            torrentRetries++;
            final long at = Math.max(0, mp.getTime());
            showLoading(T.t("Waiting for the torrent…") + " (" + torrentRetries + "/3)");
            final int token = resolveToken;
            handler.postDelayed(() -> {
                if (token != resolveToken || isFinishing() || current() == null) return;
                startMedia(current(), at > 0 ? at : Store.pos(current().u), null);
            }, 4000);
            return;
        }
        if (channelMode()) {
            showLoading(msg + "\n" + T.t("OK = retry · CH+ / CH− = another channel · 📺 = list"));
            showOverlay();
            return;
        }
        showLoading(msg);
        UiKit.makeToast(this, msg, Toast.LENGTH_LONG).show();
        final int token = resolveToken;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (token != resolveToken) return;
                if (index + 1 < queue.size()) playIndex(index + 1, true);
            }
        }, 4000);
    }

    // ---- calls / other apps' sound (ZhAudioFocus): pause, continue after, quieter for a moment
    private boolean focusDucked;
    private final ZhAudioFocus.Player focusHooks = new ZhAudioFocus.Player() {
        @Override
        public void pause() {
            if (mp != null && mp.isPlaying()) {
                mp.pause();
                osd(T.t("Paused — call or another app's sound"));
            }
        }

        @Override
        public void resume() {
            if (mp != null && !mp.isPlaying() && !ended) mp.play();
        }

        @Override
        public void duck(boolean on) {
            focusDucked = on;
            if (mp != null) mp.setVolume(muted ? 0 : on ? Math.max(1, volume * 3 / 10) : volume);
        }
    };

    private final MediaPlayer.EventListener events = new MediaPlayer.EventListener() {
        @Override
        public void onEvent(MediaPlayer.Event e) {
            switch (e.type) {
                case MediaPlayer.Event.Playing:
                    ZhAudioFocus.playing(PlayerActivity.this, "player", focusHooks, false);   // calls / other apps pause it
                    hideLoading();
                    handler.postDelayed(PlayerActivity.this::applyBoost, 300);
                    if (Store.getInt("hw", 0) == 1 && !swHintShown) {
                        swHintShown = true;
                        handler.postDelayed(() -> osd(T.t("Software decoder is on — for smooth 1080p choose ⚙ Decoder: Hardware")), 2500);
                    }
                    torrentRetries = 0;
                    handler.postDelayed(() -> { if (mp != null && mp.isPlaying()) streamRetries = 0; }, 20000);
                    if (mp != null && mp.getTime() > 60000) earlyEnds = Math.max(0, earlyEnds - 1);
                    if (audioOnly) handler.postDelayed(() -> { if (mp != null && audioOnly) mp.setVideoTrack(-1); }, 600);
                    handler.postDelayed(PlayerActivity.this::applyAfr, 1500);
                    applyAudio();
                    applyPicture();
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            applyPicture();
                        }
                    }, 1200);
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            restoreTracks();
                        }
                    }, 800);
                    break;
                case MediaPlayer.Event.Paused:
                    ZhAudioFocus.paused("player");
                    showOverlay();
                    break;
                case MediaPlayer.Event.Buffering:
                    float b = e.getBuffering();
                    if (b < 100f) {
                        showLoading(T.t("Buffering ") + (int) b + "%");
                        LedAi.hold(2500);                                    // the LED AI rests while the video loads
                    } else hideLoading();
                    break;
                case MediaPlayer.Event.Vout:
                    applyAspect();
                    handler.postDelayed(() -> enhanceVideoKnown(), 900);   // ✨ the video's size → the right filters
                    handler.post(() -> {                                     // 🚀 phone boost: picture time 0 = now
                        Store.Item ci = current();
                        if (mp != null && ci != null && ci.u.contains("/zhboost/")) LedSync.boostStart(mp.getTime());
                    });
                    break;
                case MediaPlayer.Event.EndReached:
                    ZhAudioFocus.paused("player");
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            onEnded();
                        }
                    });
                    break;
                case MediaPlayer.Event.EncounteredError:
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            Store.Item it = current();
                            if (it != null && !it.u.startsWith("/") && lastGoodTime > 0 && streamRetries < 4 && !isFinishing()) {
                                // it was playing: a network hiccup / seek on a stream — reconnect where the viewer is
                                streamRetries++;
                                boolean recentSeek = seekTarget >= 0 && System.currentTimeMillis() - seekAt < 15000;
                                final long at = recentSeek ? seekTarget : lastGoodTime;
                                final List<String> subs = new ArrayList<>(addedSubs);
                                showLoading(T.t("Reconnecting…"));
                                handler.postDelayed(() -> {
                                    if (isFinishing() || current() == null) return;
                                    startMedia(current(), at, subs);
                                }, 1200L * streamRetries);
                                return;
                            }
                            onPlayError(T.t("Cannot play: ") + (it == null ? "" : it.t));
                        }
                    });
                    break;
                default:
                    break;
            }
        }
    };

    private void onEnded() {
        if (ended) return;
        Store.Item fin0 = current();
        long len = mp == null ? 0 : mp.getLength();
        boolean net = fin0 != null && !fin0.u.startsWith("/");
        if (fin0 != null && len > 120000 && lastGoodTime > 0 && lastGoodTime < len - 90000 && earlyEnds < 6
                && (net || hashOf(fin0.u) != null)) {
            // the stream stopped early (torrent data not ready / network blip): carry on, don't ask anything
            earlyEnds++;
            final long at = lastGoodTime;
            final List<String> subs = new ArrayList<>(addedSubs);
            showLoading(T.t("Continuing…"));
            handler.postDelayed(() -> {
                if (isFinishing() || current() == null) return;
                startMedia(current(), at, subs);
            }, 1500);
            return;
        }
        ended = true;
        earlyEnds = 0;
        Store.Item fin = current();
        final String th = fin == null ? null : hashOf(fin.u);
        // "keep it for later" only makes sense if the whole file is here (Save data streams only what's watched)
        boolean whole = th != null && (!TorrentEngine.saver() || TorrentEngine.get(this).fileComplete(th, torrentFile(fin.u)));
        if (th != null && whole && !Store.getBool("tkeep_" + th, false) && !Store.getBool("tasked_" + th, false)) {
            Store.putBool("tasked_" + th, true);
            askKeep(fin, th);
            return;
        }
        afterEnded();
    }

    /** Movie from a torrent finished: keep it on the TV for later (no internet) or delete it. */
    private void askKeep(final Store.Item it, final String th) {
        int file = torrentFile(it.u);
        String loc = Store.getStr("tlocal_" + it.u, "");
        if (!loc.isEmpty() && loc.contains("|")) {
            try {
                file = Integer.parseInt(loc.split("\\|")[1]);
            } catch (Exception ignored) {
            }
        }
        final int f = file;
        new UiDialog(this).setTitle("💾  " + T.t("Keep this movie on the TV?"))
                .setMessage(it.t + "\n\n" + T.t("Keep = watch again later without internet (in the “Downloads” playlist). Delete = free the space."))
                .setPositiveButton(T.t("Keep"), (d, w) -> {
                    TorrentEngine.get(this).keep(th, f, it.t, it.u);
                    osd("💾 " + T.t("Saved in Downloads"));
                    afterEnded();
                })
                .setNegativeButton(T.t("Delete"), (d, w) -> {
                    TorrentEngine.get(this).deleteData(th);
                    osd("🗑 " + T.t("Deleted"));
                    afterEnded();
                })
                .setOnCancelListener(d -> afterEnded())
                .show();
    }

    private void afterEnded() {
        Store.Item it = current();
        if (it != null) Store.setWatched(it.u, true);
        if (it != null) {
            Store.setPos(it.u, 0);
            Store.removeHistory(it.u);
        }
        if (sleepAfterItem) {
            UiKit.makeToast(this, T.t("Sleep timer: stopped"), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (channelMode()) {
            showLoading(T.t("Channel stopped — OK = retry, CH+ / CH− = another channel"));
            showOverlay();
            return;
        }
        if (repeatMode() == 1) {
            playIndex(index, false);
            return;
        }
        if (shuffleOn() && queue.size() > 1) {
            playIndex(randomOther(), false);
            return;
        }
        if (index + 1 < queue.size()) playIndex(index + 1, true);
        else if (repeatMode() == 2) playIndex(0, false);
        else finish();
    }

    private void restoreTracks() {
        if (mp == null) return;
        if (pendingAudio != Integer.MIN_VALUE) mp.setAudioTrack(pendingAudio);
        if (pendingSpu != Integer.MIN_VALUE) mp.setSpuTrack(pendingSpu);
        pendingAudio = Integer.MIN_VALUE;
        pendingSpu = Integer.MIN_VALUE;
        mp.setSpuDelay(subDelayMs * 1000);
    }

    private void savePosition() {
        lastSave = System.currentTimeMillis();
        Store.Item it = current();
        if (mp == null || it == null || ended) return;
        long pos = mp.getTime(), len = mp.getLength();
        if (len <= 0 || pos <= 0) return;
        boolean nearEnd = pos > len - Math.max(15000, len / 50);
        Store.setPos(it.u, nearEnd ? 0 : pos);
        boolean resumable = !it.u.startsWith("content:") && !it.u.contains("/local/") && len > 60000;
        if (nearEnd) {
            Store.removeHistory(it.u);
            Store.setWatched(it.u, true);
            TvHome.refresh(this);                                 // finished: leaves the TV home row
        }
        else if (resumable && pos > 5000) {
            Store.putHistory(it.t, it.u, pos, len);
            // a stream's thumbnail opens the video a second time: only when leaving, never mid-playback
            if (it.u.startsWith("/") || !periodicSave) Thumbs.request(this, it.u, pos);
            if (!periodicSave) TvHome.refresh(this);              // TV home screen: Continue watching
        }
    }

    // =====================================================================
    // Applying settings
    // =====================================================================
    private void applyAudio() {
        if (mp == null) return;
        mp.setVolume(muted ? 0 : focusDucked ? Math.max(1, volume * 3 / 10) : volume);
        mp.setRate(rate);
        mp.setAudioDelay(Store.getInt("adelay", 0) * 1000L);
        applyEq();
    }

    /** 0 off, 1 light, 2 medium, 3 strong. The old "Night mode" switch counts as medium. */
    static int dialogLevel() {
        int d = Store.getInt("dialog", -1);
        if (d < 0) d = Store.getBool("night", false) ? 2 : 0;
        return Math.max(0, Math.min(3, d));
    }

    // 60 170 310 600 1k 3k 6k 12k 14k 16k Hz: less boom, more voice
    private static final float[] VOICE = {-3f, -2.5f, -1f, 1f, 2.5f, 3f, 1.5f, 0f, -0.5f, -1f};

    private void applyEq() {
        if (mp == null) return;
        int dl = dialogLevel();
        boolean pro = MusicFx.VIDEO.on();                    // Equalizer Pro (from the TV menu or the phone)
        if (!Store.getBool("eq_on", false) && dl == 0 && !pro) {
            mp.setEqualizer(null);
            return;
        }
        try {
            MediaPlayer.Equalizer eq = MediaPlayer.Equalizer.create();
            boolean user = Store.getBool("eq_on", false);
            float pre = (user ? Store.getFloat("eq_preamp", 0f) : 0f) - (dl > 0 ? dl : 0);
            if (pro) pre += MusicFx.VIDEO.preamp() / 100f;
            eq.setPreAmp(Math.max(-20f, Math.min(20f, pre)));
            float[] b = Store.getBands();
            int n = Math.min(b.length, MediaPlayer.Equalizer.getBandCount());
            int[] eff = pro ? MusicFx.VIDEO.effective() : null;
            float m = dl == 1 ? 0.8f : dl == 2 ? 1.3f : dl == 3 ? 1.9f : 0f;
            for (int i = 0; i < n; i++) {
                float v = (user ? b[i] : 0f) + (i < VOICE.length ? VOICE[i] * m : 0f);
                // Pro's curve read at VLC's own band frequencies (60 Hz … 16 kHz)
                if (pro) v += MusicFx.VIDEO.responseDb(MediaPlayer.Equalizer.getBandFrequency(i), eff);
                eq.setAmp(i, Math.max(-20f, Math.min(20f, v)));
            }
            mp.setEqualizer(eq);
        } catch (Throwable ignored) {
        }
    }

    private void loadPreset(int p) {
        try {
            MediaPlayer.Equalizer e = MediaPlayer.Equalizer.createFromPreset(p);
            float[] b = new float[Store.EQ_BANDS];
            int n = Math.min(b.length, MediaPlayer.Equalizer.getBandCount());
            for (int i = 0; i < n; i++) b[i] = e.getAmp(i);
            Store.putBands(b);
            Store.putFloat("eq_preamp", e.getPreAmp());
            Store.putInt("eq_preset", p);
            Store.putBool("eq_on", true);
        } catch (Throwable ignored) {
        }
        applyEq();
    }

    private void applyAspect() {
        applyPicture();
    }

    private void applyFit() {
        applyPicture();
        handler.postDelayed(new Runnable() {
            public void run() {
                applyPicture();
            }
        }, 400);
    }

    private void applyZoom() {
        applyPicture();
    }

    /** Display aspect of the current video (width/height incl. pixel shape), or 0 if unknown yet. */
    private float videoRatio() {
        try {
            IMedia.Track t = mp.getCurrentVideoTrack();
            if (t instanceof IMedia.VideoTrack) {
                IMedia.VideoTrack v = (IMedia.VideoTrack) t;
                if (v.width > 0 && v.height > 0) {
                    float sar = (v.sarNum > 0 && v.sarDen > 0) ? (float) v.sarNum / v.sarDen : 1f;
                    return v.width * sar / v.height;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private static float parseRatio(String a) {
        try {
            String[] p = a.split(":");
            return Float.parseFloat(p[0]) / Float.parseFloat(p[1]);
        } catch (Exception e) {
            return 0f;
        }
    }

    /**
     * Picture fit, worked out by the app itself so it always covers the TV:
     * Best fit = whole picture · Fill = zoom until no black bars (edges cut)
     * Stretch = force the TV's own shape · Original = 1:1 pixels.
     */
    private void applyPicture() {
        if (mp == null || root == null) return;
        int w = root.getWidth(), h = root.getHeight();
        int fit = Store.getInt("fit", 0);
        String a = Store.getStr("aspect", "");
        float zoom = Store.getInt("zoom", 100) / 100f;
        if (fit == 3) {
            mp.setVideoScale(MediaPlayer.ScaleType.SURFACE_ORIGINAL);
            mp.setAspectRatio(a.isEmpty() ? null : a);
        } else {
            mp.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT);
            if (fit == 2 && w > 0 && h > 0) {
                mp.setAspectRatio(w + ":" + h);       // stretch: picture takes the screen's shape
            } else {
                mp.setAspectRatio(a.isEmpty() ? null : a);
                if (fit == 1 && w > 0 && h > 0) {
                    float vr = a.isEmpty() ? videoRatio() : parseRatio(a);
                    float sr = (float) w / h;
                    if (vr > 0) zoom *= vr > sr ? vr / sr : sr / vr;
                }
            }
        }
        FrameLayout.LayoutParams lp;
        if (Math.abs(zoom - 1f) < 0.01f || w == 0 || h == 0) {
            lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        } else {
            lp = new FrameLayout.LayoutParams(Math.round(w * zoom), Math.round(h * zoom), Gravity.CENTER);
        }
        FrameLayout.LayoutParams old = (FrameLayout.LayoutParams) videoLayout.getLayoutParams();
        if (old == null || old.width != lp.width || old.height != lp.height) videoLayout.setLayoutParams(lp);
        if (up != null) {                                    // the upscaler draws the picture's shape itself
            float ar = fit == 2 && w > 0 && h > 0 ? (float) w / h : (a.isEmpty() ? videoRatio() : parseRatio(a));
            up.setAspect(ar);
        }
    }

    // =====================================================================
    // Subtitles
    // =====================================================================
    /** The external subtitle file shown now (latest loaded), or null. */
    public String currentSubFile() {
        for (int i = addedSubs.size() - 1; i >= 0; i--) {
            String p = addedSubs.get(i);
            if (p.startsWith("/") && new File(p).isFile()) return p;
        }
        // a subtitle next to a local video: movie.mkv -> movie.srt
        Store.Item it = current();
        if (it != null && it.u.startsWith("/")) {
            String base = it.u.replaceAll("\\.[^./]+$", "");
            for (String ext : new String[]{".srt", ".vtt", ".ass", ".ssa"}) if (new File(base + ext).isFile()) return base + ext;
        }
        return null;
    }

    public long positionMs() {
        return mp == null ? 0 : Math.max(0, mp.getTime());
    }

    public String titleNow() {
        Store.Item it = current();
        return it == null ? "" : it.t;
    }

    private void addSubtitle(String pathOrUrl, boolean select) {
        if (mp == null) return;
        Uri u = pathOrUrl.startsWith("/") ? Uri.fromFile(new File(pathOrUrl)) : Uri.parse(pathOrUrl);
        mp.addSlave(IMedia.Slave.Type.Subtitle, u, select);
        if (!addedSubs.contains(pathOrUrl)) addedSubs.add(pathOrUrl);
    }

    private void loadSubtitleAsync(final String url) {
        if (url.startsWith("/") || url.startsWith("file:")) {
            addSubtitle(url, true);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final File f = Net.downloadSubtitle(PlayerActivity.this, url);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            addSubtitle(f.getAbsolutePath(), true);
                            osd(T.t("Subtitle loaded"));
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            osd(T.t("Subtitle failed: ") + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    // =====================================================================
    // Keys (TV remote)
    // =====================================================================
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (locked && code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN
                && code != KeyEvent.KEYCODE_VOLUME_MUTE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) flashUnlock();
            return true;
        }
        if (controlsFocused()) {
            boolean nav = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
            if (code == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) hideOverlayNow();
                return true;
            }
            // OK while the timeline is selected = play / pause (a bar has no "click")
            if (getCurrentFocus() instanceof SeekBar && (code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    // seek only if the bar was moved (a needless seek drops a stream's buffer)
                    handler.removeCallbacks(timelineSeek);
                    if (mp != null && mp.getLength() > 0
                            && Math.abs(mp.getLength() * timeline.getProgress() / 1000 - mp.getTime()) > 3000) timelineSeek.run();
                    togglePause();
                }
                return true;
            }
            if (nav) {
                handler.removeCallbacks(hideOverlay);
                handler.postDelayed(hideOverlay, 9000);
                return super.dispatchKeyEvent(event);
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            try {
                if (handleKey(code, event.getRepeatCount())) return true;
            } catch (Throwable t) {
                osd("⚠ " + t.getClass().getSimpleName());   // never let a key close the player
                return true;
            }
        } else if (isPlayerKey(code)) {
            return true;   // swallow the key-up too, so the system never acts on it
        }
        return super.dispatchKeyEvent(event);
    }

    public boolean handleKey(int code, int repeat) {
        if (mp == null) return false;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                if (repeat == 0 && chipMode != 0 && !overlayVisible && code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    chipAction();
                    return true;
                }
                if (repeat == 0) {
                    boolean okKey = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                            || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
                    if (okKey && channelMode() && mp.isPlaying()) menuQueue();
                    else togglePause();
                }
                return true;
            case KeyEvent.KEYCODE_BOOKMARK:
                if (repeat == 0) {
                    if (channelMode()) menuQueue();
                    else addBookmark();
                }
                return true;
            case KeyEvent.KEYCODE_GUIDE:
            case KeyEvent.KEYCODE_TV:
                if (repeat == 0) menuQueue();
                return true;
            case KeyEvent.KEYCODE_LAST_CHANNEL:
                if (repeat == 0) lastChannel();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                mp.play();
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                mp.pause();
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                seekBy(repeat >= 3 ? -30000 : -10000);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seekBy(repeat >= 3 ? 30000 : 10000);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD:
            case KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD:
                seekBy(repeat >= 3 ? -60000 : -10000);
                return true;
            case KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_STEP_FORWARD:
                seekBy(repeat >= 3 ? 60000 : 10000);
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(repeat >= 3 ? 60000 : 10000);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (repeat == 0) {
                    if (overlayVisible) hideOverlayNow();
                    else {
                        showOverlay();
                        gearBtn.requestFocus();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (repeat == 0) {
                    showOverlay();
                    playBtn.requestFocus();
                    handler.removeCallbacks(hideOverlay);
                    handler.postDelayed(hideOverlay, 9000);
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_INFO:
                if (repeat == 0) showMenu();
                return true;
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_PAGE_UP:
                if (repeat == 0) next();
                return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                if (repeat == 0) prev();
                return true;
            case KeyEvent.KEYCODE_CAPTIONS:
            case KeyEvent.KEYCODE_PROG_YELLOW:
                if (repeat == 0) cycleSubs();
                return true;
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK:
            case KeyEvent.KEYCODE_PROG_GREEN:
                if (repeat == 0) cycleAudio();
                return true;
            case KeyEvent.KEYCODE_PROG_RED:
                if (repeat == 0) {
                    int f = (Store.getInt("fit", 0) + 1) % FIT_NAMES.length;
                    command("fit", String.valueOf(f), "");
                }
                return true;
            case KeyEvent.KEYCODE_PROG_BLUE:
                if (repeat == 0) {
                    int z = Store.getInt("zoom", 100), k = 0;
                    for (int i = 0; i < ZOOM_VALUES.length; i++) if (ZOOM_VALUES[i] == z) k = i;
                    command("zoom", String.valueOf(ZOOM_VALUES[(k + 1) % ZOOM_VALUES.length]), "");
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (repeat == 0) finish();
                return true;
            case KeyEvent.KEYCODE_BACK:
                // Back: first hides the controls, then asks once more before leaving
                if (repeat > 0) return true;
                if (overlayVisible) {
                    hideOverlayNow();
                    return true;
                }
                long now = System.currentTimeMillis();
                if (now - lastBack < 2500) finish();
                else {
                    lastBack = now;
                    osd(T.t("Press Back again to exit"));
                }
                return true;
            default:
                if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9 && repeat == 0 && channelMode()) {
                    numBuf.append(code - KeyEvent.KEYCODE_0);
                    osd(T.t("Channel ") + numBuf + "_");
                    handler.removeCallbacks(numGo);
                    handler.postDelayed(numGo, numBuf.length() >= 5 ? 0 : 1600);
                    return true;
                }
                if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9 && repeat == 0) {
                    long len = mp.getLength();
                    if (len > 0 && mp.isSeekable()) {
                        int pct = (code - KeyEvent.KEYCODE_0) * 10;
                        seekTo(len * pct / 100);
                        osd(T.t("Jump to ") + pct + "%");
                    }
                    return true;
                }
                return false;
        }
    }

    private void togglePause() {
        if (channelMode() && !mp.isPlaying() && loadingView.getVisibility() == View.VISIBLE && current() != null) {
            playIndex(index, false);
            return;
        }
        if (mp.isPlaying()) mp.pause();
        else if (ended && current() != null) playIndex(index, false);
        else mp.play();
        showOverlay();
    }

    private void seekBy(long delta) {
        long now = System.currentTimeMillis();
        long base = (seekTarget >= 0 && now - seekAt < 1500) ? seekTarget : mp.getTime();
        Store.Item it = current();
        boolean stream = it != null && !it.u.startsWith("/");
        if (!stream) {
            seekTo(base + delta);
            osd((delta > 0 ? "+" : "−") + (Math.abs(delta) / 1000) + " s");
            return;
        }
        if (!mp.isSeekable()) {
            osd(T.t("This stream cannot be seeked"));
            return;
        }
        long len = mp.getLength();
        long t = base + delta;
        if (len > 0) t = Math.min(t, len - 1000);
        t = Math.max(0, t);
        seekTarget = t;                                  // the next tap adds to this target
        seekAt = now;
        handler.removeCallbacks(applyStreamSeek);
        handler.postDelayed(applyStreamSeek, 450);       // one seek after the taps stop
        long diff = t - Math.max(0, mp.getTime());
        osd((diff >= 0 ? "⏩ +" : "⏪ −") + (Math.abs(diff) / 1000) + " s  →  " + Net.fmtTime(t));
        showOverlay();
    }

    private final Runnable applyStreamSeek = new Runnable() {
        public void run() {
            if (mp == null || seekTarget < 0) return;
            seekTo(seekTarget);
        }
    };

    private void seekTo(long t) {
        if (!mp.isSeekable()) {
            osd(T.t("This stream cannot be seeked"));
            return;
        }
        long len = mp.getLength();
        if (len > 0) t = Math.min(t, len - 1000);
        t = Math.max(0, t);
        long nowMs = System.currentTimeMillis();
        if (!internalSeek) {                              // the viewer's own jump (one run of taps = one jump)
            if (nowMs - lastUserSeekAt > 2500) seekFrom = Math.max(0, mp.getTime());
            lastUserSeekAt = nowMs;
            maybeLearnIntro(seekFrom, t);
        }
        seekTarget = t;
        seekAt = nowMs;
        mp.setTime(t);
        showOverlay();
    }

    private void next() {
        if (shuffleOn() && queue.size() > 1 && !channelMode()) playIndex(randomOther(), true);
        else if (index + 1 < queue.size()) playIndex(index + 1, true);
        else if (repeatMode() == 2) playIndex(0, true);
        else osd(T.t("This is the last item"));
    }

    private void prev() {
        if (mp.getTime() > 10000 && mp.isSeekable()) {
            seekTo(0);
            return;
        }
        if (index > 0) playIndex(index - 1, true);
        else seekTo(0);
    }

    private void cycleSubs() {
        MediaPlayer.TrackDescription[] t = mp.getSpuTracks();
        if (t == null || t.length == 0) {
            osd(T.t("No subtitles in this video"));
            return;
        }
        int cur = mp.getSpuTrack(), k = -1;
        for (int i = 0; i < t.length; i++) if (t[i].id == cur) k = i;
        MediaPlayer.TrackDescription n = t[(k + 1) % t.length];
        mp.setSpuTrack(n.id);
        osd(T.t("Subtitles: ") + niceName(n));
    }

    private void cycleAudio() {
        MediaPlayer.TrackDescription[] t = mp.getAudioTracks();
        if (t == null || t.length == 0) return;
        int cur = mp.getAudioTrack(), k = -1;
        for (int i = 0; i < t.length; i++) if (t[i].id == cur) k = i;
        for (int step = 1; step <= t.length; step++) {
            MediaPlayer.TrackDescription n = t[(k + step) % t.length];
            if (n.id < 0) continue; // skip "Disable"
            mp.setAudioTrack(n.id);
            osd(T.t("Audio: ") + niceName(n));
            return;
        }
    }

    // =====================================================================
    // Menus on the TV
    // =====================================================================
    private interface IntCb {
        void on(int i);
    }

    private interface FloatCb {
        void on(float v);
    }

    private interface Fmt {
        String f(float v);
    }

    private void choose(String title, String[] items, int checked, final IntCb cb) {
        new UiDialog(this).setTitle(title)
                .setSingleChoiceItems(items, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        d.dismiss();
                        cb.on(w);
                    }
                }).show();
    }

    /** A value you change with ◀ ▶ on the remote. */
    private void stepper(String title, float value, final float step, final float min, final float max,
                         final float reset, final Fmt fmt, final FloatCb cb) {
        final float[] cur = {value};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(8));
        final TextView tv = new ZhText(this);
        tv.setTextSize(32);
        tv.setGravity(Gravity.CENTER);
        tv.setText("◀  " + fmt.f(value) + "  ▶");
        box.addView(tv);
        TextView hint = new ZhText(this);
        hint.setGravity(Gravity.CENTER);
        hint.setText(T.t("Use ◀ ▶ on the remote to change"));
        box.addView(hint);
        AlertDialog d = new UiDialog(this).setTitle(title).setView(box)
                .setPositiveButton(T.t("Done"), null)
                .setNeutralButton(T.t("Reset"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        cb.on(reset);
                    }
                }).create();
        d.setOnKeyListener(new DialogInterface.OnKeyListener() {
            @Override
            public boolean onKey(DialogInterface di, int code, KeyEvent ev) {
                if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return true;
                float n = cur[0] + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? step : -step);
                n = Math.max(min, Math.min(max, n));
                n = Math.round(n * 1000f) / 1000f;
                cur[0] = n;
                tv.setText("◀  " + fmt.f(n) + "  ▶");
                cb.on(n);
                return true;
            }
        });
        d.show();
    }

    private void showMenu() {
        if (mp == null) return;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        labels.add(T.t("Audio track: ") + trackName(mp.getAudioTracks(), mp.getAudioTrack()));
        acts.add(new Runnable() { public void run() { menuAudio(); } });
        labels.add(T.t("Subtitles: ") + trackName(mp.getSpuTracks(), mp.getSpuTrack()));
        acts.add(new Runnable() { public void run() { menuSubs(); } });
        labels.add(T.t("Aspect ratio: ") + ASPECT_NAMES[aspectIndex()]);
        acts.add(new Runnable() { public void run() { menuAspect(); } });
        labels.add(T.t("Picture fit: ") + FIT_NAMES[Math.max(0, Math.min(3, Store.getInt("fit", 0)))]);
        acts.add(new Runnable() { public void run() { menuFit(); } });
        labels.add(T.t("Zoom / crop: ") + Store.getInt("zoom", 100) + "%");
        acts.add(new Runnable() { public void run() { menuZoom(); } });
        labels.add(T.t("Equalizer: ") + eqLabel());
        acts.add(new Runnable() { public void run() { menuEq(); } });
        labels.add("🎨 " + T.t("Picture mode") + ": " + VideoEnhance.modeLabel());
        acts.add(new Runnable() { public void run() { menuPictureMode(); } });
        labels.add("✨ " + T.t("Movie enhancer") + ": " + (VideoEnhance.on() ? VideoEnhance.styleLabel() : T.t("Off")));
        acts.add(new Runnable() { public void run() { menuEnhance(); } });
        labels.add(T.t("Pro equalizer (like Music)") + ": " + (MusicFx.VIDEO.on() ? MusicFx.VIDEO.presetLabel() : T.t("Off")));
        acts.add(new Runnable() { public void run() { PowerEqActivity.openVideo(PlayerActivity.this); } });
        labels.add(T.t("Volume / boost: ") + (muted ? "muted" : volume + "%"));
        acts.add(new Runnable() { public void run() { menuVolume(); } });
        labels.add(T.t("Playback speed: ") + fmtRate(rate));
        acts.add(new Runnable() { public void run() { menuSpeed(); } });
        labels.add(T.t("Audio delay: ") + fmtMs(Store.getInt("adelay", 0)));
        acts.add(new Runnable() { public void run() { menuAudioDelay(); } });
        labels.add(T.t("Subtitle delay: ") + fmtMs(subDelayMs));
        acts.add(new Runnable() { public void run() { menuSubDelay(); } });
        labels.add(T.t("Subtitle style (size, background, language encoding)"));
        acts.add(new Runnable() { public void run() { menuSubStyle(); } });
        labels.add(T.t("Go to time…") + "  (" + Net.fmtTime(mp.getTime()) + ")");
        acts.add(new Runnable() { public void run() { menuGoTo(); } });
        long[] introNow = Intro.get(introKey());
        labels.add(T.t("Skip intro") + ": " + (!Intro.on() ? T.t("Off") : introNow != null
                ? Net.fmtTime(introNow[0]) + " – " + Net.fmtTime(introNow[1]) + (Intro.auto() ? "  ·  " + T.t("automatic") : "")
                : T.t("not set for this series")));
        acts.add(new Runnable() { public void run() { menuIntro(); } });
        labels.add(T.t("Sleep timer: ") + sleepLabel());
        acts.add(new Runnable() { public void run() { menuSleep(); } });
        labels.add(T.t("Decoder & buffer"));
        acts.add(new Runnable() { public void run() { menuEngine(); } });
        if (queue.size() > 1) {
            labels.add(T.t("Playlist (") + (index + 1) + "/" + queue.size() + ")…");
            acts.add(new Runnable() { public void run() { menuQueue(); } });
            labels.add(T.t("Next item"));
            acts.add(new Runnable() { public void run() { next(); } });
            labels.add(T.t("Previous item"));
            acts.add(new Runnable() { public void run() { prev(); } });
        }
        if (torrentUsed && TorrentEngine.get(this).isActive()) {
            labels.add(T.t("Stop torrent and delete its data"));
            acts.add(new Runnable() { public void run() { TorrentEngine.get(PlayerActivity.this).stopAsync(); finish(); } });
        }
        labels.add((repeatMode() == 1 ? "🔂  " : "🔁  ") + T.t("Repeat: ") + repeatName());
        acts.add(new Runnable() { public void run() { command("repeat", "", ""); } });
        labels.add("🔀  " + T.t("Shuffle: ") + T.t(shuffleOn() ? "On" : "Off"));
        acts.add(new Runnable() { public void run() { command("shuffle", "", ""); } });
        if (!Ui.isTv(this)) {
            int rot = Store.getInt("rotate", 1);
            labels.add("🔄  " + T.t("Rotation: ") + T.t(rot == 0 ? "Auto" : rot == 2 ? "Portrait" : "Landscape"));
            acts.add(new Runnable() { public void run() { command("rotate", "", ""); } });
            labels.add("🔒  " + T.t("Lock screen"));
            acts.add(new Runnable() { public void run() { command("lock", "1", ""); } });
        }
        labels.add("🔖  " + T.t("Bookmark this scene"));
        acts.add(new Runnable() { public void run() { addBookmark(); } });
        if (current() != null && Store.bookmarks(current().u).length() > 0) {
            labels.add("🔖  " + T.t("Bookmarks") + " · " + Store.bookmarks(current().u).length());
            acts.add(new Runnable() { public void run() { menuBookmarks(); } });
        }
        labels.add("📸  " + T.t("Screenshot"));
        acts.add(new Runnable() { public void run() { screenshot(); } });
        labels.add("🎵  " + T.t("Audio only (picture off)") + ": " + T.t(audioOnly ? "On" : "Off"));
        acts.add(new Runnable() { public void run() { command("audioonly", audioOnly ? "0" : "1", ""); } });
        labels.add("🗣  " + T.t("Clear dialogue (quiet voices, loud music)") + ": " + dialogName(dialogLevel()));
        acts.add(new Runnable() { public void run() {
            String[] n = {dialogName(0), dialogName(1), dialogName(2), dialogName(3)};
            choose(T.t("Clear dialogue (quiet voices, loud music)"), n, dialogLevel(), new IntCb() {
                public void on(int i) { command("dialog", String.valueOf(i), ""); }
            });
        } });
        labels.add("📊  " + T.t("Volume levelling") + ": " + T.t(Store.getBool("level", false) ? "On" : "Off"));
        acts.add(new Runnable() { public void run() { command("level", Store.getBool("level", false) ? "0" : "1", ""); } });
        labels.add("🎞  " + T.t("Auto frame-rate (smooth 24p)") + ": " + T.t(Store.getBool("afr", false) ? "On" : "Off"));
        acts.add(new Runnable() { public void run() { command("afr", Store.getBool("afr", false) ? "0" : "1", ""); } });
        labels.add("🔍  " + T.t("Upscale to 4K") + ": " + T.t(UP_NAMES[Math.max(0, Math.min(3, upLevel()))])
                + (screenMaxHeight() > 0 && screenMaxHeight() < 2000 ? "  (" + T.t("needs a 4K TV") + ")" : up != null ? "  (" + T.t("on") + ")" : ""));
        acts.add(new Runnable() { public void run() {
            String[] n = {T.t("TV's own processor (recommended for most TVs)"), T.t("ZH Light — sharpen + smooth resize"),
                    T.t("ZH Balanced — sharpen + bicubic"), T.t("ZH Max — strongest detail")};
            choose(T.t("Upscale 1080p → 4K"), n, Math.max(0, Math.min(3, upLevel())), new IntCb() {
                public void on(int i) { command("upscale", String.valueOf(i), ""); }
            });
        } });
        labels.add("4K  " + T.t("4K / UHD mode") + ": " + T.t(uhdAuto() ? "Auto" : "Off") + (uhdActive ? "  (" + T.t("now 4K") + ")" : ""));
        acts.add(new Runnable() { public void run() { command("uhd", uhdAuto() ? "1" : "0", ""); } });
        labels.add("🔉  " + T.t("5.1 → 2.1 boost (louder 5.1 films on a soundbar)") + ": " + T.t(Store.getBool("mix51", false) ? "On" : "Off"));
        acts.add(new Runnable() { public void run() { command("mix51", Store.getBool("mix51", false) ? "0" : "1", ""); } });
        labels.add("🔊  " + T.t("Dolby / DTS to soundbar (passthrough)") + ": " + T.t(Store.getBool("spdif", false) ? "On" : "Off"));
        acts.add(new Runnable() { public void run() { command("spdif", Store.getBool("spdif", false) ? "0" : "1", ""); } });
        labels.add("☀  " + T.t("Brightness: ") + Store.getInt("bright", 100) + "%");
        acts.add(new Runnable() { public void run() {
            stepper(T.t("Brightness: "), Store.getInt("bright", 100), 5, 10, 150, 100, new Fmt() {
                public String f(float v) { return Math.round(v) + "%"; }
            }, new FloatCb() {
                public void on(float v) { brightPending = Math.round(v); handler.removeCallbacks(brightApply); handler.postDelayed(brightApply, 700); }
            });
        } });
        int qn = Store.getInt("quality", 0);
        labels.add("📶  " + T.t("Streaming quality: ") + (qn == 0 ? T.t("Best") : qn + "p"));
        acts.add(new Runnable() { public void run() {
            final int[] qs = {0, 1080, 720, 480, 360};
            String[] names = {T.t("Best"), "1080p", "720p", "480p", "360p (" + T.t("saves most data") + ")"};
            int sel = 0;
            for (int i = 0; i < qs.length; i++) if (qs[i] == Store.getInt("quality", 0)) sel = i;
            choose(T.t("Streaming quality: "), names, sel, new IntCb() { public void on(int i) { command("quality", String.valueOf(qs[i]), ""); } });
        } });
        labels.add("🏠  " + T.t("Go to Home"));
        acts.add(new Runnable() { public void run() { Ui.goHome(PlayerActivity.this, true); } });
        labels.add(T.t("Phone remote: http://") + Net.ip() + ":" + RemoteService.PORT);
        acts.add(new Runnable() { public void run() { osd("Open http://" + Net.ip() + ":" + RemoteService.PORT + " on your phone"); } });

        new UiDialog(this).setTitle(T.t("Options"))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        acts.get(w).run();
                    }
                }).show();
    }

    private void menuAudio() {
        final MediaPlayer.TrackDescription[] t = mp.getAudioTracks();
        if (t == null || t.length == 0) {
            osd(T.t("No audio tracks"));
            return;
        }
        String[] names = new String[t.length];
        int sel = -1;
        for (int i = 0; i < t.length; i++) {
            names[i] = niceName(t[i]);
            if (t[i].id == mp.getAudioTrack()) sel = i;
        }
        choose(T.t("Audio track"), names, sel, new IntCb() {
            public void on(int i) {
                command("audio", String.valueOf(t[i].id), "");
            }
        });
    }

    private void menuSubs() {
        final List<Integer> ids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        MediaPlayer.TrackDescription[] t = mp.getSpuTracks();
        boolean hasOff = false;
        if (t != null) for (MediaPlayer.TrackDescription d : t) if (d.id < 0) hasOff = true;
        if (!hasOff) {
            ids.add(-1);
            names.add(T.t("Off"));
        }
        int sel = -1;
        if (t != null) {
            for (MediaPlayer.TrackDescription d : t) {
                if (d.id == mp.getSpuTrack()) sel = ids.size();
                ids.add(d.id);
                names.add(niceName(d));
            }
        }
        if (sel < 0 && mp.getSpuTrack() < 0) sel = 0;
        final int extra = ids.size();
        names.add("🔎 " + T.t("Find subtitles online…"));
        names.add("⚙ " + T.t("Online subtitle settings (languages, API key)"));
        names.add(T.t("➕ Load a subtitle file from your phone…"));
        names.add(T.t("Subtitle delay…"));
        names.add(T.t("Subtitle style…"));
        choose(T.t("Subtitles"), names.toArray(new String[0]), sel, new IntCb() {
            public void on(int i) {
                if (i < extra) command("sub", String.valueOf(ids.get(i)), "");
                else if (i == extra) findSubsOnline();
                else if (i == extra + 1) subOnlineSettings();
                else if (i == extra + 2) new UiDialog(PlayerActivity.this).setTitle(T.t("Load subtitles"))
                        .setMessage("On your phone open\n\nhttp://" + Net.ip() + ":" + RemoteService.PORT
                                + "\n\nthen go to “Audio & Subs” and upload a .srt/.ass file or paste a subtitle link.")
                        .setPositiveButton(T.t("OK"), null).show();
                else if (i == extra + 3) menuSubDelay();
                else menuSubStyle();
            }
        });
    }

    private void findSubsOnline() {
        Store.Item it = current();
        final android.widget.EditText q = new android.widget.EditText(this);
        q.setSingleLine(true);
        q.setText(it == null ? "" : SubSearch.cleanTitle(it.t));
        new UiDialog(this).setTitle("🔎 " + T.t("Find subtitles online…")).setView(q)
                .setPositiveButton(T.t("Search"), (d, w) -> {
                    final String query = q.getText().toString().trim();
                    osd("🔎 …");
                    new Thread(() -> {
                        try {
                            final List<SubSearch.Hit> hits = SubSearch.search(query);
                            handler.post(() -> {
                                if (hits.isEmpty()) {
                                    osd(T.t("No subtitles found"));
                                    return;
                                }
                                String[] n = new String[hits.size()];
                                for (int k = 0; k < n.length; k++) n[k] = SubSearch.label(hits.get(k));
                                new UiDialog(this).setTitle(T.t("Subtitles") + " · " + hits.size())
                                        .setItems(n, (d2, w2) -> new Thread(() -> {
                                            try {
                                                final java.io.File f = SubSearch.download(this, hits.get(w2));
                                                handler.post(() -> command("subfile", f.getAbsolutePath(), ""));
                                            } catch (final Exception e) {
                                                handler.post(() -> osd(e.getMessage()));
                                            }
                                        }).start()).show();
                            });
                        } catch (final Exception e) {
                            handler.post(() -> osd(e.getMessage()));
                        }
                    }).start();
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void subOnlineSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), 0);
        TextView l1 = new ZhText(this);
        l1.setText(T.t("Languages (codes, comma separated): en, ta, hi, ml, te…"));
        final android.widget.EditText langs = new android.widget.EditText(this);
        langs.setText(SubSearch.langs());
        TextView l2 = new ZhText(this);
        l2.setText(T.t("OpenSubtitles API key (free at opensubtitles.com → API consumers). Optional."));
        final android.widget.EditText key = new android.widget.EditText(this);
        key.setText(Store.getStr("os_key", ""));
        box.addView(l1);
        box.addView(langs);
        box.addView(l2);
        box.addView(key);
        new UiDialog(this).setTitle("⚙ " + T.t("Online subtitle settings (languages, API key)")).setView(box)
                .setPositiveButton(T.t("Save"), (d, w) -> {
                    Store.putStr("sub_langs", langs.getText().toString().replace(" ", ""));
                    Store.putStr("os_key", key.getText().toString().trim());
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private void menuAspect() {
        choose(T.t("Aspect ratio"), ASPECT_NAMES, aspectIndex(), new IntCb() {
            public void on(int i) {
                command("aspect", ASPECT_VALUES[i], "");
            }
        });
    }

    private void menuFit() {
        choose(T.t("Picture fit"), FIT_NAMES, Store.getInt("fit", 0), new IntCb() {
            public void on(int i) {
                command("fit", String.valueOf(i), "");
            }
        });
    }

    private void menuZoom() {
        String[] names = new String[ZOOM_NAMES.length + 1];
        System.arraycopy(ZOOM_NAMES, 0, names, 0, ZOOM_NAMES.length);
        names[ZOOM_NAMES.length] = T.t("Custom…");
        int z = Store.getInt("zoom", 100), sel = -1;
        for (int i = 0; i < ZOOM_VALUES.length; i++) if (ZOOM_VALUES[i] == z) sel = i;
        choose(T.t("Zoom / crop to fill the screen"), names, sel, new IntCb() {
            public void on(int i) {
                if (i < ZOOM_VALUES.length) {
                    command("zoom", String.valueOf(ZOOM_VALUES[i]), "");
                    return;
                }
                stepper(T.t("Zoom"), Store.getInt("zoom", 100), 5, 50, 300, 100, new Fmt() {
                    public String f(float v) {
                        return Math.round(v) + "%";
                    }
                }, new FloatCb() {
                    public void on(float v) {
                        command("zoom", String.valueOf(Math.round(v)), "");
                    }
                });
            }
        });
    }

    private void menuVolume() {
        String[] names = new String[VOLS.length + 2];
        int sel = -1;
        for (int i = 0; i < VOLS.length; i++) {
            names[i] = VOLS[i] + "%" + (VOLS[i] > 100 ? T.t("  (boost)") : "");
            if (VOLS[i] == volume) sel = i;
        }
        names[VOLS.length] = muted ? T.t("Unmute") : T.t("Mute");
        names[VOLS.length + 1] = T.t("Custom…");
        choose("Volume / boost (up to 200%)", names, sel, new IntCb() {
            public void on(int i) {
                if (i < VOLS.length) command("vol", String.valueOf(VOLS[i]), "");
                else if (i == VOLS.length) command("mute", "", "");
                else stepper(T.t("Volume"), volume, 5, 0, 200, 100, new Fmt() {
                    public String f(float v) {
                        return Math.round(v) + "%";
                    }
                }, new FloatCb() {
                    public void on(float v) {
                        command("vol", String.valueOf(Math.round(v)), "");
                    }
                });
            }
        });
    }

    private void menuSpeed() {
        String[] names = new String[SPEEDS.length];
        int sel = -1;
        for (int i = 0; i < SPEEDS.length; i++) {
            names[i] = fmtRate(SPEEDS[i]);
            if (Math.abs(SPEEDS[i] - rate) < 0.01f) sel = i;
        }
        choose(T.t("Playback speed"), names, sel, new IntCb() {
            public void on(int i) {
                command("rate", String.valueOf(SPEEDS[i]), "");
            }
        });
    }

    private void menuAudioDelay() {
        stepper(T.t("Audio delay (fix lip-sync)"), Store.getInt("adelay", 0), 50, -10000, 10000, 0, new Fmt() {
            public String f(float v) {
                return fmtMs((long) v);
            }
        }, new FloatCb() {
            public void on(float v) {
                command("adelay", String.valueOf(Math.round(v)), "");
            }
        });
    }

    private void menuSubDelay() {
        stepper(T.t("Subtitle delay"), subDelayMs, 100, -60000, 60000, 0, new Fmt() {
            public String f(float v) {
                return fmtMs((long) v);
            }
        }, new FloatCb() {
            public void on(float v) {
                command("sdelay", String.valueOf(Math.round(v)), "");
            }
        });
    }

    private void menuSubStyle() {
        String[] items = {T.t("Size: ") + SUB_SIZE_NAMES[subSizeIndex()],
                T.t("Background box: ") + (Store.getBool("subbg", false) ? "On" : T.t("Off")),
                T.t("Text encoding: ") + ENC_NAMES[encIndex()]};
        new UiDialog(this).setTitle(T.t("Subtitle style"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) choose(T.t("Subtitle size"), SUB_SIZE_NAMES, subSizeIndex(), new IntCb() {
                            public void on(int i) {
                                command("subsize", String.valueOf(SUB_SIZES[i]), "");
                            }
                        });
                        else if (w == 1) command("subbg", Store.getBool("subbg", false) ? "0" : "1", "");
                        else choose(T.t("Subtitle text encoding"), ENC_NAMES, encIndex(), new IntCb() {
                            public void on(int i) {
                                command("subenc", ENC_VALUES[i], "");
                            }
                        });
                    }
                }).show();
    }

    private void menuSleep() {
        String[] names = new String[SLEEPS.length];
        for (int i = 0; i < SLEEPS.length; i++) {
            names[i] = SLEEPS[i] == 0 ? T.t("Off") : SLEEPS[i] < 0 ? T.t("At the end of this video") : SLEEPS[i] + T.t(" minutes");
        }
        choose(T.t("Sleep timer"), names, -1, new IntCb() {
            public void on(int i) {
                command("sleep", String.valueOf(SLEEPS[i]), "");
            }
        });
    }

    private void menuEngine() {
        String[] items = {T.t("Decoder: ") + (Store.getInt("hw", 0) == 1 ? T.t("Software (slower, most compatible)") : T.t("Hardware (auto)")),
                T.t("Network buffer: ") + Store.getInt("cache", 2000) / 1000f + " s"};
        new UiDialog(this).setTitle(T.t("Decoder & buffer"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            command("hw", Store.getInt("hw", 0) == 1 ? "0" : "1", "");
                        } else {
                            String[] n = new String[CACHES.length];
                            int sel = -1;
                            for (int i = 0; i < CACHES.length; i++) {
                                n[i] = (CACHES[i] / 1000f) + T.t(" seconds");
                                if (CACHES[i] == Store.getInt("cache", 2000)) sel = i;
                            }
                            choose(T.t("Network buffer (bigger = fewer stalls)"), n, sel, new IntCb() {
                                public void on(int i) {
                                    command("cache", String.valueOf(CACHES[i]), "");
                                }
                            });
                        }
                    }
                }).show();
    }

    /**
     * Channel / playlist list: logos, categories, ★ favourites, 🕘 recent, live search.
     * TV remote: type in the box, ▼ into the list, OK = play, long-press OK = ★ favourite.
     */
    private String chFilter = "";   // "" all, "★" favourites, "🕘" recent, else a category

    private void menuQueue() {
        if (queue.isEmpty()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(4), dp(16), 0);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final android.widget.EditText q = new android.widget.EditText(this);
        q.setHint("🔍 " + T.t("Type a channel name…"));
        q.setSingleLine(true);
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        top.addView(q, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button cat = Ui.button(this, "📂", true);
        top.addView(cat, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        box.addView(top);
        final android.widget.ListView lv = new android.widget.ListView(this);
        final List<Integer> idx = new ArrayList<>();
        final java.util.Set<String> favs = Store.favs();
        final List<String> recent = Store.recentChannels();
        final android.widget.BaseAdapter ad = new android.widget.BaseAdapter() {
            public int getCount() { return idx.size(); }
            public Object getItem(int p) { return queue.get(idx.get(p)); }
            public long getItemId(int p) { return idx.get(p); }
            public View getView(int p, View cv, ViewGroup parent) {
                LinearLayout row = (LinearLayout) cv;
                if (row == null) {
                    row = new LinearLayout(PlayerActivity.this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(8), dp(6), dp(8), dp(6));
                    android.widget.ImageView iv = new android.widget.ImageView(PlayerActivity.this);
                    iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                    row.addView(iv, new LinearLayout.LayoutParams(dp(56), dp(36)));
                    TextView tv = new ZhText(PlayerActivity.this);
                    tv.setTextSize(16);
                    tv.setSingleLine(true);
                    tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    tv.setPadding(dp(12), 0, 0, 0);
                    row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                    TextView g = new ZhText(PlayerActivity.this);
                    g.setTextSize(11);
                    g.setAlpha(0.6f);
                    row.addView(g);
                }
                int i = idx.get(p);
                Store.Item it = queue.get(i);
                ImageLoader.load((android.widget.ImageView) row.getChildAt(0), it.l);
                ((TextView) row.getChildAt(1)).setText((i == index ? "▶ " : "") + (favs.contains(it.u) ? "★ " : "")
                        + (i + 1) + ".  " + it.t);
                ((TextView) row.getChildAt(2)).setText(it.g);
                return row;
            }
        };
        lv.setAdapter(ad);
        box.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(dp(440), (int) (getResources().getDisplayMetrics().heightPixels * 0.62f))));
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            String ql = q.getText().toString().trim().toLowerCase(Locale.ROOT);
            idx.clear();
            int sel = -1;
            if ("🕘".equals(chFilter)) {
                for (String u : recent) {
                    for (int i = 0; i < queue.size(); i++) if (queue.get(i).u.equals(u)) { idx.add(i); break; }
                }
            } else {
                for (int i = 0; i < queue.size() && idx.size() < 4000; i++) {
                    Store.Item it = queue.get(i);
                    if ("★".equals(chFilter) && !favs.contains(it.u)) continue;
                    if (!chFilter.isEmpty() && !"★".equals(chFilter) && !chFilter.equals(it.g)) continue;
                    if (!ql.isEmpty() && !it.t.toLowerCase(Locale.ROOT).contains(ql)) continue;
                    if (i == index) sel = idx.size();
                    idx.add(i);
                }
            }
            cat.setText(chFilter.isEmpty() ? T.t("All") : "★".equals(chFilter) ? "★ " + T.t("Favourites")
                    : "🕘".equals(chFilter) ? T.t("Recent channels") : chFilter);
            cat.setCompoundDrawablesWithIntrinsicBounds(new UiKit.Icon(this, "folder-open", 18, 0xFFFFFFFF), null, null, null);
            ad.notifyDataSetChanged();
            if (sel >= 0) lv.setSelection(Math.max(0, sel - 3));
        };
        cat.setOnClickListener(v -> {
            java.util.LinkedHashMap<String, Integer> g = new java.util.LinkedHashMap<>();
            for (Store.Item it : queue) if (!it.g.isEmpty()) g.put(it.g, (g.containsKey(it.g) ? g.get(it.g) : 0) + 1);
            final List<String> keys = new ArrayList<>();
            List<String> names = new ArrayList<>();
            keys.add("");
            names.add("📺 " + T.t("All") + "  ·  " + queue.size());
            keys.add("★");
            names.add("★ " + T.t("Favourites") + "  ·  " + favs.size());
            keys.add("🕘");
            names.add("🕘 " + T.t("Recent channels"));
            List<java.util.Map.Entry<String, Integer>> es = new ArrayList<>(g.entrySet());
            java.util.Collections.sort(es, (x, y) -> y.getValue() - x.getValue());
            for (java.util.Map.Entry<String, Integer> e : es) {
                keys.add(e.getKey());
                names.add("📂 " + e.getKey() + "  ·  " + e.getValue());
            }
            new UiDialog(this).setTitle("📂 " + T.t("Categories"))
                    .setItems(names.toArray(new String[0]), (d, w) -> {
                        chFilter = keys.get(w);
                        rebuild[0].run();
                    }).show();
        });
        q.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a1, int b1, int d) { }
            public void onTextChanged(CharSequence c, int a1, int b1, int d) { }
            public void afterTextChanged(android.text.Editable e) {
                rebuild[0].run();
            }
        });
        rebuild[0].run();
        final AlertDialog d = new UiDialog(this)
                .setTitle(T.t("📺 Channels") + "  ·  " + queue.size())
                .setView(box).setNegativeButton(T.t("Close"), null).create();
        lv.setOnItemClickListener((p, v, pos, id) -> {
            d.dismiss();
            playIndex(idx.get(pos), true);
        });
        lv.setOnItemLongClickListener((p, v, pos, id) -> {
            Store.Item it = queue.get(idx.get(pos));
            boolean on = Store.toggleFav(it.u);
            if (on) favs.add(it.u);
            else favs.remove(it.u);
            osd(on ? "★ " + T.t("Added to favourites") : "☆ " + T.t("Removed from favourites"));
            ad.notifyDataSetChanged();
            return true;
        });
        q.setOnEditorActionListener((v, act, ev) -> {
            lv.requestFocus();
            return false;
        });
        d.show();
        lv.post(lv::requestFocus);
    }

    // ---- type a channel number on the remote (channel lists) ----
    private final StringBuilder numBuf = new StringBuilder();
    private final Runnable numGo = new Runnable() {
        public void run() {
            try {
                int n = Integer.parseInt(numBuf.toString());
                if (n >= 1 && n <= queue.size()) playIndex(n - 1, true);
                else osd(T.t("No channel found"));
            } catch (Exception ignored) {
            }
            numBuf.setLength(0);
        }
    };

    static String[] eqLabels() {
        float[] f = BAND_FREQS != null ? BAND_FREQS : DEFAULT_FREQS;
        int n = Math.min(Store.EQ_BANDS, f.length);
        String[] l = new String[n + 1];
        l[0] = "Pre";
        for (int i = 0; i < n; i++) l[i + 1] = freqLabel(f[i]).replace(" Hz", "").replace(" kHz", "k");
        return l;
    }

    static float[] eqValues() {
        float[] b = Store.getBands();
        float[] f = BAND_FREQS != null ? BAND_FREQS : DEFAULT_FREQS;
        int n = Math.min(Store.EQ_BANDS, f.length);
        float[] v = new float[n + 1];
        v[0] = Store.getFloat("eq_preamp", 0f);
        System.arraycopy(b, 0, v, 1, n);
        return v;
    }

    /** Equalizer: vertical bands (◀ ▶ choose, ▲ ▼ change; drag up/down on touch), presets, on/off. */
    private void menuEq() {
        loadEqInfo();
        final String[] presets = PRESETS != null ? PRESETS : DEFAULT_PRESETS;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(6), dp(20), 0);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final CheckBox on = new ZhCheck(this);
        on.setText("On");
        on.setTextSize(17);
        on.setChecked(Store.getBool("eq_on", false));
        on.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean c) {
                command("eq_on", c ? "1" : "0", "");
            }
        });
        top.addView(on, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button preset = Ui.button(this, T.t("Preset: ") + eqPresetName(), true);
        top.addView(preset);
        final Button reset = Ui.button(this, T.t("Reset"), false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(dp(8), 0, 0, 0);
        top.addView(reset, rlp);
        box.addView(top);

        final EqView eq = new EqView(this);
        eq.setBands(eqLabels(), eqValues());
        eq.setListener(new EqView.Listener() {
            public void onBand(int i, float db) {
                if (i == 0) command("eq_preamp", String.valueOf(db), "");
                else command("eq_band", String.valueOf(db), String.valueOf(i - 1));
                on.setChecked(true);
                preset.setText(T.t("Preset: ") + eqPresetName());
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(250));
        elp.setMargins(0, dp(12), 0, 0);
        box.addView(eq, elp);
        TextView hint = new ZhText(this);
        hint.setText(T.t("◀ ▶ choose band   ·   ▲ ▼ change level   ·   touch: drag up / down"));
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint);

        preset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                choose(T.t("Equalizer preset"), presets, Store.getInt("eq_preset", -1), new IntCb() {
                    public void on(int i) {
                        loadPreset(i);
                        on.setChecked(true);
                        preset.setText(T.t("Preset: ") + eqPresetName());
                        eq.setValues(eqValues());
                    }
                });
            }
        });
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                command("eq_reset", "", "");
                preset.setText(T.t("Preset: ") + eqPresetName());
                eq.setValues(eqValues());
            }
        });
        new UiDialog(this).setTitle(T.t("🎚  Equalizer")).setView(box).setPositiveButton(T.t("Done"), null).show();
        eq.post(new Runnable() {
            public void run() {
                eq.requestFocus();
            }
        });
    }

    // =====================================================================
    // Commands (from the TV menus and the phone remote)
    // =====================================================================

    /** Stores a setting. Works even when nothing is playing. Returns a message, or null if not a setting. */
    public static String applySetting(String c, String v, String b) {
        try {
            switch (c) {
                case "introon":
                    Store.putBool("intro_on", "1".equals(v));
                    return T.t("Skip intro") + ": " + T.t("1".equals(v) ? "On" : "Off");
                case "introauto":
                    Store.putBool("intro_auto", "1".equals(v));
                    return T.t("Skip intro automatically") + ": " + T.t("1".equals(v) ? "On" : "Off");
                case "vol": {
                    int x = Math.max(0, Math.min(200, Math.round(Float.parseFloat(v))));
                    Store.putInt("vol", x);
                    return "Volume " + x + "%";
                }
                case "aspect":
                    for (int i = 0; i < ASPECT_VALUES.length; i++) {
                        if (ASPECT_VALUES[i].equals(v)) {
                            Store.putStr("aspect", v);
                            return T.t("Aspect ratio: ") + ASPECT_NAMES[i];
                        }
                    }
                    return "Unknown aspect ratio";
                case "fit": {
                    int f = Math.max(0, Math.min(FIT_NAMES.length - 1, Integer.parseInt(v)));
                    Store.putInt("fit", f);
                    return FIT_NAMES[f];
                }
                case "zoom": {
                    int z = Math.max(50, Math.min(300, Math.round(Float.parseFloat(v))));
                    Store.putInt("zoom", z);
                    return "Zoom " + z + "%";
                }
                case "eq_on":
                    Store.putBool("eq_on", "1".equals(v) || "true".equals(v));
                    return "Equalizer " + (Store.getBool("eq_on", false) ? "on" : "off");
                case "eq_preset": {
                    int p = Integer.parseInt(v);
                    Store.putInt("eq_preset", p);
                    Store.putBool("eq_on", true);
                    Store.putBool("eq_pending", true);
                    return "Equalizer preset set";
                }
                case "eq_band": {
                    int band = Integer.parseInt(b);
                    float[] bands = Store.getBands();
                    if (band < 0 || band >= bands.length) return "Bad band";
                    bands[band] = Math.max(-20f, Math.min(20f, Float.parseFloat(v)));
                    Store.putBands(bands);
                    Store.putInt("eq_preset", -1);
                    Store.putBool("eq_on", true);
                    Store.putBool("eq_pending", false);
                    return "Band " + (band + 1) + ": " + fmtDb(bands[band]);
                }
                case "eq_preamp": {
                    float x = Math.max(-20f, Math.min(20f, Float.parseFloat(v)));
                    Store.putFloat("eq_preamp", x);
                    Store.putInt("eq_preset", -1);
                    Store.putBool("eq_on", true);
                    Store.putBool("eq_pending", false);
                    return "Preamp " + fmtDb(x);
                }
                case "eq_reset":
                    Store.putBands(new float[Store.EQ_BANDS]);
                    Store.putFloat("eq_preamp", 0f);
                    Store.putInt("eq_preset", 0);
                    Store.putBool("eq_pending", false);
                    return "Equalizer reset";
                case "subsize":
                    Store.putInt("subsize", Integer.parseInt(v));
                    return "Subtitle size changed";
                case "subbg":
                    Store.putBool("subbg", "1".equals(v) || "true".equals(v));
                    return "Subtitle background " + (Store.getBool("subbg", false) ? "on" : "off");
                case "subenc":
                    Store.putStr("subenc", v);
                    return "Subtitle encoding: " + (v.isEmpty() ? "automatic" : v);
                case "hw":
                    Store.putInt("hw", "1".equals(v) ? 1 : 0);
                    return T.t("Decoder: ") + ("1".equals(v) ? "software" : "hardware");
                case "cache":
                    Store.putInt("cache", Math.max(300, Math.min(60000, Integer.parseInt(v))));
                    return "Network buffer " + Store.getInt("cache", 2000) / 1000f + " s";
                case "adelay":
                    Store.putInt("adelay", Math.max(-30000, Math.min(30000, Math.round(Float.parseFloat(v)))));
                    return "Audio delay " + fmtMs(Store.getInt("adelay", 0));
                case "dialog": {
                    int dv = Math.max(0, Math.min(3, Integer.parseInt(v)));
                    Store.putInt("dialog", dv);
                    Store.putBool("night", dv > 0);
                    return "🗣 " + T.t("Clear dialogue (quiet voices, loud music)") + ": " + dialogName(dv);
                }
                case "night":
                    Store.putInt("dialog", "1".equals(v) || "true".equals(v) ? 2 : 0);
                    Store.putBool("night", dialogLevel() > 0);
                    return "🗣 " + T.t("Clear dialogue (quiet voices, loud music)") + ": " + dialogName(dialogLevel());
                case "upscale": {
                    int ul = Math.max(0, Math.min(3, Integer.parseInt(v.trim())));
                    Store.putInt("upscale", ul);
                    upGaveUp = false;
                    return "🔍 " + T.t("Upscale to 4K") + ": " + T.t(UP_NAMES[ul]);
                }
                case "uhd":
                    Store.putInt("uhd", "1".equals(v) ? 1 : 0);
                    return "4K / UHD mode: " + T.t(uhdAuto() ? "Auto" : "Off");
                case "spdif":
                    Store.putBool("spdif", "1".equals(v) || "true".equals(v));
                    if (Store.getBool("spdif", false)) Store.putBool("mix51", false);      // the two exclude each other
                    return T.t("Dolby / DTS to soundbar (passthrough)") + ": " + T.t(Store.getBool("spdif", false) ? "On" : "Off");
                case "mix51":
                    Store.putBool("mix51", "1".equals(v) || "true".equals(v));
                    if (Store.getBool("mix51", false)) Store.putBool("spdif", false);      // passthrough would skip the mix
                    return T.t("5.1 → 2.1 boost") + ": " + T.t(Store.getBool("mix51", false) ? "On" : "Off");
                case "level":
                case "afr":
                    Store.putBool(c, "1".equals(v) || "true".equals(v));
                    return T.t(c.equals("night") ? "Night mode (softer loud scenes)" : c.equals("level") ? "Volume levelling"
                            : "Auto frame-rate (smooth 24p)") + ": " + T.t(Store.getBool(c, false) ? "On" : "Off");
                case "bright": {
                    int bv = Math.max(10, Math.min(150, Math.round(Float.parseFloat(v))));
                    Store.putInt("bright", bv);
                    return "☀ " + bv + "%";
                }
                case "quality": {
                    int qv = Integer.parseInt(v);
                    Store.putInt("quality", qv);
                    return T.t("Streaming quality: ") + (qv == 0 ? T.t("Best") : qv + "p");
                }
                default:
                    return null;
            }
        } catch (Exception e) {
            return "Bad value";
        }
    }

    /** Runs a command on the TV (main thread). */
    public String command(String c, String v, String b) {
        if (mp == null) return "Player is not ready";
        String setting = applySetting(c, v, b);
        String msg = setting;
        switch (c) {
            // ---- settings that need applying ----
            case "vol":
                volume = Store.getInt("vol", 100);
                muted = false;
                applyAudio();
                break;
            case "aspect":
                applyAspect();
                break;
            case "fit":
                applyFit();
                break;
            case "zoom":
                applyZoom();
                break;
            case "eq_on": case "eq_band": case "eq_preamp": case "eq_reset":
                applyEq();
                break;
            case "eq_preset":
                Store.putBool("eq_pending", false);
                loadPreset(Store.getInt("eq_preset", 0));
                msg = T.t("Equalizer: ") + eqPresetName();
                break;
            case "subsize": case "subbg": case "subenc": case "cache":
                restartEngine();
                break;
            case "hw":
                reloadCurrent();
                break;
            case "adelay":
                mp.setAudioDelay(Store.getInt("adelay", 0) * 1000L);
                break;
            case "dialog":
            case "night":
            case "level":
            case "spdif":
            case "mix51":
                restartEngine();
                break;
            case "upscale":
                if (up != null && wantUpscale()) {                     // other level: draw again with it
                    detachVideo();
                    attachVideo();
                    handler.postDelayed(this::applyFit, 300);
                } else switchVideoOutput();
                break;
            case "uhd": {                                              // continue where we are, the new way
                Store.Item ci = current();
                uhdRestarts = 1;
                if (ci != null && mp != null) startMedia(ci, Math.max(0, mp.getTime()), new ArrayList<>(addedSubs));
                break;
            }
            case "afr":
                applyAfr();
                break;
            case "audioonly":
                setAudioOnly("1".equals(v) || (v.isEmpty() && !audioOnly));
                msg = T.t("Audio only (picture off)") + ": " + T.t(audioOnly ? "On" : "Off");
                break;
            case "bmadd":
                addBookmark();
                msg = "";
                break;
            case "bmjump": {
                JSONArray bms = current() == null ? new JSONArray() : Store.bookmarks(current().u);
                int bi = Integer.parseInt(v);
                if (bi >= 0 && bi < bms.length()) seekTo(bms.optJSONObject(bi).optLong("t"));
                break;
            }
            case "screenshot":
                screenshot();
                msg = "";
                break;
            case "bright": {
                applyBrightnessLayer();
                switchVideoOutput();
                break;
            }
            case "quality":
                restartEngine();
                break;

            // ---- player actions ----
            case "toggle": {
                boolean was = mp.isPlaying();
                togglePause();
                msg = was ? "Paused" : "Playing";
                break;
            }
            case "play":
                mp.play();
                break;
            case "pause":
                mp.pause();
                break;
            case "stop":
                finish();
                msg = "Stopped";
                break;
            case "next":
                next();
                break;
            case "prev":
                prev();
                break;
            case "item":
                playIndex(Integer.parseInt(v), true);
                break;
            case "seek":
                seekTo(Long.parseLong(v));
                break;
            case "jump":
                seekBy(Long.parseLong(v));
                break;
            // ---- skip intro (per series) ----
            case "introon":
                Store.putBool("intro_on", "1".equals(v));
                msg = T.t("Skip intro") + ": " + T.t(Intro.on() ? "On" : "Off");
                if (!Intro.on() && chipMode == 1) {
                    chipMode = 0;
                    chip.setVisibility(View.GONE);
                }
                break;
            case "introauto":
                Store.putBool("intro_auto", "1".equals(v));
                msg = T.t("Skip intro automatically") + ": " + T.t(Intro.auto() ? "On" : "Off");
                break;
            case "introstart":
            case "introend": {
                String k = introKey();
                if (k.isEmpty()) {
                    msg = T.t("This doesn't look like a series episode — no intro here");
                    break;
                }
                if ("introstart".equals(c)) Intro.setStart(k, mp.getTime());
                else Intro.setEnd(k, mp.getTime());
                long[] in = Intro.get(k);
                skipDone = "introend".equals(c) || skipDone;
                msg = T.t("Intro for this series") + ": " + (in == null ? "—" : Net.fmtTime(in[0]) + " – " + Net.fmtTime(in[1]));
                break;
            }
            case "introclear":
                Intro.clear(introKey());
                msg = T.t("Intro forgotten for this series");
                break;
            case "mute":
                muted = !muted;
                applyAudio();
                msg = muted ? "Muted" : "Volume " + volume + "%";
                break;
            case "audio":
                mp.setAudioTrack(Integer.parseInt(v));
                msg = T.t("Audio: ") + trackName(mp.getAudioTracks(), Integer.parseInt(v));
                break;
            case "sub":
                mp.setSpuTrack(Integer.parseInt(v));
                msg = T.t("Subtitles: ") + (Integer.parseInt(v) < 0 ? T.t("Off") : trackName(mp.getSpuTracks(), Integer.parseInt(v)));
                break;
            case "sdelay":
                subDelayMs = Math.max(-600000, Math.min(600000, Math.round(Float.parseFloat(v))));
                mp.setSpuDelay(subDelayMs * 1000);
                msg = "Subtitle delay " + fmtMs(subDelayMs);
                break;
            case "rate":
                rate = Math.max(0.25f, Math.min(4f, Float.parseFloat(v)));
                mp.setRate(rate);
                msg = "Speed " + fmtRate(rate);
                break;
            case "sleep": {
                int m = Integer.parseInt(v);
                sleepAfterItem = m < 0;
                sleepAt = m > 0 ? System.currentTimeMillis() + m * 60000L : 0;
                msg = T.t("Sleep timer: ") + sleepLabel();
                break;
            }
            case "subfile":
                addSubtitle(v, true);
                msg = T.t("Subtitle loaded");
                break;
            case "menu":
                showMenu();
                msg = "";
                break;
            case "repeat": {
                int rm = v.isEmpty() ? (repeatMode() + 1) % 3 : Math.max(0, Math.min(2, Integer.parseInt(v)));
                Store.putInt("repeat", rm);
                updateModeButtons();
                msg = T.t("Repeat: ") + repeatName();
                break;
            }
            case "shuffle":
                Store.putBool("shuffle", v.isEmpty() ? !shuffleOn() : "1".equals(v));
                updateModeButtons();
                msg = T.t("Shuffle: ") + T.t(shuffleOn() ? "On" : "Off");
                break;
            case "rotate": {
                int m = v.isEmpty() ? (Store.getInt("rotate", 1) + 1) % 3 : Integer.parseInt(v);
                Store.putInt("rotate", m);
                applyRotation();
                msg = T.t("Rotation: ") + T.t(m == 0 ? "Auto" : m == 2 ? "Portrait" : "Landscape");
                break;
            }
            case "lock":
                locked = "1".equals(v);
                if (locked) {
                    hideOverlayNow();
                    flashUnlock();
                    msg = "";
                } else {
                    unlockBtn.setVisibility(View.GONE);
                    showOverlay();
                    msg = T.t("Unlocked");
                }
                break;
            case "osd":
                showOverlay();
                msg = "";
                break;
            default:
                if (setting == null) return "Unknown command";
        }
        if (msg != null && !msg.isEmpty()) osd(msg);
        return msg == null ? "" : msg;
    }

    public JSONArray searchQueue(String query) throws Exception {
        String ql = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        JSONArray a = new JSONArray();
        for (int i = 0; i < queue.size() && a.length() < 200; i++) {
            if (!ql.isEmpty() && !queue.get(i).t.toLowerCase(Locale.ROOT).contains(ql)) continue;
            a.put(new JSONObject().put("i", i).put("t", queue.get(i).t).put("cur", i == index));
        }
        return a;
    }

    public List<Store.Item> queueCopy() {
        return new ArrayList<>(queue);
    }

    public void enqueue(Store.Item it) {
        queue.add(it);
        osd("Added to queue: " + it.t);
    }

    // =====================================================================
    // State for the phone page
    // =====================================================================
    public JSONObject state() throws Exception {
        JSONObject o = new JSONObject();
        o.put("player", mp != null);
        if (mp == null) return o;
        Store.Item it = current();
        o.put("title", it == null ? "" : it.t);
        o.put("idx", index);
        o.put("count", queue.size());
        o.put("pos", Math.max(0, mp.getTime()));
        o.put("len", Math.max(0, mp.getLength()));
        o.put("playing", mp.isPlaying());
        o.put("seekable", mp.isSeekable());
        o.put("vol", volume);
        o.put("muted", muted);
        o.put("rate", Math.round(rate * 100) / 100.0);
        o.put("sdelay", subDelayMs);
        o.put("audio", tracksJson(mp.getAudioTracks(), false));
        o.put("audioSel", mp.getAudioTrack());
        o.put("subs", tracksJson(mp.getSpuTracks(), true));
        o.put("subSel", mp.getSpuTrack());
        o.put("sleep", sleepLabel());
        o.put("audioOnly", audioOnly);
        o.put("bookmarks", it == null ? new JSONArray() : Store.bookmarks(it.u));
        o.put("repeat", repeatMode());
        o.put("shuffle", shuffleOn());
        o.put("loading", loadingView.getVisibility() == View.VISIBLE ? loadingView.getText().toString() : "");
        JSONArray q = new JSONArray();
        int qs = Math.max(0, Math.min(index - 50, queue.size() - 200));
        for (int i = qs; i < queue.size() && i < qs + 200; i++) q.put(queue.get(i).t);
        o.put("queue", q);
        o.put("qstart", qs);
        return o;
    }

    /** Settings that the phone page shows even when nothing plays. */
    public static void putSettings(JSONObject o) throws Exception {
        if (!o.has("vol")) o.put("vol", Store.getInt("vol", 100));
        o.put("aspect", Store.getStr("aspect", ""));
        o.put("fit", Store.getInt("fit", 0));
        o.put("zoom", Store.getInt("zoom", 100));
        o.put("subsize", Store.getInt("subsize", 16));
        o.put("subbg", Store.getBool("subbg", false));
        o.put("subenc", Store.getStr("subenc", ""));
        o.put("hw", Store.getInt("hw", 0));
        o.put("cache", Store.getInt("cache", 2000));
        o.put("adelay", Store.getInt("adelay", 0));
        o.put("bright", Store.getInt("bright", 100));
        o.put("night", dialogLevel() > 0);
        o.put("dialog", dialogLevel());
        o.put("level", Store.getBool("level", false));
        o.put("afr", Store.getBool("afr", false));
        o.put("uhd", uhdAuto());
        o.put("upscale", upLevel());
        o.put("spdif", Store.getBool("spdif", false));
        o.put("mix51", Store.getBool("mix51", false));
        o.put("quality", Store.getInt("quality", 0));
        JSONObject eq = new JSONObject();
        eq.put("on", Store.getBool("eq_on", false));
        eq.put("preset", Store.getInt("eq_preset", -1));
        eq.put("preamp", Math.round(Store.getFloat("eq_preamp", 0f) * 10) / 10.0);
        JSONArray bands = new JSONArray();
        float[] b = Store.getBands();
        float[] f = BAND_FREQS != null ? BAND_FREQS : DEFAULT_FREQS;
        for (int i = 0; i < b.length && i < f.length; i++) {
            bands.put(new JSONObject().put("f", freqLabel(f[i])).put("v", Math.round(b[i] * 10) / 10.0));
        }
        eq.put("bands", bands);
        o.put("eq", eq);
    }

    public static JSONObject optionsJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("aspects", pairs(ASPECT_VALUES, ASPECT_NAMES));
        String[] fitVals = new String[FIT_NAMES.length];
        for (int i = 0; i < fitVals.length; i++) fitVals[i] = String.valueOf(i);
        o.put("fits", pairs(fitVals, FIT_NAMES));
        String[] z = new String[ZOOM_VALUES.length];
        for (int i = 0; i < z.length; i++) z[i] = String.valueOf(ZOOM_VALUES[i]);
        o.put("zooms", pairs(z, ZOOM_NAMES));
        String[] ss = new String[SUB_SIZES.length];
        for (int i = 0; i < ss.length; i++) ss[i] = String.valueOf(SUB_SIZES[i]);
        o.put("subsizes", pairs(ss, SUB_SIZE_NAMES));
        o.put("encs", pairs(ENC_VALUES, ENC_NAMES));
        JSONArray sp = new JSONArray();
        for (float s : SPEEDS) sp.put(Math.round(s * 100) / 100.0);
        o.put("speeds", sp);
        JSONArray ca = new JSONArray();
        for (int c : CACHES) ca.put(c);
        o.put("caches", ca);
        JSONArray sl = new JSONArray();
        for (int s : SLEEPS) sl.put(s);
        o.put("sleeps", sl);
        String[] pr = PRESETS != null ? PRESETS : DEFAULT_PRESETS;
        o.put("presets", new JSONArray(java.util.Arrays.asList(pr)));
        o.put("palettes", new JSONArray(java.util.Arrays.asList(Palette.NAMES)));
        o.put("qualities", new JSONArray(java.util.Arrays.asList(0, 1080, 720, 480, 360)));
        return o;
    }

    private static JSONArray pairs(String[] vals, String[] names) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < vals.length; i++) {
            JSONArray p = new JSONArray();
            p.put(vals[i]);
            p.put(names[i]);
            a.put(p);
        }
        return a;
    }

    private static JSONArray tracksJson(MediaPlayer.TrackDescription[] t, boolean addOff) throws Exception {
        JSONArray a = new JSONArray();
        boolean hasOff = false;
        if (t != null) for (MediaPlayer.TrackDescription d : t) if (d.id < 0) hasOff = true;
        if (addOff && !hasOff) a.put(new JSONObject().put("id", -1).put("name", T.t("Off")));
        if (t != null) for (MediaPlayer.TrackDescription d : t) {
            a.put(new JSONObject().put("id", d.id).put("name", niceName(d)));
        }
        return a;
    }

    // =====================================================================
    // Small helpers
    // =====================================================================
    private static String niceName(MediaPlayer.TrackDescription d) {
        if (d.id < 0) return T.t("Off");
        return d.name == null || d.name.isEmpty() ? "Track " + d.id : d.name;
    }

    private static String trackName(MediaPlayer.TrackDescription[] t, int id) {
        if (id < 0) return T.t("Off");
        if (t != null) for (MediaPlayer.TrackDescription d : t) if (d.id == id) return niceName(d);
        return "—";
    }

    private int aspectIndex() {
        String a = Store.getStr("aspect", "");
        for (int i = 0; i < ASPECT_VALUES.length; i++) if (ASPECT_VALUES[i].equals(a)) return i;
        return 0;
    }

    private int subSizeIndex() {
        int s = Store.getInt("subsize", 16);
        for (int i = 0; i < SUB_SIZES.length; i++) if (SUB_SIZES[i] == s) return i;
        return 2;
    }

    private int encIndex() {
        String e = Store.getStr("subenc", "");
        for (int i = 0; i < ENC_VALUES.length; i++) if (ENC_VALUES[i].equals(e)) return i;
        return 0;
    }

    private String eqPresetName() {
        int p = Store.getInt("eq_preset", -1);
        String[] pr = PRESETS != null ? PRESETS : DEFAULT_PRESETS;
        return p >= 0 && p < pr.length ? pr[p] : "Custom";
    }

    private String eqLabel() {
        return Store.getBool("eq_on", false) ? eqPresetName() : T.t("Off");
    }

    private String sleepLabel() {
        if (sleepAfterItem) return "end of video";
        if (sleepAt <= 0) return T.t("Off");
        long left = Math.max(0, sleepAt - System.currentTimeMillis());
        return (left / 60000 + 1) + " min";
    }

    private static String fmtMs(long ms) {
        return (ms > 0 ? "+" : "") + String.format(Locale.US, "%.2f s", ms / 1000f);
    }

    private static String fmtRate(float r) {
        return String.format(Locale.US, "%.2fx", r).replace(".00x", ".0x");
    }

    static String fmtDb(float v) {
        return String.format(Locale.US, "%+.1f dB", v);
    }

    static String freqLabel(float f) {
        return f >= 1000 ? String.format(Locale.US, "%.0f kHz", f / 1000f) : Math.round(f) + " Hz";
    }
}
