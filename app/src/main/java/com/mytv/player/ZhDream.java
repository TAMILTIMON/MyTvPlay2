package com.mytv.player;

import android.service.dreams.DreamService;

/** "ZH StandBy" as the TV's screensaver (Settings → Screen saver): the ZH StandBy clock face you last chose. */
public class ZhDream extends DreamService {
    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        setScreenBright(false);
        setContentView(new StandByView(this));
    }
}
