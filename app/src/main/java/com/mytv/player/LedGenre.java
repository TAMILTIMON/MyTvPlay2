package com.mytv.player;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 🎬 The movie's genre for the LED strip's AI: which scene lights to expect.
 *
 *   • You choose it: Movie mood tiles (one or two: Sci-fi + Thriller …).
 *   • Or ZH Play finds it from the movie's name (internet, once per movie, kept): TMDB when a TMDB key is set in
 *     ZH Play, otherwise Wikipedia ("… is a 2023 Tamil-language action thriller film").
 *
 * Expected scenes need less proof and get a little help; unexpected ones must be very clear. Calm genres make the
 * AI look less often (less work for the TV); action / sci-fi stay quick for chases, fights and machines.
 */
final class LedGenre {
    private LedGenre() {
    }

    private static volatile Set<Integer> found = new LinkedHashSet<>();   // from the movie's name
    private static volatile String foundFor = "", foundTitle = "", foundFrom = "";
    private static volatile boolean looking;

    /** Find the genre on the internet from the movie's name (LED strip → Movie mood). */
    static boolean netOn() {
        return Store.getBool("led_genre_net", true);
    }

    // ------------------------------------------------------------------ the genres in use

    /** What the viewer chose in Movie mood (one or two real moods), else what was found from the name. */
    static Set<Integer> genres() {
        Set<Integer> g = new LinkedHashSet<>();
        int a = LedSync.moodPick(), b = LedSync.moodPick2();
        if (a >= 0) g.add(a);
        if (b >= 0 && a >= 0) g.add(b);
        if (g.isEmpty() && netOn()) g.addAll(found);
        return g;
    }

    static boolean chosenByViewer() {
        return LedSync.moodPick() >= 0;
    }

    /** "Sci-fi + Thriller (found online: Inception)" — for the screen. */
    static String label() {
        Set<Integer> g = genres();
        if (g.isEmpty()) {
            if (looking) return T.t("Finding the genre…");
            return T.t("No genre — the AI expects every kind of scene");
        }
        StringBuilder b = new StringBuilder();
        for (int x : g) {
            if (b.length() > 0) b.append(" + ");
            b.append(LedMood.name(x));
        }
        if (!chosenByViewer() && !foundTitle.isEmpty()) b.append("  (").append(T.t("found")).append(foundFrom.isEmpty() ? "" : " · " + foundFrom).append(": ").append(foundTitle).append(")");
        return b.toString();
    }

    private static final int[][] EXPECT = new int[9][];

    static {
        int RAIN = LedScenes.RAIN, SEA = LedScenes.UNDERWATER, SNOW = LedScenes.SNOW, FOREST = LedScenes.FOREST, FIRE = LedScenes.FIRE,
                FW = LedScenes.FIREWORKS, SPORT = LedScenes.STADIUM, FIGHT = LedScenes.FIGHT, CHASE = LedScenes.CHASE, TECH = LedScenes.TECH,
                PARTY = LedScenes.NEON, SPACE = LedScenes.SPACE, SUNSET = LedScenes.SUNSET, NIGHT = LedScenes.NIGHT;
        EXPECT[LedMood.ACTION] = new int[]{FIGHT, CHASE, FIRE, RAIN, NIGHT, SEA, SNOW, FOREST, SUNSET, PARTY, SPORT};
        EXPECT[LedMood.SCIFI] = new int[]{SPACE, TECH, FIGHT, CHASE, FIRE, NIGHT, PARTY, RAIN, SNOW};
        EXPECT[LedMood.MYSTERY] = new int[]{NIGHT, RAIN, CHASE, FIGHT, TECH, FIRE, FOREST};
        EXPECT[LedMood.HORROR] = new int[]{NIGHT, RAIN, FIRE, FOREST, FIGHT, SNOW};
        EXPECT[LedMood.ROMANTIC] = new int[]{SUNSET, RAIN, SEA, FOREST, FW, PARTY, SNOW, NIGHT};
        EXPECT[LedMood.HAPPY] = new int[]{PARTY, FW, SPORT, SEA, FOREST, SUNSET, SNOW, CHASE};
        EXPECT[LedMood.SAD] = new int[]{RAIN, NIGHT, SUNSET, SNOW, SEA, FOREST};
        EXPECT[LedMood.CALM] = new int[]{SEA, FOREST, SUNSET, SNOW, NIGHT, RAIN};
        EXPECT[LedMood.ANIMATION] = new int[]{SEA, SNOW, FOREST, FIRE, FW, SPORT, FIGHT, CHASE, TECH, PARTY, SPACE, SUNSET, NIGHT, RAIN};
    }

    /** Should the AI expect this scene in this movie? (no genre: everything except chases / machines, which are common sights) */
    static boolean expected(int scene) {
        Set<Integer> g = genres();
        if (g.isEmpty()) return scene != LedScenes.CHASE && scene != LedScenes.TECH;
        for (int x : g) {
            if (x < 0 || x >= EXPECT.length || EXPECT[x] == null) continue;
            for (int s : EXPECT[x]) if (s == scene) return true;
        }
        return false;
    }

    static float bonus(int scene) {
        return !genres().isEmpty() && expected(scene) ? 0.08f : 0f;
    }

    /** How often the AI looks: calm films less often (less work), action / sci-fi / animation a bit more often. */
    static float pace() {
        Set<Integer> g = genres();
        if (g.isEmpty()) return 1f;
        if (g.contains(LedMood.ACTION) || g.contains(LedMood.SCIFI) || g.contains(LedMood.ANIMATION)) return 0.85f;
        if (g.contains(LedMood.MYSTERY) || g.contains(LedMood.HORROR)) return 1f;
        return 1.4f;
    }

    /** Scene-light look for the genre: {level ×, colour richness ×}. Animation: brighter colours; horror: darker. */
    static float[] lookTweak() {
        Set<Integer> g = genres();
        float lv = 1f, sat = 1f;
        if (g.contains(LedMood.ANIMATION)) {
            sat = 1.35f;
            lv = 1.05f;
        }
        if (g.contains(LedMood.HORROR)) lv *= 0.75f;
        if (g.contains(LedMood.SAD)) lv *= 0.9f;
        return new float[]{lv, sat};
    }

    // ------------------------------------------------------------------ found from the movie's name

    /** A video started in ZH Play's player (name = its title or file name). Looks the genre up once, in the background. */
    static void movieStarted(final String name, final String url) {
        String nm = name == null ? "" : name;
        if (nm.contains("/")) nm = nm.replaceAll("[?#].*$", "").replaceAll("^.*/", "");      // a link / path: its file name
        try {
            nm = java.net.URLDecoder.decode(nm, "UTF-8");
        } catch (Exception ignored) {
        }
        final String title = MovieInfo.title(nm.replaceAll("\\.[A-Za-z0-9]{2,4}$", ""));
        if (title.length() < 2 || title.equals(foundFor)) return;
        foundFor = title;
        found = new LinkedHashSet<>();
        foundTitle = "";
        foundFrom = "";
        String cached = Store.getStr("lg_" + Thumbs.key(title.toLowerCase(Locale.ROOT)), "");
        if (!cached.isEmpty()) {
            apply(cached);
            return;
        }
        if (!netOn()) return;
        final String year = MovieInfo.year(nm);
        looking = true;
        new Thread(() -> {
            String got = "";
            try {
                got = fromTmdb(title, year);
                if (got.isEmpty()) got = fromWikipedia(title, year);
            } catch (Throwable ignored) {
            }
            looking = false;
            if (!title.equals(foundFor)) return;                       // another video started meanwhile
            if (!got.isEmpty()) {
                Store.putStr("lg_" + Thumbs.key(title.toLowerCase(Locale.ROOT)), got);
                apply(got);
            }
        }, "zh-led-genre").start();
    }

    /** "ids|title|from" → found. */
    private static void apply(String s) {
        String[] p = s.split("\\|", -1);
        Set<Integer> g = new LinkedHashSet<>();
        for (String x : p[0].split(",")) {
            try {
                if (!x.isEmpty()) g.add(Integer.parseInt(x.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        found = g;
        foundTitle = p.length > 1 ? p[1] : "";
        foundFrom = p.length > 2 ? p[2] : "";
    }

    private static String encode(Set<Integer> g, String title, String from) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (int x : g) {
            if (n++ >= 2) break;                                        // two genres are plenty
            if (b.length() > 0) b.append(',');
            b.append(x);
        }
        return b.length() == 0 ? "" : b + "|" + title.replace("|", " ") + "|" + from;
    }

    private static String http(String u, String bearer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(7000);
        c.setReadTimeout(9000);
        c.setRequestProperty("User-Agent", "ZHPlay/1.0 (Android; LED genre lookup)");
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
        try (InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0 && o.size() < 400_000) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }

    /** TMDB genre ids → our moods. */
    private static String fromTmdb(String title, String year) throws Exception {
        String key = Store.getStr("tmdb_key", "").trim();
        if (key.isEmpty()) return "";
        boolean bearer = key.length() > 40;
        String u = "https://api.themoviedb.org/3/search/multi?query=" + URLEncoder.encode(title, "UTF-8")
                + (bearer ? "" : "&api_key=" + key) + (year.isEmpty() ? "" : "&year=" + year);
        JSONArray res = new JSONObject(http(u, bearer ? key : null)).optJSONArray("results");
        if (res == null) return "";
        for (int i = 0; i < res.length(); i++) {
            JSONObject r = res.getJSONObject(i);
            JSONArray ids = r.optJSONArray("genre_ids");
            if (ids == null || ids.length() == 0) continue;
            Set<Integer> g = new LinkedHashSet<>();
            for (int k = 0; k < ids.length(); k++) {
                switch (ids.optInt(k)) {
                    case 16:
                    case 10762:
                        g.add(LedMood.ANIMATION);
                        break;
                    case 14:
                    case 10751:
                        g.add(LedMood.ANIMATION);
                        break;
                    case 878:
                    case 10765:
                        g.add(LedMood.SCIFI);
                        break;
                    case 28:
                    case 12:
                    case 10752:
                    case 37:
                    case 10759:
                        g.add(LedMood.ACTION);
                        break;
                    case 53:
                    case 80:
                    case 9648:
                        g.add(LedMood.MYSTERY);
                        break;
                    case 27:
                        g.add(LedMood.HORROR);
                        break;
                    case 10749:
                        g.add(LedMood.ROMANTIC);
                        break;
                    case 35:
                    case 10402:
                        g.add(LedMood.HAPPY);
                        break;
                    case 18:
                    case 36:
                        g.add(LedMood.SAD);
                        break;
                    case 99:
                        g.add(LedMood.CALM);
                        break;
                    default:
                        break;
                }
            }
            if (!g.isEmpty()) return encode(g, r.optString("title", r.optString("name", title)), "TMDB");
        }
        return "";
    }

    /** Wikipedia: the first sentence of the film's article names its genre. No key needed. */
    private static String fromWikipedia(String title, String year) throws Exception {
        String q = title + (year.isEmpty() ? "" : " " + year) + " film";
        JSONObject s = new JSONObject(http("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=3&srsearch="
                + URLEncoder.encode(q, "UTF-8"), null));
        JSONArray hits = s.optJSONObject("query") == null ? null : s.optJSONObject("query").optJSONArray("search");
        if (hits == null) return "";
        for (int i = 0; i < hits.length(); i++) {
            String page = hits.getJSONObject(i).optString("title");
            if (page.isEmpty()) continue;
            JSONObject sum = new JSONObject(http("https://en.wikipedia.org/api/rest_v1/page/summary/"
                    + URLEncoder.encode(page.replace(' ', '_'), "UTF-8").replace("+", "%20"), null));
            String text = (sum.optString("description") + " . " + sum.optString("extract")).toLowerCase(Locale.ROOT);
            int cut = text.indexOf(". ", Math.min(text.length(), 60));
            String first = cut > 0 ? text.substring(0, Math.min(text.length(), cut + 200)) : text;
            if (!first.contains("film") && !first.contains("series") && !first.contains("movie")) continue;   // not a film page
            Set<Integer> g = genresIn(first);
            if (!g.isEmpty()) return encode(g, page, "Wikipedia");
        }
        return "";
    }

    /** Genre words in a sentence → our moods (order: the words that come first). */
    static Set<Integer> genresIn(String t) {
        Object[][] words = {
                {"animated", LedMood.ANIMATION}, {"animation", LedMood.ANIMATION}, {"anime", LedMood.ANIMATION}, {"fantasy", LedMood.ANIMATION},
                {"science fiction", LedMood.SCIFI}, {"science-fiction", LedMood.SCIFI}, {"sci-fi", LedMood.SCIFI}, {"superhero", LedMood.SCIFI},
                {"cyberpunk", LedMood.SCIFI}, {"space opera", LedMood.SCIFI},
                {"action", LedMood.ACTION}, {"war film", LedMood.ACTION}, {"martial arts", LedMood.ACTION}, {"adventure", LedMood.ACTION},
                {"heist", LedMood.ACTION}, {"spy", LedMood.ACTION},
                {"thriller", LedMood.MYSTERY}, {"crime", LedMood.MYSTERY}, {"mystery", LedMood.MYSTERY}, {"neo-noir", LedMood.MYSTERY},
                {"horror", LedMood.HORROR}, {"supernatural", LedMood.HORROR},
                {"romantic", LedMood.ROMANTIC}, {"romance", LedMood.ROMANTIC}, {"love story", LedMood.ROMANTIC},
                {"comedy", LedMood.HAPPY}, {"musical", LedMood.HAPPY},
                {"drama", LedMood.SAD}, {"biographical", LedMood.SAD}, {"documentary", LedMood.CALM}, {"nature", LedMood.CALM},
        };
        java.util.TreeMap<Integer, Integer> at = new java.util.TreeMap<>();
        for (Object[] w : words) {
            int i = t.indexOf((String) w[0]);
            if (i >= 0 && !at.containsValue((Integer) w[1])) at.put(i * 100 + at.size(), (Integer) w[1]);
        }
        Set<Integer> g = new LinkedHashSet<>(at.values());
        // "action drama": the drama part matters less — drop SAD when a stronger genre is there
        if (g.size() > 2 && g.contains(LedMood.SAD)) g.remove(LedMood.SAD);
        return g;
    }

    /** For the screen / remote. */
    static String foundTitle() {
        return foundTitle;
    }
}
