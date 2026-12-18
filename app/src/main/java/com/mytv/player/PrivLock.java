package com.mytv.player;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * ZH Browser → private tabs lock: its own PIN or pattern (or the phone's screen lock).
 * Only a salted SHA-256 of the PIN / pattern is kept. 5 wrong tries = 30 seconds wait.
 * Forgot it? Closing all private tabs (their data is deleted anyway) lets you set a new one.
 *
 * Keys: b_priv_lock (on/off) · b_priv_lock_type (phone|pin|pattern) · b_priv_lock_hash · b_priv_lock_salt ·
 *       b_priv_lock_len (PIN length) · b_priv_lock_bio (fingerprint also unlocks) · b_priv_lock_after (seconds) · b_priv_lock_wait.
 */
public final class PrivLock {
    private PrivLock() {
    }

    static final String PHONE = "phone", PIN = "pin", PATTERN = "pattern";
    private static int wrong;

    static boolean on() {
        return Store.getBool("b_priv_lock", false);
    }

    static String type() {
        String t = Store.getStr("b_priv_lock_type", PHONE);
        if ((PIN.equals(t) || PATTERN.equals(t)) && Store.getStr("b_priv_lock_hash", "").isEmpty()) return PHONE;
        return t;
    }

    /** Seconds away from the browser before private tabs lock. */
    static int after() {
        return Store.getInt("b_priv_lock_after", 0);                // default: lock right away
    }

    static boolean phoneSecure(Context c) {
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardSecure();
    }

    static String label(Context c) {
        String t = type();
        if (PIN.equals(t)) return T.t("PIN");
        if (PATTERN.equals(t)) return T.t("Pattern");
        return T.t(phoneSecure(c) ? "Phone screen lock" : "Phone screen lock (none set)");
    }

    // ------------------------------------------------------------------ hashing

    private static String hash(String salt, String secret) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((salt + ":" + secret).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return secret;
        }
    }

    private static void save(String type, String secret) {
        byte[] r = new byte[16];
        new SecureRandom().nextBytes(r);
        StringBuilder salt = new StringBuilder();
        for (byte b : r) salt.append(String.format("%02x", b & 0xff));
        Store.putStr("b_priv_lock_salt", salt.toString());
        Store.putStr("b_priv_lock_hash", hash(salt.toString(), secret));
        Store.putStr("b_priv_lock_type", type);
        Store.putInt("b_priv_lock_len", secret.length());
    }

    private static boolean matches(String secret) {
        return hash(Store.getStr("b_priv_lock_salt", ""), secret).equals(Store.getStr("b_priv_lock_hash", ""));
    }

    private static void clearSecret() {
        Store.putStr("b_priv_lock_hash", "");
        Store.putStr("b_priv_lock_salt", "");
        Store.putStr("b_priv_lock_type", PHONE);
    }

    // ------------------------------------------------------------------ unlock

    /**
     * Asks for the PIN / pattern / screen lock, then runs ok.
     * forgot (may be null): what "Forgot?" does — the browser closes all private tabs and clears the PIN / pattern.
     */
    static void unlock(final Activity a, String title, final Runnable ok, final Runnable forgot) {
        String t = type();
        if (PHONE.equals(t)) {
            BrowserPasswords.auth(a, title, ok::run);
            return;
        }
        final boolean pin = PIN.equals(t);
        LinearLayout box = column(a);
        final TextView msg = Ui.text(a, 14, Ui.DIM, false);
        msg.setGravity(Gravity.CENTER);
        msg.setText(T.t(pin ? "Enter your PIN" : "Draw your pattern"));
        box.addView(msg);
        final DialogInterface[] dlg = new DialogInterface[1];
        final Runnable success = () -> {
            wrong = 0;
            if (dlg[0] != null) dlg[0].dismiss();
            ok.run();
        };
        final Runnable fail = () -> {
            wrong++;
            if (wrong >= 5) {
                wrong = 0;
                Store.putStr("b_priv_lock_wait", String.valueOf(System.currentTimeMillis() + 30000));
            }
            msg.setTextColor(0xFFE5484D);
            msg.setText(T.t(pin ? "Wrong PIN" : "Wrong pattern") + waitText());
        };
        final EditText pinIn;
        if (pin) {
            pinIn = pinField(a);
            final int len = Store.getInt("b_priv_lock_len", 4);
            pinIn.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence c, int x, int y, int z) { }
                public void onTextChanged(CharSequence c, int x, int y, int z) { }
                public void afterTextChanged(Editable e) {
                    if (e.length() == len) {                        // typed as many digits as the PIN has: check at once
                        String s = e.toString();
                        if (waiting()) {
                            msg.setText(T.t("Too many tries") + waitText());
                            e.clear();
                        } else if (matches(s)) success.run();
                        else {
                            e.clear();
                            fail.run();
                        }
                    }
                }
            });
            box.addView(pinIn, wide(a, 12));
        } else {
            pinIn = null;
            PatternView pv = new PatternView(a);
            pv.listener = seq -> {
                if (waiting()) {
                    msg.setText(T.t("Too many tries") + waitText());
                    return false;
                }
                if (matches(seq)) {
                    success.run();
                    return true;
                }
                fail.run();
                return false;
            };
            box.addView(pv, new LinearLayout.LayoutParams(Ui.dp(a, 260), Ui.dp(a, 260)));
            ((LinearLayout.LayoutParams) pv.getLayoutParams()).gravity = Gravity.CENTER_HORIZONTAL;
        }
        LinearLayout btns = new LinearLayout(a);
        btns.setGravity(Gravity.CENTER);
        btns.setPadding(0, Ui.dp(a, 12), 0, 0);
        if (Store.getBool("b_priv_lock_bio", true) && phoneSecure(a)) {
            Button fp = Ui.button(a, T.t("Fingerprint"), false);
            fp.setTextSize(13);
            fp.setOnClickListener(v -> BrowserPasswords.auth(a, T.t("Unlock private tabs"), success::run));
            btns.addView(fp, btnLp(a));
        }
        if (forgot != null) {
            Button fg = Ui.button(a, T.t("Forgot?"), false);
            fg.setTextSize(13);
            fg.setOnClickListener(v -> new UiDialog(a).setTitle(T.t("Forgot PIN or pattern?"))
                    .setMessage(T.t("All private tabs will be closed (their history and cookies are deleted). Then you can set a new PIN or pattern in Browser settings → Private tabs."))
                    .setPositiveButton(T.t("Close private tabs"), (d, w) -> {
                        if (dlg[0] != null) dlg[0].dismiss();
                        clearSecret();
                        forgot.run();
                    }).setNegativeButton(T.t("Cancel"), null).show());
            btns.addView(fg, btnLp(a));
        }
        if (pin) {
            Button go = Ui.button(a, T.t("Unlock"), true);
            go.setTextSize(13);
            go.setOnClickListener(v -> {
                String s = pinIn.getText().toString();
                if (waiting()) msg.setText(T.t("Too many tries") + waitText());
                else if (matches(s)) success.run();
                else {
                    pinIn.setText("");
                    fail.run();
                }
            });
            btns.addView(go, btnLp(a));
        }
        box.addView(btns);
        dlg[0] = new UiDialog(a).setTitle(title).setView(box).show();
        if (pinIn != null) showKeyboard(pinIn);
    }

    private static boolean waiting() {
        long until = 0;
        try {
            until = Long.parseLong(Store.getStr("b_priv_lock_wait", "0"));
        } catch (Exception ignored) {
        }
        return System.currentTimeMillis() < until;
    }

    private static String waitText() {
        if (!waiting()) return "";
        long until = Long.parseLong(Store.getStr("b_priv_lock_wait", "0"));
        return " — " + T.t("try again in") + " " + ((until - System.currentTimeMillis()) / 1000 + 1) + " s";
    }

    // ------------------------------------------------------------------ setup

    /** Turn the lock on / change its type: asks for the current PIN or pattern first, then lets you pick. */
    static void setup(final Activity a, final Runnable done) {
        if (on() && !PHONE.equals(type())) unlock(a, T.t("Confirm current lock"), () -> choose(a, done), null);
        else choose(a, done);
    }

    private static void choose(final Activity a, final Runnable done) {
        final boolean tv = Ui.isTv(a);
        final List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(PIN);
        names.add(T.t("PIN (4 to 8 digits)"));
        if (!tv) {
            ids.add(PATTERN);
            names.add(T.t("Pattern"));
        }
        ids.add(PHONE);
        names.add(T.t(phoneSecure(a) ? "Phone screen lock / fingerprint" : "Phone screen lock (this device has none)"));
        new UiDialog(a).setTitle(T.t("Lock private tabs with"))
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    String id = ids.get(w);
                    if (PIN.equals(id)) newPin(a, done);
                    else if (PATTERN.equals(id)) newPattern(a, done);
                    else {
                        if (!phoneSecure(a))
                            UiKit.makeToast(a, T.t("This device has no screen lock, so nothing will be asked. Choose PIN or Pattern instead."), Toast.LENGTH_LONG).show();
                        clearSecret();
                        Store.putBool("b_priv_lock", true);
                        if (done != null) done.run();
                    }
                }).setNegativeButton(T.t("Cancel"), null).show();
    }

    private static void newPin(final Activity a, final Runnable done) {
        LinearLayout box = column(a);
        final TextView msg = Ui.text(a, 14, Ui.DIM, false);
        msg.setGravity(Gravity.CENTER);
        msg.setText(T.t("Choose a PIN (4 to 8 digits)"));
        box.addView(msg);
        final EditText in = pinField(a);
        box.addView(in, wide(a, 12));
        final String[] first = {null};
        final DialogInterface[] dlg = new DialogInterface[1];
        Button go = Ui.button(a, T.t("Next"), true);
        go.setOnClickListener(v -> {
            String s = in.getText().toString();
            if (first[0] == null) {
                if (s.length() < 4) {
                    msg.setText(T.t("At least 4 digits"));
                    return;
                }
                first[0] = s;
                in.setText("");
                msg.setText(T.t("Enter the same PIN again"));
                go.setText(T.t("Save"));
            } else if (!s.equals(first[0])) {
                first[0] = null;
                in.setText("");
                msg.setText(T.t("PINs did not match — choose a PIN again"));
                go.setText(T.t("Next"));
            } else {
                save(PIN, s);
                Store.putBool("b_priv_lock", true);
                dlg[0].dismiss();
                UiKit.makeToast(a, T.t("Private tabs PIN saved"), Toast.LENGTH_SHORT).show();
                if (done != null) done.run();
            }
        });
        LinearLayout.LayoutParams gl = wide(a, 12);
        box.addView(go, gl);
        dlg[0] = new UiDialog(a).setTitle(T.t("Private tabs PIN")).setView(box).setNegativeButton(T.t("Cancel"), null).show();
        showKeyboard(in);
    }

    private static void newPattern(final Activity a, final Runnable done) {
        LinearLayout box = column(a);
        final TextView msg = Ui.text(a, 14, Ui.DIM, false);
        msg.setGravity(Gravity.CENTER);
        msg.setText(T.t("Draw a pattern — join at least 4 dots"));
        box.addView(msg);
        final String[] first = {null};
        final DialogInterface[] dlg = new DialogInterface[1];
        PatternView pv = new PatternView(a);
        pv.listener = seq -> {
            if (seq.length() < 4) {
                msg.setText(T.t("Join at least 4 dots — try again"));
                return false;
            }
            if (first[0] == null) {
                first[0] = seq;
                msg.setText(T.t("Draw the same pattern again"));
                return true;
            }
            if (!seq.equals(first[0])) {
                first[0] = null;
                msg.setText(T.t("Patterns did not match — draw a new pattern"));
                return false;
            }
            save(PATTERN, seq);
            Store.putBool("b_priv_lock", true);
            dlg[0].dismiss();
            UiKit.makeToast(a, T.t("Private tabs pattern saved"), Toast.LENGTH_SHORT).show();
            if (done != null) done.run();
            return true;
        };
        box.addView(pv, new LinearLayout.LayoutParams(Ui.dp(a, 260), Ui.dp(a, 260)));
        ((LinearLayout.LayoutParams) pv.getLayoutParams()).gravity = Gravity.CENTER_HORIZONTAL;
        dlg[0] = new UiDialog(a).setTitle(T.t("Private tabs pattern")).setView(box).setNegativeButton(T.t("Cancel"), null).show();
    }

    /** Turning the lock off asks for the current PIN / pattern first. */
    static void turnOff(final Activity a, final Runnable done) {
        Runnable off = () -> {
            Store.putBool("b_priv_lock", false);
            clearSecret();
            if (done != null) done.run();
        };
        if (PHONE.equals(type())) off.run();
        else unlock(a, T.t("Turn off the lock"), off, null);
    }

    // ------------------------------------------------------------------ small views

    private static LinearLayout column(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 20), Ui.dp(a, 12), Ui.dp(a, 20), Ui.dp(a, 4));
        return box;
    }

    private static EditText pinField(Activity a) {
        EditText e = new EditText(a);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8)});
        e.setGravity(Gravity.CENTER);
        e.setTextSize(24);
        e.setLetterSpacing(0.4f);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.DIM);
        e.setHint("••••");
        e.setBackground(Ui.card(a, Ui.FIELD, Ui.STROKE, 16));
        e.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        return e;
    }

    private static LinearLayout.LayoutParams wide(Activity a, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, Ui.dp(a, top), 0, 0);
        return lp;
    }

    private static LinearLayout.LayoutParams btnLp(Activity a) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(a, 44), 1);
        lp.setMargins(Ui.dp(a, 3), 0, Ui.dp(a, 3), 0);
        return lp;
    }

    private static void showKeyboard(final EditText e) {
        e.requestFocus();
        e.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager)
                    e.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.showSoftInput(e, 0);
        }, 200);
    }

    // ------------------------------------------------------------------ the pattern pad

    interface PatternListener {
        /** seq = dots joined, as digits 0–8. Return true when accepted (green), false when wrong (red). */
        boolean done(String seq);
    }

    /** 3 × 3 dots; drag to join them. Dots passed over in a straight line between two dots are joined too. */
    static class PatternView extends View {
        PatternListener listener;
        private final List<Integer> seq = new ArrayList<>();
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fx = -1, fy = -1;
        private int state;                                           // 0 drawing · 1 ok · 2 wrong
        private final Handler h = new Handler(Looper.getMainLooper());

        PatternView(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeWidth(Ui.dp(c, 6));
        }

        private float cx(int i) {
            return getWidth() * (1 + 2 * (i % 3)) / 6f;
        }

        private float cy(int i) {
            return getHeight() * (1 + 2 * (i / 3)) / 6f;
        }

        private int hit(float x, float y) {
            float r = Math.min(getWidth(), getHeight()) / 7f;
            for (int i = 0; i < 9; i++) {
                float dx = x - cx(i), dy = y - cy(i);
                if (dx * dx + dy * dy < r * r) return i;
            }
            return -1;
        }

        private void add(int i) {
            if (i < 0 || seq.contains(i)) return;
            if (!seq.isEmpty()) {                                    // jumping over the middle dot joins it too
                int p = seq.get(seq.size() - 1);
                int pr = p / 3, pc = p % 3, ir = i / 3, ic = i % 3;
                if ((pr + ir) % 2 == 0 && (pc + ic) % 2 == 0) {
                    int mid = ((pr + ir) / 2) * 3 + (pc + ic) / 2;
                    if (!seq.contains(mid)) seq.add(mid);
                }
            }
            seq.add(i);
            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    h.removeCallbacksAndMessages(null);
                    seq.clear();
                    state = 0;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    // fall through
                case MotionEvent.ACTION_MOVE:
                    add(hit(e.getX(), e.getY()));
                    fx = e.getX();
                    fy = e.getY();
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    fx = fy = -1;
                    if (seq.isEmpty()) return true;
                    StringBuilder sb = new StringBuilder();
                    for (int i : seq) sb.append(i);
                    boolean good = listener != null && listener.done(sb.toString());
                    state = good ? 1 : 2;
                    invalidate();
                    h.postDelayed(() -> {
                        seq.clear();
                        state = 0;
                        invalidate();
                    }, good ? 250 : 700);
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            int col = state == 2 ? 0xFFE5484D : state == 1 ? 0xFF30A46C : Ui.ACCENT;
            line.setColor(col);
            line.setAlpha(200);
            for (int k = 1; k < seq.size(); k++)
                c.drawLine(cx(seq.get(k - 1)), cy(seq.get(k - 1)), cx(seq.get(k)), cy(seq.get(k)), line);
            if (!seq.isEmpty() && fx >= 0) c.drawLine(cx(seq.get(seq.size() - 1)), cy(seq.get(seq.size() - 1)), fx, fy, line);
            float r = Math.min(getWidth(), getHeight()) / 24f;
            for (int i = 0; i < 9; i++) {
                boolean on = seq.contains(i);
                dot.setColor(on ? col : Ui.DIM);
                c.drawCircle(cx(i), cy(i), on ? r * 1.6f : r, dot);
                if (on) {
                    dot.setColor(Color.argb(60, Color.red(col), Color.green(col), Color.blue(col)));
                    c.drawCircle(cx(i), cy(i), r * 3.2f, dot);
                }
            }
        }
    }
}
