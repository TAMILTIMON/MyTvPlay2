package com.mytv.player;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Screen off, sound on: the picture goes black (an OLED is truly off; an LCD / QLED is black at its lowest
 * brightness) while music, podcasts and the sleep timer carry on. Volume and play keys still work; any other
 * key brings the picture back.
 */
public class ZhScreenOffActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 0.01f;
        getWindow().setAttributes(lp);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        final TextView t = Ui.text(this, 16, 0x99FFFFFF, false);
        t.setText(T.t("Screen off — the sound carries on. Press any key to bring the picture back."));
        t.setGravity(Gravity.CENTER);
        f.addView(t, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        setContentView(f);
        t.animate().alpha(0f).setStartDelay(3500).setDuration(800).start();
        f.setOnClickListener(v -> finish());
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_SLEEP:
                return super.dispatchKeyEvent(e);
            default:
                if (e.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
        }
    }
}
