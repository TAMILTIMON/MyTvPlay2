package com.mytv.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.widget.TextView;

/**
 * Every label of the app: no keyboard emojis, ever. Whatever text is set —
 *  · a leading emoji becomes the matching line icon (Lucide) in front of the text, in the text's colour;
 *  · a text that is only an emoji (the round badges of pop-ups, picture placeholders) becomes that icon, centred;
 *  · any other emoji is removed. Colours / bold inside the text are kept.
 */
public class ZhText extends TextView {
    private Drawable leadIcon;          // the icon this view put in front (never touches other compound drawables)
    private Drawable centerIcon;
    private String lastIconKey = "";

    public ZhText(Context c) {
        super(c);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        if (text == null || text.length() == 0) {
            clearIcons();
            super.setText(text, type);
            return;
        }
        String plain = text.toString().trim();
        String ic = UiKit.iconFor(plain);
        CharSequence clean = clean(text);
        Context c = getContext();
        if (clean.toString().trim().isEmpty() && UiKit.hasEmoji(plain)) {      // only an emoji: a centred icon
            setLead(null);
            String name = ic != null ? ic : "sparkles";
            String key = "c:" + name + ":" + getCurrentTextColor();
            if (!key.equals(lastIconKey) || centerIcon == null) {
                int sizeDp = Math.max(18, Math.round(getTextSize() / c.getResources().getDisplayMetrics().density * 1.15f));
                centerIcon = new UiKit.Icon(c, name, sizeDp, getCurrentTextColor());
                lastIconKey = key;
            }
            super.setText("", type);
            invalidate();
            return;
        }
        centerIcon = null;
        if (ic != null) {
            String key = "l:" + ic + ":" + getCurrentTextColor();
            if (!key.equals(lastIconKey) || leadIcon == null) {
                int sizeDp = Math.max(16, Math.round(getTextSize() / c.getResources().getDisplayMetrics().density + 4));
                setLead(new UiKit.Icon(c, ic, sizeDp, getCurrentTextColor()));
                lastIconKey = key;
            }
        } else setLead(null);
        super.setText(clean, type);
    }

    private void clearIcons() {
        centerIcon = null;
        setLead(null);
        lastIconKey = "";
    }

    private void setLead(Drawable d) {
        if (d == null && leadIcon == null) return;
        Drawable[] cd = getCompoundDrawables();
        // only the left slot, and only if it is ours (or empty): icons the screen set itself stay
        if (d == null) {
            if (cd[0] == leadIcon) setCompoundDrawablesWithIntrinsicBounds(null, cd[1], cd[2], cd[3]);
            leadIcon = null;
            return;
        }
        if (cd[0] != null && cd[0] != leadIcon) return;
        leadIcon = d;
        setCompoundDrawablesWithIntrinsicBounds(d, cd[1], cd[2], cd[3]);
        setCompoundDrawablePadding(Ui.dp(getContext(), 8));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Drawable d = centerIcon;
        if (d == null) return;
        int w = d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : Ui.dp(getContext(), 24);
        int h = d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : w;
        int l = (getWidth() - w) / 2, t = (getHeight() - h) / 2;
        d.setBounds(l, t, l + w, t + h);
        d.draw(canvas);
    }

    /** The text without emojis, keeping colour / bold spans. */
    static CharSequence clean(CharSequence text) {
        if (!UiKit.hasEmoji(text)) return text;
        if (!(text instanceof Spanned)) return UiKit.noEmoji(text);
        SpannableStringBuilder b = new SpannableStringBuilder(text);
        for (int i = b.length(); i > 0; ) {
            int cp = Character.codePointBefore(b, i);
            int n = Character.charCount(cp);
            if (UiKit.isEmojiCp(cp)) {
                int end = i;
                if (end < b.length() && b.charAt(end) == ' ') end++;               // and one space after it
                b.delete(i - n, end);
            }
            i -= n;
        }
        while (b.length() > 0 && b.charAt(0) == ' ') b.delete(0, 1);
        return b;
    }
}
