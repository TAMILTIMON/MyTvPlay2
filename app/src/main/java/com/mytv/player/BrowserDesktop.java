package com.mytv.player;

import android.content.Context;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ZH Browser "Desktop site", the way Chrome does it — sites get the full computer version:
 *  · the desktop Chrome identity (same Chrome version as the phone's), also in the newer "client hints"
 *    (Sec-CH-UA-Mobile / navigator.userAgentData) that Google, YouTube, Instagram… check;
 *  · a computer-wide page (1024 px) instead of the phone width, zoomed out to fit the screen;
 *  · in every frame of the page, from the first moment it loads.
 * Off again: back to the normal phone site.
 */
final class BrowserDesktop {
    private BrowserDesktop() {
    }

    static boolean on() {
        return Store.getBool("b_desktop", false);
    }

    static void set(boolean v) {
        Store.putBool("b_desktop", v);
    }

    /** The phone's own browser identity, without the WebView marker. */
    static String mobileUa(Context c) {
        try {
            return WebSettings.getDefaultUserAgent(c).replace("; wv", "");
        } catch (Throwable t) {
            return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
        }
    }

    /** Desktop Chrome, same version as this phone's WebView (sites trust a current version). */
    static String desktopUa(Context c) {
        String major = "120";
        Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(mobileUa(c));
        if (m.find()) major = m.group(1);
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + major + ".0.0.0 Safari/537.36";
    }

    /** Identity + client hints for one tab (call before loading). */
    static void apply(Context c, WebView w) {
        boolean d = on();
        WebSettings s = w.getSettings();
        s.setUserAgentString(d ? desktopUa(c) : mobileUa(c));
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);                 // a wide page is zoomed out to fit, like Chrome
        hints(s, d);
    }

    /**
     * androidx.webkit: WebSettingsCompat.setUserAgentMetadata(settings, metadata with mobile = !desktop, platform) —
     * through reflection, so WebViews / library versions without it just skip it.
     */
    private static void hints(WebSettings s, boolean desktop) {
        try {
            Class<?> feat = Class.forName("androidx.webkit.WebViewFeature");
            if (!(Boolean) feat.getMethod("isFeatureSupported", String.class).invoke(null, "USER_AGENT_METADATA")) return;
            Class<?> compat = Class.forName("androidx.webkit.WebSettingsCompat");
            Class<?> meta = Class.forName("androidx.webkit.UserAgentMetadata");
            Class<?> builder = Class.forName("androidx.webkit.UserAgentMetadata$Builder");
            Object cur = compat.getMethod("getUserAgentMetadata", WebSettings.class).invoke(null, s);
            Object b;
            try {
                b = builder.getConstructor(meta).newInstance(cur);
            } catch (Throwable t) {
                b = builder.getConstructor().newInstance();
            }
            builder.getMethod("setMobile", boolean.class).invoke(b, !desktop);
            builder.getMethod("setPlatform", String.class).invoke(b, desktop ? "Linux" : "Android");
            try {
                builder.getMethod("setPlatformVersion", String.class).invoke(b, desktop ? "" : android.os.Build.VERSION.RELEASE);
                builder.getMethod("setModel", String.class).invoke(b, desktop ? "" : android.os.Build.MODEL);
            } catch (Throwable ignored) {
            }
            Object built = builder.getMethod("build").invoke(b);
            compat.getMethod("setUserAgentMetadata", WebSettings.class, meta).invoke(null, s, built);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ the page side (every frame)

    private static final Set<WebView> attached = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<WebView, Boolean>());

    /** Adds the bridge and the document-start script to a tab (once). */
    static void attach(WebView w) {
        if (!attached.add(w)) return;
        try {
            w.addJavascriptInterface(new Object() {
                @JavascriptInterface
                public boolean on() {
                    return BrowserDesktop.on();
                }
            }, "ZHDesk");
        } catch (Throwable ignored) {
        }
        try {
            Class<?> feat = Class.forName("androidx.webkit.WebViewFeature");
            if (!(Boolean) feat.getMethod("isFeatureSupported", String.class).invoke(null, "DOCUMENT_START_SCRIPT")) return;
            Set<String> any = new HashSet<>();
            any.add("*");
            Class.forName("androidx.webkit.WebViewCompat")
                    .getMethod("addDocumentStartJavaScript", WebView.class, String.class, Set.class)
                    .invoke(null, w, JS, any);
        } catch (Throwable ignored) {
        }
    }

    static void detach(WebView w) {
        attached.remove(w);
    }

    /** For WebViews without document-start scripts: as early as possible (main frame). */
    static void inject(WebView w) {
        if (!on()) return;
        try {
            w.evaluateJavascript(JS, null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * When desktop is on: the page says "computer" (navigator.platform / userAgentData / no touch points) and its
     * phone viewport (width=device-width) becomes a 1024 px computer page — also when the site sets it later.
     */
    static final String JS = "(function(){try{var D=window.ZHDesk;if(!D||!D.on()||window.__zhDesk)return;window.__zhDesk=1;"
            + "try{Object.defineProperty(navigator,'platform',{get:function(){return 'Linux x86_64'}});}catch(e){}"
            + "try{Object.defineProperty(navigator,'maxTouchPoints',{get:function(){return 0}});}catch(e){}"
            + "try{var ud=navigator.userAgentData;if(ud){var b=ud.brands||[];"
            + "var fake={brands:b,mobile:false,platform:'Linux',getHighEntropyValues:function(h){return Promise.resolve({brands:b,mobile:false,"
            + "platform:'Linux',platformVersion:'',model:'',architecture:'x86',bitness:'64',uaFullVersion:'',fullVersionList:b})},"
            + "toJSON:function(){return {brands:b,mobile:false,platform:'Linux'}}};"
            + "Object.defineProperty(navigator,'userAgentData',{get:function(){return fake}});}}catch(e){}"
            + "var W='width=1024';"
            + "function fix(){try{var ms=document.querySelectorAll('meta[name=viewport]');"
            + "if(!ms.length){var h=document.head||document.documentElement;if(!h)return;var m=document.createElement('meta');"
            + "m.name='viewport';m.content=W;h.appendChild(m);return;}"
            + "for(var i=0;i<ms.length;i++){if(ms[i].content!==W)ms[i].setAttribute('content',W);}}catch(e){}}"
            + "fix();var o=null;try{o=new MutationObserver(fix);o.observe(document.documentElement||document,{childList:true,subtree:true,"
            + "attributes:true,attributeFilter:['content']});}catch(e){}"
            + "document.addEventListener('DOMContentLoaded',fix);"
            + "window.addEventListener('load',function(){fix();setTimeout(function(){try{o&&o.disconnect()}catch(e){}},10000)});"
            + "}catch(e){}})();";
}
