package com.mytv.player;

import android.text.Html;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bookmarks import / export in the standard "bookmarks.html" format that Chrome, Firefox, Edge, Brave and Opera
 * all read and write (Netscape bookmark file). Folders are kept.
 */
final class BrowserBookmarks {
    private BrowserBookmarks() {
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static String exportHtml(List<BrowserData.Entry> l) {
        StringBuilder b = new StringBuilder();
        b.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
                .append("<!-- This is an automatically generated file. It will be read and overwritten. DO NOT EDIT! -->\n")
                .append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
                .append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
                .append("    <DT><H3>ZH Browser</H3>\n    <DL><p>\n");
        List<String> folders = new ArrayList<>();
        for (BrowserData.Entry e : l) if (e.folder != null && !e.folder.isEmpty() && !folders.contains(e.folder)) folders.add(e.folder);
        for (String f : folders) {
            b.append("        <DT><H3>").append(esc(f)).append("</H3>\n        <DL><p>\n");
            for (BrowserData.Entry e : l) if (f.equals(e.folder)) link(b, e, "            ");
            b.append("        </DL><p>\n");
        }
        for (BrowserData.Entry e : l) if (e.folder == null || e.folder.isEmpty()) link(b, e, "        ");
        b.append("    </DL><p>\n</DL><p>\n");
        return b.toString();
    }

    private static void link(StringBuilder b, BrowserData.Entry e, String ind) {
        b.append(ind).append("<DT><A HREF=\"").append(esc(e.url)).append("\" ADD_DATE=\"").append(Math.max(0, e.time / 1000))
                .append("\">").append(esc(e.title)).append("</A>\n");
    }

    private static final Pattern TOKEN = Pattern.compile("(?is)<h3[^>]*>(.*?)</h3>|<a\\s[^>]*href\\s*=\\s*\"([^\"]*)\"([^>]*)>(.*?)</a>|<dl[^>]*>|</dl>");
    private static final Pattern ADD_DATE = Pattern.compile("(?i)add_date\\s*=\\s*\"(\\d+)\"");

    /** Reads a bookmarks.html file. The folder of each bookmark is its nearest folder (sub-folders become "Parent / Child"). */
    static List<BrowserData.Entry> importHtml(String html) {
        List<BrowserData.Entry> out = new ArrayList<>();
        List<String> stack = new ArrayList<>();
        String pending = null;                                       // a folder title waiting for its <DL>
        Matcher m = TOKEN.matcher(html);
        while (m.find()) {
            String tok = m.group();
            if (m.group(1) != null) {
                pending = text(m.group(1));
            } else if (m.group(2) != null) {
                String url = Html.fromHtml(m.group(2)).toString().trim();
                if (!url.matches("(?i)^(https?|ftp)://.*")) continue;       // skip javascript:, place:, about: …
                BrowserData.Entry e = new BrowserData.Entry();
                e.url = url;
                e.title = text(m.group(4));
                if (e.title.isEmpty()) e.title = BrowserData.host(url);
                Matcher d = ADD_DATE.matcher(m.group(3));
                e.time = d.find() ? Long.parseLong(d.group(1)) * 1000 : System.currentTimeMillis();
                e.folder = folderName(stack);
                out.add(e);
            } else if (tok.toLowerCase(java.util.Locale.ROOT).startsWith("<dl")) {
                stack.add(pending == null ? "" : pending);
                pending = null;
            } else if (!stack.isEmpty()) {
                stack.remove(stack.size() - 1);
            }
        }
        return out;
    }

    /** Browser-made top folders (Bookmarks bar, Other bookmarks, ZH Browser…) aren't kept as folder names. */
    private static String folderName(List<String> stack) {
        List<String> parts = new ArrayList<>();
        for (String s : stack) {
            if (s.isEmpty() || s.matches("(?i)bookmarks( bar| toolbar| menu)?|other bookmarks|mobile bookmarks|favorites( bar)?|zh browser|speed dial"))
                continue;
            parts.add(s);
        }
        if (parts.isEmpty()) return "";
        String f = parts.size() == 1 ? parts.get(0) : parts.get(parts.size() - 2) + " / " + parts.get(parts.size() - 1);
        return f.length() > 40 ? f.substring(0, 40) : f;
    }

    private static String text(String h) {
        return Html.fromHtml(h).toString().replaceAll("\\s+", " ").trim();
    }
}
