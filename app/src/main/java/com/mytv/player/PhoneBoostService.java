package com.mytv.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Build;
import android.os.IBinder;
import android.view.Surface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 🚀 Phone boost: the PHONE plays the movie for the TV.
 *   phone: reads the video (Seedr link, torrent, any link or file) → decodes it with its own video chip → enhances it
 *   on its graphics chip (crispness + colour) → re-encodes it as simple H.264 sized for the TV → streams it to the TV
 *   over home Wi-Fi. The TV only plays an easy stream (its video chip, little memory).
 *   LED strip: the phone also sends tiny pictures with their times, so the TV's LED strip follows exactly what's on
 *   screen (all effects, AI) — even when the TV's hardware decoder hides the picture.
 *
 * Every part has its own switch (phone remote → Phone boost): enhance, crispness, colour, LED pictures, quality.
 * Seek / pause from the phone's Phone boost screen.
 */
public class PhoneBoostService extends Service {
    private static final String CH = "zh_phone_boost";
    private static final int ID = 7342, PORT = 8790;
    static final int LED_W = 48, LED_H = 27, AI_W = 224, AI_H = 126;
    private static volatile Object[] aiJpeg;                   // {ms, jpeg} — the newest picture for the TV's LED AI

    // ------------------------------------------------------------------ settings (each its own switch)

    static boolean enhanceOn() {
        return Store.getBool("pb_enh", true);
    }

    /** 0 off · 1 low · 2 medium · 3 high. */
    static int sharp() {
        return Store.getInt("pb_sharp", 1);
    }

    /** VideoEnhance style index (0 = gentle, 1 = original …). */
    static int style() {
        return Store.getInt("pb_style", 0);
    }

    static boolean ledOn() {
        return Store.getBool("pb_led", true);
    }

    /** 0 = by the TV's profile · 720 · 1080. */
    static int quality() {
        return Store.getInt("pb_q", 0);
    }

    // ------------------------------------------------------------------ state (for the screen)

    static volatile boolean running;
    static volatile String status = "", title = "", url = "", error = "";
    static volatile long durationMs, posMs, startMs, tvPosMs = -1;
    static volatile int outW, outH, fps;
    private static volatile String sid = "";
    private static volatile Thread pipe;
    private static volatile boolean stopNow;
    private static ServerSocket server;
    private static final LinkedBlockingQueue<byte[]> QUEUE = new LinkedBlockingQueue<>(48);   // ~3 MB in flight
    private static final List<Object[]> LED = new ArrayList<>();                              // {ms, rgb bytes}
    private static volatile int tvRes = 1080;

    /** Start playing url on the TV through this phone (from ms). */
    static void play(Context c, String u, String t, long fromMs) {
        url = u;
        title = t == null ? "" : t;
        startMs = Math.max(0, fromMs);
        error = "";
        Intent i = new Intent(c, PhoneBoostService.class).setAction("play");
        starting = true;
        stopAsked = false;
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ex) {
            starting = false;
            error = T.t("Couldn't start") + ": " + ex.getMessage();
        }
    }

    private static volatile boolean starting, stopAsked;           // see onStartCommand

    static void seek(Context c, long ms) {
        if (url.isEmpty()) return;
        play(c, url, title, ms);
    }

    static void stop(Context c) {
        stopNow = true;
        if (starting) stopAsked = true;                            // stop after startForeground (else Android crashes the app)
        else c.stopService(new Intent(c, PhoneBoostService.class));
        final String ip = Store.getStr("last_tv", "");
        if (!ip.isEmpty()) new Thread(() -> {
            try {
                HashMap<String, String> q = new HashMap<>();
                q.put("c", "stop");
                q.put("v", "");
                TvClient.post(ip, "/cmd", q);
            } catch (Exception ignored) {
            }
        }).start();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    private Notification note(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm != null) nm.createNotificationChannel(new NotificationChannel(CH, "Phone boost", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CH);
        } else b = new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_media_play).setContentTitle(UiKit.noEmoji("🚀 " + T.t("Playing on the TV through this phone")))
                .setContentText(UiKit.noEmoji(text)).setOngoing(true).build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = note(title);
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
        } catch (Throwable t) {
            starting = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        starting = false;
        if (stopAsked) {
            stopAsked = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        startServer();
        restart();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopNow = true;
        running = false;
        if (pipe != null) pipe.interrupt();
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
        QUEUE.clear();
        status = T.t("Stopped");
        super.onDestroy();
    }

    /** A new session from startMs: the old pipeline stops, the TV is told to play the new stream. */
    private void restart() {
        stopNow = true;
        Thread old = pipe;
        if (old != null) {
            old.interrupt();
            try {
                old.join(3000);
            } catch (InterruptedException ignored) {
            }
        }
        QUEUE.clear();
        synchronized (LED) {
            LED.clear();
        }
        stopNow = false;
        sid = Long.toString(System.currentTimeMillis(), 36);
        final String mySid = sid;
        running = true;
        pipe = new Thread(() -> runPipeline(mySid), "zh-boost-pipe");
        pipe.start();
        new Thread(() -> tellTv(mySid), "zh-boost-tell").start();
        new Thread(() -> ledSender(mySid), "zh-boost-led").start();
    }

    // ------------------------------------------------------------------ talking to the TV

    private void tellTv(String mySid) {
        String ip = Store.getStr("last_tv", "");
        if (ip.isEmpty()) {
            error = T.t("Connect to the TV first");
            return;
        }
        try {                                                         // the TV's screen size (TV profile) → the stream size
            JSONObject st = TvClient.postDirect(ip, "/state", new HashMap<>());
            JSONObject enh = st.optJSONObject("enh");
            JSONObject tv = enh == null ? null : enh.optJSONObject("tv");
            if (tv != null) tvRes = tv.optInt("res", 1080);
        } catch (Exception ignored) {
        }
        try {
            Thread.sleep(900);                                        // let the first pictures be ready
        } catch (InterruptedException e) {
            return;
        }
        try {
            HashMap<String, String> q = new HashMap<>();
            q.put("url", "http://" + Net.ip() + ":" + PORT + "/zhboost/" + mySid + ".ts");
            q.put("title", "🚀 " + title);
            TvClient.post(ip, "/play", q);
            status = T.t("Playing on the TV");
        } catch (Exception e) {
            error = T.t("Can't reach the TV — same Wi-Fi?");
        }
        while (running && mySid.equals(sid) && !stopNow) {             // where the TV is (LED timing + not running too far ahead)
            try {
                JSONObject st = TvClient.postDirect(ip, "/state", new HashMap<>());
                tvPosMs = st.optLong("boostPos", -1);
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    /** Tiny pictures with their times → the TV's LED strip. */
    private void ledSender(String mySid) {
        String ip = Store.getStr("last_tv", "");
        if (ip.isEmpty()) return;
        HashMap<String, String> q = new HashMap<>();
        while (running && mySid.equals(sid) && !stopNow) {
            try {
                Thread.sleep(400);
                if (!ledOn()) continue;
                List<Object[]> batch;
                synchronized (LED) {
                    if (LED.isEmpty()) continue;
                    batch = new ArrayList<>(LED);
                    LED.clear();
                }
                JSONArray a = new JSONArray();
                for (Object[] f : batch)
                    a.put(new JSONObject().put("t", f[0]).put("px", android.util.Base64.encodeToString((byte[]) f[1], android.util.Base64.NO_WRAP)));
                q.clear();
                q.put("sid", mySid);
                q.put("w", String.valueOf(LED_W));
                q.put("h", String.valueOf(LED_H));
                q.put("frames", a.toString());
                Object[] aj = aiJpeg;
                aiJpeg = null;
                if (aj != null) {
                    q.put("ait", String.valueOf(aj[0]));
                    q.put("ai", android.util.Base64.encodeToString((byte[]) aj[1], android.util.Base64.NO_WRAP));
                }
                TvClient.postDirect(ip, "/boostframes", q);
            } catch (InterruptedException e) {
                return;
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ the stream server (the TV reads from here)

    private static void startServer() {
        if (server != null && !server.isClosed()) return;
        try {
            server = new ServerSocket(PORT);
        } catch (IOException e) {
            error = T.t("Can't open the stream port") + " " + PORT;
            return;
        }
        final ServerSocket ss = server;
        new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    final Socket s = ss.accept();
                    new Thread(() -> serve(s), "zh-boost-http").start();
                } catch (IOException e) {
                    return;
                }
            }
        }, "zh-boost-server").start();
    }

    private static volatile Socket client;

    private static void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            StringBuilder req = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {                             // the request line + headers
                req.append((char) c);
                if (req.length() > 8192 || req.toString().endsWith("\r\n\r\n")) break;
            }
            String line = req.toString().split("\r\n", 2)[0];
            OutputStream o = s.getOutputStream();
            String want = "/zhboost/" + sid + ".ts";
            if (!line.startsWith("GET ") || !line.contains(want)) {
                o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
                o.flush();
                s.close();
                return;
            }
            Socket old = client;
            client = s;
            if (old != null) try {
                old.close();
            } catch (IOException ignored) {
            }
            o.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n".getBytes());
            s.setSendBufferSize(256 * 1024);
            String mine = sid;
            while (!s.isClosed() && mine.equals(sid)) {
                byte[] b = QUEUE.poll(1, TimeUnit.SECONDS);
                if (b == null) {
                    if (!running) break;
                    continue;
                }
                o.write(b);
            }
        } catch (Exception ignored) {
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Muxer output → 64 KB chunks → the queue (blocks when the TV isn't reading: the pipeline waits). */
    private static final class Chunker implements TsMux.Out {
        private byte[] buf = new byte[64 * 1024];
        private int n;

        public void write(byte[] b, int off, int len) throws IOException {
            if (n + len > buf.length) flush();
            System.arraycopy(b, off, buf, n, len);
            n += len;
        }

        void flush() throws IOException {
            if (n == 0) return;
            byte[] c = java.util.Arrays.copyOf(buf, n);
            n = 0;
            try {
                while (!stopNow && !QUEUE.offer(c, 500, TimeUnit.MILLISECONDS)) {
                    // the TV's buffer is full (paused, or far ahead): wait
                }
            } catch (InterruptedException e) {
                throw new IOException("stopped");
            }
        }
    }

    // ------------------------------------------------------------------ the pipeline

    private static final String VS = "uniform mat4 uTex;attribute vec4 aPos;attribute vec4 aUv;varying vec2 v;"
            + "void main(){gl_Position=aPos;v=(uTex*aUv).xy;}";
    /** Crispness (unsharp mask on 4 neighbours) + colour matrix. */
    private static final String FS = "#extension GL_OES_EGL_image_external : require\nprecision mediump float;"
            + "uniform samplerExternalOES s;uniform vec2 px;uniform float k;uniform mat4 cm;uniform vec4 co;varying vec2 v;"
            + "void main(){vec4 c=texture2D(s,v);"
            + "if(k>0.0){vec4 n=texture2D(s,v+vec2(px.x,0.0))+texture2D(s,v-vec2(px.x,0.0))+texture2D(s,v+vec2(0.0,px.y))+texture2D(s,v-vec2(0.0,px.y));"
            + "c=clamp(c+(c-n*0.25)*k,0.0,1.0);}"
            + "gl_FragColor=vec4(clamp((cm*vec4(c.rgb,1.0)).rgb+co.rgb,0.0,1.0),1.0);}";

    private void runPipeline(String mySid) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null, enc = null, aDec = null, aEnc = null;
        EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
        EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        EGLSurface surf = EGL14.EGL_NO_SURFACE;
        SurfaceTexture st = null;
        Surface decSurface = null;
        status = T.t("Opening the video…");
        try {
            String src = url;
            if (Formats.isTorrent(src)) {                              // a torrent: this phone downloads it
                status = T.t("Getting the torrent on this phone…");
                List<Store.Item> files = TorrentEngine.get(this).open(src);
                if (files.isEmpty()) throw new IOException(T.t("No video in this torrent"));
                src = files.get(0).u;
            }
            HashMap<String, String> hdr = new HashMap<>();
            hdr.put("User-Agent", Net.UA);
            if (src.startsWith("/")) ex.setDataSource(src);
            else ex.setDataSource(src, hdr);
            int vt = -1, at = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (m == null) continue;
                if (vt < 0 && m.startsWith("video/")) vt = i;
                if (at < 0 && m.startsWith("audio/")) at = i;
            }
            if (vt < 0) throw new IOException(T.t("No video picture in this file"));
            MediaFormat vf = ex.getTrackFormat(vt);
            durationMs = vf.containsKey(MediaFormat.KEY_DURATION) ? vf.getLong(MediaFormat.KEY_DURATION) / 1000 : 0;
            int sw = vf.getInteger(MediaFormat.KEY_WIDTH), sh = vf.getInteger(MediaFormat.KEY_HEIGHT);
            fps = vf.containsKey(MediaFormat.KEY_FRAME_RATE) ? Math.max(15, Math.min(60, vf.getInteger(MediaFormat.KEY_FRAME_RATE))) : 30;
            // the size for the TV
            int lines = quality() == 720 || quality() == 1080 ? quality() : (tvRes <= 720 ? 720 : 1080);
            float sc = Math.min(1f, Math.min(lines / (float) sh, lines * 16f / 9f / sw));
            outW = Math.max(160, Math.round(sw * sc / 16f) * 16);
            outH = Math.max(90, Math.round(sh * sc / 2f) * 2);
            // the encoder (H.264, no B-frames: the stream stays simple)
            MediaFormat ef = MediaFormat.createVideoFormat("video/avc", outW, outH);
            ef.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, outH <= 720 ? 4_500_000 : 8_000_000);
            ef.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            ef.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
            ef.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41);
            if (Build.VERSION.SDK_INT >= 29) ef.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            enc = MediaCodec.createEncoderByType("video/avc");
            try {
                enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            } catch (Exception e) {                                    // an encoder without High profile
                ef.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
                ef.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41);
                enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            }
            Surface encSurface = enc.createInputSurface();
            enc.start();
            // EGL on the encoder's surface
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            EGL14.eglInitialize(dpy, ver, 0, ver, 1);
            int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142, 1, EGL14.EGL_NONE};                        // EGL_RECORDABLE_ANDROID
            EGLConfig[] cfg = new EGLConfig[1];
            int[] nc = new int[1];
            EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, nc, 0);
            ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surf = EGL14.eglCreateWindowSurface(dpy, cfg[0], encSurface, new int[]{EGL14.EGL_NONE}, 0);
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx);
            int prog = program(VS, FS);
            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0]);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            st = new SurfaceTexture(tex[0]);
            final Object frameLock = new Object();
            final boolean[] frameReady = {false};
            st.setOnFrameAvailableListener(t -> {
                synchronized (frameLock) {
                    frameReady[0] = true;
                    frameLock.notifyAll();
                }
            });
            decSurface = new Surface(st);
            dec = MediaCodec.createDecoderByType(vf.getString(MediaFormat.KEY_MIME));
            dec.configure(vf, decSurface, null, 0);
            dec.start();
            // LED: a tiny picture drawn into its own frame buffer
            int[] fbo = new int[1], ftex = new int[1];
            GLES20.glGenFramebuffers(1, fbo, 0);
            GLES20.glGenTextures(1, ftex, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ftex[0]);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, LED_W, LED_H, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, ftex[0], 0);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            ByteBuffer ledBuf = ByteBuffer.allocateDirect(LED_W * LED_H * 4).order(ByteOrder.nativeOrder());
            int[] afbo = new int[1], atex = new int[1];                  // the AI picture's frame buffer
            GLES20.glGenFramebuffers(1, afbo, 0);
            GLES20.glGenTextures(1, atex, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, atex[0]);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, AI_W, AI_H, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, afbo[0]);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, atex[0], 0);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            ByteBuffer aiBuf = ByteBuffer.allocateDirect(AI_W * AI_H * 4).order(ByteOrder.nativeOrder());
            android.graphics.Bitmap aiBmp = android.graphics.Bitmap.createBitmap(AI_W, AI_H, android.graphics.Bitmap.Config.ARGB_8888);
            // audio: as it is when the TV can play it, else turned into AAC on the phone
            int aType = TsMux.A_NONE;
            byte[] asc = null;
            MediaFormat af = at >= 0 ? ex.getTrackFormat(at) : null;
            String am = af == null ? "" : af.getString(MediaFormat.KEY_MIME);
            if ("audio/mp4a-latm".equals(am)) {
                aType = TsMux.A_AAC;
                ByteBuffer c0 = af.getByteBuffer("csd-0");
                if (c0 != null) {
                    asc = new byte[c0.remaining()];
                    c0.duplicate().get(asc);
                }
            } else if ("audio/ac3".equals(am)) aType = TsMux.A_AC3;
            else if ("audio/eac3".equals(am)) aType = TsMux.A_EAC3;
            else if ("audio/mpeg".equals(am)) aType = TsMux.A_MP3;
            else if (am != null && am.contains("dts")) aType = TsMux.A_DTS;
            else if (af != null) {                                     // Opus / Vorbis / FLAC / TrueHD…: decode + AAC
                try {
                    aDec = MediaCodec.createDecoderByType(am);
                    aDec.configure(af, null, null, 0);
                    aDec.start();
                    int sr = af.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    MediaFormat ae = MediaFormat.createAudioFormat("audio/mp4a-latm", sr, 2);
                    ae.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                    ae.setInteger(MediaFormat.KEY_BIT_RATE, 192_000);
                    aEnc = MediaCodec.createEncoderByType("audio/mp4a-latm");
                    aEnc.configure(ae, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    aEnc.start();
                    aType = TsMux.A_AAC;
                } catch (Exception e) {
                    aDec = null;
                    aEnc = null;
                    aType = TsMux.A_NONE;
                }
            }
            if (af != null && (aType != TsMux.A_NONE)) ex.selectTrack(at);
            ex.selectTrack(vt);
            ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            Chunker ch = new Chunker();
            TsMux mux = new TsMux(ch, aType);
            if (asc != null) mux.aacConfig(asc);
            boolean aacCfgFromEnc = aEnc != null;
            // the colour + crispness for the shader
            float[] cm = new float[16], co = new float[4];
            colour(cm, co);
            float k = enhanceOn() ? new float[]{0f, 0.35f, 0.7f, 1.1f}[Math.max(0, Math.min(3, sharp()))] : 0f;
            float[] texM = new float[16];
            FloatBuffer quad = floats(-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1);
            int aPos = GLES20.glGetAttribLocation(prog, "aPos"), aUv = GLES20.glGetAttribLocation(prog, "aUv");
            long baseUs = -1, lastLedMs = -100000, lastAiMs = -100000;
            byte[] spsPps = null;
            boolean inDone = false, decDone = false, encDone = false;
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            ByteBuffer sample = ByteBuffer.allocate(2 * 1024 * 1024);
            status = T.t("Playing on the TV") + " · " + outW + "×" + outH + (enhanceOn() ? " · " + T.t("enhanced") : "");
            while (!stopNow && mySid.equals(sid) && !encDone) {
                // 1. feed: video → decoder, audio → stream (or AAC encoder)
                while (!inDone) {
                    int tr = ex.getSampleTrackIndex();
                    if (tr < 0) {
                        int ib = dec.dequeueInputBuffer(10_000);
                        if (ib >= 0) {
                            dec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        }
                        break;
                    }
                    if (tr == vt) {
                        int ib = dec.dequeueInputBuffer(0);
                        if (ib < 0) break;                                // the decoder is full: drain first
                        ByteBuffer b = dec.getInputBuffer(ib);
                        int n = ex.readSampleData(b, 0);
                        long t = ex.getSampleTime();
                        if (baseUs < 0) baseUs = t;
                        dec.queueInputBuffer(ib, 0, Math.max(0, n), t, 0);
                        ex.advance();
                    } else {
                        sample.clear();
                        int n = ex.readSampleData(sample, 0);
                        long t = ex.getSampleTime();
                        ex.advance();
                        if (n <= 0 || baseUs < 0 || t < baseUs) continue;   // nothing before the first picture
                        if (aDec != null) {
                            int ib = aDec.dequeueInputBuffer(5_000);
                            if (ib >= 0) {
                                ByteBuffer b = aDec.getInputBuffer(ib);
                                b.clear();
                                sample.limit(n);
                                b.put(sample);
                                aDec.queueInputBuffer(ib, 0, n, t, 0);
                            }
                        } else {
                            byte[] fr = new byte[n];
                            sample.get(fr, 0, n);
                            mux.audio(fr, n, pts90(t, baseUs));
                        }
                    }
                }
                // 1b. audio transcoding (when needed)
                if (aDec != null) {
                    int ob;
                    while ((ob = aDec.dequeueOutputBuffer(bi, 0)) >= 0) {
                        ByteBuffer pcm = aDec.getOutputBuffer(ob);
                        int ch0 = aDec.getOutputFormat().getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        if (pcm != null && bi.size > 0) toAac(aEnc, pcm, bi, ch0);
                        aDec.releaseOutputBuffer(ob, false);
                    }
                    int eo;
                    while ((eo = aEnc.dequeueOutputBuffer(bi, 0)) >= 0 || eo == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (eo == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            ByteBuffer c0 = aEnc.getOutputFormat().getByteBuffer("csd-0");
                            if (c0 != null && aacCfgFromEnc) {
                                byte[] a2 = new byte[c0.remaining()];
                                c0.duplicate().get(a2);
                                mux.aacConfig(a2);
                            }
                            continue;
                        }
                        ByteBuffer o = aEnc.getOutputBuffer(eo);
                        if (o != null && bi.size > 0 && (bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            byte[] fr = new byte[bi.size];
                            o.position(bi.offset);
                            o.get(fr);
                            mux.audio(fr, fr.length, pts90(bi.presentationTimeUs, baseUs));
                        }
                        aEnc.releaseOutputBuffer(eo, false);
                    }
                }
                // 2. decoded picture → enhance on the graphics chip → encoder (+ LED picture)
                if (!decDone) {
                    int ob = dec.dequeueOutputBuffer(bi, 10_000);
                    if (ob >= 0) {
                        boolean render = bi.size > 0;
                        long pts = bi.presentationTimeUs;
                        if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decDone = true;
                            enc.signalEndOfInputStream();
                        }
                        dec.releaseOutputBuffer(ob, render);
                        if (render) {
                            synchronized (frameLock) {
                                long until = System.currentTimeMillis() + 500;
                                while (!frameReady[0] && System.currentTimeMillis() < until) frameLock.wait(50);
                                frameReady[0] = false;
                            }
                            st.updateTexImage();
                            st.getTransformMatrix(texM);
                            long ms = baseUs < 0 ? 0 : (pts - baseUs) / 1000;
                            if (ledOn() && ms - lastAiMs >= 1000) {          // a bigger picture for the TV's LED AI (~1 per second)
                                lastAiMs = ms;
                                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, afbo[0]);
                                draw(prog, tex[0], texM, quad, aPos, aUv, AI_W, AI_H, 0f, IDENT, ZERO);
                                aiBuf.clear();
                                GLES20.glReadPixels(0, 0, AI_W, AI_H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, aiBuf);
                                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                                aiBuf.rewind();
                                aiBmp.copyPixelsFromBuffer(aiBuf);
                                android.graphics.Matrix flip = new android.graphics.Matrix();
                                flip.preScale(1, -1);
                                android.graphics.Bitmap up = android.graphics.Bitmap.createBitmap(aiBmp, 0, 0, AI_W, AI_H, flip, false);
                                java.io.ByteArrayOutputStream jo = new java.io.ByteArrayOutputStream(12 * 1024);
                                up.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, jo);
                                up.recycle();
                                aiJpeg = new Object[]{ms, jo.toByteArray()};
                            }
                            if (ledOn() && ms - lastLedMs >= 125) {          // the LED picture (~8 per second)
                                lastLedMs = ms;
                                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
                                draw(prog, tex[0], texM, quad, aPos, aUv, LED_W, LED_H, 0f, IDENT, ZERO);
                                ledBuf.clear();
                                GLES20.glReadPixels(0, 0, LED_W, LED_H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ledBuf);
                                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                                byte[] rgb = new byte[LED_W * LED_H * 3];
                                for (int y = 0; y < LED_H; y++)                  // GL rows are bottom-up
                                    for (int x = 0; x < LED_W; x++) {
                                        int si = ((LED_H - 1 - y) * LED_W + x) * 4, di = (y * LED_W + x) * 3;
                                        rgb[di] = ledBuf.get(si);
                                        rgb[di + 1] = ledBuf.get(si + 1);
                                        rgb[di + 2] = ledBuf.get(si + 2);
                                    }
                                synchronized (LED) {
                                    LED.add(new Object[]{ms, rgb});
                                    while (LED.size() > 400) LED.remove(0);
                                }
                            }
                            draw(prog, tex[0], texM, quad, aPos, aUv, outW, outH, enhanceOn() ? k : 0f,
                                    enhanceOn() ? cm : IDENT, enhanceOn() ? co : ZERO);
                            EGLExt.eglPresentationTimeANDROID(dpy, surf, pts * 1000);
                            EGL14.eglSwapBuffers(dpy, surf);
                            posMs = startMs + ms;
                            // not too far ahead of the TV (keeps the TV's memory small)
                            while (!stopNow && tvPosMs >= 0 && ms - tvPosMs > 25_000) Thread.sleep(200);
                        }
                    }
                }
                // 3. encoder output → the stream
                int eo;
                while ((eo = enc.dequeueOutputBuffer(bi, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (eo == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = enc.getOutputFormat();
                        ByteBuffer s0 = of.getByteBuffer("csd-0"), s1 = of.getByteBuffer("csd-1");
                        int n0 = s0 == null ? 0 : s0.remaining(), n1 = s1 == null ? 0 : s1.remaining();
                        spsPps = new byte[n0 + n1];
                        if (s0 != null) s0.duplicate().get(spsPps, 0, n0);
                        if (s1 != null) s1.duplicate().get(spsPps, n0, n1);
                        continue;
                    }
                    if (eo < 0) continue;
                    ByteBuffer o = enc.getOutputBuffer(eo);
                    if ((bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        if (spsPps == null && o != null) {
                            spsPps = new byte[bi.size];
                            o.position(bi.offset);
                            o.get(spsPps);
                        }
                    } else if (o != null && bi.size > 0) {
                        o.position(bi.offset);
                        o.limit(bi.offset + bi.size);
                        mux.video(o, bi.size, pts90(bi.presentationTimeUs, baseUs < 0 ? bi.presentationTimeUs : baseUs),
                                (bi.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0, spsPps);
                    }
                    enc.releaseOutputBuffer(eo, false);
                    if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encDone = true;
                        break;
                    }
                }
                ch.flush();
            }
            if (encDone) status = T.t("Finished");
        } catch (InterruptedException e) {
            // a seek / stop
        } catch (Throwable t) {
            error = T.t("Phone boost stopped") + ": " + t.getMessage();
            status = error;
            CrashLog.record("Phone boost", String.valueOf(t));
        } finally {
            release(dec);
            release(enc);
            release(aDec);
            release(aEnc);
            if (decSurface != null) decSurface.release();
            if (st != null) st.release();
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            }
            ex.release();
            if (mySid.equals(sid)) running = false;
        }
    }

    private static final float[] IDENT = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    private static final float[] ZERO = {0, 0, 0, 0};

    /** 90 kHz stream time: starts at 1.4 s (room for the clock reference). */
    private static long pts90(long us, long baseUs) {
        return 126_000 + Math.max(0, us - baseUs) * 9 / 100;
    }

    /** The phone's colour style as a matrix (column-major for GL) + offset. Uses the movie enhancer's styles. */
    private static void colour(float[] m, float[] o) {
        int st = style();
        float c, s, b, w;
        float[][] P = {{1.03f, 1.05f, 0, 0}, {1, 1, 0, 0}, {1.08f, 1.30f, 2, 0}, {1.05f, 1.05f, 0, 7}, {1.15f, 1.20f, 0, 2},
                {1.12f, 0.92f, -6, -8}, {1.08f, 1.45f, 4, 2}, {1.00f, 1.10f, 3, 12}, {1.10f, 1.10f, 0, -10}, {1.15f, 0.85f, -10, -4}, {1.03f, 1.00f, 0, 2}};
        float[] p = P[Math.max(0, Math.min(P.length - 1, st))];
        c = p[0];
        s = p[1];
        b = p[2] / 255f;
        w = p[3] / 255f;
        // saturation (Rec.601 luma weights) then contrast around mid-grey
        float lr = 0.299f, lg = 0.587f, lb = 0.114f, is = 1 - s;
        float[][] S = {{lr * is + s, lg * is, lb * is}, {lr * is, lg * is + s, lb * is}, {lr * is, lg * is, lb * is + s}};
        for (int col = 0; col < 3; col++)
            for (int row = 0; row < 3; row++) m[col * 4 + row] = S[row][col] * c;   // column-major
        m[3] = m[7] = m[11] = 0;
        m[12] = m[13] = m[14] = 0;
        m[15] = 1;
        float t = 0.5f * (1 - c) + b;
        o[0] = t + w;
        o[1] = t;
        o[2] = t - w;
        o[3] = 0;
    }

    private static void draw(int prog, int tex, float[] texM, FloatBuffer quad, int aPos, int aUv, int w, int h, float k, float[] cm, float[] co) {
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "s"), 0);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uTex"), 1, false, texM, 0);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "px"), 1f / Math.max(1, outW), 1f / Math.max(1, outH));
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "k"), k);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "cm"), 1, false, cm, 0);
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(prog, "co"), 1, co, 0);
        quad.position(0);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aPos);
        quad.position(2);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aUv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static FloatBuffer floats(float... f) {
        FloatBuffer b = ByteBuffer.allocateDirect(f.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(f);
        b.position(0);
        return b;
    }

    private static int program(String vs, String fs) throws IOException {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs), f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IOException("GL: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String src) throws IOException {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IOException("GL: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    /** PCM (16-bit) → stereo → the AAC encoder. */
    private static void toAac(MediaCodec aEnc, ByteBuffer pcm, MediaCodec.BufferInfo bi, int ch) {
        pcm.position(bi.offset);
        pcm.limit(bi.offset + bi.size);
        java.nio.ShortBuffer sb = pcm.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        int frames = sb.remaining() / Math.max(1, ch);
        int ib = aEnc.dequeueInputBuffer(10_000);
        if (ib < 0) return;
        ByteBuffer in = aEnc.getInputBuffer(ib);
        in.clear();
        in.order(ByteOrder.LITTLE_ENDIAN);
        int max = Math.min(frames, in.capacity() / 4);
        for (int i = 0; i < max; i++) {
            int l = sb.get(i * ch), r = ch > 1 ? sb.get(i * ch + 1) : l;
            if (ch >= 3) {                                               // + centre (dialogue)
                int c = sb.get(i * ch + 2);
                l = Math.max(-32768, Math.min(32767, (int) (l * 0.7f + c * 0.5f)));
                r = Math.max(-32768, Math.min(32767, (int) (r * 0.7f + c * 0.5f)));
            }
            in.putShort((short) l);
            in.putShort((short) r);
        }
        aEnc.queueInputBuffer(ib, 0, max * 4, bi.presentationTimeUs, 0);
    }

    private static void release(MediaCodec c) {
        if (c == null) return;
        try {
            c.stop();
        } catch (Throwable ignored) {
        }
        try {
            c.release();
        } catch (Throwable ignored) {
        }
    }
}
