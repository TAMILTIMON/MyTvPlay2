package com.mytv.player;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * A small MPEG-TS writer (the format TV streams use): H.264 video + one audio track (AAC / AC-3 / E-AC-3 / MP3 / DTS).
 * Streamable: the TV can start playing as soon as the first bytes arrive. Pure Java.
 */
final class TsMux {
    static final int A_NONE = 0, A_AAC = 0x0F, A_MP3 = 0x03, A_AC3 = 0x81, A_EAC3 = 0x87, A_DTS = 0x82;

    interface Out {
        void write(byte[] b, int off, int len) throws java.io.IOException;
    }

    private static final int PID_PMT = 0x1000, PID_V = 0x100, PID_A = 0x101;
    private final Out out;
    private final int audioType;
    private final int[] cc = new int[0x2000];
    private final byte[] pkt = new byte[188];
    private long lastTables = -1;
    private final ByteArrayOutputStream pes = new ByteArrayOutputStream(256 * 1024);
    private byte[] aacCfg;                                   // AAC: AudioSpecificConfig → ADTS headers

    TsMux(Out out, int audioType) {
        this.out = out;
        this.audioType = audioType;
    }

    void aacConfig(byte[] asc) {
        aacCfg = asc;
    }

    // ------------------------------------------------------------------ tables

    private void tables() throws java.io.IOException {
        // PAT
        byte[] pat = {0x00, (byte) 0xB0, 0x0D, 0x00, 0x01, (byte) 0xC1, 0x00, 0x00, 0x00, 0x01, (byte) (0xE0 | (PID_PMT >> 8)), (byte) PID_PMT, 0, 0, 0, 0};
        crc(pat, 0, 12);
        section(0, pat);
        // PMT
        ByteArrayOutputStream m = new ByteArrayOutputStream();
        m.write(0x02);
        int esLen = 5 + (audioType != A_NONE ? 5 : 0);
        int secLen = 9 + esLen + 4;
        m.write(0xB0 | (secLen >> 8));
        m.write(secLen & 0xFF);
        m.write(0x00);
        m.write(0x01);
        m.write(0xC1);
        m.write(0x00);
        m.write(0x00);
        m.write(0xE0 | (PID_V >> 8));                          // PCR on the video
        m.write(PID_V & 0xFF);
        m.write(0xF0);
        m.write(0x00);
        m.write(0x1B);                                           // H.264
        m.write(0xE0 | (PID_V >> 8));
        m.write(PID_V & 0xFF);
        m.write(0xF0);
        m.write(0x00);
        if (audioType != A_NONE) {
            m.write(audioType);
            m.write(0xE0 | (PID_A >> 8));
            m.write(PID_A & 0xFF);
            m.write(0xF0);
            m.write(0x00);
        }
        m.write(0);
        m.write(0);
        m.write(0);
        m.write(0);
        byte[] pmt = m.toByteArray();
        crc(pmt, 0, pmt.length - 4);
        section(PID_PMT, pmt);
    }

    private void section(int pid, byte[] sec) throws java.io.IOException {
        java.util.Arrays.fill(pkt, (byte) 0xFF);
        pkt[0] = 0x47;
        pkt[1] = (byte) (0x40 | (pid >> 8));
        pkt[2] = (byte) pid;
        pkt[3] = (byte) (0x10 | (cc[pid]++ & 0x0F));
        pkt[4] = 0;                                              // pointer field
        System.arraycopy(sec, 0, pkt, 5, Math.min(sec.length, 183));
        out.write(pkt, 0, 188);
    }

    /** CRC-32/MPEG2 over b[from .. from+len) written at b[from+len .. +4). */
    private static void crc(byte[] b, int from, int len) {
        int c = 0xFFFFFFFF;
        for (int i = from; i < from + len; i++) {
            c ^= (b[i] & 0xFF) << 24;
            for (int k = 0; k < 8; k++) c = (c & 0x80000000) != 0 ? (c << 1) ^ 0x04C11DB7 : c << 1;
        }
        b[from + len] = (byte) (c >>> 24);
        b[from + len + 1] = (byte) (c >>> 16);
        b[from + len + 2] = (byte) (c >>> 8);
        b[from + len + 3] = (byte) c;
    }

    // ------------------------------------------------------------------ PES

    private static void putTs(ByteArrayOutputStream o, int marker, long t) {
        o.write((int) (marker << 4 | ((t >> 29) & 0x0E) | 1));
        o.write((int) (t >> 22));
        o.write((int) (((t >> 14) & 0xFE) | 1));
        o.write((int) (t >> 7));
        o.write((int) (((t << 1) & 0xFE) | 1));
    }

    /** One H.264 access unit (Annex-B, with start codes). pts90 = 90 kHz. */
    void video(ByteBuffer data, int size, long pts90, boolean key, byte[] spsPps) throws java.io.IOException {
        if (key || lastTables < 0 || pts90 - lastTables > 45000) {
            tables();
            lastTables = pts90;
        }
        pes.reset();
        pes.write(0);
        pes.write(0);
        pes.write(1);
        pes.write(0xE0);
        pes.write(0);                                            // length 0 = unbounded (video)
        pes.write(0);
        pes.write(0x80);
        pes.write(0x80);                                         // PTS only
        pes.write(5);
        putTs(pes, 2, pts90);
        pes.write(0);
        pes.write(0);
        pes.write(0);
        pes.write(1);
        pes.write(0x09);                                         // access unit delimiter
        pes.write(0xF0);
        if (key && spsPps != null) pes.write(spsPps, 0, spsPps.length);
        byte[] tmp = new byte[size];
        data.get(tmp, 0, size);
        pes.write(tmp, 0, size);
        packets(PID_V, pes.toByteArray(), true, pts90 - 9000 < 0 ? 0 : pts90 - 9000);   // PCR a little before the PTS
    }

    /** One audio frame (raw from the file; AAC gets an ADTS header). */
    void audio(byte[] frame, int len, long pts90) throws java.io.IOException {
        if (audioType == A_NONE || lastTables < 0) return;          // wait for the first video picture
        pes.reset();
        boolean priv = audioType == A_AC3 || audioType == A_EAC3 || audioType == A_DTS;
        int hdr = audioType == A_AAC ? 7 : 0;
        int plen = 3 + 5 + hdr + len;
        pes.write(0);
        pes.write(0);
        pes.write(1);
        pes.write(priv ? 0xBD : 0xC0);
        pes.write(plen >> 8);
        pes.write(plen & 0xFF);
        pes.write(0x80);
        pes.write(0x80);
        pes.write(5);
        putTs(pes, 2, pts90);
        if (audioType == A_AAC) {
            int obj = 2, fi = 4, ch = 2;
            if (aacCfg != null && aacCfg.length >= 2) {
                obj = (aacCfg[0] & 0xFF) >> 3;
                fi = ((aacCfg[0] & 0x07) << 1) | ((aacCfg[1] & 0xFF) >> 7);
                ch = ((aacCfg[1] & 0xFF) >> 3) & 0x0F;
            }
            int fl = len + 7;
            pes.write(0xFF);
            pes.write(0xF1);
            int prof = obj >= 1 && obj <= 4 ? obj - 1 : 1;          // HE-AAC (5, 29): signalled as LC (SBR is found by the player)
            pes.write((prof << 6) | (fi << 2) | (ch >> 2));
            pes.write(((ch & 3) << 6) | (fl >> 11));
            pes.write((fl >> 3) & 0xFF);
            pes.write(((fl & 7) << 5) | 0x1F);
            pes.write(0xFC);
        }
        pes.write(frame, 0, len);
        packets(PID_A, pes.toByteArray(), false, -1);
    }

    private void packets(int pid, byte[] p, boolean video, long pcr) throws java.io.IOException {
        int pos = 0;
        boolean first = true;
        while (pos < p.length) {
            int left = p.length - pos;
            boolean withPcr = first && pcr >= 0;
            int afMin = withPcr ? 8 : 0;                         // adaptation field size (incl. length byte)
            int room = 184 - afMin;
            int af = afMin;
            if (left < room) af = 184 - left;                       // stuffing for the last piece
            int i = 0;
            pkt[i++] = 0x47;
            pkt[i++] = (byte) ((first ? 0x40 : 0) | (pid >> 8));
            pkt[i++] = (byte) pid;
            pkt[i++] = (byte) ((af > 0 ? 0x30 : 0x10) | (cc[pid]++ & 0x0F));
            if (af > 0) {
                pkt[i++] = (byte) (af - 1);
                if (af > 1) {
                    int flags = withPcr ? 0x10 : 0;
                    if (first && video) flags |= 0x40;           // random access
                    pkt[i++] = (byte) flags;
                    int used = 2;
                    if (withPcr) {
                        long base = pcr;
                        pkt[i++] = (byte) (base >> 25);
                        pkt[i++] = (byte) (base >> 17);
                        pkt[i++] = (byte) (base >> 9);
                        pkt[i++] = (byte) (base >> 1);
                        pkt[i++] = (byte) (((base & 1) << 7) | 0x7E);
                        pkt[i++] = 0;
                        used += 6;
                    }
                    for (; used < af; used++) pkt[i++] = (byte) 0xFF;
                }
            }
            int n = 188 - i;
            System.arraycopy(p, pos, pkt, i, n);
            pos += n;
            out.write(pkt, 0, 188);
            first = false;
        }
    }
}
