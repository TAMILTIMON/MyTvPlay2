package com.mytv.player;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/** ZH StandBy from ZH Home: Left / Right change the clock face (remembered), any other key leaves. */
public class StandByActivity extends Activity {
    private StandByView v;
    private TextView label;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        FrameLayout root = new FrameLayout(this);
        v = new StandByView(this);
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        label = Ui.text(this, 14, 0x99FFFFFF, false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Ui.dp(this, 24);
        root.addView(label, lp);
        setContentView(root);
        showLabel();
    }

    private void showLabel() {
        label.setText("‹  " + T.t(StandByView.FACES[v.face()]) + "  ›");
        label.setAlpha(1f);
        label.animate().cancel();
        label.animate().alpha(0f).setStartDelay(2500).setDuration(600).start();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            v.step(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            showLabel();
            return true;
        }
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE)
            return super.onKeyDown(code, e);
        finish();
        return true;
    }
}
