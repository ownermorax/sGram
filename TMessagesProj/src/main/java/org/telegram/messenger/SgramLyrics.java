package org.telegram.messenger;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * sGram: поиск текста песен (LRCLIB → NetEase → теги файла) и обложек (iTunes) для плеера sGram.
 * Результаты кэшируются на диске: files/sgram_lyrics, files/sgram_covers.
 */
public class SgramLyrics {

    public static class Line {
        public long time;
        public String text;

        Line(long time, String text) {
            this.time = time;
            this.text = text;
        }
    }

    public static class Result {
        public ArrayList<Line> lines = new ArrayList<>();
        public boolean synced;
        public String source;

        public boolean isEmpty() {
            return lines.isEmpty();
        }
    }

    public interface Callback<T> {
        void onResult(T result);
    }

    private static final String UA = "sGram (https://sgram.xpowl.xyz)";
    private static final Pattern TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final HashMap<String, Result> memory = new HashMap<>();
    private static final DispatchQueue queue = new DispatchQueue("sgramLyrics");

    // ------------------------------------------------------------------ нормализация

    /** Убирает мусор из названия: (speed up), [youtube], feat., «Official Video», расширение. */
    public static String cleanTitle(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?i)\\.(mp3|m4a|flac|ogg|opus|wav)$", "");
        s = s.replaceAll("[(\\[【][^)\\]】]*[)\\]】]", " ");
        s = s.replaceAll("(?i)\\b(feat|ft)\\.?\\s.*$", " ");
        s = s.replaceAll("(?i)\\b(official|lyrics?|audio|video|remaster(ed)?|prod\\.?)\\b.*$", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** Первый исполнитель: «madk1d, greyrock & tewiq» → «madk1d». */
    public static String mainArtist(String s) {
        if (s == null) return "";
        String[] parts = s.split("\\s*(,|&|/|;|\\bfeat\\.?|\\bft\\.?|\\bx\\b|\\bи\\b)\\s*");
        return parts.length > 0 ? parts[0].trim() : s.trim();
    }

    /** «Artist - Title» в названии, когда исполнителя нет. */
    private static String[] splitDash(String artist, String title) {
        if (TextUtils.isEmpty(artist) && title != null) {
            int i = title.indexOf(" - ");
            if (i > 0) return new String[]{title.substring(0, i).trim(), title.substring(i + 3).trim()};
        }
        return new String[]{artist == null ? "" : artist, title == null ? "" : title};
    }

    // ------------------------------------------------------------------ текст

    /** Ищет текст в фоне; callback — в UI-потоке. embedded — текст из тегов файла (может быть null). */
    private static String keyOf(String artist, String title, int durationSec) {
        String[] at = splitDash(artist, title);
        return (at[0] + "\n" + at[1] + "\n" + durationSec).toLowerCase(Locale.ROOT);
    }

    public static void loadLyrics(String artist, String title, int durationSec, String embedded, Callback<Result> cb) {
        String[] at = splitDash(artist, title);
        final String a = at[0], t = at[1];
        final String key = keyOf(artist, title, durationSec);
        Result cached = memory.get(key);
        if (cached != null) {
            cb.onResult(cached);
            return;
        }
        queue.postRunnable(() -> {
            Result r = null;
            try {
                r = findLyrics(key, a, t, durationSec, embedded);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            if (r == null) r = new Result();
            Result res = r;
            if (!res.isEmpty()) {
                if (memory.size() > 40) memory.clear();
                memory.put(key, res);
            }
            AndroidUtilities.runOnUIThread(() -> cb.onResult(res));
        });
    }

    /** «Найти текст заново»: забываем и найденный, и свой текст. */
    public static void forget(String artist, String title, int durationSec) {
        String key = keyOf(artist, title, durationSec);
        memory.remove(key);
        File f = cacheFile("sgram_lyrics", key, ".lrc");
        if (f != null) f.delete();
        f = cacheFile(CUSTOM_DIR, key, ".lrc");
        if (f != null) f.delete();
    }

    // ------------------------------------------------------------------ свой текст

    /** Текст, написанный или поправленный вручную (окно «Текст песни»): важнее всех источников. */
    private static final String CUSTOM_DIR = "sgram_lyrics_custom";

    public static String getCustom(String artist, String title, int durationSec) {
        File f = cacheFile(CUSTOM_DIR, keyOf(artist, title, durationSec), ".lrc");
        return f != null && f.exists() ? readFile(f) : null;
    }

    /** Текст для правки: свой → найденный раньше. Читает диск. */
    public static String getText(String artist, String title, int durationSec) {
        String s = getCustom(artist, title, durationSec);
        if (s == null) {
            File f = cacheFile("sgram_lyrics", keyOf(artist, title, durationSec), ".lrc");
            if (f != null && f.exists()) s = readFile(f);
        }
        return s;
    }

    /** Сохранить свой текст; пустой — удалить свой и вернуться к поиску. */
    public static void setCustom(String artist, String title, int durationSec, String text) {
        String key = keyOf(artist, title, durationSec);
        memory.remove(key);
        File f = cacheFile(CUSTOM_DIR, key, ".lrc");
        if (f == null) return;
        if (TextUtils.isEmpty(text) || text.trim().isEmpty()) {
            f.delete();
            return;
        }
        writeFile(f, text);
        Result r = parse(text);
        r.source = "custom";
        if (!r.isEmpty()) memory.put(key, r);
    }

    /** Поиск в сети мимо кэша — для кнопки «Найти» в окне правки. Не из UI-потока. */
    public static String searchOnline(String artist, String title, int durationSec) {
        String[] at = splitDash(artist, title);
        return searchText(at[0], at[1], durationSec, new String[1]);
    }

    /** Result обратно в текст: синхронный — строками «[мм:сс.xx]текст». */
    public static String toText(Result r) {
        if (r == null || r.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Line l : r.lines) {
            if (sb.length() > 0) sb.append('\n');
            if (r.synced && l.time >= 0) sb.append(formatTag(l.time));
            sb.append(l.text);
        }
        return sb.toString();
    }

    public static String formatTag(long ms) {
        ms = Math.max(0, ms);
        return String.format(Locale.US, "[%02d:%02d.%02d]", ms / 60000, ms / 1000 % 60, ms % 1000 / 10);
    }

    private static Result findLyrics(String key, String artist, String title, int dur, String embedded) {
        File custom = cacheFile(CUSTOM_DIR, key, ".lrc");
        if (custom != null && custom.exists()) {
            String text = readFile(custom);
            if (text != null) {
                Result r = parse(text);
                r.source = "custom";
                return r;
            }
        }
        File cache = cacheFile("sgram_lyrics", key, ".lrc");
        if (cache != null && cache.exists()) {
            String text = readFile(cache);
            if (text != null) {
                Result r = parse(text);
                r.source = "cache";
                return r;
            }
        }
        Result embeddedRes = TextUtils.isEmpty(embedded) ? null : parse(embedded);
        if (embeddedRes != null && embeddedRes.synced) {
            embeddedRes.source = "file";
            return embeddedRes;
        }
        String[] source = new String[1];
        String text = searchText(artist, title, dur, source);
        if (text == null && embeddedRes != null && !embeddedRes.isEmpty()) {
            embeddedRes.source = "file";
            return embeddedRes;
        }
        if (text == null) return null;
        Result r = parse(text);
        r.source = source[0];
        if (cache != null && !r.isEmpty()) writeFile(cache, text);
        return r;
    }

    /** LRCLIB → NetEase; source[0] — откуда текст. */
    private static String searchText(String artist, String title, int dur, String[] source) {
        String ca = mainArtist(cleanTitle(artist)), ct = cleanTitle(title);
        String text = null;
        try {
            text = lrclibGet(artist, title, dur);
            if (text == null && (!ca.equals(artist) || !ct.equals(title))) text = lrclibGet(ca, ct, dur);
            if (text == null) text = lrclibSearch("track_name=" + enc(ct) + (ca.isEmpty() ? "" : "&artist_name=" + enc(ca)), dur, ct);
            if (text == null) text = lrclibSearch("q=" + enc((ca + " " + ct).trim()), dur, ct);
        } catch (Throwable e) {
            FileLog.e(e);
        }
        source[0] = "LRCLIB";
        if (text == null || !hasTimeTags(text)) {
            try {
                String ne = netease(ca, ct, dur);
                if (ne != null && (text == null || hasTimeTags(ne))) {
                    text = ne;
                    source[0] = "NetEase";
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        return text;
    }

    private static String lrclibGet(String artist, String title, int dur) throws Exception {
        if (TextUtils.isEmpty(title)) return null;
        String url = "https://lrclib.net/api/get?track_name=" + enc(title) + "&artist_name=" + enc(artist == null ? "" : artist)
                + (dur > 0 ? "&duration=" + dur : "");
        String body = http(url);
        if (body == null) return null;
        return pickLrclib(new JSONObject(body));
    }

    private static String lrclibSearch(String query, int dur, String title) throws Exception {
        String body = http("https://lrclib.net/api/search?" + query);
        if (body == null) return null;
        JSONArray arr = new JSONArray(body);
        String bestPlain = null, best = null;
        int bestScore = Integer.MAX_VALUE;
        String lt = title.toLowerCase(Locale.ROOT);
        for (int i = 0; i < arr.length() && i < 30; i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o.optBoolean("instrumental")) continue;
            int d = (int) Math.round(o.optDouble("duration", 0));
            int diff = dur > 0 && d > 0 ? Math.abs(d - dur) : 0;
            if (dur > 0 && d > 0 && diff > 8) continue;
            String name = o.optString("trackName", "").toLowerCase(Locale.ROOT);
            int score = diff + (name.contains(lt) || lt.contains(name) ? 0 : 20);
            String synced = o.optString("syncedLyrics", null);
            if (!TextUtils.isEmpty(synced) && !"null".equals(synced)) {
                if (score < bestScore) {
                    bestScore = score;
                    best = synced;
                }
            } else if (bestPlain == null) {
                String plain = o.optString("plainLyrics", null);
                if (!TextUtils.isEmpty(plain) && !"null".equals(plain)) bestPlain = plain;
            }
        }
        return best != null ? best : bestPlain;
    }

    private static String pickLrclib(JSONObject o) {
        if (o.optBoolean("instrumental")) return null;
        String s = o.optString("syncedLyrics", null);
        if (!TextUtils.isEmpty(s) && !"null".equals(s)) return s;
        s = o.optString("plainLyrics", null);
        return !TextUtils.isEmpty(s) && !"null".equals(s) ? s : null;
    }

    private static String netease(String artist, String title, int dur) throws Exception {
        if (TextUtils.isEmpty(title)) return null;
        String body = http("https://music.163.com/api/search/get?type=1&limit=10&s=" + enc((artist + " " + title).trim()));
        if (body == null) return null;
        JSONObject res = new JSONObject(body).optJSONObject("result");
        JSONArray songs = res == null ? null : res.optJSONArray("songs");
        if (songs == null) return null;
        long id = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < songs.length(); i++) {
            JSONObject s = songs.getJSONObject(i);
            int d = s.optInt("duration", 0) / 1000;
            int diff = dur > 0 && d > 0 ? Math.abs(d - dur) : 0;
            if (dur > 0 && d > 0 && diff > 6) continue;
            if (diff < bestDiff) {
                bestDiff = diff;
                id = s.optLong("id");
            }
        }
        if (id == 0) return null;
        body = http("https://music.163.com/api/song/lyric?lv=1&kv=1&tv=-1&id=" + id);
        if (body == null) return null;
        JSONObject lrc = new JSONObject(body).optJSONObject("lrc");
        String text = lrc == null ? null : lrc.optString("lyric", null);
        if (TextUtils.isEmpty(text)) return null;
        // NetEase кладёт служебные строки «作词 : …» — выкидываем
        return text.replaceAll("(?m)^\\[[^]]*][^\\n]*(作词|作曲|编曲|制作人|混音|母带|录音)\\s*[:：][^\\n]*\\n?", "");
    }

    private static boolean hasTimeTags(String text) {
        return TAG.matcher(text).find();
    }

    public static Result parse(String text) {
        Result r = new Result();
        if (text == null) return r;
        String[] rows = text.replace("\r", "").split("\n");
        for (String row : rows) {
            Matcher m = TAG.matcher(row);
            ArrayList<Long> times = new ArrayList<>();
            int end = 0;
            while (m.find() && m.start() == end) {
                long min = Long.parseLong(m.group(1)), sec = Long.parseLong(m.group(2));
                long ms = 0;
                if (m.group(3) != null) {
                    String f = m.group(3);
                    ms = Long.parseLong(f) * (f.length() == 1 ? 100 : f.length() == 2 ? 10 : 1);
                }
                times.add(min * 60000 + sec * 1000 + ms);
                end = m.end();
            }
            String line = row.substring(end).replaceAll("<\\d+:\\d+(?:\\.\\d+)?>", "").trim();
            if (!times.isEmpty()) {
                r.synced = true;
                for (long tm : times) r.lines.add(new Line(tm, line));
            } else if (!row.matches("^\\[[a-zA-Z]+:.*]$")) {
                r.lines.add(new Line(-1, row.trim()));
            }
        }
        if (r.synced) {
            ArrayList<Line> timed = new ArrayList<>();
            for (Line l : r.lines) if (l.time >= 0) timed.add(l);
            Collections.sort(timed, (x, y) -> Long.compare(x.time, y.time));
            r.lines = timed;
        } else {
            // убрать пустые строки по краям
            while (!r.lines.isEmpty() && r.lines.get(0).text.isEmpty()) r.lines.remove(0);
            while (!r.lines.isEmpty() && r.lines.get(r.lines.size() - 1).text.isEmpty()) r.lines.remove(r.lines.size() - 1);
        }
        boolean any = false;
        for (Line l : r.lines) if (!l.text.isEmpty()) any = true;
        if (!any) r.lines.clear();
        return r;
    }

    // ------------------------------------------------------------------ обложки

    /** Обложка из iTunes по очищенному названию (600×600). callback — в UI-потоке, null если нет. */
    public static void loadCover(String artist, String title, int durationSec, Callback<Bitmap> cb) {
        String[] at = splitDash(artist, title);
        String ca = mainArtist(cleanTitle(at[0])), ct = cleanTitle(at[1]);
        String key = (ca + "\n" + ct).toLowerCase(Locale.ROOT);
        queue.postRunnable(() -> {
            Bitmap bmp = null;
            try {
                File cache = cacheFile("sgram_covers", key, ".jpg");
                if (cache != null && cache.exists() && cache.length() > 0) {
                    bmp = BitmapFactory.decodeFile(cache.getAbsolutePath());
                } else if (cache != null && cache.exists()) {
                    bmp = null; // уже искали — не нашли
                } else if (!ct.isEmpty()) {
                    String url = itunesArtwork(ca, ct, durationSec);
                    byte[] data = url == null ? null : httpBytes(url);
                    if (data != null) bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (cache != null) {
                        try (FileOutputStream out = new FileOutputStream(cache)) {
                            if (bmp != null) out.write(data);
                        }
                    }
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
            Bitmap res = bmp;
            AndroidUtilities.runOnUIThread(() -> cb.onResult(res));
        });
    }

    private static String itunesArtwork(String artist, String title, int dur) throws Exception {
        String body = http("https://itunes.apple.com/search?media=music&entity=song&limit=15&term=" + enc((artist + " " + title).trim()));
        if (body == null) return null;
        JSONArray arr = new JSONObject(body).optJSONArray("results");
        if (arr == null) return null;
        String lt = title.toLowerCase(Locale.ROOT), la = artist.toLowerCase(Locale.ROOT);
        String best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            String art = o.optString("artworkUrl100", null);
            if (art == null) continue;
            String name = o.optString("trackName", "").toLowerCase(Locale.ROOT);
            String an = o.optString("artistName", "").toLowerCase(Locale.ROOT);
            int score = 0;
            if (!(name.contains(lt) || lt.contains(name))) score += 30;
            if (!la.isEmpty() && !(an.contains(la) || la.contains(an))) score += 40;
            int d = o.optInt("trackTimeMillis", 0) / 1000;
            if (dur > 0 && d > 0) score += Math.min(20, Math.abs(d - dur));
            if (score < bestScore) {
                bestScore = score;
                best = art;
            }
        }
        if (best == null || bestScore >= 60) return null;
        return best.replace("100x100bb", "600x600bb");
    }

    // ------------------------------------------------------------------ сеть и файлы

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    private static String http(String url) throws Exception {
        byte[] b = httpBytes(url);
        return b == null ? null : new String(b, "UTF-8");
    }

    private static byte[] httpBytes(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 8 * 1024 * 1024) return null;
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    private static File cacheFile(String dir, String key, String ext) {
        try {
            File d = new File(ApplicationLoader.applicationContext.getFilesDir(), dir);
            if (!d.exists() && !d.mkdirs()) return null;
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] h = md.digest(key.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format(Locale.US, "%02x", b));
            return new File(d, sb + ext);
        } catch (Exception e) {
            return null;
        }
    }

    private static String readFile(File f) {
        try (FileInputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeFile(File f, String text) {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes("UTF-8"));
        } catch (Exception e) {
            FileLog.e(e);
        }
    }
}
