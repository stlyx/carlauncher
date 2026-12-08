package com.carlauncher;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class LyricsFetcher {

    private static final String TAG = "CarLyrics";
    private static final String UA = "CarLyricsOverlay/1.0 (Android)";
    private static final int TIMEOUT_MS = 6500;

    private static final Pattern JUNK_PARENS = Pattern.compile(
            "\\s*[\\(\\uFF08\\[\\u3010][^\\)\\uFF09\\]\\u3011]*(?:official|video|audio|lyric|mv|hd|4k|remaster|explicit|feat\\.?|ft\\.?|live|ver\\.?|version|radio\\s*edit|single|deluxe|bonus|topic)[^\\)\\uFF09\\]\\u3011]*[\\)\\uFF09\\]\\u3011]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FEAT_TAIL = Pattern.compile(
            "\\s+(?:feat\\.?|ft\\.?)\\s+.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOPIC_SUFFIX = Pattern.compile(
            "\\s*-\\s*Topic$", Pattern.CASE_INSENSITIVE);

    public static final class Result {
        public final List<LrcParser.Line> lines;
        public final String source;
        public final boolean fromCache;

        public Result(List<LrcParser.Line> lines, String source, boolean fromCache) {
            this.lines = lines;
            this.source = source;
            this.fromCache = fromCache;
        }
    }

    private final File cacheDir;
    private final Map<String, Result> memCache = Collections.synchronizedMap(
            new LinkedHashMap<String, Result>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
                    return size() > 80;
                }
            });

    public LyricsFetcher(Context context) {
        this.cacheDir = new File(context.getApplicationContext().getCacheDir(), "lyrics_v1");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
    }

    public void clearCache() {
        memCache.clear();
        try {
            File[] files = cacheDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {}
    }

    public Result fetch(String rawTitle, String rawArtist, String rawAlbum, long durationMs) {
        String title = safe(rawTitle);
        String artist = cleanArtist(safe(rawArtist));
        String album = safe(rawAlbum);
        if (title.isEmpty()) {
            return new Result(Collections.<LrcParser.Line>emptyList(), "无歌名", false);
        }

        String cleanT = cleanTitle(title);
        String key = buildCacheKey(cleanT, artist);

        Result cached = memCache.get(key);
        if (cached != null) {
            return cached;
        }
        Result disk = readDiskCache(key);
        if (disk != null) {
            memCache.put(key, disk);
            return disk;
        }

        int durationSec = durationMs > 0 ? (int) (durationMs / 1000L) : 0;
        boolean hasCjk = containsCjk(cleanT) || containsCjk(artist);

        Result fetched = null;
        if (hasCjk) {
            // CJK tracks: LRCLIB exact -> NetEase (great Chinese + translations) -> LRCLIB search
            fetched = fetchFromLrclibGet(cleanT, artist, album, durationSec);
            if (isEmpty(fetched)) {
                fetched = fetchFromNetease(cleanT, artist, durationMs);
            }
            if (isEmpty(fetched)) {
                fetched = fetchFromLrclibSearch(cleanT, artist, durationSec);
            }
        } else {
            // Global / English / JP / KR tracks: LRCLIB exact -> LRCLIB search -> NetEase fallback
            fetched = fetchFromLrclibGet(cleanT, artist, album, durationSec);
            if (isEmpty(fetched)) {
                fetched = fetchFromLrclibSearch(cleanT, artist, durationSec);
            }
            if (isEmpty(fetched)) {
                fetched = fetchFromNetease(cleanT, artist, durationMs);
            }
        }

        // Last resort: try raw uncleaned title if different
        if (isEmpty(fetched) && !cleanT.equals(title)) {
            fetched = fetchFromLrclibSearch(title, artist, durationSec);
        }

        if (fetched != null && !fetched.lines.isEmpty()) {
            memCache.put(key, fetched);
            return fetched;
        }

        Result miss = new Result(Collections.<LrcParser.Line>emptyList(), "未匹配到同步歌词", false);
        memCache.put(key, miss);
        return miss;
    }

    private Result fetchFromLrclibGet(String title, String artist, String album, int durationSec) {
        if (artist.isEmpty()) return null;
        try {
            StringBuilder sb = new StringBuilder("https://lrclib.net/api/get?track_name=")
                    .append(enc(title))
                    .append("&artist_name=").append(enc(artist));
            if (!album.isEmpty()) {
                sb.append("&album_name=").append(enc(album));
            }
            if (durationSec > 5) {
                sb.append("&duration=").append(durationSec);
            }
            String body = httpGet(sb.toString(), null);
            if (body == null) return null;
            JSONObject obj = new JSONObject(body);
            String synced = obj.optString("syncedLyrics", "");
            if (synced.isEmpty() || "null".equals(synced)) return null;
            List<LrcParser.Line> lines = LrcParser.parse(synced, null);
            if (lines.isEmpty()) return null;
            writeDiskCache(buildCacheKey(title, artist), "LRCLIB", synced, "");
            return new Result(lines, "LRCLIB", false);
        } catch (Throwable t) {
            Log.d(TAG, "lrclib get miss: " + t.getMessage());
            return null;
        }
    }

    private Result fetchFromLrclibSearch(String title, String artist, int durationSec) {
        try {
            String query = artist.isEmpty() ? title : (title + " " + artist);
            String url = "https://lrclib.net/api/search?q=" + enc(query);
            String body = httpGet(url, null);
            if (body == null) return null;
            JSONArray arr = new JSONArray(body);
            String bestSynced = null;
            double bestScore = Double.MAX_VALUE;
            String normTitle = normalizeForCompare(title);
            String normArtist = normalizeForCompare(artist);

            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String synced = item.optString("syncedLyrics", "");
                if (synced.isEmpty() || "null".equals(synced)) continue;

                double itemDur = item.optDouble("duration", -1);
                double score = 0;
                if (durationSec > 5 && itemDur > 0) {
                    double diff = Math.abs(itemDur - durationSec);
                    if (diff > 25) continue;
                    score += diff;
                }
                String candTitle = normalizeForCompare(item.optString("trackName", ""));
                String candArtist = normalizeForCompare(item.optString("artistName", ""));
                if (!candTitle.contains(normTitle) && !normTitle.contains(candTitle)) {
                    score += 30;
                }
                if (!normArtist.isEmpty() && !candArtist.contains(normArtist) && !normArtist.contains(candArtist)) {
                    score += 20;
                }
                if (score < bestScore) {
                    bestScore = score;
                    bestSynced = synced;
                }
            }
            if (bestSynced == null) return null;
            List<LrcParser.Line> lines = LrcParser.parse(bestSynced, null);
            if (lines.isEmpty()) return null;
            writeDiskCache(buildCacheKey(title, artist), "LRCLIB", bestSynced, "");
            return new Result(lines, "LRCLIB", false);
        } catch (Throwable t) {
            Log.d(TAG, "lrclib search err: " + t.getMessage());
            return null;
        }
    }

    private Result fetchFromNetease(String title, String artist, long durationMs) {
        try {
            String query = artist.isEmpty() ? title : (title + " " + artist);
            String searchUrl = "https://music.163.com/api/search/get/web?s=" + enc(query) + "&type=1&offset=0&limit=6";
            String searchBody = httpGet(searchUrl, "https://music.163.com/");
            if (searchBody == null) return null;
            JSONObject root = new JSONObject(searchBody);
            JSONObject result = root.optJSONObject("result");
            if (result == null) return null;
            JSONArray songs = result.optJSONArray("songs");
            if (songs == null || songs.length() == 0) return null;

            long bestId = -1;
            double bestScore = Double.MAX_VALUE;
            String normTitle = normalizeForCompare(title);
            String normArtist = normalizeForCompare(artist);

            for (int i = 0; i < songs.length(); i++) {
                JSONObject song = songs.optJSONObject(i);
                if (song == null) continue;
                long id = song.optLong("id", -1);
                if (id <= 0) continue;

                double score = i * 2.0;
                long dur = song.optLong("duration", 0);
                if (durationMs > 5000 && dur > 0) {
                    double diffSec = Math.abs(dur - durationMs) / 1000.0;
                    if (diffSec > 25) continue;
                    score += diffSec;
                }
                String candName = normalizeForCompare(song.optString("name", ""));
                if (!candName.contains(normTitle) && !normTitle.contains(candName)) {
                    score += 35;
                }
                if (!normArtist.isEmpty()) {
                    JSONArray artistsArr = song.optJSONArray("artists");
                    boolean artistHit = false;
                    if (artistsArr != null) {
                        for (int j = 0; j < artistsArr.length(); j++) {
                            JSONObject a = artistsArr.optJSONObject(j);
                            if (a != null) {
                                String an = normalizeForCompare(a.optString("name", ""));
                                if (!an.isEmpty() && (an.contains(normArtist) || normArtist.contains(an))) {
                                    artistHit = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (!artistHit) score += 20;
                }
                if (score < bestScore) {
                    bestScore = score;
                    bestId = id;
                }
            }
            if (bestId <= 0) return null;

            String lyricUrl = "https://music.163.com/api/song/lyric?os=pc&id=" + bestId + "&lv=-1&kv=-1&tv=-1";
            String lyricBody = httpGet(lyricUrl, "https://music.163.com/");
            if (lyricBody == null) return null;
            JSONObject lyricRoot = new JSONObject(lyricBody);
            JSONObject lrcObj = lyricRoot.optJSONObject("lrc");
            String lrc = lrcObj != null ? lrcObj.optString("lyric", "") : "";
            if (lrc.isEmpty()) return null;
            JSONObject tObj = lyricRoot.optJSONObject("tlyric");
            String tlrc = tObj != null ? tObj.optString("lyric", "") : "";

            List<LrcParser.Line> lines = LrcParser.parse(lrc, tlrc);
            if (lines.isEmpty()) return null;
            String src = tlrc.isEmpty() ? "网易云" : "网易云(双语)";
            writeDiskCache(buildCacheKey(title, artist), src, lrc, tlrc);
            return new Result(lines, src, false);
        } catch (Throwable t) {
            Log.d(TAG, "netease err: " + t.getMessage());
            return null;
        }
    }

    private String httpGet(String urlStr, String referer) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json");
            if (referer != null) {
                conn.setRequestProperty("Referer", referer);
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                return null;
            }
            InputStream is = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private Result readDiskCache(String key) {
        try {
            File f = new File(cacheDir, key + ".json");
            if (!f.exists()) return null;
            byte[] buf = new byte[(int) Math.min(f.length(), 512 * 1024)];
            FileInputStream fis = new FileInputStream(f);
            int n = fis.read(buf);
            fis.close();
            if (n <= 0) return null;
            JSONObject obj = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
            String src = obj.optString("source", "缓存");
            String lrc = obj.optString("lrc", "");
            String tlrc = obj.optString("tlrc", "");
            List<LrcParser.Line> lines = LrcParser.parse(lrc, tlrc);
            if (lines.isEmpty()) return null;
            return new Result(lines, src + "·缓存", true);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writeDiskCache(String key, String source, String lrc, String tlrc) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("source", source);
            obj.put("lrc", lrc);
            obj.put("tlrc", tlrc == null ? "" : tlrc);
            File f = new File(cacheDir, key + ".json");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
        } catch (Throwable ignored) {}
    }

    private static boolean isEmpty(Result r) {
        return r == null || r.lines == null || r.lines.isEmpty();
    }

    public static String cleanTitle(String title) {
        if (title == null) return "";
        String s = JUNK_PARENS.matcher(title).replaceAll("");
        s = FEAT_TAIL.matcher(s).replaceAll("");
        return s.trim().isEmpty() ? title.trim() : s.trim();
    }

    public static String cleanArtist(String artist) {
        if (artist == null) return "";
        String s = TOPIC_SUFFIX.matcher(artist).replaceAll("").trim();
        // Apple Music / YTM sometimes put "Artist1 & Artist2" or "Artist - Album"
        int dashIdx = s.indexOf(" - ");
        if (dashIdx > 0) {
            s = s.substring(0, dashIdx).trim();
        }
        int commaIdx = s.indexOf(',');
        if (commaIdx > 0) {
            s = s.substring(0, commaIdx).trim();
        }
        return s;
    }

    private static boolean containsCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static String normalizeForCompare(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}]+", "");
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String buildCacheKey(String title, String artist) {
        String raw = normalizeForCompare(title) + "|" + normalizeForCompare(artist);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12 && i < dig.length; i++) {
                sb.append(String.format(Locale.US, "%02x", dig[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(raw.hashCode());
        }
    }
}
