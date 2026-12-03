package com.mytv.player;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.InputType;
import android.util.Base64;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * ZH Browser saved passwords.
 * Passwords are encrypted with a key kept in Android's hardware key store (it never leaves the phone and isn't in backups).
 * Filling, showing or copying a password asks for the fingerprint / face / screen lock first.
 */
final class BrowserPasswords {
    private BrowserPasswords() {
    }

    static final String KEY = "b_pw", NEVER = "b_pw_never";
    private static final String ALIAS = "zh_browser_passwords";
    static final int REQ_AUTH = 76;

    static boolean enabled() {
        return Store.getBool("b_pw_on", true);
    }

    static boolean askAuth() {
        return Store.getBool("b_pw_auth", true);
    }

    // ================================================================== the encrypted list

    static final class Login {
        String host, user, enc;
        long when;

        String password() {
            return decrypt(enc);
        }
    }

    static List<Login> all() {
        List<Login> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Store.getStr(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Login x = new Login();
                x.host = o.optString("h");
                x.user = o.optString("u");
                x.enc = o.optString("p");
                x.when = o.optLong("t");
                l.add(x);
            }
        } catch (Exception ignored) {
        }
        return l;
    }

    private static void saveAll(List<Login> l) {
        JSONArray a = new JSONArray();
        try {
            for (Login x : l) a.put(new JSONObject().put("h", x.host).put("u", x.user).put("p", x.enc).put("t", x.when));
        } catch (Exception ignored) {
        }
        Store.putStr(KEY, a.toString());
    }

    static List<Login> forHost(String host) {
        List<Login> out = new ArrayList<>();
        String h = bare(host);
        if (h.isEmpty()) return out;
        for (Login x : all()) if (bare(x.host).equals(h)) out.add(x);
        return out;
    }

    /** example.com and www.example.com / m.example.com share passwords. */
    static String bare(String host) {
        if (host == null) return "";
        return host.toLowerCase(java.util.Locale.ROOT).replaceFirst("^(www\\d?|m|mobile|login|accounts?)\\.", "");
    }

    static boolean known(String host, String user, String pass) {
        for (Login x : forHost(host)) if (x.user.equals(user) && pass.equals(x.password())) return true;
        return false;
    }

    static boolean save(String host, String user, String pass) {
        String enc = encrypt(pass);
        if (enc == null) return false;
        List<Login> l = all();
        for (int i = l.size() - 1; i >= 0; i--) {
            if (bare(l.get(i).host).equals(bare(host)) && l.get(i).user.equals(user)) l.remove(i);
        }
        Login x = new Login();
        x.host = host;
        x.user = user;
        x.enc = enc;
        x.when = System.currentTimeMillis();
        l.add(0, x);
        saveAll(l);
        return true;
    }

    static void delete(Login d) {
        List<Login> l = all();
        for (int i = l.size() - 1; i >= 0; i--) {
            if (l.get(i).host.equals(d.host) && l.get(i).user.equals(d.user)) l.remove(i);
        }
        saveAll(l);
    }

    static boolean never(String host) {
        try {
            JSONArray a = new JSONArray(Store.getStr(NEVER, "[]"));
            for (int i = 0; i < a.length(); i++) if (bare(a.getString(i)).equals(bare(host))) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    static void setNever(String host, boolean on) {
        try {
            JSONArray a = new JSONArray(Store.getStr(NEVER, "[]")), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!bare(a.getString(i)).equals(bare(host))) out.put(a.getString(i));
            if (on) out.put(bare(host));
            Store.putStr(NEVER, out.toString());
        } catch (Exception ignored) {
        }
    }

    // ================================================================== key store encryption (AES-GCM)

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    private static String encrypt(String plain) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV(), ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String decrypt(String enc) {
        try {
            String[] p = enc.split(":");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    // ================================================================== fingerprint / face / screen lock

    interface Ok {
        void ok();
    }

    private static Ok pending;

    /** Asks for the fingerprint, face or screen lock. A phone with no screen lock has nothing to check: goes straight on. */
    static void auth(final Activity a, String title, final Ok ok) {
        KeyguardManager km = (KeyguardManager) a.getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardSecure()) {
            ok.ok();
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.hardware.biometrics.BiometricPrompt.Builder b = new android.hardware.biometrics.BiometricPrompt.Builder(a)
                        .setTitle(title).setSubtitle(T.t("Use your fingerprint, face or screen lock"));
                if (Build.VERSION.SDK_INT >= 30) {
                    b.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
                            | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
                } else {
                    //noinspection deprecation
                    b.setDeviceCredentialAllowed(true);
                }
                b.build().authenticate(new CancellationSignal(), a.getMainExecutor(),
                        new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult r) {
                                ok.ok();
                            }
                        });
                return;
            } catch (Throwable ignored) {
                // fall back to the screen lock screen
            }
        }
        @SuppressWarnings("deprecation")
        Intent i = km.createConfirmDeviceCredentialIntent(title, T.t("Confirm it's you"));
        if (i == null) {
            ok.ok();
            return;
        }
        pending = ok;
        a.startActivityForResult(i, REQ_AUTH);
    }

    /** From the screen's onActivityResult. */
    static boolean onResult(int req, int res) {
        if (req != REQ_AUTH) return false;
        Ok o = pending;
        pending = null;
        if (o != null && res == Activity.RESULT_OK) o.ok();
        return true;
    }

    // ================================================================== page scripts

    /** Watches log-in forms: when one is sent, tells the app the user name and password (window.ZHPass.seen). */
    static final String WATCH_JS = "(function(){if(window.__zhpw)return;window.__zhpw=1;"
            + "function grab(root){try{var ps=(root||document).querySelectorAll('input[type=password]');var p=null;"
            + "for(var i=0;i<ps.length;i++){if(ps[i].value){p=ps[i];break;}}if(!p)return;"
            + "var f=p.form||document,ins=f.querySelectorAll('input'),u='';"
            + "for(var j=0;j<ins.length;j++){var e=ins[j];if(e===p)break;var t=(e.type||'text').toLowerCase();"
            + "if((t=='text'||t=='email'||t=='tel')&&e.value)u=e.value;}"
            + "if(!u){var c=document.querySelector('input[autocomplete=username],input[type=email],input[name*=user i],input[name*=email i],input[id*=user i]');if(c&&c.value)u=c.value;}"
            + "ZHPass.seen(u||'',p.value,location.host);}catch(x){}}"
            + "document.addEventListener('submit',function(e){grab(e.target);},true);"
            + "document.addEventListener('click',function(e){var b=e.target&&e.target.closest?e.target.closest('button,input[type=submit],[role=button]'):null;if(b)grab(b.form||document);},true);"
            + "document.addEventListener('keydown',function(e){if(e.key=='Enter'&&e.target&&e.target.type=='password')grab(e.target.form||document);},true);"
            + "window.addEventListener('beforeunload',function(){grab(document);});"
            + "})()";

    static final String HAS_FORM_JS = "(function(){return !!document.querySelector('input[type=password]');})()";

    /** Puts a user name and password into the log-in form (also when the site uses React / Vue fields). */
    static String fillJs(String user, String pass) {
        return "(function(u,p){function set(e,v){try{var s=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;s.call(e,v);}catch(x){e.value=v;}"
                + "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));}"
                + "var p0=document.querySelector('input[type=password]');if(p0)set(p0,p);"
                + "var f=p0&&p0.form?p0.form:document,ins=f.querySelectorAll('input'),uf=null;"
                + "for(var j=0;j<ins.length;j++){var e=ins[j];if(e===p0)break;var t=(e.type||'text').toLowerCase();if(t=='text'||t=='email'||t=='tel')uf=e;}"
                + "if(!uf)uf=document.querySelector('input[autocomplete=username],input[type=email]');if(uf&&u)set(uf,u);"
                + "return !!p0;})(" + JSONObject.quote(user) + "," + JSONObject.quote(pass) + ")";
    }

    // ================================================================== saved passwords screen

    static void manager(final Activity a) {
        auth(a, T.t("Saved passwords"), () -> list(a));
    }

    private static void list(final Activity a) {
        final List<Login> l = all();
        List<String> names = new ArrayList<>();
        for (Login x : l) names.add("🔑 " + bare(x.host) + "  ·  " + (x.user.isEmpty() ? T.t("(no user name)") : x.user));
        names.add("➕ " + T.t("Add a password"));
        names.add("🚫 " + T.t("Never saved for") + "…");
        new UiDialog(a).setTitle(T.t("Saved passwords") + " · " + l.size())
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    if (w == l.size()) add(a);
                    else if (w == l.size() + 1) neverList(a);
                    else one(a, l.get(w));
                }).setNegativeButton(T.t("Close"), null).show();
    }

    private static void one(final Activity a, final Login x) {
        final String pw = x.password();
        String[] it = {T.t("Copy user name"), T.t("Copy password"), T.t("Show password"), T.t("Delete")};
        new UiDialog(a).setTitle(bare(x.host) + " · " + x.user).setItems(it, (d, w) -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (w == 0 && cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("user", x.user));
            else if (w == 1 && cm != null) {
                android.content.ClipData cd = android.content.ClipData.newPlainText("password", pw);
                if (Build.VERSION.SDK_INT >= 24) {                          // keep it out of the keyboard's clipboard preview
                    android.os.PersistableBundle e = new android.os.PersistableBundle();
                    e.putBoolean("android.content.extra.IS_SENSITIVE", true);
                    cd.getDescription().setExtras(e);
                }
                cm.setPrimaryClip(cd);
                UiKit.makeToast(a, T.t("Password copied"), Toast.LENGTH_SHORT).show();
            } else if (w == 2) {
                new UiDialog(a).setTitle(bare(x.host)).setMessage(x.user + "\n\n" + pw).setPositiveButton(T.t("OK"), null).show();
            } else if (w == 3) {
                new UiDialog(a).setTitle(T.t("Delete this password?")).setMessage(bare(x.host) + " · " + x.user)
                        .setPositiveButton(T.t("Delete"), (d2, w2) -> {
                            delete(x);
                            list(a);
                        }).setNegativeButton(T.t("Cancel"), null).show();
            }
        }).show();
    }

    private static void add(final Activity a) {
        final EditText site = field(a, T.t("Site (example.com)"), InputType.TYPE_TEXT_VARIATION_URI);
        final EditText user = field(a, T.t("User name or email"), InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        final EditText pass = field(a, T.t("Password"), InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 20), Ui.dp(a, 6), Ui.dp(a, 20), 0);
        box.addView(site);
        box.addView(user);
        box.addView(pass);
        new UiDialog(a).setTitle(T.t("Add a password")).setView(box).setPositiveButton(T.t("Save"), (d, w) -> {
            String h = site.getText().toString().trim().replaceFirst("^https?://", "").replaceFirst("/.*$", "");
            if (h.isEmpty() || pass.getText().length() == 0) return;
            if (!save(h, user.getText().toString().trim(), pass.getText().toString()))
                UiKit.makeToast(a, T.t("Can't save passwords on this Android version"), Toast.LENGTH_LONG).show();
            list(a);
        }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private static EditText field(Activity a, String hint, int variation) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        return e;
    }

    private static void neverList(final Activity a) {
        final List<String> n = new ArrayList<>();
        try {
            JSONArray j = new JSONArray(Store.getStr(NEVER, "[]"));
            for (int i = 0; i < j.length(); i++) n.add(j.getString(i));
        } catch (Exception ignored) {
        }
        if (n.isEmpty()) {
            UiKit.makeToast(a, T.t("No sites here — they appear when you tap \"Never\""), Toast.LENGTH_LONG).show();
            return;
        }
        new UiDialog(a).setTitle(T.t("Never saved for") + " — " + T.t("tap to remove")).setItems(n.toArray(new String[0]), (d, w) -> {
            setNever(n.get(w), false);
            neverList(a);
        }).setNegativeButton(T.t("Close"), null).show();
    }
}
