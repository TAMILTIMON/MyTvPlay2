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
        try {
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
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
                }
            }, h);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void fail(Throwable t) {
        error = T.t("Can't open the camera") + (t != null && t.getMessage() != null ? ": " + t.getMessage() : "");
        stop();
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
        Size best = new Size(320, 240);
        if (m == null) return best;
        Size[] all = m.getOutputSizes(ImageFormat.YUV_420_888);
        if (all == null) return best;
        long bestA = Long.MAX_VALUE;
        for (Size s : all) {
            long a = (long) s.getWidth() * s.getHeight();
            if (s.getWidth() >= (LedAi.enabled() && LedSync.aiMode() == LedSync.AI_CAM ? 320 : 160) && a < bestA) {   // AI with Cam: a sharper picture
                bestA = a;
                best = s;
            }
        }
        return best;
    }

    private static int[] px = new int[W * H];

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
            int[] out = toArgb(p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(),
                    p[1].getBuffer(), p[1].getRowStride(), p[1].getPixelStride(),
                    p[2].getBuffer(), p[2].getRowStride(), p[2].getPixelStride(), iw, ih, W, H, cropPercent());
            last = out;
            lastW = W;
            lastH = H;
            LedSync.cameraFrame(out, W, H, now);
            if (LedSync.aiCamWanted() && LedAi.due(now)) {           // 🧠 AI with Cam: a bigger copy for the AI engine
                int[] big = toArgb(p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(),
                        p[1].getBuffer(), p[1].getRowStride(), p[1].getPixelStride(),
                        p[2].getBuffer(), p[2].getRowStride(), p[2].getPixelStride(), iw, ih, LedSync.AI_W, LedSync.AI_H, cropPercent());
                LedSync.aiCamera(big, LedSync.AI_W, LedSync.AI_H, now);
            }
        } catch (Throwable ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    /** How much of the middle of the camera picture is used (the TV), 50..100 %. */
    static int cropPercent() {
        return Store.getInt("led_camera_crop", 80);
    }

    /**
     * The middle part of a YUV_420_888 picture, shrunk to w×h ARGB. Pure Java (buffers only).
     */
    static int[] toArgb(ByteBuffer y, int yRow, int yPix, ByteBuffer u, int uRow, int uPix, ByteBuffer v, int vRow, int vPix,
                        int iw, int ih, int w, int h, int cropPct) {
        int[] o = new int[w * h];
        float c = Math.max(0.3f, Math.min(1f, cropPct / 100f));
        float cw = iw * c, chh = ih * c, x0 = (iw - cw) / 2f, y0 = (ih - chh) / 2f;
        for (int j = 0; j < h; j++) {
            int sy = Math.min(ih - 1, (int) (y0 + (j + 0.5f) * chh / h));
            for (int i = 0; i < w; i++) {
                int sx = Math.min(iw - 1, (int) (x0 + (i + 0.5f) * cw / w));
                int Y = y.get(sy * yRow + sx * yPix) & 255;
                int U = (u.get((sy / 2) * uRow + (sx / 2) * uPix) & 255) - 128;
                int V = (v.get((sy / 2) * vRow + (sx / 2) * vPix) & 255) - 128;
                int R = clamp(Math.round(Y + 1.402f * V));
                int G = clamp(Math.round(Y - 0.344f * U - 0.714f * V));
                int B = clamp(Math.round(Y + 1.772f * U));
                o[j * w + i] = 0xFF000000 | (R << 16) | (G << 8) | B;
            }
        }
        return o;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }
}
