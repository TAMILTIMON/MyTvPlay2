package com.mytv.player;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * ZH Upscaler: 1080p (or lower) movies drawn at the TV's 4K resolution on the graphics chip.
 *
 *   video chip decodes → GL texture → pass 1: adaptive sharpen at the movie's own size (cheap, restores detail)
 *                                   → pass 2: Catmull-Rom bicubic resize to the 4K screen + colour (styles, boost)
 *
 * Levels: 1 Light (bilinear resize) · 2 Balanced (bicubic) · 3 Max (bicubic + stronger detail).
 * Safety: the first seconds are timed; too slow for the movie's frame rate → one level lower; even Light too slow →
 * {@link Listener#tooSlow()} and the player goes back to the TV's own upscaling.
 * VLC is fed through its video-output object (getVLCVout) by reflection, so the build never depends on it.
 */
public final class ZhUpscaler implements SurfaceTexture.OnFrameAvailableListener, SurfaceHolder.Callback {

    public interface Listener {
        void tooSlow();

        void levelChanged(int level);
    }

    private final Context ctx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler gh;

    private SurfaceView out, subs;
    private ViewGroup parent;
    private Object vout;                                   // org.videolan.libvlc.interfaces.IVLCVout

    // GL (render thread only)
    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglCtx = EGL14.EGL_NO_CONTEXT;
    private EGLConfig eglCfg;
    private EGLSurface pbuf = EGL14.EGL_NO_SURFACE, win = EGL14.EGL_NO_SURFACE;
    private int oesTex, fbo, fboTex, fboW, fboH;
    private int progA, progB, progBLin;
    private SurfaceTexture st;
    private final float[] texM = new float[16];
    private FloatBuffer quad;
    private int winW, winH;

    // state (any thread → read on render thread)
    private volatile int level;
    private volatile int vidW = 1920, vidH = 1080;
    private volatile float aspect;                         // display aspect wanted (0 = from the video size)
    private volatile float fps = 30f;
    private volatile float[] colour;                        // android ColorMatrix (20) or null
    private volatile boolean released;

    // safety timing
    private long calibStart;
    private int calibFrames;
    private double calibMs;
    private boolean calibrating = true;

    public ZhUpscaler(Context c, int level, Listener l) {
        ctx = c;
        this.level = Math.max(1, Math.min(3, level));
        listener = l;
    }

    public int level() {
        return level;
    }

    /** The view the picture is in (the LED strip reads its colours from it). */
    public SurfaceView view() {
        return out;
    }

    // ================================================================== attach / detach (main thread)

    /** Puts the output into {@code into} and hands VLC the decoder texture. Returns false if VLC refused (→ normal output). */
    public boolean attach(Object mediaPlayer, ViewGroup into, int bufW, int bufH) {
        try {
            parent = into;
            thread = new HandlerThread("zh-upscale", android.os.Process.THREAD_PRIORITY_DISPLAY);
            thread.start();
            gh = new Handler(thread.getLooper());
            final CountDownLatch ready = new CountDownLatch(1);
            gh.post(() -> {
                try {
                    initGl();
                } catch (Throwable t) {
                    st = null;
                }
                ready.countDown();
            });
            if (!ready.await(2, TimeUnit.SECONDS) || st == null) {
                release();
                return false;
            }
            out = new SurfaceView(ctx);
            out.getHolder().addCallback(this);
            if (bufW > 0 && bufH > 0) out.getHolder().setFixedSize(bufW, bufH);   // the 4K picture
            subs = new SurfaceView(ctx);                                          // subtitles on top, see-through
            subs.setZOrderMediaOverlay(true);
            subs.getHolder().setFormat(android.graphics.PixelFormat.TRANSLUCENT);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
            into.addView(out, lp);
            into.addView(subs, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

            vout = mediaPlayer.getClass().getMethod("getVLCVout").invoke(mediaPlayer);
            vout.getClass().getMethod("setVideoSurface", SurfaceTexture.class).invoke(vout, st);
            try {
                vout.getClass().getMethod("setSubtitlesView", SurfaceView.class).invoke(vout, subs);
            } catch (Throwable ignored) {                                          // older engine: no subtitles surface
            }
            int w = into.getWidth() > 0 ? into.getWidth() : 1920, h = into.getHeight() > 0 ? into.getHeight() : 1080;
            vout.getClass().getMethod("setWindowSize", int.class, int.class).invoke(vout, w, h);
            vout.getClass().getMethod("attachViews").invoke(vout);
            into.addOnLayoutChangeListener(sizeWatch);
            return true;
        } catch (Throwable t) {
            detach();
            return false;
        }
    }

    private final android.view.View.OnLayoutChangeListener sizeWatch = (v, l, t, r, b, ol, ot, or, ob) -> {
        if (vout == null || (r - l == or - ol && b - t == ob - ot)) return;
        try {
            vout.getClass().getMethod("setWindowSize", int.class, int.class).invoke(vout, r - l, b - t);
        } catch (Throwable ignored) {
        }
    };

    /** VLC stops drawing here, the views go away, the graphics are freed. */
    public void detach() {
        if (vout != null) {
            try {
                vout.getClass().getMethod("detachViews").invoke(vout);
            } catch (Throwable ignored) {
            }
            vout = null;
        }
        if (parent != null) {
            parent.removeOnLayoutChangeListener(sizeWatch);
            if (out != null) parent.removeView(out);
            if (subs != null) parent.removeView(subs);
        }
        release();
    }

    private void release() {
        released = true;
        if (gh != null) {
            final CountDownLatch done = new CountDownLatch(1);
            gh.post(() -> {
                freeGl();
                done.countDown();
            });
            try {
                done.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }
        if (thread != null) thread.quitSafely();
        thread = null;
        gh = null;
    }

    // ================================================================== settings (any thread)

    public void setVideo(int w, int h, float frameRate) {
        if (w > 0 && h > 0) {
            vidW = w;
            vidH = h;
        }
        if (frameRate > 1) fps = frameRate;
    }

    public void setAspect(float displayAspect) {
        aspect = displayAspect;
        redraw();
    }

    public void setColour(float[] colorMatrix20) {
        colour = colorMatrix20;
        redraw();
    }

    private void redraw() {
        if (gh != null) gh.post(() -> draw(false));
    }

    // ================================================================== surface callbacks (main thread)

    @Override
    public void surfaceCreated(SurfaceHolder h) {
        final android.view.Surface s = h.getSurface();
        if (gh != null) gh.post(() -> makeWindow(s));
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int format, int w, int ht) {
        winW = w;
        winH = ht;
        redraw();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        if (gh == null) return;
        final CountDownLatch done = new CountDownLatch(1);
        gh.post(() -> {
            dropWindow();
            done.countDown();
        });
        try {
            done.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    @Override
    public void onFrameAvailable(SurfaceTexture s) {
        draw(true);                                       // (delivered on the render thread)
    }

    // ================================================================== GL

    private static final String VS =
            "attribute vec2 aPos;attribute vec2 aUv;uniform mat4 uTex;varying vec2 vUv;"
                    + "void main(){gl_Position=vec4(aPos,0.0,1.0);vUv=(uTex*vec4(aUv,0.0,1.0)).xy;}";

    private static final String PREC = "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n";

    /** Pass 1: contrast-adaptive sharpen at the movie's own size (edges crisper, flat areas and noise left alone). */
    private static final String FS_A = "#extension GL_OES_EGL_image_external : require\n" + PREC
            + "uniform samplerExternalOES s;uniform vec2 dX;uniform vec2 dY;uniform float peak;varying vec2 vUv;"
            + "float L(vec3 c){return dot(c,vec3(0.299,0.587,0.114));}"
            + "void main(){vec3 c=texture2D(s,vUv).rgb;vec3 n=texture2D(s,vUv-dY).rgb;vec3 so=texture2D(s,vUv+dY).rgb;"
            + "vec3 w=texture2D(s,vUv-dX).rgb;vec3 e=texture2D(s,vUv+dX).rgb;"
            + "float mn=min(L(c),min(min(L(n),L(so)),min(L(w),L(e))));float mx=max(L(c),max(max(L(n),L(so)),max(L(w),L(e))));"
            + "float amp=sqrt(clamp(min(mn,1.0-mx)/max(mx,0.0001),0.0,1.0));float k=amp*peak;"
            + "vec3 o=(c+(n+so+w+e)*k)/(1.0+4.0*k);gl_FragColor=vec4(clamp(o,0.0,1.0),1.0);}";

    /** Pass 2 (Balanced / Max): Catmull-Rom bicubic in 5 taps + the colour matrix. */
    private static final String FS_B = PREC
            + "uniform sampler2D s;uniform vec2 sz;uniform mat4 cm;uniform vec4 co;varying vec2 vUv;"
            + "void main(){vec2 p=vUv*sz;vec2 tc=floor(p-0.5)+0.5;vec2 f=p-tc;"
            + "vec2 w0=f*(-0.5+f*(1.0-0.5*f));vec2 w1=1.0+f*f*(-2.5+1.5*f);vec2 w2=f*(0.5+f*(2.0-1.5*f));vec2 w3=f*f*(-0.5+0.5*f);"
            + "vec2 w12=w1+w2;vec2 t0=(tc-1.0)/sz;vec2 t3=(tc+2.0)/sz;vec2 t12=(tc+w2/w12)/sz;"
            + "vec3 r=texture2D(s,vec2(t12.x,t0.y)).rgb*(w12.x*w0.y)+texture2D(s,vec2(t0.x,t12.y)).rgb*(w0.x*w12.y)"
            + "+texture2D(s,t12).rgb*(w12.x*w12.y)+texture2D(s,vec2(t3.x,t12.y)).rgb*(w3.x*w12.y)+texture2D(s,vec2(t12.x,t3.y)).rgb*(w12.x*w3.y);"
            + "float ws=w12.x*w0.y+w0.x*w12.y+w12.x*w12.y+w3.x*w12.y+w12.x*w3.y;r=clamp(r/ws,0.0,1.0);"
            + "gl_FragColor=vec4(clamp((cm*vec4(r,1.0)).rgb+co.rgb,0.0,1.0),1.0);}";

    /** Pass 2 (Light): plain bilinear resize + the colour matrix. */
    private static final String FS_BL = PREC
            + "uniform sampler2D s;uniform mat4 cm;uniform vec4 co;varying vec2 vUv;"
            + "void main(){vec3 r=texture2D(s,vUv).rgb;gl_FragColor=vec4(clamp((cm*vec4(r,1.0)).rgb+co.rgb,0.0,1.0),1.0);}";

    private void initGl() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        EGL14.eglInitialize(dpy, v, 0, v, 1);
        int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE};
        EGLConfig[] cfg = new EGLConfig[1];
        int[] n = new int[1];
        EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0);
        if (n[0] < 1) throw new RuntimeException("no EGL config");
        eglCfg = cfg[0];
        eglCtx = EGL14.eglCreateContext(dpy, eglCfg, EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        pbuf = EGL14.eglCreatePbufferSurface(dpy, eglCfg, new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        EGL14.eglMakeCurrent(dpy, pbuf, pbuf, eglCtx);

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        oesTex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        progA = program(VS, FS_A);
        progB = program(VS, FS_B);
        progBLin = program(VS, FS_BL);
        if (progA == 0 || progB == 0 || progBLin == 0) throw new RuntimeException("shader");

        quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        st = new SurfaceTexture(oesTex);
        st.setOnFrameAvailableListener(this, gh);
        calibStart = 0;
    }

    private void makeWindow(android.view.Surface s) {
        if (released || dpy == EGL14.EGL_NO_DISPLAY) return;
        dropWindow();
        try {
            win = EGL14.eglCreateWindowSurface(dpy, eglCfg, s, new int[]{EGL14.EGL_NONE}, 0);
        } catch (Throwable e) {
            win = EGL14.EGL_NO_SURFACE;
        }
    }

    private void dropWindow() {
        if (win != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(dpy, pbuf, pbuf, eglCtx);
            EGL14.eglDestroySurface(dpy, win);
            win = EGL14.EGL_NO_SURFACE;
        }
    }

    private void freeGl() {
        try {
            dropWindow();
            if (st != null) {
                st.setOnFrameAvailableListener(null);
                st.release();
                st = null;
            }
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, pbuf, pbuf, eglCtx);
                if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
                if (fboTex != 0) GLES20.glDeleteTextures(1, new int[]{fboTex}, 0);
                if (oesTex != 0) GLES20.glDeleteTextures(1, new int[]{oesTex}, 0);
                for (int p : new int[]{progA, progB, progBLin}) if (p != 0) GLES20.glDeleteProgram(p);
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (pbuf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, pbuf);
                if (eglCtx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, eglCtx);
                EGL14.eglTerminate(dpy);
            }
        } catch (Throwable ignored) {
        }
        fbo = fboTex = oesTex = 0;
        dpy = EGL14.EGL_NO_DISPLAY;
        eglCtx = EGL14.EGL_NO_CONTEXT;
    }

    private void ensureFbo(int w, int h) {
        if (fbo != 0 && w == fboW && h == fboH) return;
        if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
        if (fboTex != 0) GLES20.glDeleteTextures(1, new int[]{fboTex}, 0);
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        fboTex = t[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glGenFramebuffers(1, t, 0);
        fbo = t[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        fboW = w;
        fboH = h;
    }

    private static final float[] IDENT = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    /** One frame: latch the decoder's picture, sharpen at its size, resize to the screen. */
    private void draw(boolean newFrame) {
        if (released || st == null || win == EGL14.EGL_NO_SURFACE || winW <= 0 || winH <= 0) {
            if (newFrame && st != null && !released) try {
                EGL14.eglMakeCurrent(dpy, pbuf, pbuf, eglCtx);
                st.updateTexImage();                    // keep the decoder flowing even without a screen
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            long t0 = SystemClock.elapsedRealtimeNanos();
            EGL14.eglMakeCurrent(dpy, win, win, eglCtx);
            if (newFrame) st.updateTexImage();
            st.getTransformMatrix(texM);
            int sw = vidW, sh = vidH, lv = level;
            ensureFbo(sw, sh);

            // ---- pass 1: sharpen at the movie's size (into the FBO)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glViewport(0, 0, sw, sh);
            GLES20.glUseProgram(progA);
            setQuad(-1, -1, 1, 1);
            bindQuad(progA);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(progA, "uTex"), 1, false, texM, 0);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(progA, "dX"), texM[0] / sw, texM[1] / sw);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(progA, "dY"), texM[4] / sh, texM[5] / sh);
            float sharp = lv == 1 ? 0.30f : lv == 2 ? 0.50f : 0.80f;            // CAS "sharpness"
            GLES20.glUniform1f(GLES20.glGetUniformLocation(progA, "peak"), -1f / (8f - 3f * sharp));
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(progA, "s"), 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            // ---- pass 2: resize to the screen, letterboxed to the picture's shape
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, winW, winH);
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            float ar = aspect > 0 ? aspect : (float) sw / sh, wr = (float) winW / winH;
            float qx = 1, qy = 1;
            if (ar > wr) qy = wr / ar;
            else qx = ar / wr;
            int p = lv == 1 ? progBLin : progB;
            GLES20.glUseProgram(p);
            setQuad(-qx, -qy, qx, qy);
            bindQuad(p);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uTex"), 1, false, IDENT, 0);
            if (p == progB) GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "sz"), sw, sh);
            float[] cm = new float[16], co = new float[4];
            colourUniforms(colour, cm, co);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "cm"), 1, false, cm, 0);
            GLES20.glUniform4fv(GLES20.glGetUniformLocation(p, "co"), 1, co, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "s"), 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            if (newFrame && calibrating) GLES20.glFinish();          // only while timing: the real GPU cost
            EGL14.eglSwapBuffers(dpy, win);
            if (newFrame && calibrating) calibrate((SystemClock.elapsedRealtimeNanos() - t0) / 1e6);
        } catch (Throwable ignored) {
        }
    }

    /** First ~3 s of a level: is the graphics chip fast enough for this movie's frame rate? */
    private void calibrate(double ms) {
        long now = SystemClock.elapsedRealtime();
        if (calibStart == 0) {
            calibStart = now;
            calibFrames = 0;
            calibMs = 0;
            return;                                               // (the first frame sets things up: not counted)
        }
        calibFrames++;
        calibMs += ms;
        if (now - calibStart < 3000 || calibFrames < 20) return;
        double avg = calibMs / calibFrames, budget = 1000.0 / Math.max(15f, fps) * 0.75;
        if (avg <= budget) {
            calibrating = false;                                  // fast enough: stop timing (no more glFinish)
            return;
        }
        if (level > 1) {
            level--;
            calibStart = 0;
            final int l = level;
            main.post(() -> listener.levelChanged(l));
        } else {
            calibrating = false;
            main.post(listener::tooSlow);
        }
    }

    /** android ColorMatrix (4×5, offsets 0..255) → GL mat4 (column-major) + offset vec4 (0..1). */
    static void colourUniforms(float[] a, float[] cm, float[] co) {
        if (a == null || a.length < 20) {
            System.arraycopy(IDENT, 0, cm, 0, 16);
            co[0] = co[1] = co[2] = co[3] = 0;
            return;
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) cm[c * 4 + r] = a[r * 5 + c];
            co[r] = a[r * 5 + 4] / 255f;
        }
    }

    private void setQuad(float x0, float y0, float x1, float y1) {
        quad.clear();
        quad.put(new float[]{x0, y0, 0, 0, x1, y0, 1, 0, x0, y1, 0, 1, x1, y1, 1, 1});
        quad.position(0);
    }

    private void bindQuad(int p) {
        int aPos = GLES20.glGetAttribLocation(p, "aPos"), aUv = GLES20.glGetAttribLocation(p, "aUv");
        quad.position(0);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aPos);
        quad.position(2);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aUv);
        quad.position(0);
    }

    private static int program(String vs, String fs) {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs), f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        if (v == 0 || f == 0) return 0;
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        if (ok[0] == 0) {
            GLES20.glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            GLES20.glDeleteShader(s);
            return 0;
        }
        return s;
    }
}
