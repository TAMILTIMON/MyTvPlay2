package com.mytv.player;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.widget.Toast;

/**
 * Back to the TV's own home screen: undoes what ZH Home and the ZH Home .bat files changed.
 *
 * From the TV (ZH Home setup → "Back to the TV's original home screen"):
 *  • the Home button helper goes off, ZH Home stops being a home screen (it can be switched on again in
 *    ZH Play → Settings → ZH Home);
 *  • with the Full remote (ADB) on, the apps the .bat turned off come back on, Netflix may run in the background
 *    again and the animations are back — the same as zh-home-undo.bat does from a computer.
 * Safety: if the TV's own home screen is still turned off (Motorola .bat step 4) and ADB can't turn it back on,
 * ZH Home stays — a TV with no home screen at all would be stuck.
 */
final class ZhHomeUndo {
    private ZhHomeUndo() {
    }

    /** ZH Home switched off by the person (App.zhHomeSwitch keeps it off). */
    static final String K_OFF = "zh_home_off";

    /** Everything the ZH Home .bat files can turn off (all three TVs). The TV's own home and setup come first. */
    static final String[] PKGS = {
            "com.google.android.apps.tv.launcherx", "com.google.android.tungsten.setupwraith", "com.google.android.tvlauncher",
            "com.google.android.katniss",
            "com.google.android.youtube.tvmusic", "com.google.android.videos", "com.google.android.feedback",
            "com.google.android.tv.bugreportsender",
            "com.smartdevice.recordactivation", "com.smartdevice.aftersale", "com.android.tv.feedbackconsent",
            "com.android.adservices.api", "com.android.ondevicepersonalization.services", "com.android.federatedcompute.services",
            "com.smartdevice.recommendation", "com.smartdevice.leanbacklauncher.customizer",
            "com.Smartdevice.emanual", "com.android.healthconnect.controller", "com.android.health.connect.backuprestore",
            "com.smartdevice.dailymanage", "com.smartdevice.myapp", "com.google.android.play.games", "tv.mopa.ginga",
            "org.obs.mhegservice",
            "com.audiocn.karaoke.global.micmanager", "com.loostone.tuning", "com.amazon.amazonvideo.livingroom",
            "com.netflix.tokenmanager", "com.google.android.apps.mediashell", "com.mediatek.dialservice",
            "com.smartdevice.dtv.icast"};

    static boolean off() {
        return Store.getBool(K_OFF, false);
    }

    /** The shell line that puts everything back (also printed for zh-home-undo.bat). */
    static String script(Context c) {
        StringBuilder sb = new StringBuilder();
        for (String p : PKGS) sb.append("pm enable ").append(p).append(" >/dev/null 2>&1; ");
        sb.append("cmd appops set com.netflix.ninja RUN_ANY_IN_BACKGROUND default >/dev/null 2>&1; ");
        sb.append("cmd appops set com.netflix.ninja RUN_IN_BACKGROUND default >/dev/null 2>&1; ");
        sb.append("cmd appops write-settings >/dev/null 2>&1; ");
        sb.append("settings put global window_animation_scale 1; settings put global transition_animation_scale 1; ");
        sb.append("settings put global animator_duration_scale 1; settings put secure screensaver_enabled 1; ");
        sb.append("cmd role remove-role-holder --user 0 android.app.role.HOME ").append(c.getPackageName()).append(" >/dev/null 2>&1; ");
        sb.append("echo done");
        return sb.toString();
    }

    /** Is one of the TV's own home screens there and switched on? (Settings' stand-in screen doesn't count.) */
    static boolean stockHomeReady(Context c) {
        try {
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            for (ResolveInfo ri : c.getPackageManager().queryIntentActivities(q, 0)) {
                String p = ri.activityInfo.packageName;
                if (p.equals(c.getPackageName()) || p.equals("com.android.settings") || p.equals("com.android.tv.settings")
                        || p.contains("setupwizard") || p.contains("setupwraith") || p.contains("provision")) continue;
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static void dialog(final Activity a) {
        String msg = T.t("This puts the TV back the way it was:") + "\n\n"
                + "• " + T.t("Home opens the TV's own home screen again (Google TV / PatchWall)") + "\n"
                + "• " + T.t("the Home button helper turns off") + "\n"
                + (AdbClient.enabled()
                ? "• " + T.t("apps the ZH Home .bat file turned off come back on, Google Assistant included; animations come back") + "\n"
                : "• " + T.t("apps the .bat file turned off stay off for now: run zh-home-undo.bat on the computer for those (or turn on the Full remote (ADB) in ZH Play settings and do this again)") + "\n")
                + "\n" + T.t("ZH Play stays, with all its features. ZH Home can be switched on again: ZH Play → Settings → ZH Home.");
        new GlassDialog(a).setTitle(T.t("Back to the TV's original home screen?")).setMessage(msg)
                .setPositiveButton(T.t("Undo now"), (d, w) -> run(a))
                .setNegativeButton(T.t("Cancel"), null).show();
    }

    static void run(final Activity a) {
        Store.putBool(ZhLauncherActivity.K_REDIRECT, false);      // the Home button helper: off
        UiKit.makeToast(a, T.t("Putting the TV back…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String err = null;
            if (AdbClient.enabled()) {
                try {
                    AdbClient.shell(a, script(a));
                } catch (Throwable e) {
                    err = e.getMessage();
                }
            }
            final String e2 = err;
            a.runOnUiThread(() -> finish(a, e2));
        }).start();
    }

    private static void finish(final Activity a, String adbError) {
        if (!stockHomeReady(a)) {                                 // never leave the TV without a home screen
            new GlassDialog(a).setTitle(T.t("ZH Home stays for now"))
                    .setMessage(T.t("The TV's own home screen is still turned off (by the .bat file's step 4), so ZH Home must stay or the TV would have no home screen.")
                            + "\n\n" + T.t("On the computer run zh-home-undo.bat (it turns the TV's home screen back on first), or turn on ZH Play → Settings → Full remote (ADB) and try again.")
                            + (adbError == null ? "" : "\n\n" + adbError))
                    .setPositiveButton(T.t("OK"), null).show();
            return;
        }
        setOff(a, true);
        UiKit.makeToast(a, T.t("Done — Home opens the TV's own home screen. ZH Play → Settings → ZH Home brings ZH Home back."), Toast.LENGTH_LONG).show();
        try {
            a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
        if (a instanceof ZhLauncherActivity) a.finish();
    }

    /** Switch ZH Home off (no longer a home screen) or on again. */
    static void setOff(Context c, boolean off) {
        Store.putBool(K_OFF, off);
        if (off) Store.putBool(ZhLauncherActivity.K_REDIRECT, false);
        try {
            ComponentName cn = new ComponentName(c, ZhLauncherActivity.class);
            c.getPackageManager().setComponentEnabledSetting(cn, off ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) {
        }
        if (off) try {                                    // gear-button helper goes with it (Google TV handles it again)
            c.getPackageManager().setComponentEnabledSetting(new ComponentName(c, ZhSettingsKeyActivity.class),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) {
        }
    }

    /** ZH Play → Settings → ZH Home. */
    static void settingsItem(final Activity a) {
        if (!Ui.isTv(a)) {
            UiKit.makeToast(a, T.t("ZH Home is the TV's home screen — change it on the TV"), Toast.LENGTH_LONG).show();
            return;
        }
        if (off()) {
            new GlassDialog(a).setTitle(T.t("Turn ZH Home on again?"))
                    .setMessage(T.t("ZH Home comes back. Then, in ZH Home: Settings → ZH Home setup → Home button helper, to make the Home button open it."))
                    .setPositiveButton(T.t("Turn on"), (d, w) -> {
                        setOff(a, false);
                        try {
                            a.startActivity(new Intent(a, ZhLauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } catch (Throwable ignored) {
                        }
                    }).setNegativeButton(T.t("Cancel"), null).show();
        } else dialog(a);
    }
}
