package com.mytv.player;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 🎮 The phone-as-gamepad's TV half. Started through ADB as the "shell" user, like {@link KeyInjector}:
 *   CLASSPATH=<this apk> app_process / com.mytv.player.GamepadHid
 * It creates a REAL game controller on the TV through Linux /dev/uhid, so every game and emulator sees an ordinary
 * "Xbox 360" pad (sticks, triggers, D-pad, all buttons, auto-mapped in RetroArch / PPSSPP) — no game needs to know
 * about ZH Play. If /dev/uhid is not allowed on a TV, it falls back to gamepad key presses (buttons + D-pad).
 * Listens only on 127.0.0.1. Lines: "ping" → "pong N", "open" → "ok uhid|keys", "s <18 hex>" (state, no reply),
 * "close", "quit". The pad disappears when the connection closes.
 */
public final class GamepadHid {
    public static final int PORT = 5578;
    public static final int VERSION = 1;

    /** Report: 16 buttons, hat (4 bit) + 4 pad, X Y Z Rx Ry Rz (0..255). 9 bytes. Kernel: button n → BTN_A + n-1. */
    static final byte[] DESCRIPTOR = bytes(
            0x05, 0x01, 0x09, 0x05, 0xA1, 0x01,                 // Generic Desktop · Game Pad · Application
            0x05, 0x09, 0x19, 0x01, 0x29, 0x10, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02,   // 16 buttons
            0x05, 0x01, 0x09, 0x39, 0x15, 0x00, 0x25, 0x07, 0x35, 0x00, 0x46, 0x3B, 0x01, 0x65, 0x14,
            0x75, 0x04, 0x95, 0x01, 0x81, 0x42,                 // hat switch, 8 = centred (null)
            0x65, 0x00, 0x75, 0x04, 0x95, 0x01, 0x81, 0x03,     // padding
            0x09, 0x30, 0x09, 0x31, 0x09, 0x32, 0x09, 0x33, 0x09, 0x34, 0x09, 0x35,
            0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x06, 0x81, 0x02,   // X Y Z Rx Ry Rz
            0xC0);
    // Vendor_045e_Product_028e.kl: ABS_X/Y left stick, ABS_Z LTRIGGER, ABS_RX/RY right stick, ABS_RZ RTRIGGER
    static final int VID = 0x045e, PID = 0x028e;
    static final String NAME = "Microsoft X-Box 360 pad";

    private static final int UHID_DESTROY = 1, UHID_CREATE2 = 11, UHID_INPUT2 = 12, EVENT_SIZE = 4376;
    private static RandomAccessFile uhid;
    private static boolean keysMode;
    private static Object im;
    private static Method inject;
    private static int lastButtons, lastHat = 8, lastStickDir = 8;
    private static boolean lastLt, lastRt;

    public static void main(String[] args) throws Exception {
        try {
            Object mgr;
            try {
                mgr = Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null);
            } catch (Throwable t) {
                mgr = Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null);
            }
            im = mgr;
            inject = mgr.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
        } catch (Throwable ignored) {
        }
        ServerSocket ss = new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"));
        while (true) {
            Socket s = ss.accept();
            serve(s);                                            // one phone at a time
        }
    }

    private static void serve(Socket s) {
        try {
            s.setTcpNoDelay(true);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            OutputStream out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                String r;
                try {
                    if (line.startsWith("s ")) {
                        state(hex(line.substring(2).trim()));
                        continue;                                // states get no reply (fast)
                    } else if (line.equals("ping")) r = "pong " + VERSION;
                    else if (line.equals("open")) r = open() ? "ok uhid" : "ok keys";
                    else if (line.equals("close")) {
                        close();
                        r = "ok";
                    } else if (line.equals("quit")) {
                        close();
                        out.write("ok\n".getBytes("UTF-8"));
                        out.flush();
                        System.exit(0);
                        return;
                    } else r = "err unknown";
                } catch (Throwable t) {
                    r = "err " + t;
                }
                out.write((r + "\n").getBytes("UTF-8"));
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            close();
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Creates the controller. true = real pad (uhid), false = key presses only. */
    static boolean open() {
        if (uhid != null) return true;
        keysMode = false;
        try {
            RandomAccessFile f = new RandomAccessFile("/dev/uhid", "rw");
            ByteBuffer b = ByteBuffer.allocate(EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(UHID_CREATE2);
            putStr(b, NAME, 128);
            putStr(b, "zhplay/gamepad0", 64);
            putStr(b, "zhplay-phone-pad", 64);
            b.putShort((short) DESCRIPTOR.length);
            b.putShort((short) 0x03);                            // BUS_USB
            b.putInt(VID);
            b.putInt(PID);
            b.putInt(0x0114);
            b.putInt(0);
            b.put(DESCRIPTOR);
            f.write(b.array());
            uhid = f;
            report(new byte[]{0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0});
            return true;
        } catch (Throwable t) {
            keysMode = true;
            return false;
        }
    }

    static void close() {
        RandomAccessFile f = uhid;
        uhid = null;
        if (f != null) {
            try {
                ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(UHID_DESTROY);
                f.write(b.array());
            } catch (Throwable ignored) {
            }
            try {
                f.close();
            } catch (Throwable ignored) {
            }
        }
        if (keysMode) {
            try {
                state(new byte[]{0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0});   // let go of everything
            } catch (Throwable ignored) {
            }
        }
    }

    /** 9-byte state from the phone. */
    static void state(byte[] r) throws Exception {
        if (r.length != 9) return;
        if (uhid != null) report(r);
        else if (keysMode) keys(r);
    }

    private static void report(byte[] r) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(4 + 2 + r.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(UHID_INPUT2);
        b.putShort((short) r.length);
        b.put(r);
        uhid.write(b.array());
    }

    // ------------------------------------------------------------------ fallback: gamepad key presses
    private static final int[] BTN_KEYS = {KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, 0, KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y, 0, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, 0, 0,
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_MODE,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, 0};

    private static void keys(byte[] r) throws Exception {
        int buttons = (r[0] & 255) | ((r[1] & 255) << 8);
        for (int i = 0; i < 16; i++) {
            int bit = 1 << i;
            if (BTN_KEYS[i] != 0 && (buttons & bit) != (lastButtons & bit)) key(BTN_KEYS[i], (buttons & bit) != 0);
        }
        lastButtons = buttons;
        boolean lt = (r[5] & 255) > 128, rt = (r[8] & 255) > 128;
        if (lt != lastLt) key(KeyEvent.KEYCODE_BUTTON_L2, lt);
        if (rt != lastRt) key(KeyEvent.KEYCODE_BUTTON_R2, rt);
        lastLt = lt;
        lastRt = rt;
        // D-pad, or the left stick pushed far, as arrow keys
        int hat = r[2] & 15;
        if (hat > 7) hat = stickDir((r[3] & 255) - 128, (r[4] & 255) - 128);
        if (hat != lastHat) {
            dpad(lastHat, false);
            dpad(hat, true);
            lastHat = hat;
        }
    }

    private static int stickDir(int x, int y) {
        if (x * x + y * y < 70 * 70) return 8;
        double a = Math.toDegrees(Math.atan2(x, -y));            // 0 = up, clockwise
        return (int) Math.round(((a + 360) % 360) / 45.0) % 8;
    }

    private static void dpad(int hat, boolean down) throws Exception {
        if (hat > 7) return;
        boolean up = hat == 7 || hat == 0 || hat == 1, right = hat >= 1 && hat <= 3, dn = hat >= 3 && hat <= 5, left = hat >= 5;
        if (up) key(KeyEvent.KEYCODE_DPAD_UP, down);
        if (right) key(KeyEvent.KEYCODE_DPAD_RIGHT, down);
        if (dn) key(KeyEvent.KEYCODE_DPAD_DOWN, down);
        if (left) key(KeyEvent.KEYCODE_DPAD_LEFT, down);
    }

    private static void key(int code, boolean down) throws Exception {
        if (inject == null) return;
        long now = SystemClock.uptimeMillis();
        KeyEvent e = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0, 0, -1, 0, 0,
                InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_DPAD);
        inject.invoke(im, e, 0);
    }

    // ------------------------------------------------------------------ helpers
    private static void putStr(ByteBuffer b, String s, int len) throws Exception {
        byte[] v = s.getBytes("UTF-8");
        int n = Math.min(v.length, len - 1);
        b.put(v, 0, n);
        for (int i = n; i < len; i++) b.put((byte) 0);
    }

    static byte[] bytes(int... v) {
        byte[] o = new byte[v.length];
        for (int i = 0; i < v.length; i++) o[i] = (byte) v[i];
        return o;
    }

    static byte[] hex(String h) {
        byte[] o = new byte[h.length() / 2];
        for (int i = 0; i < o.length; i++) o[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return o;
    }
}
