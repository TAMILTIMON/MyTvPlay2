package com.mytv.player;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 🎮 TV side of the phone gamepad. The phone sends its controller state by UDP (fast, ~every change) to
 * {@link #UDP_PORT}; this passes it to {@link GamepadHid} (started through the Full remote / ADB), which is a real
 * controller for every game. Safety: no packets for 2 s → everything is let go; 10 min idle → the pad is removed.
 */
final class TvGamepad {
    private TvGamepad() {
    }

    static final int UDP_PORT = 5579;
    private static final byte[] NEUTRAL = {0, 0, 8, (byte) 128, (byte) 128, 0, (byte) 128, (byte) 128, 0};
    private static Socket line;
    private static BufferedReader lineIn;
    private static OutputStream lineOut;
    private static volatile DatagramSocket udp;
    private static volatile String mode = "";
    /** Only the phone that opened the pad may drive it (sent back with every packet). */
    private static volatile int token = new java.security.SecureRandom().nextInt();

    static int token() {
        return token;
    }

    /** Gets the pad ready. Returns "uhid" (real controller) / "keys" (buttons as keys), or throws why not. */
    static synchronized String start(Context c) throws Exception {
        if (!AdbClient.enabled())
            throw new Exception("Turn on the Full remote (ADB) on this TV first: phone remote - Settings - Full remote");
        String pong = ask("ping");
        if (pong == null || !pong.equals("pong " + GamepadHid.VERSION)) {
            if (pong != null) ask("quit");                          // an older helper from before an update
            closeLine();
            String apk = c.getApplicationInfo().sourceDir;
            AdbClient.shell(c, "(CLASSPATH=" + apk + " nohup app_process / " + GamepadHid.class.getName()
                    + " </dev/null >/dev/null 2>&1 &)");
            for (int i = 0; i < 30 && !("pong " + GamepadHid.VERSION).equals(pong); i++) {
                Thread.sleep(150);
                pong = ask("ping");
            }
            if (pong == null) throw new Exception("The gamepad helper didn't start on the TV - try again");
        }
        String r = ask("open");
        mode = r != null && r.endsWith("uhid") ? "uhid" : "keys";
        token = new java.security.SecureRandom().nextInt();
        listen();
        return mode;
    }

    static synchronized void stop() {
        ask("close");
        closeLine();
        DatagramSocket u = udp;
        udp = null;
        if (u != null) u.close();
        mode = "";
    }

    static String mode() {
        return mode;
    }

    /** Receives the phone's packets: 'Z' 'G' token(4) seq(2) state(9) = 17 bytes. */
    private static void listen() throws Exception {
        if (udp != null && !udp.isClosed()) return;
        final DatagramSocket u = new DatagramSocket(null);
        u.setReuseAddress(true);
        u.bind(new InetSocketAddress(UDP_PORT));
        u.setSoTimeout(500);
        udp = u;
        Thread t = new Thread(() -> {
            byte[] buf = new byte[64];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            int lastSeq = -1;
            long last = System.currentTimeMillis();
            boolean neutral = true;
            StringBuilder sb = new StringBuilder(24);
            while (udp == u && !u.isClosed()) {
                try {
                    u.receive(p);
                    if (p.getLength() < 17 || buf[0] != 'Z' || buf[1] != 'G') continue;
                    int tk = ((buf[2] & 255) << 24) | ((buf[3] & 255) << 16) | ((buf[4] & 255) << 8) | (buf[5] & 255);
                    if (tk != token) continue;                             // not the phone that opened the pad
                    int seq = ((buf[6] & 255) << 8) | (buf[7] & 255);
                    if (lastSeq >= 0) {
                        int d = (seq - lastSeq) & 0xFFFF;
                        if (d == 0 || d > 0x8000) continue;             // old / repeated packet
                    }
                    lastSeq = seq;
                    last = System.currentTimeMillis();
                    sb.setLength(0);
                    for (int i = 8; i < 17; i++) {
                        sb.append(Character.forDigit((buf[i] >> 4) & 15, 16)).append(Character.forDigit(buf[i] & 15, 16));
                    }
                    send("s " + sb);
                    neutral = false;
                } catch (java.net.SocketTimeoutException idle) {
                    long gap = System.currentTimeMillis() - last;
                    if (!neutral && gap > 2000) {                       // phone went quiet: let go of everything
                        send("s " + hex(NEUTRAL));
                        neutral = true;
                        lastSeq = -1;                                   // the phone may start counting again
                    }
                    if (gap > 10 * 60_000) {
                        stop();
                        return;
                    }
                } catch (Throwable e) {
                    if (udp != u) return;
                }
            }
        }, "zh-gamepad");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    // ------------------------------------------------------------------ the line to GamepadHid
    private static synchronized boolean openLine() {
        if (line != null && !line.isClosed()) return true;
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", GamepadHid.PORT), 300);
            s.setTcpNoDelay(true);
            s.setSoTimeout(2500);
            line = s;
            lineIn = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            lineOut = s.getOutputStream();
            if (!mode.isEmpty()) {                                     // reconnected: the pad needs creating again
                lineOut.write("open\n".getBytes("UTF-8"));
                lineOut.flush();
                lineIn.readLine();
            }
            return true;
        } catch (Exception e) {
            closeLine();
            return false;
        }
    }

    private static synchronized void closeLine() {
        try {
            if (line != null) line.close();
        } catch (Exception ignored) {
        }
        line = null;
        lineIn = null;
        lineOut = null;
    }

    private static synchronized String ask(String cmd) {
        if (!openLine()) return null;
        try {
            lineOut.write((cmd + "\n").getBytes("UTF-8"));
            lineOut.flush();
            return lineIn.readLine();
        } catch (Exception e) {
            closeLine();
            return null;
        }
    }

    private static synchronized void send(String cmd) {
        if (!openLine()) return;
        try {
            lineOut.write((cmd + "\n").getBytes("UTF-8"));
            lineOut.flush();
        } catch (Exception e) {
            closeLine();
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }
}
