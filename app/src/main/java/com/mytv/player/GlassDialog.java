package com.mytv.player;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * ZH Home's menus and questions in frosted glass: see-through, glossy, rounded, the photo still showing behind.
 * Drop-in for the AlertDialog builder calls ZH Home uses (title, message, list, checklist, own view, 3 buttons).
 * Real background blur where Android has it (12+ with blur on, not in light mode); elsewhere tinted glass.
 */
final class GlassDialog {
    private final Context c;
    private CharSequence title, message;
    private CharSequence[] items;
    private DialogInterface.OnClickListener itemsL;
    private boolean[] checked;
    private DialogInterface.OnMultiChoiceClickListener multiL;
    private View view;
    private CharSequence posT, negT, neuT;
    private DialogInterface.OnClickListener posL, negL, neuL;

    GlassDialog(Context c) {
        this.c = c;
    }

    GlassDialog setTitle(CharSequence t) {
        title = t;
        return this;
    }

    GlassDialog setMessage(CharSequence m) {
        message = m;
        return this;
    }

    GlassDialog setItems(CharSequence[] it, DialogInterface.OnClickListener l) {
        items = it;
        itemsL = l;
        return this;
    }

    GlassDialog setMultiChoiceItems(CharSequence[] it, boolean[] chk, DialogInterface.OnMultiChoiceClickListener l) {
        items = it;
        checked = chk;
        multiL = l;
        return this;
    }

    GlassDialog setView(View v) {
        view = v;
        return this;
    }

    GlassDialog setPositiveButton(CharSequence t, DialogInterface.OnClickListener l) {
        posT = t;
        posL = l;
        return this;
    }

    GlassDialog setNegativeButton(CharSequence t, DialogInterface.OnClickListener l) {
        negT = t;
        negL = l;
        return this;
    }

    GlassDialog setNeutralButton(CharSequence t, DialogInterface.OnClickListener l) {
        neuT = t;
        neuL = l;
        return this;
    }

    private int dp(float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** The glass: dark see-through fill, a thin light edge, a soft shine across the top. */
    static Drawable glass(Context c, float radiusDp, int fill) {
        float r = radiusDp * c.getResources().getDisplayMetrics().density;
        GradientDrawable base = new GradientDrawable();
        base.setCornerRadius(r);
        base.setColor(fill);
        base.setStroke(Math.max(1, (int) c.getResources().getDisplayMetrics().density), 0x33FFFFFF);
        GradientDrawable shine = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x24FFFFFF, 0x08FFFFFF, 0x00FFFFFF});
        shine.setCornerRadius(r);
        return new LayerDrawable(new Drawable[]{base, shine});
    }

    private static Drawable pill(Context c, int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        g.setColor(fill);
        if (stroke != 0) g.setStroke((int) (2 * c.getResources().getDisplayMetrics().density), stroke);
        return g;
    }

    /** A list row / button: soft glass, white with dark words when focused. */
    private TextView row(CharSequence text, boolean button, boolean main) {
        final TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(button ? 15 : 16);
        if (button) t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setFocusable(true);
        t.setClickable(true);
        t.setSoundEffectsEnabled(!"none".equals(ZhHomeExtras.click()));
        t.setGravity(button ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        t.setPadding(dp(button ? 22 : 18), dp(button ? 10 : 14), dp(button ? 22 : 18), dp(button ? 10 : 14));
        final int idle = main ? 0x40FFFFFF : 0x17FFFFFF;
        t.setBackground(pill(c, idle, 0, button ? 22 : 16));
        final boolean lite = ZhHomeExtras.lite(c);
        t.setOnFocusChangeListener((v, has) -> {
            v.setBackground(pill(c, has ? 0xF2FFFFFF : idle, 0, button ? 22 : 16));
            ((TextView) v).setTextColor(has ? 0xFF111111 : Color.WHITE);
            v.animate().scaleX(has ? 1.02f : 1f).scaleY(has ? 1.02f : 1f).setDuration(lite ? 0 : 120).start();
        });
        return t;
    }

    Dialog create() {
        final Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        int sw = c.getResources().getDisplayMetrics().widthPixels, sh = c.getResources().getDisplayMetrics().heightPixels;
        boolean tv = Ui.isTv(c);

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(20), dp(22), dp(16));
        card.setBackground(glass(c, 28, 0xC71A1D26));

        View first = null;
        if (title != null && title.length() > 0) {
            TextView tt = new TextView(c);
            tt.setText(title);
            tt.setTextColor(Color.WHITE);
            tt.setTextSize(20);
            tt.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
            tt.setPadding(dp(4), 0, dp(4), dp(12));
            card.addView(tt);
        }
        if (message != null && message.length() > 0) {
            ScrollView ms = new ScrollView(c);
            TextView mt = new TextView(c);
            mt.setText(message);
            mt.setTextColor(0xE0FFFFFF);
            mt.setTextSize(15);
            mt.setLineSpacing(0, 1.15f);
            mt.setPadding(dp(4), 0, dp(4), dp(8));
            mt.setTextIsSelectable(false);
            ms.addView(mt);
            card.addView(ms, new LinearLayout.LayoutParams(-1, -2, 0f));
            ms.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            ms.post(() -> {
                int max = (int) (sh * 0.5f);
                if (ms.getHeight() > max) {
                    ms.getLayoutParams().height = max;
                    ms.requestLayout();
                }
            });
        }
        if (view != null) {
            if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
            card.addView(view);
        }
        if (items != null) {
            ScrollView is = new ScrollView(c);
            is.setVerticalScrollBarEnabled(false);
            LinearLayout list = new LinearLayout(c);
            list.setOrientation(LinearLayout.VERTICAL);
            final List<TextView> rows = new ArrayList<>();
            for (int i = 0; i < items.length; i++) {
                final int k = i;
                final TextView r = row(checked != null ? (checked[i] ? "✓  " : "○  ") + items[i] : items[i], false, false);
                r.setOnClickListener(v -> {
                    if (checked != null) {
                        checked[k] = !checked[k];
                        r.setText((checked[k] ? "✓  " : "○  ") + items[k]);
                        if (multiL != null) multiL.onClick(d, k, checked[k]);
                    } else {
                        d.dismiss();
                        if (itemsL != null) itemsL.onClick(d, k);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = i == 0 ? 0 : dp(8);
                list.addView(r, lp);
                rows.add(r);
                if (first == null) first = r;
            }
            is.addView(list);
            card.addView(is, new LinearLayout.LayoutParams(-1, -2));
            is.post(() -> {
                int max = (int) (sh * 0.62f);
                if (is.getHeight() > max) {
                    is.getLayoutParams().height = max;
                    is.requestLayout();
                }
            });
        }
        if (posT != null || negT != null || neuT != null) {
            LinearLayout bar = new LinearLayout(c);
            bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            bar.setPadding(0, dp(14), 0, 0);
            if (neuT != null) {
                TextView b = row(neuT, true, false);
                b.setOnClickListener(v -> {
                    d.dismiss();
                    if (neuL != null) neuL.onClick(d, DialogInterface.BUTTON_NEUTRAL);
                });
                bar.addView(b);
                View sp = new View(c);
                bar.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
            }
            if (negT != null) {
                TextView b = row(negT, true, false);
                b.setOnClickListener(v -> {
                    d.dismiss();
                    if (negL != null) negL.onClick(d, DialogInterface.BUTTON_NEGATIVE);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.leftMargin = dp(10);
                bar.addView(b, lp);
                if (first == null && posT == null && view == null) first = b;
            }
            if (posT != null) {
                TextView b = row(posT, true, true);
                b.setOnClickListener(v -> {
                    d.dismiss();
                    if (posL != null) posL.onClick(d, DialogInterface.BUTTON_POSITIVE);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.leftMargin = dp(10);
                bar.addView(b, lp);
                if (first == null || view == null && items == null) first = b;
            }
            card.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        }

        FrameLayout wrap = new FrameLayout(c);
        int w = tv ? Math.min(dp(520), (int) (sw * 0.6f)) : Math.min(dp(420), (int) (sw * 0.9f));
        if (view != null && items == null && message == null) w = ViewGroup.LayoutParams.WRAP_CONTENT;
        wrap.addView(card, new FrameLayout.LayoutParams(w, -2, Gravity.CENTER));
        d.setContentView(wrap);

        Window win = d.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams a = win.getAttributes();
            a.dimAmount = 0.35f;
            if (Build.VERSION.SDK_INT >= 31 && !ZhHomeExtras.lite(c)) {
                try {
                    win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                    a.setBlurBehindRadius(dp(24));
                } catch (Throwable ignored) {
                }
            }
            win.setAttributes(a);
        }
        final View f = first;
        if (f != null) d.setOnShowListener(x -> f.requestFocus());
        return d;
    }

    Dialog show() {
        Dialog d = create();
        if (c instanceof Activity && ((Activity) c).isFinishing()) return d;
        d.show();
        return d;
    }
}
