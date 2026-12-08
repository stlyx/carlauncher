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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class LyricsFetcher {

    private static final String TAG = "CarLyrics";
    private static final String UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 CarLyricsOverlay/1.1";
    private static final int TIMEOUT_MS = 6500;

    public static final int PROVIDER_NONE = 0;
    public static final int PROVIDER_NETEASE = 1;
    public static final int PROVIDER_LRCLIB = 2;

    private static final Pattern JUNK_PARENS = Pattern.compile(
            "\\s*[\\(\\uFF08\\[\\u3010][^\\)\\uFF09\\]\\u3011]*(?:official|video|audio|lyric|mv|hd|4k|remaster|explicit|feat\\.?|ft\\.?|live|ver\\.?|version|radio\\s*edit|single|deluxe|bonus|topic)[^\\)\\uFF09\\]\\u3011]*[\\)\\uFF09\\]\\u3011]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FEAT_TAIL = Pattern.compile(
            "\\s+(?:feat\\.?|ft\\.?)\\s+.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOPIC_SUFFIX = Pattern.compile(
            "\\s*-\\s*Topic$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOISE_VERSION = Pattern.compile(
            "(?:instrumental|karaoke|type\\s*beat|\\bbeat\\b|\\bdj\\b|remix|cover|伴奏|纯音乐|翻唱|片段|卡拉OK|消音)",
            Pattern.CASE_INSENSITIVE);

    public static final class Result {
        public final List<LrcParser.Line> lines;
        public final String source;
        public final boolean fromCache;
        public final int provider;
        public final int candidateIndex;
        public final String rawLrc;
        public final String rawTlrc;

        public Result(List<LrcParser.Line> lines, String source, boolean fromCache,
                      int provider, int candidateIndex, String rawLrc, String rawTlrc) {
            this.lines = lines;
            this.source = source;
            this.fromCache = fromCache;
            this.provider = provider;
            this.candidateIndex = candidateIndex;
            this.rawLrc = rawLrc == null ? "" : rawLrc;
            this.rawTlrc = rawTlrc == null ? "" : rawTlrc;
        }
    }

    private static final class ScoredSong {
        final long id;
        final double score;

        ScoredSong(long id, double score) {
            this.id = id;
            this.score = score;
        }
    }

    private static final class ScoredLrc {
        final String synced;
        final double score;

        ScoredLrc(String synced, double score) {
            this.synced = synced;
            this.score = score;
        }
    }

    private final File cacheDir;
    private final File legacyCacheDir;
    private final Map<String, Result> memCache = Collections.synchronizedMap(
            new LinkedHashMap<String, Result>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
                    return size() > 80;
                }
            });

    public LyricsFetcher(Context context) {
        File baseCache = context.getApplicationContext().getCacheDir();
        this.cacheDir = new File(baseCache, "lyrics_v2");
        this.legacyCacheDir = new File(baseCache, "lyrics_v1");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
    }

    public void clearCache() {
        memCache.clear();
        deleteFilesInDir(cacheDir);
        deleteFilesInDir(legacyCacheDir);
    }

    private static void deleteFilesInDir(File dir) {
        try {
            if (dir == null || !dir.exists()) return;
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {}
    }

    public Result fetch(String rawTitle, String rawArtist, String rawAlbum, long durationMs,
                        int preferredSource, boolean bypassCache) {
        String title = safe(rawTitle);
        String artist = cleanArtist(safe(rawArtist));
        String album = safe(rawAlbum);
        if (title.isEmpty()) {
            return new Result(Collections.<LrcParser.Line>emptyList(), "无歌名", false,
                    PROVIDER_NONE, 0, "", "");
        }

        String cleanT = cleanTitle(title);
        String key = buildCacheKey(cleanT, artist);

        if (!bypassCache) {
            Result cached = memCache.get(key);
            if (cached != null) {
                return cached;
            }
            Result disk = readDiskCache(key);
            if (disk != null) {
                memCache.put(key, disk);
                return disk;
            }
        }

        int durationSec = durationMs > 0 ? (int) (durationMs / 1000L) : 0;
        Result fetched;

        if (preferredSource == LyricPrefs.SOURCE_LRCLIB_FIRST) {
            fetched = fetchFromLrclib(cleanT, artist, album, durationSec, 0);
            if (isEmpty(fetched)) {
                fetched = fetchFromNetease(cleanT, artist, durationMs, 0);
            }
            if (isEmpty(fetched) && !cleanT.equals(title)) {
                fetched = fetchFromLrclib(title, artist, album, durationSec, 0);
            }
            if (isEmpty(fetched) && !cleanT.equals(title)) {
                fetched = fetchFromNetease(title, artist, durationMs, 0);
            }
        } else {
            // Default: NetEase first (great Chinese + synced bilingual translations), LRCLIB fallback
            fetched = fetchFromNetease(cleanT, artist, durationMs, 0);
            if (isEmpty(fetched)) {
                fetched = fetchFromLrclib(cleanT, artist, album, durationSec, 0);
            }
            if (isEmpty(fetched) && !cleanT.equals(title)) {
                fetched = fetchFromNetease(title, artist, durationMs, 0);
            }
            if (isEmpty(fetched) && !cleanT.equals(title)) {
                fetched = fetchFromLrclib(title, artist, album, durationSec, 0);
            }
        }

        if (fetched != null && !fetched.lines.isEmpty()) {
            saveResultToCache(key, fetched);
            return fetched;
        }

        Result miss = new Result(Collections.<LrcParser.Line>emptyList(), "未匹配到同步歌词", false,
                PROVIDER_NONE, 0, "", "");
        if (!bypassCache) {
            memCache.put(key, miss);
        }
        return miss;
    }

    public Result fetchFromProvider(String rawTitle, String rawArtist, String rawAlbum,
                                    long durationMs, int provider, int candidateIndex) {
        String title = safe(rawTitle);
        String artist = cleanArtist(safe(rawArtist));
        String album = safe(rawAlbum);
        if (title.isEmpty()) return null;

        String cleanT = cleanTitle(title);
        int durationSec = durationMs > 0 ? (int) (durationMs / 1000L) : 0;
        Result fetched = null;

        if (provider == PROVIDER_NETEASE) {
            fetched = fetchFromNetease(cleanT, artist, durationMs, candidateIndex);
            if (isEmpty(fetched) && candidateIndex == 0 && !cleanT.equals(title)) {
                fetched = fetchFromNetease(title, artist, durationMs, 0);
            }
        } else if (provider == PROVIDER_LRCLIB) {
            fetched = fetchFromLrclib(cleanT, artist, album, durationSec, candidateIndex);
            if (isEmpty(fetched) && candidateIndex == 0 && !cleanT.equals(title)) {
                fetched = fetchFromLrclib(title, artist, album, durationSec, 0);
            }
        }
        return isEmpty(fetched) ? null : fetched;
    }

    public void saveTrackSelection(String rawTitle, String rawArtist, Result chosen) {
        if (chosen == null || chosen.lines == null || chosen.lines.isEmpty()) return;
        String cleanT = cleanTitle(safe(rawTitle));
        String artist = cleanArtist(safe(rawArtist));
        if (cleanT.isEmpty()) return;
        saveResultToCache(buildCacheKey(cleanT, artist), chosen);
    }

    private void saveResultToCache(String key, Result r) {
        memCache.put(key, r);
        writeDiskCache(key, r.source, r.provider, r.candidateIndex, r.rawLrc, r.rawTlrc);
    }

    private Result fetchFromLrclib(String title, String artist, String album,
                                   int durationSec, int candidateIndex) {
        if (candidateIndex <= 0) {
            Result exact = fetchFromLrclibGet(title, artist, album, durationSec);
            if (!isEmpty(exact)) {
                return exact;
            }
            return fetchFromLrclibSearch(title, artist, durationSec, 0);
        }
        return fetchFromLrclibSearch(title, artist, durationSec, candidateIndex);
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
            return new Result(lines, "LRCLIB", false, PROVIDER_LRCLIB, 0, synced, "");
        } catch (Throwable t) {
            Log.d(TAG, "lrclib get miss: " + t.getMessage());
            return null;
        }
    }

    private Result fetchFromLrclibSearch(String title, String artist, int durationSec, int candidateIndex) {
        try {
            String query = artist.isEmpty() ? title : (title + " " + artist);
            String url = "https://lrclib.net/api/search?q=" + enc(query);
            String body = httpGet(url, null);
            if (body == null) return null;
            JSONArray arr = new JSONArray(body);

            String normTitle = normalizeForCompare(title);
            String normArtist = normalizeForCompare(artist);
            boolean queryWantsNoise = NOISE_VERSION.matcher(title).find();
            List<ScoredLrc> candidates = new ArrayList<>();

            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String synced = item.optString("syncedLyrics", "");
                if (synced.isEmpty() || "null".equals(synced)) continue;

                double itemDur = item.optDouble("duration", -1);
                double score = i * 0.5;
                if (durationSec > 5 && itemDur > 0) {
                    double diff = Math.abs(itemDur - durationSec);
                    if (diff > 30) continue;
                    score += diff;
                }
                String rawCandTitle = item.optString("trackName", "");
                String candTitle = normalizeForCompare(rawCandTitle);
                String candArtist = normalizeForCompare(item.optString("artistName", ""));
                if (!candTitle.contains(normTitle) && !normTitle.contains(candTitle)) {
                    score += 30;
                }
                if (!normArtist.isEmpty() && !candArtist.contains(normArtist) && !normArtist.contains(candArtist)) {
                    score += 20;
                }
                if (!queryWantsNoise && NOISE_VERSION.matcher(rawCandTitle).find()) {
                    score += 80;
                }
                candidates.add(new ScoredLrc(synced, score));
            }

            if (candidates.isEmpty()) return null;
            Collections.sort(candidates, new Comparator<ScoredLrc>() {
                @Override
                public int compare(ScoredLrc a, ScoredLrc b) {
                    return Double.compare(a.score, b.score);
                }
            });

            Set<String> seen = new HashSet<>();
            int validIdx = 0;
            for (ScoredLrc c : candidates) {
                String trimmed = c.synced.trim();
                if (!seen.add(trimmed)) continue;
                List<LrcParser.Line> lines = LrcParser.parse(c.synced, null);
                if (lines.isEmpty()) continue;
                if (validIdx == candidateIndex) {
                    String label = candidateIndex == 0 ? "LRCLIB" : ("LRCLIB #" + (candidateIndex + 1));
                    return new Result(lines, label, false, PROVIDER_LRCLIB, candidateIndex, c.synced, "");
                }
                validIdx++;
            }
            return null;
        } catch (Throwable t) {
            Log.d(TAG, "lrclib search err: " + t.getMessage());
            return null;
        }
    }

    private Result fetchFromNetease(String title, String artist, long durationMs, int candidateIndex) {
        try {
            String query = artist.isEmpty() ? title : (title + " " + artist);
            String searchUrl = "https://music.163.com/api/search/get/web?s=" + enc(query) + "&type=1&offset=0&limit=10";
            String searchBody = httpGet(searchUrl, "https://music.163.com/");
            if (searchBody == null) return null;
            JSONObject root = new JSONObject(searchBody);
            JSONObject result = root.optJSONObject("result");
            if (result == null) return null;
            JSONArray songs = result.optJSONArray("songs");
            if (songs == null || songs.length() == 0) return null;

            String normTitle = normalizeForCompare(title);
            String normArtist = normalizeForCompare(artist);
            boolean queryWantsNoise = NOISE_VERSION.matcher(title).find();
            List<ScoredSong> scored = new ArrayList<>();

            for (int i = 0; i < songs.length(); i++) {
                JSONObject song = songs.optJSONObject(i);
                if (song == null) continue;
                long id = song.optLong("id", -1);
                if (id <= 0) continue;

                double score = i * 2.0;
                long dur = song.optLong("duration", 0);
                if (durationMs > 5000 && dur > 0) {
                    double diffSec = Math.abs(dur - durationMs) / 1000.0;
                    if (diffSec > 30) continue;
                    score += diffSec;
                }
                String rawName = song.optString("name", "");
                String candName = normalizeForCompare(rawName);
                if (!candName.contains(normTitle) && !normTitle.contains(candName)) {
                    score += 35;
                }
                if (!queryWantsNoise && NOISE_VERSION.matcher(rawName).find()) {
                    score += 80;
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
                    if (!artistHit) score += 25;
                }
                scored.add(new ScoredSong(id, score));
            }

            if (scored.isEmpty()) return null;
            Collections.sort(scored, new Comparator<ScoredSong>() {
                @Override
                public int compare(ScoredSong a, ScoredSong b) {
                    return Double.compare(a.score, b.score);
                }
            });

            Set<String> seenLrc = new HashSet<>();
            int validIdx = 0;
            int maxProbes = Math.min(scored.size(), Math.max(4, candidateIndex + 4));
            for (int i = 0; i < maxProbes; i++) {
                long songId = scored.get(i).id;
                String lyricUrl = "https://music.163.com/api/song/lyric?os=pc&id=" + songId + "&lv=-1&kv=-1&tv=-1";
                String lyricBody = httpGet(lyricUrl, "https://music.163.com/");
                if (lyricBody == null) continue;
                JSONObject lyricRoot = new JSONObject(lyricBody);
                JSONObject lrcObj = lyricRoot.optJSONObject("lrc");
                String lrc = lrcObj != null ? lrcObj.optString("lyric", "") : "";
                if (lrc.isEmpty()) continue;
                JSONObject tObj = lyricRoot.optJSONObject("tlyric");
                String tlrc = tObj != null ? tObj.optString("lyric", "") : "";

                List<LrcParser.Line> lines = LrcParser.parse(lrc, tlrc);
                if (isPlaceholderLyric(lines)) continue;
                if (!seenLrc.add(lrc.trim())) continue;

                if (validIdx == candidateIndex) {
                    String baseSrc = tlrc.isEmpty() ? "网易云" : "网易云(双语)";
                    String label = candidateIndex == 0 ? baseSrc : (baseSrc + " #" + (candidateIndex + 1));
                    return new Result(lines, label, false, PROVIDER_NETEASE, candidateIndex, lrc, tlrc);
                }
                validIdx++;
            }
            return null;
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
            int provider = obj.optInt("provider", inferProviderFromSource(src));
            int candIdx = obj.optInt("candidateIndex", 0);
            String lrc = obj.optString("lrc", "");
            String tlrc = obj.optString("tlrc", "");
            List<LrcParser.Line> lines = LrcParser.parse(lrc, tlrc);
            if (lines.isEmpty()) return null;
            return new Result(lines, src + "·缓存", true, provider, candIdx, lrc, tlrc);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int inferProviderFromSource(String src) {
        if (src == null) return PROVIDER_NONE;
        if (src.contains("网易云")) return PROVIDER_NETEASE;
        if (src.contains("LRCLIB")) return PROVIDER_LRCLIB;
        return PROVIDER_NONE;
    }

    private void writeDiskCache(String key, String source, int provider, int candidateIndex,
                                String lrc, String tlrc) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("source", source);
            obj.put("provider", provider);
            obj.put("candidateIndex", candidateIndex);
            obj.put("lrc", lrc == null ? "" : lrc);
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

    private static boolean isPlaceholderLyric(List<LrcParser.Line> lines) {
        if (lines == null || lines.isEmpty()) return true;
        if (lines.size() <= 3) {
            for (LrcParser.Line l : lines) {
                if (l.text != null && (l.text.contains("纯音乐")
                        || l.text.contains("请欣赏")
                        || l.text.contains("暂无歌词"))) {
                    return true;
                }
            }
        }
        return false;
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
