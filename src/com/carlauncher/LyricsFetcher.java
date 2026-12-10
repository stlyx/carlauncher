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
import java.util.HashMap;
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
    public static final int PROVIDER_LYRICSPLUS = 3;

    private static final String CLIENT_PKG_HEADER = "CarLauncher <https://github.com/stlyx/carlauncher>";
    private static final String[] DEFAULT_LYRICSPLUS_BASES = new String[]{
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.prjktla.workers.dev"
    };
    private static final long MIRROR_COOLDOWN_MS = 5L * 60L * 1000L;

    private static final Pattern JUNK_PARENS = Pattern.compile(
            "\\s*[\\(\\uFF08\\[\\u3010][^\\)\\uFF09\\]\\u3011]*(?:official|video|audio|lyric|mv|hd|4k|remaster|explicit|feat\\.?|ft\\.?|live|ver\\.?|version|radio\\s*edit|single|deluxe|bonus|topic|合作音乐人|合作音樂人)[^\\)\\uFF09\\]\\u3011]*[\\)\\uFF09\\]\\u3011]",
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

    private static final class HttpResponse {
        final int code;
        final String body;

        HttpResponse(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static final class LyricsPlusProbe {
        final Result result;
        final boolean serverHealthy;

        LyricsPlusProbe(Result result, boolean serverHealthy) {
            this.result = result;
            this.serverHealthy = serverHealthy;
        }
    }

    private final Context appContext;
    private final File cacheDir;
    private final File legacyCacheDir;
    private final Map<String, Long> unhealthyMirrors = Collections.synchronizedMap(new HashMap<String, Long>());
    private final Map<String, Result> memCache = Collections.synchronizedMap(
            new LinkedHashMap<String, Result>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
                    return size() > 80;
                }
            });

    public LyricsFetcher(Context context) {
        this.appContext = context.getApplicationContext();
        File baseCache = appContext.getCacheDir();
        this.cacheDir = new File(baseCache, "lyrics_v2");
        this.legacyCacheDir = new File(baseCache, "lyrics_v1");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
    }

    public void clearCache() {
        memCache.clear();
        unhealthyMirrors.clear();
        deleteFilesInDir(cacheDir);
        deleteFilesInDir(legacyCacheDir);
    }

    public void resetMirrorCooldowns() {
        unhealthyMirrors.clear();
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
        int[] order = getProviderOrder(preferredSource);
        Result fetched = null;

        for (int prov : order) {
            fetched = fetchSingleProvider(prov, cleanT, artist, album, durationMs, durationSec, 0);
            if (!isEmpty(fetched)) {
                break;
            }
        }
        if (isEmpty(fetched) && !cleanT.equals(title)) {
            for (int prov : order) {
                fetched = fetchSingleProvider(prov, title, artist, album, durationMs, durationSec, 0);
                if (!isEmpty(fetched)) {
                    break;
                }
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

    private static int[] getProviderOrder(int preferredSource) {
        if (preferredSource == LyricPrefs.SOURCE_LYRICSPLUS_FIRST) {
            return new int[]{PROVIDER_LYRICSPLUS, PROVIDER_NETEASE, PROVIDER_LRCLIB};
        }
        if (preferredSource == LyricPrefs.SOURCE_LRCLIB_FIRST) {
            return new int[]{PROVIDER_LRCLIB, PROVIDER_LYRICSPLUS, PROVIDER_NETEASE};
        }
        // Default: NetEase first (Chinese + synced bilingual), LyricsPlus (Apple/QQ/MXM), LRCLIB fallback
        return new int[]{PROVIDER_NETEASE, PROVIDER_LYRICSPLUS, PROVIDER_LRCLIB};
    }

    private Result fetchSingleProvider(int provider, String title, String artist, String album,
                                       long durationMs, int durationSec, int candidateIndex) {
        if (provider == PROVIDER_NETEASE) {
            return fetchFromNetease(title, artist, durationMs, candidateIndex);
        }
        if (provider == PROVIDER_LYRICSPLUS) {
            return fetchFromLyricsPlus(title, artist, album, durationMs, candidateIndex);
        }
        if (provider == PROVIDER_LRCLIB) {
            return fetchFromLrclib(title, artist, album, durationSec, candidateIndex);
        }
        return null;
    }

    public Result fetchFromProvider(String rawTitle, String rawArtist, String rawAlbum,
                                    long durationMs, int provider, int candidateIndex) {
        String title = safe(rawTitle);
        String artist = cleanArtist(safe(rawArtist));
        String album = safe(rawAlbum);
        if (title.isEmpty()) return null;

        String cleanT = cleanTitle(title);
        int durationSec = durationMs > 0 ? (int) (durationMs / 1000L) : 0;
        Result fetched = fetchSingleProvider(provider, cleanT, artist, album, durationMs, durationSec, candidateIndex);
        if (isEmpty(fetched) && candidateIndex == 0 && !cleanT.equals(title)) {
            fetched = fetchSingleProvider(provider, title, artist, album, durationMs, durationSec, 0);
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

    private Result fetchFromLyricsPlus(String title, String artist, String album,
                                       long durationMs, int candidateIndex) {
        if (title.isEmpty() || artist.isEmpty() || candidateIndex < 0 || candidateIndex > 2) {
            return null;
        }
        String sourceParam = null;
        if (candidateIndex == 1) {
            sourceParam = "qq";
        } else if (candidateIndex == 2) {
            sourceParam = "musixmatch-word,musixmatch,spotify";
        }

        String customBase = LyricPrefs.getLyricsPlusUrl(appContext);
        List<String> allBases = new ArrayList<>();
        if (!customBase.isEmpty()) {
            allBases.add(customBase);
        }
        for (String def : DEFAULT_LYRICSPLUS_BASES) {
            if (!allBases.contains(def)) {
                allBases.add(def);
            }
        }

        long now = System.currentTimeMillis();
        List<String> activeBases = new ArrayList<>();
        for (String base : allBases) {
            Long downAt = unhealthyMirrors.get(base);
            if (downAt == null || (now - downAt) >= MIRROR_COOLDOWN_MS) {
                activeBases.add(base);
            }
        }
        if (activeBases.isEmpty()) {
            activeBases.addAll(allBases);
        }

        for (String base : activeBases) {
            boolean isCustom = !customBase.isEmpty() && customBase.equals(base);
            LyricsPlusProbe probe = queryLyricsPlusMirror(
                    base, title, artist, album, durationMs, sourceParam, candidateIndex);
            if (!isEmpty(probe.result)) {
                unhealthyMirrors.remove(base);
                return probe.result;
            }
            if (probe.serverHealthy) {
                unhealthyMirrors.remove(base);
                if (!isCustom) {
                    // Healthy built-in mirror returned genuine 404/no-match; no need to stall on backup mirrors.
                    return null;
                }
            } else {
                unhealthyMirrors.put(base, System.currentTimeMillis());
            }
        }
        return null;
    }

    private LyricsPlusProbe queryLyricsPlusMirror(String baseUrl, String title, String artist,
                                                  String album, long durationMs,
                                                  String sourceParam, int candidateIndex) {
        if (!album.isEmpty()) {
            LyricsPlusProbe withAlbum = queryLyricsPlusOnce(
                    baseUrl, title, artist, album, durationMs, sourceParam, candidateIndex);
            if (!isEmpty(withAlbum.result) || !withAlbum.serverHealthy) {
                return withAlbum;
            }
            // Retry without album when server is healthy (e.g., Simplified/Traditional or Single vs Album mismatch)
        }
        return queryLyricsPlusOnce(baseUrl, title, artist, "", durationMs, sourceParam, candidateIndex);
    }

    private LyricsPlusProbe queryLyricsPlusOnce(String baseUrl, String title, String artist,
                                                String album, long durationMs,
                                                String sourceParam, int candidateIndex) {
        try {
            StringBuilder url = new StringBuilder(baseUrl)
                    .append("/v2/lyrics/get?title=").append(enc(title))
                    .append("&artist=").append(enc(artist));
            if (!album.isEmpty()) {
                url.append("&album=").append(enc(album));
            }
            if (durationMs > 5000L) {
                url.append("&duration=").append(durationMs / 1000L);
            }
            if (sourceParam != null && !sourceParam.isEmpty()) {
                url.append("&source=").append(enc(sourceParam));
            }

            HttpResponse resp = httpGetDetailed(url.toString(), null, CLIENT_PKG_HEADER);
            if (resp.code == 200 && resp.body != null && !resp.body.isEmpty()) {
                String trimmed = resp.body.trim();
                if (!trimmed.startsWith("{")) {
                    return new LyricsPlusProbe(null, false);
                }
                Result parsed = parseLyricsPlusJson(trimmed, title, durationMs, candidateIndex);
                return new LyricsPlusProbe(parsed, true);
            }
            if ((resp.code == 404 || resp.code == 400) && isLyricsPlusJsonError(resp.body)) {
                return new LyricsPlusProbe(null, true);
            }
            Log.d(TAG, "lyricsplus mirror unhealthy (" + baseUrl + ") code=" + resp.code);
            return new LyricsPlusProbe(null, false);
        } catch (Throwable t) {
            Log.d(TAG, "lyricsplus err (" + baseUrl + "): " + t.getMessage());
            return new LyricsPlusProbe(null, false);
        }
    }

    private static boolean isLyricsPlusJsonError(String body) {
        if (body == null) return false;
        String t = body.trim();
        return t.startsWith("{") && t.contains("\"error\"");
    }

    static Result parseLyricsPlusJson(String jsonBody, String queryTitle, long reqDurationMs, int candidateIndex) {
        try {
            JSONObject root = new JSONObject(jsonBody);
            String type = root.optString("type", "");
            if ("static".equalsIgnoreCase(type)
                    || "none".equalsIgnoreCase(type)
                    || "plain".equalsIgnoreCase(type)) {
                return null;
            }

            JSONObject meta = root.optJSONObject("metadata");
            String metaTitle = meta != null ? meta.optString("title", "") : "";
            String metaSource = meta != null ? meta.optString("source", "") : root.optString("source", "");
            if (metaSource.isEmpty()) {
                JSONObject pt = root.optJSONObject("processingTime");
                if (pt != null) {
                    metaSource = pt.optString("winnerSource", "");
                }
            }

            boolean queryWantsNoise = NOISE_VERSION.matcher(safe(queryTitle)).find();
            if (!queryWantsNoise && !metaTitle.isEmpty() && NOISE_VERSION.matcher(metaTitle).find()) {
                return null;
            }

            if (reqDurationMs > 5000L) {
                double respDurSec = extractLyricsPlusDurationSec(root, meta);
                if (respDurSec > 5.0) {
                    double diffSec = Math.abs(respDurSec - (reqDurationMs / 1000.0));
                    if (diffSec > 35.0) {
                        return null;
                    }
                }
            }

            JSONArray arr = root.optJSONArray("lyrics");
            if (arr == null || arr.length() == 0) {
                return null;
            }

            StringBuilder lrcSb = new StringBuilder();
            StringBuilder tlrcSb = new StringBuilder();
            boolean hasPositiveTime = false;
            long lastKeptTimeMs = -1000L;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                long timeMs = item.optLong("time", -1L);
                if (timeMs < 0L) continue;

                String text = item.optString("text", "");
                if (text.trim().isEmpty()) {
                    JSONArray syls = item.optJSONArray("syllabus");
                    if (syls != null && syls.length() > 0) {
                        StringBuilder joined = new StringBuilder();
                        for (int j = 0; j < syls.length(); j++) {
                            JSONObject sObj = syls.optJSONObject(j);
                            if (sObj != null) {
                                joined.append(sObj.optString("text", ""));
                            }
                        }
                        text = joined.toString();
                    }
                }
                text = text.replace('\r', ' ').replace('\n', ' ').trim();
                if (text.isEmpty() || "♪".equals(text) || "🎵".equals(text)) {
                    continue;
                }

                JSONObject elem = item.optJSONObject("element");
                boolean isBg = item.optBoolean("isBackground", false)
                        || (elem != null && elem.optBoolean("isBackground", false));
                if (isBg && lastKeptTimeMs >= 0L && Math.abs(timeMs - lastKeptTimeMs) <= 50L) {
                    continue;
                }

                if (timeMs > 0L) {
                    hasPositiveTime = true;
                }
                lastKeptTimeMs = timeMs;
                String tag = formatLrcTimestamp(timeMs);
                lrcSb.append(tag).append(text).append('\n');

                String trans = extractLyricsPlusTranslation(item);
                if (!trans.isEmpty() && !trans.equals(text)) {
                    tlrcSb.append(tag).append(trans).append('\n');
                }
            }

            if (!hasPositiveTime) {
                return null;
            }
            String rawLrc = lrcSb.toString();
            String rawTlrc = tlrcSb.toString();
            List<LrcParser.Line> lines = LrcParser.parse(rawLrc, rawTlrc);
            if (isPlaceholderLyric(lines)) {
                return null;
            }

            String label = formatLyricsPlusLabel(metaSource, candidateIndex);
            return new Result(lines, label, false, PROVIDER_LYRICSPLUS, candidateIndex, rawLrc, rawTlrc);
        } catch (Throwable t) {
            return null;
        }
    }

    private static double extractLyricsPlusDurationSec(JSONObject root, JSONObject meta) {
        if (meta != null) {
            String td = meta.optString("totalDuration", "").trim();
            double parsed = parseDurationStringSec(td);
            if (parsed > 0.0) return parsed;
            double numDur = meta.optDouble("duration", -1.0);
            if (numDur > 0.0) return numDur > 3600.0 ? (numDur / 1000.0) : numDur;
        }
        JSONObject pt = root.optJSONObject("processingTime");
        if (pt != null) {
            JSONObject sel = pt.optJSONObject("selectedSongMetadata");
            if (sel != null) {
                double d = sel.optDouble("duration", -1.0);
                if (d > 0.0) return d > 3600.0 ? (d / 1000.0) : d;
            }
        }
        double topDur = root.optDouble("duration", -1.0);
        if (topDur > 0.0) return topDur > 3600.0 ? (topDur / 1000.0) : topDur;
        return -1.0;
    }

    private static double parseDurationStringSec(String s) {
        if (s == null || s.isEmpty()) return -1.0;
        try {
            if (!s.contains(":")) {
                return Double.parseDouble(s);
            }
            String[] parts = s.split(":");
            if (parts.length == 2) {
                return Double.parseDouble(parts[0]) * 60.0 + Double.parseDouble(parts[1]);
            }
            if (parts.length == 3) {
                return Double.parseDouble(parts[0]) * 3600.0
                        + Double.parseDouble(parts[1]) * 60.0
                        + Double.parseDouble(parts[2]);
            }
        } catch (Throwable ignored) {}
        return -1.0;
    }

    private static String extractLyricsPlusTranslation(JSONObject item) {
        Object tr = item.opt("translation");
        if (tr instanceof String) {
            String s = ((String) tr).replace('\r', ' ').replace('\n', ' ').trim();
            if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
        } else if (tr instanceof JSONObject) {
            String s = ((JSONObject) tr).optString("text", "").replace('\r', ' ').replace('\n', ' ').trim();
            if (!s.isEmpty()) return s;
        }
        JSONObject trMap = item.optJSONObject("translations");
        if (trMap != null) {
            String[] keys = new String[]{"zh-Hans", "zh-CN", "zh", "zh-Hant", "zh-TW"};
            for (String k : keys) {
                Object val = trMap.opt(k);
                if (val instanceof String) {
                    String s = ((String) val).replace('\r', ' ').replace('\n', ' ').trim();
                    if (!s.isEmpty()) return s;
                } else if (val instanceof JSONObject) {
                    String s = ((JSONObject) val).optString("text", "").replace('\r', ' ').replace('\n', ' ').trim();
                    if (!s.isEmpty()) return s;
                }
            }
        }
        return "";
    }

    private static String formatLrcTimestamp(long timeMs) {
        long clamped = Math.max(0L, timeMs);
        long totalSec = clamped / 1000L;
        long ms = clamped % 1000L;
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "[%02d:%02d:%02d.%03d]", hours, mins, secs, ms);
        }
        return String.format(Locale.US, "[%02d:%02d.%03d]", mins, secs, ms);
    }

    private static String formatLyricsPlusLabel(String metaSource, int candidateIndex) {
        String s = safe(metaSource).toLowerCase(Locale.ROOT);
        if (s.contains("apple")) return "LyricsPlus(Apple)";
        if (s.contains("qq")) return "LyricsPlus(QQ)";
        if (s.contains("musixmatch")) return "LyricsPlus(MXM)";
        if (s.contains("spotify")) return "LyricsPlus(Spotify)";
        if (s.contains("deezer")) return "LyricsPlus(Deezer)";
        return candidateIndex > 0 ? ("LyricsPlus #" + (candidateIndex + 1)) : "LyricsPlus";
    }

    private String httpGet(String urlStr, String referer) {
        HttpResponse resp = httpGetDetailed(urlStr, referer, null);
        return resp.code == 200 ? resp.body : null;
    }

    private HttpResponse httpGetDetailed(String urlStr, String referer, String clientPackage) {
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
            if (clientPackage != null) {
                conn.setRequestProperty("X-Client-Package", clientPackage);
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) {
                return new HttpResponse(code, null);
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            br.close();
            return new HttpResponse(code, sb.toString());
        } catch (Throwable t) {
            return new HttpResponse(-1, null);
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
        if (src.contains("LyricsPlus")) return PROVIDER_LYRICSPLUS;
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
