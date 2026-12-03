package com.mytv.player;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * ZH Browser extras: translate the whole page, reader mode, read aloud, save page offline,
 * print / save as PDF, QR codes (scan & show), long screenshot.
 */
final class BrowserTools {
    private BrowserTools() {
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ================================================================== translate the whole page

    static final String[][] LANGS = {{"en", "English"}, {"ta", "தமிழ் Tamil"}, {"hi", "हिन्दी Hindi"}, {"te", "తెలుగు Telugu"},
            {"ml", "മലയാളം Malayalam"}, {"kn", "ಕನ್ನಡ Kannada"}, {"ar", "العربية Arabic"}, {"fr", "Français"}, {"de", "Deutsch"},
            {"es", "Español"}, {"ja", "日本語"}, {"ko", "한국어"}, {"zh-CN", "中文"}};

    static String translateLang() {
        String def = Locale.getDefault().getLanguage();
        return Store.getStr("b_tr_lang", def == null || def.isEmpty() ? "en" : def);
    }

    static void translatePage(Activity a, WebView w) {
        String u = w.getUrl();
        if (u == null || !u.startsWith("http")) {
            UiKit.makeToast(a, T.t("Open a web page first"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (u.contains("translate.goog") || u.contains("translate.google.")) {
            UiKit.makeToast(a, T.t("This page is already translated"), Toast.LENGTH_SHORT).show();
            return;
        }
        w.loadUrl("https://translate.google.com/translate?sl=auto&tl=" + translateLang() + "&u=" + Uri.encode(u));
        UiKit.makeToast(a, T.t("Translating the page…") + " (" + langName(translateLang()) + ")", Toast.LENGTH_SHORT).show();
    }

    static String langName(String code) {
        for (String[] l : LANGS) if (l[0].equalsIgnoreCase(code)) return l[1];
        return code;
    }

    // ================================================================== reader mode / read aloud: the article

    /** Finds the article on the page (the part with the most paragraph text) and cleans it. */
    private static final String EXTRACT_JS = "(function(){try{"
            + "function sc(e){var t=0,ps=e.querySelectorAll('p');for(var i=0;i<ps.length;i++)t+=(ps[i].innerText||'').length;return t;}"
            + "var cs=document.querySelectorAll('article,main,[role=main],section,div'),best=document.body,bs=-1;"
            + "for(var i=0;i<cs.length;i++){var s=sc(cs[i]);if(s<200)continue;var l=(cs[i].innerText||'').length;var d=s-(l-s)*0.3;if(d>bs){bs=d;best=cs[i];}}"
            + "var c=best.cloneNode(true);"
            + "c.querySelectorAll('script,style,noscript,iframe,form,nav,aside,footer,button,input,select,svg,video,audio,canvas,[aria-hidden=true],[role=navigation],[role=banner]').forEach(function(e){e.remove();});"
            + "c.querySelectorAll('*').forEach(function(e){['style','class','id','onclick','width','height','srcset','sizes'].forEach(function(k){e.removeAttribute(k);});});"
            + "c.querySelectorAll('img').forEach(function(im){var s=im.getAttribute('data-src')||im.getAttribute('data-lazy-src')||im.getAttribute('src');"
            + "if(s){try{im.setAttribute('src',new URL(s,location.href).href);}catch(x){}}else im.remove();});"
            + "c.querySelectorAll('a').forEach(function(a){if(a.href)a.setAttribute('href',a.href);});"
            + "var h1=document.querySelector('h1');"
            + "return JSON.stringify({t:(h1&&h1.innerText.length>5?h1.innerText:document.title)||'',h:c.innerHTML,x:(c.innerText||document.body.innerText||''),u:location.href,s:location.hostname});"
            + "}catch(e){return JSON.stringify({t:document.title,h:'',x:(document.body?document.body.innerText:''),u:location.href,s:location.hostname});}})()";

    interface Article {
        void got(JSONObject a);
    }

    static void article(WebView w, Article cb) {
        w.evaluateJavascript(EXTRACT_JS, r -> {
            try {
                Object v = new JSONTokener(r).nextValue();          // the result comes as a quoted string
                cb.got(new JSONObject(String.valueOf(v)));
            } catch (Exception e) {
                cb.got(null);
            }
        });
    }

    static void readerMode(final Activity a, final WebView w) {
        String u = w.getUrl();
        if (u == null || !u.startsWith("http")) {
            UiKit.makeToast(a, T.t("Open an article first"), Toast.LENGTH_SHORT).show();
            return;
        }
        article(w, j -> {
            if (j == null || j.optString("x").trim().length() < 300) {
                UiKit.makeToast(a, T.t("No article found on this page"), Toast.LENGTH_SHORT).show();
                return;
            }
            w.loadDataWithBaseURL(j.optString("u"), readerHtml(j), "text/html", "utf-8", j.optString("u"));
        });
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String readerHtml(JSONObject j) {
        int size = Store.getInt("b_reader_size", 19);
        String theme = Store.getStr("b_reader_theme", Ui.dark() ? "dark" : "light");
        int words = j.optString("x").split("\\s+").length;
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>" + esc(j.optString("t")) + "</title><style>"
                + "body{margin:0;font:" + size + "px/1.7 Georgia,'Noto Serif',serif;transition:background .2s}"
                + "body.light{background:#fbfaf7;color:#1d1b16}body.sepia{background:#f4ecd8;color:#3b2f1e}body.dark{background:#121214;color:#e6e3dc}"
                + "body.sans{font-family:system-ui,Roboto,sans-serif}"
                + ".bar{position:sticky;top:0;display:flex;gap:6px;flex-wrap:wrap;padding:8px 12px;background:inherit;border-bottom:1px solid rgba(128,128,128,.25)}"
                + ".bar button{font:600 14px system-ui;padding:7px 12px;border-radius:18px;border:1px solid rgba(128,128,128,.4);background:transparent;color:inherit}"
                + "main{max-width:720px;margin:0 auto;padding:16px 20px 80px}h1.t{font-size:1.5em;line-height:1.25;margin:.4em 0 .2em}"
                + ".m{opacity:.65;font:14px system-ui;margin-bottom:1.4em}img{max-width:100%;height:auto;border-radius:8px}"
                + "a{color:#7c5cff}pre,code{white-space:pre-wrap;font-size:.85em}blockquote{border-left:3px solid #7c5cff;margin:1em 0;padding-left:1em;opacity:.85}"
                + "</style></head><body class='" + theme + "'>"
                + "<div class=bar><button onclick=\"fs(-1)\">A−</button><button onclick=\"fs(1)\">A+</button>"
                + "<button onclick=\"th('light')\">☀</button><button onclick=\"th('sepia')\">📜</button><button onclick=\"th('dark')\">🌙</button>"
                + "<button onclick=\"document.body.classList.toggle('sans')\">Aa</button>"
                + "<button onclick=\"location.href=" + JSONObject.quote(j.optString("u")).replace("\"", "'") + "\">" + esc(T.t("Original page")) + "</button></div>"
                + "<main><h1 class=t>" + esc(j.optString("t")) + "</h1><div class=m>" + esc(j.optString("s")) + " · "
                + Math.max(1, words / 220) + " " + esc(T.t("min read")) + "</div>" + j.optString("h") + "</main>"
                + "<script>var z=" + size + ";function fs(d){z=Math.max(13,Math.min(34,z+d*2));document.body.style.fontSize=z+'px';}"
                + "function th(t){document.body.classList.remove('light','sepia','dark');document.body.classList.add(t);}</script>"
                + "</body></html>";
    }

    // ------------------------------------------------------------------ read aloud

    private static TextToSpeech tts;
    private static boolean ttsReady;
    private static List<String> chunks = new ArrayList<>();
    private static int chunkAt;
    private static float rate = 1f;
    private static boolean speaking;

    static void readAloud(final Activity a, WebView w) {
        article(w, j -> {
            String text = j == null ? "" : j.optString("x").trim();
            if (text.length() < 20) {
                UiKit.makeToast(a, T.t("Nothing to read on this page"), Toast.LENGTH_SHORT).show();
                return;
            }
            String title = j.optString("t");
            chunks = split((title.isEmpty() ? "" : title + ".\n") + text);
            chunkAt = 0;
            startTts(a.getApplicationContext(), text);
            controls(a);
        });
    }

    /** Sentences, joined into pieces Android's voice can take (< 3500 characters). */
    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String s : text.split("(?<=[.!?।…])\\s+|\\n+")) {
            if (s.trim().isEmpty()) continue;
            if (cur.length() + s.length() > 400) {
                if (cur.length() > 0) out.add(cur.toString());
                cur.setLength(0);
            }
            while (s.length() > 3500) {
                out.add(s.substring(0, 3500));
                s = s.substring(3500);
            }
            cur.append(s).append(' ');
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static void startTts(final Context c, final String sample) {
        if (tts != null && ttsReady) {
            speakFrom(chunkAt);
            return;
        }
        tts = new TextToSpeech(c, st -> {
            ttsReady = st == TextToSpeech.SUCCESS;
            if (!ttsReady) {
                MAIN.post(() -> UiKit.makeToast(c, T.t("No text-to-speech voice on this device"), Toast.LENGTH_LONG).show());
                return;
            }
            Locale l = sample.matches("(?s).*[\\u0B80-\\u0BFF].*") ? new Locale("ta", "IN")
                    : sample.matches("(?s).*[\\u0900-\\u097F].*") ? new Locale("hi", "IN") : Locale.getDefault();
            if (tts.isLanguageAvailable(l) >= TextToSpeech.LANG_AVAILABLE) tts.setLanguage(l);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                public void onStart(String id) {
                }

                public void onDone(String id) {
                    try {
                        chunkAt = Integer.parseInt(id) + 1;
                    } catch (Exception ignored) {
                    }
                    if (chunkAt >= chunks.size()) speaking = false;
                }

                public void onError(String id) {
                }
            });
            speakFrom(chunkAt);
        });
    }

    private static void speakFrom(int i) {
        if (tts == null) return;
        tts.stop();
        tts.setSpeechRate(rate);
        speaking = true;
        for (int k = i; k < chunks.size(); k++) {
            if (Build.VERSION.SDK_INT >= 21) tts.speak(chunks.get(k), TextToSpeech.QUEUE_ADD, null, String.valueOf(k));
        }
    }

    private static void controls(final Activity a) {
        final String[] items = {"⏸  " + T.t("Pause"), "▶  " + T.t("Resume"), "⏮  " + T.t("From the start"),
                "⚡  " + T.t("Speed") + ": " + rate + "×", "⏹  " + T.t("Stop")};
        new UiDialog(a).setTitle("🔊 " + T.t("Read aloud") + "  ·  " + Math.min(chunkAt + 1, chunks.size()) + "/" + chunks.size())
                .setItems(items, (d, w) -> {
                    if (tts == null) return;
                    switch (w) {
                        case 0:
                            tts.stop();
                            speaking = false;
                            controls(a);
                            break;
                        case 1:
                            speakFrom(chunkAt);
                            controls(a);
                            break;
                        case 2:
                            chunkAt = 0;
                            speakFrom(0);
                            controls(a);
                            break;
                        case 3:
                            final float[] rs = {0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
                            String[] n = new String[rs.length];
                            for (int i = 0; i < rs.length; i++) n[i] = rs[i] + "×";
                            new UiDialog(a).setTitle(T.t("Speed")).setItems(n, (d2, i) -> {
                                rate = rs[i];
                                if (speaking) speakFrom(chunkAt);
                                controls(a);
                            }).show();
                            break;
                        default:
                            stopAloud();
                    }
                }).setNegativeButton(T.t("Hide (keeps reading)"), null).show();
    }

    static boolean reading() {
        return speaking;
    }

    static void openControls(Activity a) {
        if (tts != null) controls(a);
    }

    static void stopAloud() {
        speaking = false;
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignored) {
            }
        }
        tts = null;
        ttsReady = false;
    }

    // ================================================================== save page offline

    static File offlineDir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "offline");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    static void savePage(final Activity a, WebView w) {
        String u = w.getUrl();
        if (u == null || !u.startsWith("http")) {
            UiKit.makeToast(a, T.t("Open a web page first"), Toast.LENGTH_SHORT).show();
            return;
        }
        String title = w.getTitle() == null || w.getTitle().isEmpty() ? BrowserData.host(u) : w.getTitle();
        String name = title.replaceAll("[\\\\/:*?\"<>|\\n\\r]", "_");
        if (name.length() > 70) name = name.substring(0, 70);
        final File f = new File(offlineDir(a), name + " · " + System.currentTimeMillis() / 1000 + ".mht");
        w.saveWebArchive(f.getAbsolutePath(), false, path -> UiKit.makeToast(a, path != null
                ? "✅ " + T.t("Saved for offline reading") + " — " + T.t("Menu → Saved pages")
                : T.t("Couldn't save this page"), Toast.LENGTH_LONG).show());
    }

    interface Open {
        void url(String u);
    }

    static void savedPages(final Activity a, final Open open) {
        File[] fs = offlineDir(a).listFiles();
        if (fs == null || fs.length == 0) {
            UiKit.makeToast(a, T.t("No saved pages yet — Menu → Save page offline"), Toast.LENGTH_LONG).show();
            return;
        }
        Arrays.sort(fs, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        final File[] files = fs;
        String[] n = new String[fs.length];
        for (int i = 0; i < fs.length; i++) {
            String s = fs[i].getName().replaceAll(" · \\d+\\.mht$", "").replaceAll("\\.mht$", "");
            n[i] = "📄 " + s + "  ·  " + TvInfo.gb(fs[i].length());
        }
        new UiDialog(a).setTitle(T.t("Saved pages")).setItems(n, (d, w) -> {
            final File f = files[w];
            new UiDialog(a).setTitle(n[w]).setItems(new String[]{T.t("Open"), T.t("Delete")}, (d2, w2) -> {
                if (w2 == 0) open.url("file://" + f.getAbsolutePath());
                else {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    savedPages(a, open);
                }
            }).show();
        }).setNegativeButton(T.t("Close"), null).show();
    }

    // ================================================================== print / save as PDF

    static void print(Activity a, WebView w) {
        try {
            android.print.PrintManager pm = (android.print.PrintManager) a.getSystemService(Context.PRINT_SERVICE);
            String job = (w.getTitle() == null || w.getTitle().isEmpty() ? "ZH Browser page" : w.getTitle());
            pm.print(job, w.createPrintDocumentAdapter(job), new android.print.PrintAttributes.Builder().build());
            UiKit.makeToast(a, T.t("Choose a printer — or \"Save as PDF\""), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            UiKit.makeToast(a, T.t("Printing isn't available on this device"), Toast.LENGTH_LONG).show();
        }
    }

    // ================================================================== QR codes

    /** Shows the page's link as a QR code (scan it with another phone). */
    static void showQr(Activity a, String url) {
        if (url == null || url.isEmpty()) return;
        try {
            final Bitmap b = QrCode.make(url, 600);                     // the app's QR maker (ZXing)
            if (b == null) throw new IllegalArgumentException("too long");
            ImageView iv = new ImageView(a);
            iv.setImageBitmap(b);
            iv.setAdjustViewBounds(true);
            int pad = Ui.dp(a, 16);
            iv.setPadding(pad, pad, pad, 0);
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.addView(iv, new LinearLayout.LayoutParams(Ui.dp(a, 260), Ui.dp(a, 260)));
            TextView t = Ui.text(a, 12, Ui.DIM, false);
            t.setText(url);
            t.setMaxLines(3);
            t.setPadding(pad, Ui.dp(a, 8), pad, 0);
            box.addView(t);
            new UiDialog(a).setTitle(T.t("Page QR code")).setView(box)
                    .setPositiveButton(T.t("Share"), (d, w) -> shareImage(a, b, "qr"))
                    .setNegativeButton(T.t("Close"), null).show();
        } catch (Throwable e) {
            UiKit.makeToast(a, T.t("This link is too long for a QR code"), Toast.LENGTH_SHORT).show();
        }
    }

    /** Scans a QR code with Google's scanner (no camera permission needed), else a scanner app. */
    static void scanQr(final Activity a, final Open open) {
        try {
            Class<?> sc = Class.forName("com.google.mlkit.vision.codescanner.GmsBarcodeScanning");
            Object scanner = sc.getMethod("getClient", Context.class).invoke(null, a);
            Object task = scanner.getClass().getMethod("startScan").invoke(scanner);
            Class<?> okL = Class.forName("com.google.android.gms.tasks.OnSuccessListener");
            Object ok = java.lang.reflect.Proxy.newProxyInstance(a.getClassLoader(), new Class[]{okL}, (p, m, args) -> {
                if ("onSuccess".equals(m.getName()) && args != null && args[0] != null) {
                    Object raw = args[0].getClass().getMethod("getRawValue").invoke(args[0]);
                    if (raw != null) MAIN.post(() -> scanned(a, String.valueOf(raw), open));
                }
                return null;
            });
            task.getClass().getMethod("addOnSuccessListener", okL).invoke(task, ok);
            Class<?> failL = Class.forName("com.google.android.gms.tasks.OnFailureListener");
            Object fail = java.lang.reflect.Proxy.newProxyInstance(a.getClassLoader(), new Class[]{failL}, (p, m, args) -> {
                if ("onFailure".equals(m.getName())) MAIN.post(() -> scanWithApp(a));
                return null;
            });
            task.getClass().getMethod("addOnFailureListener", failL).invoke(task, fail);
        } catch (Throwable t) {
            scanWithApp(a);
        }
    }

    private static void scanWithApp(Activity a) {
        try {
            a.startActivityForResult(new Intent("com.google.zxing.client.android.SCAN").putExtra("SCAN_MODE", "QR_CODE_MODE"), 75);
        } catch (Throwable t) {
            UiKit.makeToast(a, T.t("No QR scanner on this device (needs Google Play services or a scanner app)"), Toast.LENGTH_LONG).show();
        }
    }

    /** What a scan found: open a link, or show the text. */
    static void scanned(final Activity a, final String raw, final Open open) {
        if (raw.matches("(?i)^(https?://|www\\.).*")) {
            open.url(raw.startsWith("www.") ? "https://" + raw : raw);
            return;
        }
        new UiDialog(a).setTitle(T.t("QR code")).setMessage(raw)
                .setPositiveButton(T.t("Search the web"), (d, w) -> open.url(BrowserPrefs.searchUrl(raw)))
                .setNeutralButton(T.t("Copy"), (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("qr", raw));
                })
                .setNegativeButton(T.t("Close"), null).show();
    }

    // ================================================================== long screenshot

    /** The whole page as one tall picture: scrolls down a screen at a time and joins the pieces. */
    static void longScreenshot(final Activity a, final WebView w) {
        final int vw = w.getWidth(), vh = w.getHeight();
        @SuppressWarnings("deprecation") float scale = w.getScale();
        final int total = Math.max(vh, Math.round(w.getContentHeight() * scale));
        if (vw <= 0 || vh <= 0) return;
        final float s = Math.min(1f, 720f / vw);                       // 720 px wide is plenty
        final int outH = Math.min(Math.round(total * s), 14000);
        final int maxY = Math.round(outH / s);
        final Bitmap out;
        try {
            out = Bitmap.createBitmap(Math.round(vw * s), outH, Bitmap.Config.RGB_565);
        } catch (Throwable t) {
            UiKit.makeToast(a, T.t("The page is too long for this device's memory"), Toast.LENGTH_LONG).show();
            return;
        }
        final Canvas c = new Canvas(out);
        c.scale(s, s);
        final int startY = w.getScrollY();
        UiKit.makeToast(a, T.t("Taking a long screenshot… keep still"), Toast.LENGTH_SHORT).show();
        final int[] y = {0};
        MAIN.post(new Runnable() {
            public void run() {
                w.scrollTo(0, Math.min(y[0], Math.max(0, total - vh)));
                MAIN.postDelayed(() -> {
                    try {
                        w.draw(c);                                   // draws the part on screen at its place in the page
                    } catch (Throwable ignored) {
                    }
                    y[0] += vh;
                    if (y[0] < Math.min(total, maxY)) MAIN.post(this);
                    else {
                        w.scrollTo(0, startY);
                        saved(a, out);
                    }
                }, 350);
            }
        });
    }

    private static void saved(final Activity a, final Bitmap b) {
        final Uri u = saveImage(a, b, "ZH Browser " + System.currentTimeMillis() / 1000);
        if (u == null) {
            UiKit.makeToast(a, T.t("Couldn't save the screenshot"), Toast.LENGTH_LONG).show();
            return;
        }
        new UiDialog(a).setTitle("✅ " + T.t("Long screenshot saved"))
                .setMessage(T.t("In Pictures / ZH Play") + "  ·  " + b.getWidth() + " × " + b.getHeight())
                .setPositiveButton(T.t("Share"), (d, w) -> a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                        .setType("image/png").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), T.t("Share"))))
                .setNeutralButton(T.t("Open"), (d, w) -> {
                    try {
                        a.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    } catch (Throwable ignored) {
                    }
                })
                .setNegativeButton(T.t("Close"), null).show();
    }

    /** Saves a picture into Pictures/ZH Play (Android 10+: no permission needed). */
    static Uri saveImage(Context c, Bitmap b, String name) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name + ".png");
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ZH Play");
                Uri u = c.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (u == null) return null;
                try (OutputStream o = c.getContentResolver().openOutputStream(u)) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, o);
                }
                return u;
            }
            File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "ZH Play");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, name + ".png");
            try (OutputStream o = new java.io.FileOutputStream(f)) {
                b.compress(Bitmap.CompressFormat.PNG, 100, o);
            }
            return androidx.core.content.FileProvider.getUriForFile(c, c.getPackageName() + ".files", f);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void shareImage(Activity a, Bitmap b, String name) {
        Uri u = saveImage(a, b, name + " " + System.currentTimeMillis() / 1000);
        if (u != null) a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), T.t("Share")));
    }

    // ================================================================== page info / page source

    private static final String INFO_JS = "(function(){try{var r=performance.getEntriesByType('resource'),n=r.length,b=0,th={};"
            + "for(var i=0;i<r.length;i++){b+=r[i].transferSize||0;try{var h=new URL(r[i].name).hostname;if(h!=location.hostname)th[h]=1;}catch(x){}}"
            + "var nav=performance.getEntriesByType('navigation')[0];if(nav)b+=nav.transferSize||0;"
            + "return JSON.stringify({res:n,bytes:b,third:Object.keys(th).length,lang:document.documentElement.lang||'',"
            + "mod:document.lastModified||'',imgs:document.images.length,scripts:document.scripts.length,"
            + "load:nav?Math.round(nav.loadEventEnd||nav.domComplete||0):0,ls:(function(){try{return localStorage.length}catch(e){return 0}})()});"
            + "}catch(e){return '{}';}})()";

    interface Action {
        void run();
    }

    /** What is this page: secure or not, certificate, cookies, trackers blocked, size, scripts and passwords for the site. */
    static void pageInfo(final Activity a, final WebView w, final int blocked, final Action siteSettings, final Action source) {
        final String u = w.getUrl();
        if (u == null || !u.startsWith("http")) {
            UiKit.makeToast(a, T.t("Open a web page first"), Toast.LENGTH_SHORT).show();
            return;
        }
        w.evaluateJavascript(INFO_JS, r -> {
            JSONObject j;
            try {
                j = new JSONObject(String.valueOf(new JSONTokener(r).nextValue()));
            } catch (Exception e) {
                j = new JSONObject();
            }
            String host = BrowserData.host(u);
            StringBuilder b = new StringBuilder();
            boolean https = u.startsWith("https");
            b.append(https ? "🔒 " + T.t("Connection is secure (HTTPS)") : "⚠ " + T.t("Not secure — what you send here can be read"));
            android.net.http.SslCertificate c = w.getCertificate();
            if (c != null) {
                b.append("\n\n").append(T.t("Certificate")).append("\n  ").append(T.t("Issued to")).append(": ").append(cn(c.getIssuedTo()));
                b.append("\n  ").append(T.t("Issued by")).append(": ").append(cn(c.getIssuedBy()));
                java.text.DateFormat df = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM);
                if (c.getValidNotAfterDate() != null) b.append("\n  ").append(T.t("Valid until")).append(": ").append(df.format(c.getValidNotAfterDate()));
            }
            String ck = android.webkit.CookieManager.getInstance().getCookie(u);
            int cookies = ck == null || ck.trim().isEmpty() ? 0 : ck.split(";").length;
            b.append("\n\n").append(T.t("Cookies")).append(": ").append(cookies);
            b.append("\n").append(T.t("Ads & trackers blocked")).append(": ").append(blocked);
            if (j.optInt("res") > 0) {
                b.append("\n").append(T.t("Files loaded")).append(": ").append(j.optInt("res"));
                if (j.optLong("bytes") > 0) b.append("  (").append(TvInfo.gb(j.optLong("bytes"))).append(")");
                b.append("\n").append(T.t("Other sites used by this page")).append(": ").append(j.optInt("third"));
            }
            if (j.optInt("load") > 0) b.append("\n").append(T.t("Load time")).append(": ").append(String.format(Locale.US, "%.1f s", j.optInt("load") / 1000f));
            b.append("\n").append(T.t("Images")).append(": ").append(j.optInt("imgs")).append("   ").append(T.t("Scripts")).append(": ").append(j.optInt("scripts"));
            if (!j.optString("lang").isEmpty()) b.append("\n").append(T.t("Language")).append(": ").append(j.optString("lang"));
            if (!j.optString("mod").isEmpty()) b.append("\n").append(T.t("Last changed")).append(": ").append(j.optString("mod"));
            int us = BrowserScripts.countFor(host);
            if (us > 0) b.append("\n").append(T.t("Your user scripts running")).append(": ").append(us);
            int pw = BrowserPasswords.forHost(host).size();
            if (pw > 0) b.append("\n").append(T.t("Saved passwords")).append(": ").append(pw);
            b.append("\n\n").append(u);
            new UiDialog(a).setTitle(host).setMessage(b.toString())
                    .setPositiveButton(T.t("Site settings"), (d, k) -> siteSettings.run())
                    .setNeutralButton(T.t("Delete cookies"), (d, k) -> {
                        int n = deleteCookies(u);
                        UiKit.makeToast(a, n + " " + T.t("cookies deleted for") + " " + host, Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton(T.t("Page source"), (d, k) -> source.run()).show();
        });
    }

    private static String cn(android.net.http.SslCertificate.DName d) {
        if (d == null) return "-";
        String n = d.getCName();
        if (n == null || n.isEmpty()) n = d.getOName();
        return n == null || n.isEmpty() ? d.getDName() : n;
    }

    /** Ends every cookie this page can see (for its address and its parent domains). */
    static int deleteCookies(String url) {
        android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
        String ck = cm.getCookie(url);
        if (ck == null || ck.trim().isEmpty()) return 0;
        String host = BrowserData.host(url);
        List<String> domains = new ArrayList<>();
        String h = host;
        while (h.contains(".")) {
            domains.add(h);
            h = h.substring(h.indexOf('.') + 1);
        }
        int n = 0;
        for (String part : ck.split(";")) {
            String name = part.split("=", 2)[0].trim();
            if (name.isEmpty()) continue;
            n++;
            for (String path : new String[]{"/", ""}) {
                cm.setCookie(url, name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT" + (path.isEmpty() ? "" : "; Path=" + path));
                for (String dm : domains)
                    cm.setCookie(url, name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=." + dm + (path.isEmpty() ? "" : "; Path=" + path));
            }
        }
        cm.flush();
        return n;
    }

    /** The page's HTML, read-only, with line numbers off and wrapping on. Opens in the same tab (Back returns). */
    static void viewSource(final Activity a, final WebView w) {
        final String u = w.getUrl();
        if (u == null || !u.startsWith("http")) return;
        w.evaluateJavascript("'<!DOCTYPE html>\\n'+document.documentElement.outerHTML", r -> {
            String html;
            try {
                html = String.valueOf(new JSONTokener(r).nextValue());
            } catch (Exception e) {
                html = "";
            }
            if (html.length() > 1_500_000) html = html.substring(0, 1_500_000) + "\n…";
            String page = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                    + "<title>" + esc(T.t("Source") + ": " + BrowserData.host(u)) + "</title><style>body{margin:0;background:#16161a;color:#d6d6e0}"
                    + ".h{position:sticky;top:0;background:#24242c;padding:10px 12px;font:600 13px system-ui;color:#a99bff;word-break:break-all}"
                    + "pre{margin:0;padding:12px;font:12px/1.5 ui-monospace,monospace;white-space:pre-wrap;word-break:break-word}</style></head>"
                    + "<body><div class=h>view-source: " + esc(u) + "</div><pre>" + esc(html) + "</pre></body></html>";
            w.loadDataWithBaseURL("about:blank", page, "text/html", "utf-8", null);
        });
    }
}
