package com.mytv.player;

import java.util.List;

/**
 * Poweramp-style sound engine for the phone music player (the engine itself is {@link FxEngine}).
 * Same calls as before for the music player, the browser and the curve view; {@link #VIDEO} is a
 * second, separate engine with its own settings for ZH Play's video player.
 */
public final class MusicFx {
    private MusicFx() {
    }

    /** The music player's engine (settings "mfx_…", as always). */
    public static final FxEngine M = new FxEngine("mfx_");
    /** The video player's engine (settings "vfx_…"): its own EQ, presets in common. */
    public static final FxEngine VIDEO = new FxEngine("vfx_");
    /** On the phone: a copy of the TV video player's settings; every change goes to the TV (TvFxSync). */
    public static final FxEngine TV = new FxEngine("tvfx_");

    public static final int[] FREQS = FxEngine.FREQS;
    public static final String[] LABELS = FxEngine.LABELS;
    public static final int MIN = FxEngine.MIN, MAX = FxEngine.MAX;
    public static final String[] PRESETS = FxEngine.PRESETS;

    /** Told about every change of the music EQ (the browser applies the same EQ to its pages). */
    public static volatile Runnable onChange;

    public static boolean on() {
        return M.on();
    }

    public static void setOn(boolean v) {
        M.setOn(v);
    }

    public static int[] bands() {
        return M.bands();
    }

    public static void setBands(int[] b) {
        M.setBands(b);
    }

    public static void preset(int i) {
        M.preset(i);
    }

    public static int presetIndex() {
        return M.presetIndex();
    }

    public static int preamp() {
        return M.preamp();
    }

    public static void setPreamp(int mb) {
        M.setPreamp(mb);
    }

    public static int bassTone() {
        return M.bassTone();
    }

    public static int trebleTone() {
        return M.trebleTone();
    }

    public static void setTone(int bass, int treble) {
        M.setTone(bass, treble);
    }

    public static boolean limiterOn() {
        return M.limiterOn();
    }

    public static int limiterTh() {
        return M.limiterTh();
    }

    public static boolean advanced() {
        return FxEngine.advanced();
    }

    public static int[] effective() {
        return M.effective();
    }

    public static float responseDb(float hz, int[] eff) {
        return M.responseDb(hz, eff);
    }

    public static List<String> userPresets() {
        return M.userPresets();
    }

    public static void saveUser(String name) {
        M.saveUser(name);
    }

    public static void loadUser(String name) {
        M.loadUser(name);
    }

    public static void deleteUser(String name) {
        M.deleteUser(name);
    }

    public static String presetLabel() {
        return M.presetLabel();
    }

    public static int session() {
        return M.session();
    }

    public static void attach(int audioSession) {
        M.attach(audioSession);
    }

    public static void apply() {
        M.apply();
    }

    public static float[] balance() {
        return M.balance();
    }

    public static void release() {
        M.release();
    }
}
