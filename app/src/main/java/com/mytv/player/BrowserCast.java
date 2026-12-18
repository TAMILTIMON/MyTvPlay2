package com.mytv.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 📺 Site cast buttons → the ZH Play TV.
 *
 * Websites show a Cast button through Google Cast (cast_sender.js / cast.framework) or the
 * Remote Playback API (video.remote.prompt()). Inside a WebView neither exists, so sites say
 * "cast not available". This class gives the page a small stand-in for both: the TV shows up as a
 * cast device, and "cast" sends the video to the ZH Play TV through the normal /play path.
 * Play / pause / seek / volume on the site's cast controls go to the TV with /cmd.
 *
 * The stand-in is added to every frame (player iframes too) at document start when the WebView
 * supports it, and is also returned in place of gstatic's cast_sender.js / cast_framework.js.
 */
final class BrowserCast {

    interface Host {
        /** The best stream found on this page (main thread), or null. */
        String bestStream();

        /** The link the TV opens: through this phone, or URL plus |Referer=…&User-Agent=… (main thread). */
        String withHeaders(String url, String referer);

        boolean isTv();

        /** Media in a frame (embedded players too) started / stopped playing. Any thread. */
        void framePlaying(boolean playing);

        /** The tab's title, e.g. "Ben 10: Alien Force S1 E1" (main thread). */
        String pageTitle();
    }

    static boolean enabled() {
        return Store.getBool("b_cast", true);
    }

    private final Activity act;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> picks = new ConcurrentHashMap<>();
    private volatile String stateJson = "{}";
    private volatile String ip = "";
    private volatile long lastAsk = 0;
    private volatile boolean polling = false;
    /** Set only after the user picked the TV in our dialog: a page can't send to the TV on its own. */
    private volatile boolean allowed = false;

    BrowserCast(Activity a, Host h) {
        act = a;
        host = h;
    }

    /** Adds the bridge and the document-start script to one tab. */
    void attach(WebView w) {
        if (!enabled()) return;
        try {
            w.addJavascriptInterface(this, "ZHCast");
        } catch (Throwable ignored) {
        }
        addDocumentStart(w);
    }

    /** androidx.webkit: WebViewCompat.addDocumentStartJavaScript(w, js, {"*"}) — through reflection, so older WebViews just skip it. */
    private static void addDocumentStart(WebView w) {
        try {
            Class<?> feat = Class.forName("androidx.webkit.WebViewFeature");
            boolean ok = (Boolean) feat.getMethod("isFeatureSupported", String.class).invoke(null, "DOCUMENT_START_SCRIPT");
            if (!ok) return;
            Set<String> any = new HashSet<>();
            any.add("*");
            Class.forName("androidx.webkit.WebViewCompat")
                    .getMethod("addDocumentStartJavaScript", WebView.class, String.class, Set.class)
                    .invoke(null, w, JS, any);
        } catch (Throwable ignored) {
        }
    }

    /** Fallback for WebViews without document-start scripts: run it as early as we can (main frame). */
    static void inject(WebView w) {
        if (!enabled()) return;
        try {
            w.evaluateJavascript(JS, null);
        } catch (Throwable ignored) {
        }
    }

    /** gstatic's Cast sender scripts → our stand-in (so sites that load them get a working Cast API). */
    static WebResourceResponse intercept(String url) {
        if (!enabled() || url == null) return null;
        String l = url.toLowerCase(Locale.US);
        if (!l.contains("gstatic.com")) return null;
        if (!(l.contains("cast_sender.js") || l.contains("cast_framework.js"))) return null;
        try {
            WebResourceResponse r = new WebResourceResponse("application/javascript", "utf-8",
                    new ByteArrayInputStream(JS.getBytes(Charset.forName("UTF-8"))));
            Map<String, String> h = new HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "no-store");
            r.setResponseHeaders(h);
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ calls / other apps (every frame)

    private static volatile String mediaCmd = "0:";
    private static int mediaSeq;

    /** fpause / fresume / duck / unduck for the media in every frame (embedded players too). */
    static synchronized void sendMediaCmd(String c) {
        mediaCmd = (++mediaSeq) + ":" + c;
    }

    @JavascriptInterface
    public String mediaCmd() {
        return mediaCmd;
    }

    @JavascriptInterface
    public void framePlaying(boolean p) {
        host.framePlaying(p);
    }

    // ------------------------------------------------------------------ page → app (any thread)

    @JavascriptInterface
    public boolean available() {
        return enabled() && !host.isTv() && !Store.getStr("last_tv", "").isEmpty();
    }

    @JavascriptInterface
    public String tvName() {
        String n = Store.getStr("last_tv_name", "");
        return n.isEmpty() ? "ZH Play TV" : n;
    }

    /** Shows the device picker. The page asks picked(id) until there is an answer. */
    @JavascriptInterface
    public void pick(final String id) {
        if (id == null) return;
        main.post(() -> {
            if (act.isFinishing()) {
                picks.put(id, "no");
                return;
            }
            if (host.isTv()) {
                picks.put(id, "no");
                UiKit.makeToast(act, T.t("This is the TV — cast from the phone's ZH Browser"), Toast.LENGTH_LONG).show();
                return;
            }
            final String tvIp = Store.getStr("last_tv", "");
            if (tvIp.isEmpty()) {
                picks.put(id, "no");
                new UiDialog(act).setTitle("📺 " + T.t("Cast"))
                        .setMessage(T.t("This phone isn't connected to a ZH Play TV yet. Open Remote and connect to your TV, then press Cast again."))
                        .setPositiveButton(T.t("Connect"), (d, w) -> {
                            try {
                                act.startActivity(new android.content.Intent(act, ConnectActivity.class));
                            } catch (Exception ignored) {
                            }
                        })
                        .setNegativeButton(T.t("Cancel"), null).show();
                return;
            }
            final boolean[] chosen = {false};
            android.app.Dialog d = new UiDialog(act).setTitle("📺 " + T.t("Cast to"))
                    .setItems(new String[]{"📺  " + tvName() + "  (" + tvIp + ")"}, (dd, w) -> {
                        chosen[0] = true;
                        ip = tvIp;
                        allowed = true;
                        picks.put(id, "ok:" + tvName());
                    })
                    .setNegativeButton(T.t("Cancel"), null).create();
            d.setOnDismissListener(x -> {
                if (!chosen[0]) picks.put(id, "no");
            });
            d.show();
        });
    }

    @JavascriptInterface
    public String picked(String id) {
        String r = id == null ? null : picks.remove(id);
        return r == null ? "" : r;
    }

    /**
     * Send a video to the TV. url may be empty or a blob: address (hls.js players): then the stream
     * this page loaded is used.
     */
    @JavascriptInterface
    public void load(final String url, final String title, final String type, final double start, final String frameUrl) {
        if (!allowed) return;
        main.post(() -> send(url, title, start, frameUrl, false));
    }

    /**
     * The site connected but didn't send a video within a few seconds (some players wait for things
     * a WebView never gives them): send the stream the page is playing. Skipped when the site
     * already sent one.
     */
    @JavascriptInterface
    public void loadAuto(final String url, final String title, final double start, final String frameUrl) {
        if (!allowed) return;
        main.post(() -> {
            if (System.currentTimeMillis() - lastSendAt < 20000) return;
            send(url, title, start, frameUrl, true);
        });
    }

    private volatile long lastSendAt = 0;
    private String lastSendUrl = "";

    /** Main thread. */
    private void send(String url, String title, double start, String frameUrl, boolean auto) {
        try {
            String tvIp = ip.isEmpty() ? Store.getStr("last_tv", "") : ip;
            if (tvIp.isEmpty()) return;
            ip = tvIp;
            String u = url == null ? "" : url.trim();
            if (!u.startsWith("http")) u = host.bestStream();
            if (u == null || u.isEmpty()) {
                UiKit.makeToast(act, T.t("Start the video on the page first, then press Cast again"), Toast.LENGTH_LONG).show();
                return;
            }
            long now = System.currentTimeMillis();
            if (u.equals(lastSendUrl) && now - lastSendAt < 15000) return;   // the same video twice (site + fallback)
            lastSendUrl = u;
            lastSendAt = now;
            String pt = host.pageTitle();
            String tt = title == null ? "" : title.trim();
            if (auto || tt.isEmpty()) tt = pt == null ? "" : pt.trim();
            final String t = tt.isEmpty() ? Formats.titleFromUrl(u) : tt;
            final String sendUrl = host.withHeaders(u, frameUrl);
            final long startMs = start > 3 ? (long) (start * 1000) : 0;
            UiKit.makeToast(act, "📺 " + T.t("Casting to") + " " + tvName() + "…", Toast.LENGTH_SHORT).show();
            final String fip = tvIp;
            new Thread(() -> {
                String msg;
                try {
                    HashMap<String, String> p = new HashMap<>();
                    p.put("url", sendUrl);
                    p.put("title", t);
                    p.put("mode", "now");
                    JSONObject r = TvClient.post(fip, "/play", p);
                    msg = r.optBoolean("ok", true) ? "▶ " + T.t("Playing on TV") + ": " + t : r.optString("msg", T.t("Failed"));
                    final String m1 = msg;
                    main.post(() -> UiKit.makeToast(act, m1, Toast.LENGTH_SHORT).show());
                    msg = null;
                    if (startMs > 0) {                 // continue where the page was
                        for (int i = 0; i < 25; i++) {
                            Thread.sleep(700);
                            JSONObject st = TvClient.post(fip, "/state", new HashMap<String, String>());
                            if (st.optBoolean("player") && st.optLong("len") > 0) {
                                cmdNow(fip, "seek", String.valueOf(startMs));
                                break;
                            }
                        }
                    }
                } catch (TvClient.AuthNeeded e) {
                    msg = T.t("Open the remote and enter the TV PIN first");
                } catch (Exception e) {
                    msg = T.t("Cannot reach the TV");
                }
                if (msg != null) {
                    final String m = msg;
                    main.post(() -> UiKit.makeToast(act, m, Toast.LENGTH_LONG).show());
                }
            }).start();
            startPolling();
        } catch (Throwable e) {
            CrashLog.record("Browser cast", String.valueOf(e));
        }
    }

    /** toggle / play / pause / seek (ms) / vol (0–200) / mute / stop */
    @JavascriptInterface
    public void cmd(final String c, final String v) {
        final String tvIp = ip.isEmpty() ? Store.getStr("last_tv", "") : ip;
        if (!allowed || tvIp.isEmpty() || c == null) return;
        new Thread(() -> cmdNow(tvIp, c, v == null ? "" : v)).start();
    }

    private static void cmdNow(String tvIp, String c, String v) {
        try {
            HashMap<String, String> p = new HashMap<>();
            p.put("c", c);
            p.put("v", v);
            p.put("b", "");
            TvClient.post(tvIp, "/cmd", p);
        } catch (Exception ignored) {
        }
    }

    /** The TV player's last state: {player,pos,len,playing,vol,muted,title}. */
    @JavascriptInterface
    public String state() {
        if (!allowed) return "{}";
        lastAsk = System.currentTimeMillis();
        startPolling();
        return stateJson;
    }

    /** The page ended the cast session. */
    @JavascriptInterface
    public void end(boolean stopTv) {
        if (stopTv) cmd("stop", "");
        allowed = false;
        lastAsk = 0;
        lastSendAt = 0;
        lastSendUrl = "";
    }

    private synchronized void startPolling() {
        if (polling) return;
        polling = true;
        lastAsk = System.currentTimeMillis();
        new Thread(() -> {
            try {
                while (System.currentTimeMillis() - lastAsk < 8000) {
                    String tvIp = ip.isEmpty() ? Store.getStr("last_tv", "") : ip;
                    try {
                        JSONObject s = TvClient.post(tvIp, "/state", new HashMap<String, String>());
                        JSONObject o = new JSONObject();
                        o.put("player", s.optBoolean("player"));
                        o.put("pos", s.optLong("pos"));
                        o.put("len", s.optLong("len"));
                        o.put("playing", s.optBoolean("playing"));
                        o.put("vol", s.optInt("vol", 100));
                        o.put("muted", s.optBoolean("muted"));
                        o.put("title", s.optString("title", ""));
                        o.put("ok", true);
                        stateJson = o.toString();
                    } catch (Exception e) {
                        stateJson = "{\"ok\":false}";
                    }
                    Thread.sleep(1000);
                }
            } catch (InterruptedException ignored) {
            } finally {
                polling = false;
            }
        }, "zh-cast-state").start();
    }

    // ------------------------------------------------------------------ the page side

    static final String JS = "(function(){try{\n"
            + "var W=window,B=W.ZHCast;if(!B||W.__zhCastOn)return;W.__zhCastOn=1;\n"
            + "function ok(){try{return B.available()}catch(e){return false}}\n"
            + "function later(f){setTimeout(f,0)}\n"
            + "function call(f){if(typeof f==='function'){var a=[].slice.call(arguments,1);later(function(){try{f.apply(null,a)}catch(e){}})}}\n"
            + "function abs(u){try{return u?new URL(u,location.href).href:''}catch(e){return u||''}}\n"
            + "function pick(cb){var id='p'+Date.now()+Math.floor(Math.random()*1e6);B.pick(id);var n=0;"
            + "var t=setInterval(function(){var r='';try{r=B.picked(id)}catch(e){}if(r){clearInterval(t);cb(r.indexOf('ok:')===0?r.substring(3):null)}"
            + "else if(++n>900){clearInterval(t);cb(null)}},200)}\n"
            // ---------------- shared session / TV state
            + "var S={on:false,name:'',media:null,fns:[],sess:null,loaded:false};\n"
            + "var st={player:false,pos:0,len:0,playing:false,vol:100,muted:false,title:''};\n"
            + "function poll(){if(!S.on)return;try{var j=JSON.parse(B.state()||'{}');if(j.ok){st=j;S.fns.forEach(function(f){try{f(st)}catch(e){}})}}catch(e){}setTimeout(poll,1000)}\n"
            + "function start(name){S.on=true;S.name=name;S.loaded=false;setTimeout(poll,800);"
            + "setTimeout(function(){if(S.on&&!S.loaded)auto()},3500);setTimeout(function(){if(S.on&&!S.loaded)auto()},9000)}\n"
            + "function vid(){var b=null;try{document.querySelectorAll('video').forEach(function(v){if(!b||(v.currentTime>0&&!b.currentTime)||v.offsetWidth*v.offsetHeight>b.offsetWidth*b.offsetHeight)b=v})}catch(e){}return b}\n"
            + "function auto(){var v=vid(),u=v?(v.currentSrc||v.src||''):'';if(u.indexOf('http')!==0)u='';S.loaded=true;"
            + "try{B.loadAuto(u,'',+(v&&v.currentTime)||0,location.href)}catch(e){}try{if(v&&!v.paused)v.pause()}catch(e){}"
            + "var se=S.sess;if(se&&!se.media.length){var mi=new M.MediaInfo(u||location.href,'');mi.metadata=new M.GenericMediaMetadata();mi.metadata.title=document.title;"
            + "var m=new Media(se,mi);se.media=[m];se._m.forEach(function(f){try{f(m)}catch(e){}});if(ctx._cs)ctx._cs._fire('mediasession',{type:'mediasession',mediaSession:m})}}\n"
            + "function stop(tv){if(!S.on)return;S.on=false;try{B.end(!!tv)}catch(e){}S.fns.forEach(function(f){try{f(null)}catch(e){}})}\n"
            + "function send(url,title,type,t){S.loaded=true;try{B.load(abs(url)||'',title||'',type||'',+t||0,location.href)}catch(e){}"
            + "try{document.querySelectorAll('video,audio').forEach(function(m){if(!m.paused)m.pause()})}catch(e){}}\n"
            // ---------------- chrome.cast (v2 sender API)
            + "W.chrome=W.chrome||{};var C=W.chrome.cast&&W.chrome.cast.__zh?W.chrome.cast:{__zh:1};W.chrome.cast=C;\n"
            + "C.isAvailable=true;C.VERSION=[1,2];\n"
            + "C.AutoJoinPolicy={TAB_AND_ORIGIN_SCOPED:'tab_and_origin_scoped',ORIGIN_SCOPED:'origin_scoped',PAGE_SCOPED:'page_scoped'};\n"
            + "C.DefaultActionPolicy={CREATE_SESSION:'create_session',CAST_THIS_TAB:'cast_this_tab'};\n"
            + "C.ReceiverAvailability={AVAILABLE:'available',UNAVAILABLE:'unavailable'};\n"
            + "C.SessionStatus={CONNECTED:'connected',DISCONNECTED:'disconnected',STOPPED:'stopped'};\n"
            + "C.ReceiverType={CAST:'cast',DIAL:'dial',HANGOUT:'hangout',CUSTOM:'custom'};\n"
            + "C.ReceiverAction={CAST:'cast',STOP:'stop'};C.Capability={VIDEO_OUT:'video_out',AUDIO_OUT:'audio_out',VIDEO_IN:'video_in',AUDIO_IN:'audio_in',MULTIZONE_GROUP:'multizone_group'};\n"
            + "C.ErrorCode={CANCEL:'cancel',TIMEOUT:'timeout',API_NOT_INITIALIZED:'api_not_initialized',INVALID_PARAMETER:'invalid_parameter',"
            + "EXTENSION_NOT_COMPATIBLE:'extension_not_compatible',EXTENSION_MISSING:'extension_missing',RECEIVER_UNAVAILABLE:'receiver_unavailable',"
            + "SESSION_ERROR:'session_error',CHANNEL_ERROR:'channel_error',LOAD_MEDIA_FAILED:'load_media_failed'};\n"
            + "C.Error=function(c,d,x){this.code=c;this.description=d||null;this.details=x||null};\n"
            + "C.Image=function(u){this.url=u;this.height=null;this.width=null};\n"
            + "C.Volume=function(l,m){this.level=l==null?null:l;this.muted=m==null?null:m};\n"
            + "C.Receiver=function(l,f,c,v){this.label=l;this.friendlyName=f;this.capabilities=c||['video_out','audio_out'];this.volume=v||null;this.receiverType='cast';this.displayStatus=null};\n"
            + "C.SessionRequest=function(a,c,t){this.appId=a;this.capabilities=c||['video_out','audio_out'];this.requestSessionTimeout=t||60000;this.language=null};\n"
            + "C.ApiConfig=function(r,s,l,a,d){this.sessionRequest=r;this.sessionListener=s;this.receiverListener=l;this.autoJoinPolicy=a;this.defaultActionPolicy=d};\n"
            + "C.timeout={};C.setCustomReceivers=function(r,s){call(s)};C.setReceiverDisplayStatus=function(r,s){call(s)};C.unescape=function(s){return s};C.logMessage=function(){};\n"
            + "var M=C.media=C.media||{};M.DEFAULT_MEDIA_RECEIVER_APP_ID='CC1AD845';\n"
            + "M.MediaCommand={PAUSE:'pause',SEEK:'seek',STREAM_VOLUME:'stream_volume',STREAM_MUTE:'stream_mute'};\n"
            + "M.MetadataType={GENERIC:0,MOVIE:1,TV_SHOW:2,MUSIC_TRACK:3,PHOTO:4,AUDIOBOOK_CHAPTER:5};\n"
            + "M.PlayerState={IDLE:'IDLE',PLAYING:'PLAYING',PAUSED:'PAUSED',BUFFERING:'BUFFERING'};\n"
            + "M.IdleReason={CANCELLED:'CANCELLED',INTERRUPTED:'INTERRUPTED',FINISHED:'FINISHED',ERROR:'ERROR'};\n"
            + "M.StreamType={BUFFERED:'BUFFERED',LIVE:'LIVE',OTHER:'OTHER'};M.ResumeState={PLAYBACK_START:'PLAYBACK_START',PLAYBACK_PAUSE:'PLAYBACK_PAUSE'};\n"
            + "M.TrackType={TEXT:'TEXT',AUDIO:'AUDIO',VIDEO:'VIDEO'};M.TextTrackType={SUBTITLES:'SUBTITLES',CAPTIONS:'CAPTIONS',DESCRIPTIONS:'DESCRIPTIONS',CHAPTERS:'CHAPTERS',METADATA:'METADATA'};\n"
            + "M.RepeatMode={OFF:'REPEAT_OFF',ALL:'REPEAT_ALL',SINGLE:'REPEAT_SINGLE',ALL_AND_SHUFFLE:'REPEAT_ALL_AND_SHUFFLE'};\n"
            + "M.HlsSegmentFormat={AAC:'aac',AC3:'ac3',MP3:'mp3',TS:'ts',TS_AAC:'ts_aac',E_AC3:'e_ac3',FMP4:'fmp4'};M.HlsVideoSegmentFormat={MPEG2_TS:'mpeg2_ts',FMP4:'fmp4'};\n"
            + "M.MediaInfo=function(id,type){this.contentId=id;this.contentUrl=null;this.contentType=type;this.streamType='BUFFERED';this.duration=null;this.metadata=null;this.tracks=null;this.customData=null;this.textTrackStyle=null};\n"
            + "function Meta(t){this.metadataType=this.type=t;this.title=null;this.subtitle=null;this.images=null}\n"
            + "M.GenericMediaMetadata=function(){Meta.call(this,0)};M.MovieMediaMetadata=function(){Meta.call(this,1)};M.TvShowMediaMetadata=function(){Meta.call(this,2)};"
            + "M.MusicTrackMediaMetadata=function(){Meta.call(this,3)};M.PhotoMediaMetadata=function(){Meta.call(this,4)};\n"
            + "M.LoadRequest=function(mi){this.media=mi;this.autoplay=true;this.currentTime=null;this.customData=null;this.activeTrackIds=null};\n"
            + "M.QueueItem=function(mi){this.media=mi;this.autoplay=true;this.startTime=0;this.itemId=null};\n"
            + "M.QueueLoadRequest=function(items){this.items=items||[];this.startIndex=0;this.repeatMode='REPEAT_OFF'};\n"
            + "M.SeekRequest=function(){this.currentTime=null;this.resumeState=null};M.PlayRequest=function(){};M.PauseRequest=function(){};M.StopRequest=function(){};\n"
            + "M.VolumeRequest=function(v){this.volume=v};M.EditTracksInfoRequest=function(ids,style){this.activeTrackIds=ids;this.textTrackStyle=style};\n"
            + "M.Track=function(id,type){this.trackId=id;this.type=type};M.TextTrackStyle=function(){};M.timeout={};\n"
            // a media session on the TV
            + "function Media(sess,info){var m=this;m.sessionId=sess.sessionId;m.mediaSessionId=1;m.media=info;m.playerState='BUFFERING';m.idleReason=null;"
            + "m.currentTime=0;m.playbackRate=1;m.volume=new C.Volume(1,false);m.supportedMediaCommands=15;m.activeTrackIds=[];m.customData=null;m._u=[];m._t=Date.now();"
            + "S.fns.push(function(s){if(!s){m.playerState='IDLE';m.idleReason='CANCELLED'}else{m.currentTime=s.pos/1000;m._t=Date.now();"
            + "if(s.len>0&&info)info.duration=s.len/1000;m.playerState=!s.player?'IDLE':s.playing?'PLAYING':'PAUSED';m.volume=new C.Volume(Math.min(1,s.vol/100),!!s.muted)}"
            + "m._u.forEach(function(f){try{f(!!s)}catch(e){}})})}\n"
            + "Media.prototype={getEstimatedTime:function(){return this.currentTime+(this.playerState==='PLAYING'?(Date.now()-this._t)/1000:0)},"
            + "getEstimatedLiveSeekableRange:function(){return null},"
            + "play:function(r,a){B.cmd('play','');this.playerState='PLAYING';call(a)},pause:function(r,a){B.cmd('pause','');this.playerState='PAUSED';call(a)},"
            + "seek:function(r,a){if(r&&r.currentTime!=null){B.cmd('seek',String(Math.round(r.currentTime*1000)));this.currentTime=r.currentTime;this._t=Date.now()}call(a)},"
            + "stop:function(r,a){stop(true);call(a)},setVolume:function(r,a){var v=r&&r.volume;if(v){if(v.level!=null)B.cmd('vol',String(Math.round(v.level*100)));if(v.muted!=null&&v.muted!==this.volume.muted)B.cmd('mute','')}call(a)},"
            + "editTracksInfo:function(r,a){call(a)},queueNext:function(a){B.cmd('next','');call(a)},queuePrev:function(a){B.cmd('prev','');call(a)},"
            + "supportsCommand:function(){return true},addUpdateListener:function(f){this._u.push(f)},removeUpdateListener:function(f){this._u=this._u.filter(function(x){return x!==f})}};\n"
            // a cast session
            + "function Session(name,appId){var s=this;s.sessionId='zh-'+Date.now();s.appId=appId||'CC1AD845';s.displayName='ZH Play';s.statusText='ZH Play';"
            + "s.receiver=new C.Receiver('zhplay',name);s.receiver.volume=new C.Volume(1,false);s.status='connected';s.media=[];s.namespaces=[{name:'urn:x-cast:com.google.cast.media'}];"
            + "s.transportId=s.sessionId;s._u=[];s._m=[];S.sess=s;"
            + "S.fns.push(function(st2){if(!st2){s.status='stopped'}else{s.receiver.volume=new C.Volume(Math.min(1,st2.vol/100),!!st2.muted)}s._u.forEach(function(f){try{f(!!st2)}catch(e){}})})}\n"
            + "Session.prototype={loadMedia:function(r,a,b){var mi=r&&r.media||{};var md=mi.metadata||{};"
            + "send(mi.contentUrl||mi.contentId||mi.entity,md.title||md.seriesTitle,mi.contentType,r&&r.currentTime);"
            + "var m=new Media(this,mi);this.media=[m];var self=this;this._m.forEach(function(f){try{f(m)}catch(e){}});call(a,m);return m},"
            + "queueLoad:function(r,a,b){var it=r&&r.items&&r.items[r.startIndex||0];if(!it){call(b,new C.Error('invalid_parameter'));return}"
            + "this.loadMedia({media:it.media,currentTime:it.startTime},a,b)},"
            + "stop:function(a){stop(true);this.status='stopped';call(a)},leave:function(a){stop(false);this.status='disconnected';call(a)},"
            + "setReceiverVolumeLevel:function(l,a){B.cmd('vol',String(Math.round(l*100)));call(a)},setReceiverMuted:function(mu,a){if(mu!==this.receiver.volume.muted)B.cmd('mute','');call(a)},"
            + "sendMessage:function(ns,msg,a){call(a)},addMessageListener:function(){},removeMessageListener:function(){},"
            + "addUpdateListener:function(f){this._u.push(f)},removeUpdateListener:function(f){this._u=this._u.filter(function(x){return x!==f})},"
            + "addMediaListener:function(f){this._m.push(f)},removeMediaListener:function(f){this._m=this._m.filter(function(x){return x!==f})},"
            + "getDialApp:function(){},queueAppendItem:function(i,a){call(a)},queueInsertItems:function(r,a){call(a)},queueJumpToItem:function(i,a){call(a)},"
            + "queueRemoveItem:function(i,a){call(a)},queueReorderItems:function(r,a){call(a)},queueUpdateItems:function(r,a){call(a)},queueSetRepeatMode:function(r,a){call(a)},queueMoveItemToNewIndex:function(i,n,a){call(a)}};\n"
            + "var cfg=null;\n"
            + "C.initialize=function(c,a,b){cfg=c;call(a);if(c&&c.receiverListener)call(c.receiverListener,ok()?'available':'unavailable')};\n"
            + "C.requestSession=function(a,b,req){pick(function(n){if(!n){call(b,new C.Error('cancel','Cancelled'));return}start(n);var s=new Session(n,(req||cfg&&cfg.sessionRequest||{}).appId);call(a,s)})};\n"
            + "C.requestSessionById=function(){};C.addReceiverActionListener=function(){};C.removeReceiverActionListener=function(){};C.precache=function(){};\n"
            // ---------------- cast.framework (CAF)
            + "W.cast=W.cast||{};var F=W.cast.framework&&W.cast.framework.__zh?W.cast.framework:{__zh:1};W.cast.framework=F;F.VERSION='1.0.19';\n"
            + "F.LoggerLevel={DEBUG:0,INFO:800,WARNING:900,ERROR:1000,NONE:1500};F.setLoggerLevel=function(){};\n"
            + "F.CastState={NO_DEVICES_AVAILABLE:'NO_DEVICES_AVAILABLE',NOT_CONNECTED:'NOT_CONNECTED',CONNECTING:'CONNECTING',CONNECTED:'CONNECTED'};\n"
            + "F.SessionState={NO_SESSION:'NO_SESSION',SESSION_STARTING:'SESSION_STARTING',SESSION_STARTED:'SESSION_STARTED',SESSION_START_FAILED:'SESSION_START_FAILED',"
            + "SESSION_ENDING:'SESSION_ENDING',SESSION_ENDED:'SESSION_ENDED',SESSION_RESUMED:'SESSION_RESUMED'};\n"
            + "F.CastContextEventType={CAST_STATE_CHANGED:'caststatechanged',SESSION_STATE_CHANGED:'sessionstatechanged'};\n"
            + "F.SessionEventType={APPLICATION_STATUS_CHANGED:'applicationstatuschanged',APPLICATION_METADATA_CHANGED:'applicationmetadatachanged',"
            + "ACTIVE_INPUT_STATE_CHANGED:'activeinputstatechanged',VOLUME_CHANGED:'volumechanged',MEDIA_SESSION:'mediasession'};\n"
            + "F.ActiveInputState={ACTIVE_INPUT_STATE_UNKNOWN:-1,ACTIVE_INPUT_STATE_NO:0,ACTIVE_INPUT_STATE_YES:1};\n"
            + "F.RemotePlayerEventType={ANY_CHANGE:'anyChanged',IS_CONNECTED_CHANGED:'isConnectedChanged',IS_MEDIA_LOADED_CHANGED:'isMediaLoadedChanged',"
            + "QUEUE_DATA_CHANGED:'queueDataChanged',VIDEO_INFO_CHANGED:'videoInfoChanged',DURATION_CHANGED:'durationChanged',CURRENT_TIME_CHANGED:'currentTimeChanged',"
            + "IS_PAUSED_CHANGED:'isPausedChanged',VOLUME_LEVEL_CHANGED:'volumeLevelChanged',CAN_CONTROL_VOLUME_CHANGED:'canControlVolumeChanged',IS_MUTED_CHANGED:'isMutedChanged',"
            + "CAN_PAUSE_CHANGED:'canPauseChanged',CAN_SEEK_CHANGED:'canSeekChanged',DISPLAY_NAME_CHANGED:'displayNameChanged',STATUS_TEXT_CHANGED:'statusTextChanged',"
            + "TITLE_CHANGED:'titleChanged',DISPLAY_STATUS_CHANGED:'displayStatusChanged',MEDIA_INFO_CHANGED:'mediaInfoChanged',IMAGE_URL_CHANGED:'imageUrlChanged',"
            + "PLAYER_STATE_CHANGED:'playerStateChanged',LIVE_SEEKABLE_RANGE_CHANGED:'liveSeekableRangeChanged'};\n"
            + "function Ev(){this._l={}}Ev.prototype={addEventListener:function(t,f){(this._l[t]=this._l[t]||[]).push(f)},"
            + "removeEventListener:function(t,f){if(this._l[t])this._l[t]=this._l[t].filter(function(x){return x!==f})},"
            + "_fire:function(t,e){(this._l[t]||[]).slice().forEach(function(f){try{f(e)}catch(x){}})}};\n"
            + "function CS(s){Ev.call(this);this._s=s;this._state='SESSION_STARTED'}CS.prototype=Object.create(Ev.prototype);\n"
            + "CS.prototype.getSessionObj=function(){return this._s};CS.prototype.getSessionId=function(){return this._s.sessionId};"
            + "CS.prototype.getSessionState=function(){return this._state};CS.prototype.getCastDevice=function(){return this._s.receiver};"
            + "CS.prototype.getApplicationMetadata=function(){return {applicationId:this._s.appId,name:'ZH Play',images:[],namespaces:[]}};"
            + "CS.prototype.getApplicationStatus=function(){return 'ZH Play'};CS.prototype.getActiveInputState=function(){return 1};"
            + "CS.prototype.getVolume=function(){return this._s.receiver.volume.level};CS.prototype.isMute=function(){return this._s.receiver.volume.muted};"
            + "CS.prototype.setVolume=function(l){this._s.setReceiverVolumeLevel(l);return Promise.resolve()};CS.prototype.setMute=function(m){this._s.setReceiverMuted(m);return Promise.resolve()};"
            + "CS.prototype.getMediaSession=function(){return this._s.media[0]||null};"
            + "CS.prototype.loadMedia=function(r){var self=this;return new Promise(function(res){self._s.loadMedia(r,function(m){self._fire('mediasession',{type:'mediasession',mediaSession:m});res()})})};"
            + "CS.prototype.sendMessage=function(){return Promise.resolve()};CS.prototype.addMessageListener=function(){};CS.prototype.removeMessageListener=function(){};"
            + "CS.prototype.endSession=function(stopCasting){ctx.endCurrentSession(stopCasting)};\n"
            + "function Ctx(){Ev.call(this);this._o={};this._cs=null;this._state='NO_SESSION'}Ctx.prototype=Object.create(Ev.prototype);\n"
            + "Ctx.prototype.setOptions=function(o){this._o=o||{};var self=this;later(function(){self._fire('caststatechanged',{type:'caststatechanged',castState:self.getCastState()})})};"
            + "Ctx.prototype.getCastState=function(){return this._cs?'CONNECTED':this._state==='SESSION_STARTING'?'CONNECTING':ok()?'NOT_CONNECTED':'NOT_CONNECTED'};"
            + "Ctx.prototype.getSessionState=function(){return this._state};Ctx.prototype.getCurrentSession=function(){return this._cs};"
            + "Ctx.prototype._set=function(s,err){this._state=s;this._fire('sessionstatechanged',{type:'sessionstatechanged',sessionState:s,session:this._cs,errorCode:err||null});"
            + "this._fire('caststatechanged',{type:'caststatechanged',castState:this.getCastState()});rp._sync()};"
            + "Ctx.prototype.requestSession=function(){var self=this;if(self._cs)return Promise.resolve();self._set('SESSION_STARTING');"
            + "return new Promise(function(res,rej){pick(function(n){if(!n){self._set('SESSION_START_FAILED','cancel');self._state='NO_SESSION';rej('cancel');return}"
            + "start(n);self._cs=new CS(new Session(n,self._o.receiverApplicationId));self._set('SESSION_STARTED');res(null)})})};"
            + "Ctx.prototype.endCurrentSession=function(stopCasting){if(!this._cs)return;this._set('SESSION_ENDING');stop(stopCasting);this._cs._state='SESSION_ENDED';this._cs=null;this._set('SESSION_ENDED');this._state='NO_SESSION'};"
            + "Ctx.prototype.setLaunchCredentialsData=function(){};\n"
            + "var ctx=F.CastContext&&F.CastContext.__i||new Ctx();F.CastContext={__i:ctx,getInstance:function(){return ctx}};\n"
            + "F.CastSession=CS;F.CastOptions=function(){};\n"
            // RemotePlayer + controller
            + "F.RemotePlayer=function(){var p=this;p.isConnected=false;p.isMediaLoaded=false;p.duration=0;p.currentTime=0;p.volumeLevel=1;p.canControlVolume=true;"
            + "p.isPaused=false;p.isMuted=false;p.canPause=true;p.canSeek=true;p.displayName='';p.statusText='';p.title='';p.displayStatus='';p.imageUrl=null;"
            + "p.mediaInfo=null;p.playerState=null;p.savedPlayerState=null;p.controller=null;p.liveSeekableRange=null;p.queueData=null;p.videoInfo=null;"
            + "p.breakStatus=null;rps.push(p)};\n"
            + "var rps=[],rcs=[];var rp={_sync:function(){rcs.forEach(function(c){c._sync()})}};\n"
            + "F.RemotePlayerController=function(p){Ev.call(this);this.p=p;p.controller=this;rcs.push(this);var self=this;"
            + "setTimeout(function(){self._sync()},0);setTimeout(function(){self._sync()},600)};F.RemotePlayerController.prototype=Object.create(Ev.prototype);\n"
            + "var RC=F.RemotePlayerController.prototype;\n"
            + "RC._ch=function(k,v){var p=this.p;if(p[k]===v)return;p[k]=v;var e={type:k+'Changed',field:k,value:v};this._fire(k+'Changed',e);this._fire('anyChanged',e)};\n"
            + "RC._sync=function(){var cs=ctx._cs,m=cs&&cs._s.media[0];this._ch('isConnected',!!cs);this._ch('displayName',cs?cs._s.receiver.friendlyName:'');"
            + "this._ch('isMediaLoaded',!!(m&&st.player));if(m){this._ch('mediaInfo',m.media);this._ch('title',m.media&&m.media.metadata&&m.media.metadata.title||st.title||'');"
            + "this._ch('duration',st.len/1000);this._ch('currentTime',st.pos/1000);this._ch('isPaused',!st.playing);this._ch('playerState',st.player?(st.playing?'PLAYING':'PAUSED'):'IDLE');"
            + "this._ch('volumeLevel',Math.min(1,st.vol/100));this._ch('isMuted',!!st.muted)}};\n"
            + "RC.playOrPause=function(){B.cmd('toggle','');this._ch('isPaused',!this.p.isPaused)};RC.stop=function(){ctx.endCurrentSession(true)};"
            + "RC.seek=function(){B.cmd('seek',String(Math.round((this.p.currentTime||0)*1000)))};RC.setVolumeLevel=function(){B.cmd('vol',String(Math.round((this.p.volumeLevel||0)*100)))};"
            + "RC.muteOrUnmute=function(){B.cmd('mute','');this._ch('isMuted',!this.p.isMuted)};RC.getFormattedTime=function(t){t=Math.floor(t||0);var h=Math.floor(t/3600),m=Math.floor(t%3600/60),s=t%60;"
            + "return (h?h+':'+(m<10?'0':''):'')+m+':'+(s<10?'0':'')+s};RC.getSeekPosition=function(t,d){return d?t/d*100:0};RC.getSeekTime=function(p,d){return p*d/100};"
            + "RC.skipAd=function(){};RC.seekToLiveEdge=function(){};RC.setClosedCaption=function(){};\n"
            + "S.fns.push(function(){rp._sync()});\n"
            // <google-cast-launcher> button
            + "try{if(W.customElements&&!customElements.get('google-cast-launcher')){var L=class extends HTMLElement{connectedCallback(){var el=this;if(el.__zh)return;el.__zh=1;el.style.cursor='pointer';"
            + "if(!el.innerHTML.trim())el.innerHTML='<svg viewBox=\"0 0 24 24\" width=\"100%\" height=\"100%\" style=\"fill:var(--disconnected-color,#fff)\"><path d=\"M1 18v3h3c0-1.66-1.34-3-3-3zm0-4v2c2.76 0 5 2.24 5 5h2c0-3.87-3.13-7-7-7zm0-4v2c4.97 0 9 4.03 9 9h2c0-6.08-4.93-11-11-11zm20-7H3c-1.1 0-2 .9-2 2v3h2V5h18v14h-7v2h7c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z\"/></svg>';"
            + "el.addEventListener('click',function(e){e.preventDefault();if(ctx._cs)ctx.endCurrentSession(true);else ctx.requestSession().catch(function(){})})}};"
            + "customElements.define('google-cast-launcher',L)}}catch(e){}\n"
            // ---------------- Remote Playback API (video.remote.prompt())
            + "try{if(W.HTMLMediaElement){var RP=function(el){Ev.call(this);this.el=el;this.state='disconnected';this.onconnecting=null;this.onconnect=null;this.ondisconnect=null};"
            + "RP.prototype=Object.create(Ev.prototype);\n"
            + "RP.prototype._go=function(s){this.state=s;var e={type:s==='connected'?'connect':s};var h=this['on'+e.type];if(typeof h==='function')try{h.call(this,e)}catch(x){}this._fire(e.type,e)};\n"
            + "RP.prototype.watchAvailability=function(cb){var a=ok();later(function(){try{cb(a)}catch(e){}});return Promise.resolve(1)};"
            + "RP.prototype.cancelWatchAvailability=function(){return Promise.resolve()};\n"
            + "RP.prototype.prompt=function(){var self=this,el=self.el;if(self.state==='connected'){stop(true);self._go('disconnected');return Promise.resolve()}"
            + "return new Promise(function(res,rej){pick(function(n){if(!n){rej(new DOMException('Cancelled','NotAllowedError'));return}self._go('connecting');start(n);"
            + "var u=el.currentSrc||el.src||'';if(!u){var so=el.querySelector&&el.querySelector('source[src]');if(so)u=so.src}"
            + "send(u.indexOf('blob:')===0?'':u,document.title,'',el.currentTime);self._go('connected');"
            + "S.fns.push(function(s){if(!s&&self.state==='connected')self._go('disconnected')});res()})})};\n"
            + "Object.defineProperty(HTMLMediaElement.prototype,'remote',{configurable:true,enumerable:true,get:function(){return this.__zhRP||(this.__zhRP=new RP(this))}});"
            + "W.RemotePlayback=RP}}catch(e){}\n"
            // ---------------- calls / other apps: this frame's media (embedded players too) pauses / continues / goes quieter
            + "try{var zl=null,zw=null;setInterval(function(){var m=document.querySelectorAll('video,audio');if(!m.length)return;"
            + "var pl=false;for(var i=0;i<m.length;i++){if(!m[i].paused&&!m[i].ended)pl=true;}"
            + "if(pl!==zw){zw=pl;try{B.framePlaying(pl)}catch(e){}}"
            + "var c='';try{c=B.mediaCmd()}catch(e){}var k=c.indexOf(':');if(k<0)return;var sq=c.substring(0,k);"
            + "if(zl===null){zl=sq;return}if(sq===zl)return;zl=sq;var cm=c.substring(k+1);"
            + "[].forEach.call(m,function(x){if(cm=='fpause'){if(!x.paused){x.__zhFP=1;x.pause();}}"
            + "else if(cm=='fresume'){if(x.__zhFP){x.__zhFP=0;try{x.play()}catch(e){}}}"
            + "else if(cm=='duck'){if(x.__zhV==null){x.__zhV=x.volume;x.volume=x.volume*0.3}}"
            + "else if(cm=='unduck'){if(x.__zhV!=null){x.volume=x.__zhV;x.__zhV=null}}});},700)}catch(e){}\n"
            // ---------------- tell the page the Cast API is ready
            + "function ready(){if(W.__zhCastReady)return;var f=W.__onGCastApiAvailable;if(typeof f==='function'){W.__zhCastReady=1;try{f(true,'')}catch(e){}}}\n"
            + "ready();if(!W.__zhCastReady){var cb0;try{Object.defineProperty(W,'__onGCastApiAvailable',{configurable:true,get:function(){return cb0},"
            + "set:function(v){cb0=v;setTimeout(ready,0)}})}catch(e){}}\n"
            + "}catch(e){}})();";
}
