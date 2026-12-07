package com.mytv.player;

import android.content.Context;
import android.widget.CheckBox;

/** Check boxes of the app: the label never shows keyboard emojis (same rule as ZhText). */
public class ZhCheck extends CheckBox {
    public ZhCheck(Context c) {
        super(c);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        super.setText(text == null ? null : ZhText.clean(text), type);
    }
}
