package com.mytv.player;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 💡 Optional camera looking at the TV (like the light makers' camera): then the strip follows what's
 * really on the screen — also Netflix / Prime / a set-top box, which ZH Play itself can't see.
 *
 *  • Android camera (a USB webcam the TV supports, or a built-in one): used directly.
 *  • A USB webcam the TV only "sees" as a USB device: found and permission asked here; reading it
 *    needs a USB-camera (UVC) driver inside ZH Play — prepared, to be added when needed.
 *
 * Point the camera so the TV fills most of its view; the middle of the picture is used.
 */
final class LedCamera {
    private LedCamera() {
    }

    static final String ACTION_USB = "com.tamil.castplay.USB_CAMERA_PERMISSION";

    // ================================================================== what this TV has

    /** One camera ZH Play found. */
    static final class Found {
        String id;            // Android camera id, or null for a USB-only camera
        String name;
        boolean external;     // plugged in (USB) rather than built in
        UsbDevice usb;        // the USB device (USB-only cameras)
        boolean usbAllowed;
    }

    /** Every camera this TV / phone can see: Android cameras first, then USB video devices. */
    static List<Found> scan(Context c) {
        List<Found> out = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
                for (String id : cm.getCameraIdList()) {
                    CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                    Integer f = ch.get(CameraCharacteristics.LENS_FACING);
                    Found x = new Found();
                    x.id = id;
                    x.external = f != null && Build.VERSION.SDK_INT >= 23 && f == CameraCharacteristics.LENS_FACING_EXTERNAL;
                    x.name = (x.external ? T.t("USB camera") : f != null && f == CameraCharacteristics.LENS_FACING_FRONT
                            ? T.t("Front camera") : T.t("Back camera")) + " (" + id + ")";
                    out.add(x);
                }
            } catch (Throwable ignored) {
                // no camera service on this TV
            }
        }
        try {
            UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
            if (um != null) {
                for (UsbDevice d : um.getDeviceList().values()) {
                    if (!isVideo(d)) continue;
                    Found x = new Found();
                    x.usb = d;
                    x.external = true;
                    String n = Build.VERSION.SDK_INT >= 21 && d.getProductName() != null ? d.getProductName() : T.t("USB camera");
                    x.name = n + String.format(" (USB %04x:%04x)", d.getVendorId(), d.getProductId());
                    x.usbAllowed = um.hasPermission(d);
                    out.add(x);
                }
            }
        } catch (Throwable ignored) {
            // no USB host on this device
        }
        return out;
    }

    /** A USB video (UVC) device: class 14 on the device or one of its interfaces. */
    static boolean isVideo(UsbDevice d) {
        if (d.getDeviceClass() == UsbConstants.USB_CLASS_VIDEO) return true;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO) return true;
        }
        return false;
    }

    static boolean cameraAllowed(Context c) {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    /** Asks Android: "Allow ZH Play to access this USB device?" — answer comes to done (true = allowed). */
    static void askUsb(Context c, UsbDevice d, final Runnable done) {
        try {
            final Context app = c.getApplicationContext();
            UsbManager um = (UsbManager) app.getSystemService(Context.USB_SERVICE);
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context cx, Intent i) {
                    try {
                        app.unregisterReceiver(this);
                    } catch (Throwable ignored) {
                    }
                    if (done != null) done.run();
                }
            };
            IntentFilter f = new IntentFilter(ACTION_USB);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(r, f);
            int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            PendingIntent pi = PendingIntent.getBroadcast(app, 4931, new Intent(ACTION_USB).setPackage(app.getPackageName()), fl);
            um.requestPermission(d, pi);
        } catch (Throwable t) {
            if (done != null) done.run();
        }
    }

    // ================================================================== the setting

    /** "Use the camera for the lights" is switched on. */
    static boolean wanted() {
        return Store.getBool("led_camera", false);
    }

    /** The Android camera chosen (first plugged-in one by default). */
    static String chosenId(Context c) {
        String id = Store.getStr("led_camera_id", "");
        List<Found> all = scan(c);
        for (Found f : all) if (f.id != null && f.id.equals(id)) return id;
        for (Found f : all) if (f.id != null && f.external) return f.id;
        return null;
    }

    // ================================================================== reading the camera

    static final int W = 64, H = 36;
    private static CameraDevice device;
    private static CameraCaptureSession session;
    private static ImageReader reader;
    private static HandlerThread thread;
    private static volatile boolean active;
    private static volatile String error = "";
    private static volatile int[] last;                 // newest frame (W×H ARGB), for the preview
    private static volatile int lastW, lastH;
    private static long lastFrame;

    static boolean active() {
        return active;
    }

    static String error() {
        return error;
    }

    /** The newest small frame (for the aiming preview), or null. {pixels…} with lastW() × lastH(). */
    static int[] lastFrame() {
        return last;
    }

    static int lastW() {
        return lastW;
    }

    static int lastH() {
        return lastH;
    }

    /** Opens the camera (called by the LED service, or by the test in the LED strip screen). */
    @SuppressLint("MissingPermission")
    static synchronized void start(Context c) {
        if (active || device != null) return;
        if (Build.VERSION.SDK_INT < 21) {
            error = T.t("This Android is too old for the camera");
            return;
        }
        if (!cameraAllowed(c)) {
            error = T.t("Camera permission not given yet");
            return;
        }
        final String id = chosenId(c);
        if (id == null) {
            error = scan(c).isEmpty() ? T.t("No camera found") : T.t("This TV sees the USB camera, but Android can't open it (needs ZH Play's USB camera driver)");
            return;
        }
        appCtx = c.getApplicationContext();
        try {
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            openedMinW = wantedMinW();
            Size sz = smallest(cm.getCameraCharacteristics(id));
            thread = new HandlerThread("led-camera");
            thread.start();
            final Handler h = new Handler(thread.getLooper());
            reader = ImageReader.newInstance(sz.getWidth(), sz.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(LedCamera::frame, h);
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    synchronized (LedCamera.class) {
                        device = d;
                        try {
                            final CaptureRequest.Builder rb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                            rb.addTarget(reader.getSurface());
                            //noinspection deprecation
                            d.createCaptureSession(Collections.singletonList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                                @Override
                                public void onConfigured(CameraCaptureSession s) {
                                    session = s;
                                    try {
                                        s.setRepeatingRequest(rb.build(), null, h);
                                        active = true;
                                        retried = false;
                                        error = "";
                                    } catch (Throwable t) {
                                        fail(t);
                                    }
                                }

                                @Override
                                public void onConfigureFailed(CameraCaptureSession s) {
                                    fail(null);
                                }
                            }, h);
                        } catch (Throwable t) {
                            fail(t);
                        }
                    }
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    error = T.t("Camera unplugged");
                    stop();
                }

                @Override
                public void onError(CameraDevice d, int e) {
                    error = T.t("Camera error") + " " + e;
                    stop();
                    retrySafe();
                }
            }, h);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void fail(Throwable t) {
        error = T.t("Can't open the camera") + (t != null && t.getMessage() != null ? ": " + t.getMessage() : "");
        stop();
        retrySafe();
    }

    /** Opening at a bigger picture size failed: try once more exactly like the first version did. */
    private static void retrySafe() {
        if (safeSize || retried || openedMinW <= 160 || appCtx == null) return;
        safeSize = true;
        retried = true;
        new Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (wanted() || LedSync.aiCamWanted()) start(appCtx);
        }, 700);
    }

    static synchronized void stop() {
        active = false;
        try {
            if (session != null) session.close();
        } catch (Throwable ignored) {
        }
        session = null;
        try {
            if (device != null) device.close();
        } catch (Throwable ignored) {
        }
        device = null;
        try {
            if (reader != null) reader.close();
        } catch (Throwable ignored) {
        }
        reader = null;
        if (thread != null) thread.quitSafely();
        thread = null;
    }

    /** The smallest picture size the camera gives (≥ 160 wide) — plenty for colours, light on old TVs. */
    private static Size smallest(CameraCharacteristics ch) {
        StreamConfigurationMap m = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] all = m == null ? null : m.getOutputSizes(ImageFormat.YUV_420_888);
        if (all == null || all.length == 0) return new Size(320, 240);
        Size s = pick(all, wantedMinW());                            // zoom / AI with Cam: a sharper picture
        if (s == null) s = pick(all, 160);                           // the camera has nothing that big: the first version's size
        if (s == null) {                                             // only tiny sizes: the biggest of them
            s = all[0];
            for (Size x : all) if ((long) x.getWidth() * x.getHeight() > (long) s.getWidth() * s.getHeight()) s = x;
        }
        return s;                                                    // always one the camera really offers
    }

    /** The smallest size at least minW wide, or null. */
    private static Size pick(Size[] all, int minW) {
        Size best = null;
        long bestA = Long.MAX_VALUE;
        for (Size x : all) {
            long a = (long) x.getWidth() * x.getHeight();
            if (x.getWidth() >= minW && a < bestA) {
                bestA = a;
                best = x;
            }
        }
        return best;
    }

    // ================================================================== zoom + the TV's 4 corners

    /** Zoom 100 … 400 % (ZH Play enlarges the middle of the camera picture). */
    static int zoom() {
        return Math.max(100, Math.min(400, Store.getInt("led_cam_zoom", 100)));
    }

    /**
     * The TV's 4 corners in the (zoomed) camera picture, 0..1: TL x,y, TR x,y, BR x,y, BL x,y — or null when not
     * drawn (then the middle "picture area used" is taken). Set in the LED strip screen → Camera → Draw the TV.
     */
    static float[] quad() {
        String q = Store.getStr("led_cam_quad", "");
        if (q.isEmpty()) return null;
        try {
            String[] p = q.split(",");
            if (p.length != 8) return null;
            float[] f = new float[8];
            for (int i = 0; i < 8; i++) f[i] = Math.max(0f, Math.min(1f, Float.parseFloat(p[i].trim())));
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    /** A sharper camera picture is opened when zoomed in a lot, or when the AI uses the camera. */
    static int wantedMinW() {
        if (safeSize) return 160;                                // a bigger size failed on this camera: open like the first version
        if (zoom() > 160) return 640;
        if (LedAi.enabled() && LedSync.aiMode() == LedSync.AI_CAM) return 320;
        return 160;
    }

    private static volatile int openedMinW = 160;
    /** After a failed open at a bigger size: the first version's smallest size, until the app restarts. */
    private static volatile boolean safeSize;
    private static volatile boolean retried;
    private static Context appCtx;

    /** After a zoom change: the camera re-opens at a bigger size if it needs one. */
    static void zoomChanged(Context c) {
        if (active && wantedMinW() != openedMinW) {
            stop();
            start(c);
        }
    }

    /** Where each output pixel is read from (worked out once, again only when zoom / corners / size change). */
    private static final class Lut {
        String key = "";
        int[] at = new int[0];                                  // y * iw + x for each output pixel
    }

    private static final Lut LUT_SMALL = new Lut(), LUT_AI = new Lut(), LUT_VIEW = new Lut();

    private static void build(Lut l, int iw, int ih, int w, int h, boolean useQuad) {
        float[] q = useQuad ? quad() : null;
        int z = zoom(), crop = useQuad ? cropPercent() : 100;
        String key = iw + "x" + ih + ">" + w + "x" + h + "|" + z + "|" + crop + "|" + (q == null ? "-" : java.util.Arrays.toString(q));
        if (key.equals(l.key)) return;
        int[] at = l.at.length == w * h ? l.at : new int[w * h];
        // homography: the unit square → the 4 corners (Heckbert's closed form)
        double a = 0, b = 0, cc = 0, d = 0, e = 0, f = 0, g = 0, hh = 0;
        if (q != null) {
            double x0 = q[0], y0 = q[1], x1 = q[2], y1 = q[3], x2 = q[4], y2 = q[5], x3 = q[6], y3 = q[7];
            double dx1 = x1 - x2, dx2 = x3 - x2, dx3 = x0 - x1 + x2 - x3, dy1 = y1 - y2, dy2 = y3 - y2, dy3 = y0 - y1 + y2 - y3;
            double den = dx1 * dy2 - dx2 * dy1;
            if (Math.abs(dx3) < 1e-9 && Math.abs(dy3) < 1e-9 || Math.abs(den) < 1e-12) {
                a = x1 - x0; b = x3 - x0; cc = x0; d = y1 - y0; e = y3 - y0; f = y0;
            } else {
                g = (dx3 * dy2 - dx2 * dy3) / den;
                hh = (dx1 * dy3 - dx3 * dy1) / den;
                a = x1 - x0 + g * x1; b = x3 - x0 + hh * x3; cc = x0;
                d = y1 - y0 + g * y1; e = y3 - y0 + hh * y3; f = y0;
            }
        }
        float zf = z / 100f, c = Math.max(0.3f, Math.min(1f, crop / 100f));
        for (int j = 0; j < h; j++) {
            double v = (j + 0.5) / h;
            for (int i = 0; i < w; i++) {
                double u = (i + 0.5) / w, qx, qy;
                if (q != null) {
                    double den2 = g * u + hh * v + 1;
                    qx = (a * u + b * v + cc) / den2;
                    qy = (d * u + e * v + f) / den2;
                } else {
                    qx = 0.5 + (u - 0.5) * c;
                    qy = 0.5 + (v - 0.5) * c;
                }
                int sx = (int) Math.round((0.5 + (qx - 0.5) / zf) * iw - 0.5), sy = (int) Math.round((0.5 + (qy - 0.5) / zf) * ih - 0.5);
                sx = Math.max(0, Math.min(iw - 1, sx));
                sy = Math.max(0, Math.min(ih - 1, sy));
                at[j * w + i] = sy * iw + sx;
            }
        }
        l.at = at;
        l.key = key;
    }

    private static int[] px = new int[W * H];                  // reused: no new memory for each frame
    private static int[] aiPx = new int[LedSync.AI_W * LedSync.AI_H];
    static final int VIEW_W = 256, VIEW_H = 144;
    private static final int[][] view = {new int[VIEW_W * VIEW_H], new int[VIEW_W * VIEW_H]};
    private static volatile int viewIdx = -1;
    private static volatile long viewAskAt, lastView;
    private static volatile int viewSeq;

    /** The corner editor is open: make the whole (zoomed) camera picture ~3 times a second for it. */
    static void wantView() {
        viewAskAt = System.currentTimeMillis();
    }

    /** The whole zoomed camera picture (VIEW_W × VIEW_H), or null. */
    static int[] view() {
        int i = viewIdx;
        return i < 0 ? null : view[i];
    }

    static int viewSeq() {
        return viewSeq;
    }

    /** The whole camera picture as a small JPEG (for the phone remote's corner editor). */
    static String viewJpeg() {
        int[] v = view();
        if (v == null) return "";
        try {
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(v, VIEW_W, VIEW_H, android.graphics.Bitmap.Config.ARGB_8888);
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, o);
            b.recycle();
            return android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static void frame(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            long now = System.currentTimeMillis();
            if (now - lastFrame < 66) return;
            lastFrame = now;
            int iw = img.getWidth(), ih = img.getHeight();
            Image.Plane[] p = img.getPlanes();
            build(LUT_SMALL, iw, ih, W, H, true);
            int[] out = new int[W * H];                               // (small: the preview keeps it)
            toArgb(p, iw, LUT_SMALL, out);
            last = out;
            lastW = W;
            lastH = H;
            LedSync.cameraFrame(out, W, H, now);
            if (LedSync.aiCamWanted() && LedAi.due(now)) {           // 🧠 AI with Cam: the TV's area, bigger, for the AI
                build(LUT_AI, iw, ih, LedSync.AI_W, LedSync.AI_H, true);
                toArgb(p, iw, LUT_AI, aiPx);
                LedSync.aiCamera(aiPx, LedSync.AI_W, LedSync.AI_H, now);
            }
            if (now - viewAskAt < 3000 && now - lastView > 300) {    // the corner editor is open
                lastView = now;
                build(LUT_VIEW, iw, ih, VIEW_W, VIEW_H, false);
                int k = viewIdx == 0 ? 1 : 0;
                toArgb(p, iw, LUT_VIEW, view[k]);
                viewIdx = k;
                viewSeq++;
            }
        } catch (Throwable ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    /** YUV_420_888 → ARGB through a look-up table. Pure Java (buffers only). */
    private static void toArgb(Image.Plane[] p, int iw, Lut l, int[] o) {
        ByteBuffer y = p[0].getBuffer(), u = p[1].getBuffer(), v = p[2].getBuffer();
        int yRow = p[0].getRowStride(), yPix = p[0].getPixelStride(), uRow = p[1].getRowStride(), uPix = p[1].getPixelStride(),
                vRow = p[2].getRowStride(), vPix = p[2].getPixelStride();
        int[] at = l.at;
        int n = Math.min(o.length, at.length);
        for (int k = 0; k < n; k++) {
            int sy = at[k] / iw, sx = at[k] - sy * iw;
            int Y = y.get(sy * yRow + sx * yPix) & 255;
            int U = (u.get((sy / 2) * uRow + (sx / 2) * uPix) & 255) - 128;
            int V = (v.get((sy / 2) * vRow + (sx / 2) * vPix) & 255) - 128;
            int R = clamp(Math.round(Y + 1.402f * V));
            int G = clamp(Math.round(Y - 0.344f * U - 0.714f * V));
            int B = clamp(Math.round(Y + 1.772f * U));
            o[k] = 0xFF000000 | (R << 16) | (G << 8) | B;
        }
    }

    /** How much of the middle of the camera picture is used (the TV), 50..100 %. */
    static int cropPercent() {
        return Store.getInt("led_camera_crop", 80);
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }
}
