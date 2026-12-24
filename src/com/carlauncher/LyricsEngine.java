package com.carlauncher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LyricsEngine {

    private static final String TAG = "CarLyrics";
    private static final long TICK_MS = 200L;
    private static final long PAUSE_HIDE_DELAY_MS = 4000L;

    private static final Set<String> PREFERRED_PLAYERS = new HashSet<>(Arrays.asList(
            "com.apple.android.music",
            "com.google.android.apps.youtube.music"
    ));

    public interface UiListener {
        void onEngineStateChanged();
    }

    public interface SwitchCallback {
        void onResult(boolean switched, String message);
    }

    private static volatile LyricsEngine instance;

    public static LyricsEngine getInstance(Context context) {
        if (instance == null) {
            synchronized (LyricsEngine.class) {
                if (instance == null) {
                    instance = new LyricsEngine(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService fetchExecutor = Executors.newSingleThreadExecutor();
    private final LyricsFetcher fetcher;
    private final OverlayController overlayController;
    private final MediaSessionManager mediaSessionManager;
    private final ComponentName listenerComponent;

    private final Map<MediaController, ControllerCallback> callbacks = new HashMap<>();
    private MediaController activeController;

    private boolean listenerBound = false;
    private UiListener uiListener;

    private String currentTrackKey = "";
    private String currentTitle = "";
    private String currentArtist = "";
    private String currentAlbum = "";
    private String currentPlayerPkg = "";
    private long currentDurationMs = 0L;
    private PlaybackState currentPlaybackState;

    private List<LrcParser.Line> currentLines = Collections.emptyList();
    private String lyricSourceStatus = "等待播放";
    private String currentPrimaryLine = "";
    private String currentSecondaryLine = "";
    private int lastRenderedLineIdx = -999;
    private long pauseStartElapsed = 0L;
    private int currentProvider = LyricsFetcher.PROVIDER_NONE;
    private int currentCandidateIndex = 0;
    private int trackInitialProvider = LyricsFetcher.PROVIDER_NONE;
    private int switchStep = 0;
    private String currentRawLrc = "";
    private long fetchSeq = 0L;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override
                public void onActiveSessionsChanged(final List<MediaController> controllers) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            updateControllers(controllers);
                        }
                    });
                }
            };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            renderCurrentLyricTick();
            if (isPlayingState(currentPlaybackState)) {
                mainHandler.postDelayed(this, TICK_MS);
            } else if (pauseStartElapsed > 0
                    && SystemClock.elapsedRealtime() - pauseStartElapsed < PAUSE_HIDE_DELAY_MS + 300) {
                mainHandler.postDelayed(this, 500L);
            }
        }
    };

    private LyricsEngine(Context context) {
        this.appContext = context;
        this.fetcher = new LyricsFetcher(context);
        this.overlayController = new OverlayController(context);
        this.overlayController.setOnDiagChanged(new Runnable() {
            @Override
            public void run() {
                notifyUi();
            }
        });
        this.mediaSessionManager = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
        this.listenerComponent = new ComponentName(context, LyricNotificationListener.class);
    }

    public OverlayController getOverlayController() {
        return overlayController;
    }

    public void setUiListener(UiListener listener) {
        this.uiListener = listener;
        notifyUi();
    }

    public boolean hasNotificationListenerPermission() {
        String flat = Settings.Secure.getString(appContext.getContentResolver(), "enabled_notification_listeners");
        if (flat == null) return false;
        return flat.contains(listenerComponent.flattenToString())
                || flat.contains(appContext.getPackageName() + "/" + LyricNotificationListener.class.getName());
    }

    public boolean isListenerBound() {
        return listenerBound;
    }

    public void onNotificationListenerConnected() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listenerBound = true;
                registerSessionMonitor();
                notifyUi();
            }
        });
    }

    public void onNotificationListenerDisconnected() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listenerBound = false;
                unregisterSessionMonitor();
                notifyUi();
            }
        });
    }

    public void onActivityDisplayDetected(Display display, Activity activity) {
        if (display != null && display.getDisplayId() != Display.DEFAULT_DISPLAY) {
            overlayController.setCarDisplay(display, activity);
        }
        refreshSessionsIfAllowed();
    }

    public void onAccessibilityStateChanged() {
        overlayController.onAccessibilityStateChanged();
        notifyUi();
    }

    public void onSettingsChanged(Activity optionalActivity) {
        overlayController.applyLayoutSettings();
        overlayController.tryAttachBestDisplay(optionalActivity);
        refreshSessionsIfAllowed();
        lastRenderedLineIdx = -999;
        renderCurrentLyricTick();
        notifyUi();
    }

    public void clearLyricCache() {
        fetcher.clearCache();
        currentTrackKey = "";
        currentProvider = LyricsFetcher.PROVIDER_NONE;
        currentCandidateIndex = 0;
        trackInitialProvider = LyricsFetcher.PROVIDER_NONE;
        switchStep = 0;
        currentRawLrc = "";
        refreshSessionsIfAllowed();
    }

    public void refetchCurrentWithPreferredSource() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                fetcher.resetMirrorCooldowns();
                if (currentTitle.isEmpty()) {
                    return;
                }
                trackInitialProvider = LyricsFetcher.PROVIDER_NONE;
                switchStep = 0;
                startTrackFetch(true);
            }
        });
    }

    public void onLyricsPlusUrlChanged() {
        refetchCurrentWithPreferredSource();
    }

    public void switchLyricSource(final SwitchCallback callback) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (currentTitle.isEmpty()) {
                    if (callback != null) {
                        callback.onResult(false, "当前没有正在播放的歌曲");
                    }
                    return;
                }
                final long reqSeq = ++fetchSeq;
                final String reqKey = currentTrackKey;
                final String reqTitle = currentTitle;
                final String reqArtist = currentArtist;
                final String reqAlbum = currentAlbum;
                final long reqDur = currentDurationMs;
                final String prevStatus = lyricSourceStatus;
                final String prevRawLrc = currentRawLrc;
                final int startStep = switchStep;

                int baseProv = trackInitialProvider != LyricsFetcher.PROVIDER_NONE
                        ? trackInitialProvider
                        : (currentProvider != LyricsFetcher.PROVIDER_NONE
                                ? currentProvider
                                : preferredProviderForPref(LyricPrefs.getPreferredSource(appContext)));
                if (trackInitialProvider == LyricsFetcher.PROVIDER_NONE) {
                    trackInitialProvider = baseProv;
                }

                final int[] provOrder = buildSwitchProviderOrder(baseProv);
                final int[][] slots = new int[][]{
                        {provOrder[0], 0}, {provOrder[1], 0}, {provOrder[2], 0},
                        {provOrder[0], 1}, {provOrder[1], 1}, {provOrder[2], 1},
                        {provOrder[0], 2}, {provOrder[1], 2}, {provOrder[2], 2}
                };

                lyricSourceStatus = "正在切换歌词源…";
                notifyUi();

                fetchExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        LyricsFetcher.Result chosen = null;
                        int chosenStep = startStep;
                        String prevTrim = prevRawLrc == null ? "" : prevRawLrc.trim();

                        for (int attempt = 1; attempt <= slots.length; attempt++) {
                            int idx = (startStep + attempt) % slots.length;
                            int prov = slots[idx][0];
                            int candIdx = slots[idx][1];
                            LyricsFetcher.Result cand = fetcher.fetchFromProvider(
                                    reqTitle, reqArtist, reqAlbum, reqDur, prov, candIdx);
                            if (cand == null || cand.lines == null || cand.lines.isEmpty()) {
                                continue;
                            }
                            boolean isDup = !prevTrim.isEmpty() && cand.rawLrc.trim().equals(prevTrim);
                            if (isDup) {
                                continue;
                            }
                            chosen = cand;
                            chosenStep = idx;
                            fetcher.saveTrackSelection(reqTitle, reqArtist, cand);
                            break;
                        }

                        final LyricsFetcher.Result finalChosen = chosen;
                        final int finalStep = chosenStep;
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (reqSeq != fetchSeq || !reqKey.equals(currentTrackKey)) {
                                    if (callback != null) {
                                        callback.onResult(false, "");
                                    }
                                    return;
                                }
                                if (finalChosen != null) {
                                    currentLines = finalChosen.lines;
                                    currentProvider = finalChosen.provider;
                                    currentCandidateIndex = finalChosen.candidateIndex;
                                    currentRawLrc = finalChosen.rawLrc;
                                    switchStep = finalStep;
                                    lyricSourceStatus = finalChosen.source + " (" + finalChosen.lines.size() + "行)";
                                    lastRenderedLineIdx = -999;
                                    renderCurrentLyricTick();
                                    notifyUi();
                                    if (callback != null) {
                                        callback.onResult(true, "已切换为: " + finalChosen.source);
                                    }
                                } else {
                                    lyricSourceStatus = prevStatus;
                                    notifyUi();
                                    if (callback != null) {
                                        callback.onResult(false, "其他歌词源暂无更多匹配");
                                    }
                                }
                            }
                        });
                    }
                });
            }
        });
    }

    public void refreshSessionsIfAllowed() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mediaSessionManager == null) return;
                if (!hasNotificationListenerPermission()) return;
                try {
                    List<MediaController> list = mediaSessionManager.getActiveSessions(listenerComponent);
                    updateControllers(list);
                } catch (SecurityException se) {
                    Log.w(TAG, "getActiveSessions security err: " + se.getMessage());
                } catch (Throwable t) {
                    Log.w(TAG, "getActiveSessions err", t);
                }
            }
        });
    }

    private void registerSessionMonitor() {
        if (mediaSessionManager == null) return;
        try {
            mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            mediaSessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, mainHandler);
            List<MediaController> list = mediaSessionManager.getActiveSessions(listenerComponent);
            updateControllers(list);
        } catch (Throwable t) {
            Log.w(TAG, "registerSessionMonitor err", t);
        }
    }

    private void unregisterSessionMonitor() {
        if (mediaSessionManager != null) {
            try {
                mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            } catch (Throwable ignored) {}
        }
        clearControllerCallbacks();
        activeController = null;
    }

    private void clearControllerCallbacks() {
        for (Map.Entry<MediaController, ControllerCallback> e : callbacks.entrySet()) {
            try {
                e.getKey().unregisterCallback(e.getValue());
            } catch (Throwable ignored) {}
        }
        callbacks.clear();
    }

    private boolean isTargetPlayer(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(appContext.getPackageName())) {
            return false;
        }
        if (LyricPrefs.isOnlyAppleAndYt(appContext)) {
            return PREFERRED_PLAYERS.contains(pkg);
        }
        return true;
    }

    private void updateControllers(List<MediaController> controllers) {
        clearControllerCallbacks();
        if (controllers == null || controllers.isEmpty()) {
            setActiveController(null);
            return;
        }
        for (MediaController mc : controllers) {
            if (mc == null) continue;
            if (!isTargetPlayer(mc.getPackageName())) continue;
            ControllerCallback cb = new ControllerCallback(mc);
            try {
                mc.registerCallback(cb, mainHandler);
                callbacks.put(mc, cb);
            } catch (Throwable ignored) {}
        }
        selectBestController();
    }

    private void selectBestController() {
        MediaController playing = null;
        MediaController pausedWithMeta = null;
        for (MediaController mc : callbacks.keySet()) {
            PlaybackState pb = mc.getPlaybackState();
            if (isPlayingState(pb)) {
                if (playing == null || PREFERRED_PLAYERS.contains(mc.getPackageName())) {
                    playing = mc;
                }
            } else if (mc.getMetadata() != null) {
                if (pausedWithMeta == null || PREFERRED_PLAYERS.contains(mc.getPackageName())) {
                    pausedWithMeta = mc;
                }
            }
        }
        setActiveController(playing != null ? playing : pausedWithMeta);
    }

    private void setActiveController(MediaController mc) {
        activeController = mc;
        if (mc == null) {
            currentPlayerPkg = "";
            currentTitle = "";
            currentArtist = "";
            currentAlbum = "";
            currentDurationMs = 0;
            currentPlaybackState = null;
            currentTrackKey = "";
            currentLines = Collections.emptyList();
            lyricSourceStatus = "等待播放";
            currentPrimaryLine = "";
            currentSecondaryLine = "";
            currentProvider = LyricsFetcher.PROVIDER_NONE;
            currentCandidateIndex = 0;
            trackInitialProvider = LyricsFetcher.PROVIDER_NONE;
            switchStep = 0;
            currentRawLrc = "";
            fetchSeq++;
            mainHandler.removeCallbacks(tickRunnable);
            if (!overlayController.isPhonePreviewMode()) {
                overlayController.updateLyrics("", "", false);
            }
            notifyUi();
            return;
        }
        currentPlayerPkg = mc.getPackageName();
        handlePlaybackState(mc.getPlaybackState());
        handleMetadata(mc.getMetadata());
    }

    private void handlePlaybackState(PlaybackState pb) {
        currentPlaybackState = pb;
        if (isPlayingState(pb)) {
            pauseStartElapsed = 0L;
            lastRenderedLineIdx = -999;
            mainHandler.removeCallbacks(tickRunnable);
            mainHandler.post(tickRunnable);
        } else {
            if (pauseStartElapsed == 0L) {
                pauseStartElapsed = SystemClock.elapsedRealtime();
            }
            mainHandler.removeCallbacks(tickRunnable);
            mainHandler.post(tickRunnable);
        }
        notifyUi();
    }

    private void handleMetadata(MediaMetadata meta) {
        if (meta == null) return;
        String title = safeStr(meta.getString(MediaMetadata.METADATA_KEY_TITLE));
        if (title.isEmpty()) {
            title = safeStr(meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        }
        String artist = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ARTIST));
        if (artist.isEmpty()) {
            artist = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
        }
        String album = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM));
        long duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION);

        if (title.isEmpty()) return;

        String trackKey = currentPlayerPkg + "|" + title + "|" + artist + "|" + duration;
        if (trackKey.equals(currentTrackKey)) {
            return;
        }
        currentTrackKey = trackKey;
        currentTitle = title;
        currentArtist = artist;
        currentAlbum = album;
        currentDurationMs = duration;
        currentLines = Collections.emptyList();
        lastRenderedLineIdx = -999;
        currentProvider = LyricsFetcher.PROVIDER_NONE;
        currentCandidateIndex = 0;
        trackInitialProvider = LyricsFetcher.PROVIDER_NONE;
        switchStep = 0;
        currentRawLrc = "";
        startTrackFetch(false);
    }

    private void startTrackFetch(final boolean bypassCache) {
        final long reqSeq = ++fetchSeq;
        final String reqKey = currentTrackKey;
        final String reqTitle = currentTitle;
        final String reqArtist = currentArtist;
        final String reqAlbum = currentAlbum;
        final long reqDur = currentDurationMs;
        final int prefSource = LyricPrefs.getPreferredSource(appContext);

        lyricSourceStatus = "正在匹配歌词…";
        renderCurrentLyricTick();
        notifyUi();

        fetchExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final LyricsFetcher.Result res = fetcher.fetch(
                        reqTitle, reqArtist, reqAlbum, reqDur, prefSource, bypassCache);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (reqSeq != fetchSeq || !reqKey.equals(currentTrackKey)) {
                            return;
                        }
                        currentLines = res.lines;
                        currentProvider = res.provider;
                        currentCandidateIndex = res.candidateIndex;
                        currentRawLrc = res.rawLrc;
                        trackInitialProvider = res.provider;
                        switchStep = computeInitialStep(res.provider, res.candidateIndex);
                        lyricSourceStatus = res.source + (res.lines.isEmpty() ? "" : (" (" + res.lines.size() + "行)"));
                        lastRenderedLineIdx = -999;
                        renderCurrentLyricTick();
                        notifyUi();
                    }
                });
            }
        });
    }

    private static int preferredProviderForPref(int prefSource) {
        if (prefSource == LyricPrefs.SOURCE_LYRICSPLUS_FIRST) {
            return LyricsFetcher.PROVIDER_LYRICSPLUS;
        }
        if (prefSource == LyricPrefs.SOURCE_LRCLIB_FIRST) {
            return LyricsFetcher.PROVIDER_LRCLIB;
        }
        return LyricsFetcher.PROVIDER_NETEASE;
    }

    private static int[] buildSwitchProviderOrder(int baseProv) {
        if (baseProv == LyricsFetcher.PROVIDER_LYRICSPLUS) {
            return new int[]{
                    LyricsFetcher.PROVIDER_LYRICSPLUS,
                    LyricsFetcher.PROVIDER_NETEASE,
                    LyricsFetcher.PROVIDER_LRCLIB
            };
        }
        if (baseProv == LyricsFetcher.PROVIDER_LRCLIB) {
            return new int[]{
                    LyricsFetcher.PROVIDER_LRCLIB,
                    LyricsFetcher.PROVIDER_LYRICSPLUS,
                    LyricsFetcher.PROVIDER_NETEASE
            };
        }
        return new int[]{
                LyricsFetcher.PROVIDER_NETEASE,
                LyricsFetcher.PROVIDER_LYRICSPLUS,
                LyricsFetcher.PROVIDER_LRCLIB
        };
    }

    private static int computeInitialStep(int provider, int candidateIndex) {
        if (candidateIndex <= 0) return 0;
        return Math.min(2, candidateIndex) * 3;
    }

    private void renderCurrentLyricTick() {
        boolean playing = isPlayingState(currentPlaybackState);
        boolean shouldShowOverlay = LyricPrefs.isEnabled(appContext) || overlayController.isPhonePreviewMode();

        if (!shouldShowOverlay) {
            lastRenderedLineIdx = -999;
            overlayController.updateLyrics("", "", false);
            return;
        }

        if (currentTitle.isEmpty()) {
            if (!overlayController.isPhonePreviewMode()) {
                lastRenderedLineIdx = -999;
                overlayController.updateLyrics("", "", false);
            }
            return;
        }

        if (!playing) {
            boolean pausedTooLong = pauseStartElapsed > 0
                    && (SystemClock.elapsedRealtime() - pauseStartElapsed) >= PAUSE_HIDE_DELAY_MS;
            if (pausedTooLong && !overlayController.isPhonePreviewMode()) {
                lastRenderedLineIdx = -999;
                overlayController.updateLyrics("", "", false);
                return;
            }
        }

        boolean tradToSimp = LyricPrefs.isTradToSimp(appContext);

        if (currentLines == null || currentLines.isEmpty()) {
            String fallbackTitle = "♪ " + currentTitle + (currentArtist.isEmpty() ? "" : (" - " + currentArtist));
            if (tradToSimp) {
                fallbackTitle = ChineseConverter.toSimplified(fallbackTitle);
            }
            currentPrimaryLine = fallbackTitle;
            currentSecondaryLine = lyricSourceStatus;
            overlayController.updateLyrics(fallbackTitle, "", playing || overlayController.isPhonePreviewMode());
            return;
        }

        long posMs = computePositionMs(currentPlaybackState) + LyricPrefs.getOffsetMs(appContext);
        if (posMs < 0) posMs = 0;

        int idx = LrcParser.findIndex(currentLines, posMs);
        if (idx == lastRenderedLineIdx) {
            return;
        }
        lastRenderedLineIdx = idx;

        String primary;
        String secondary = "";
        if (idx < 0) {
            // Before first lyric timestamp (intro)
            primary = "♪ " + currentTitle;
            if (!currentLines.isEmpty()) {
                secondary = currentLines.get(0).text;
            }
        } else {
            LrcParser.Line cur = currentLines.get(idx);
            primary = cur.text;
            if (cur.translation != null && !cur.translation.isEmpty()) {
                secondary = cur.translation;
            } else if (idx + 1 < currentLines.size()) {
                secondary = currentLines.get(idx + 1).text;
            }
        }

        if (tradToSimp) {
            primary = ChineseConverter.toSimplified(primary);
            secondary = ChineseConverter.toSimplified(secondary);
        }

        currentPrimaryLine = primary;
        currentSecondaryLine = secondary;
        overlayController.updateLyrics(primary, secondary, true);
        notifyUi();
    }

    private static long computePositionMs(PlaybackState pb) {
        if (pb == null) return 0L;
        long pos = pb.getPosition();
        if (pb.getState() == PlaybackState.STATE_PLAYING) {
            long delta = SystemClock.elapsedRealtime() - pb.getLastPositionUpdateTime();
            float speed = pb.getPlaybackSpeed();
            if (speed <= 0f) speed = 1f;
            pos += (long) (delta * speed);
        }
        return Math.max(0L, pos);
    }

    private static boolean isPlayingState(PlaybackState pb) {
        if (pb == null) return false;
        int st = pb.getState();
        return st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    public String getPlayerDisplayName() {
        if ("com.apple.android.music".equals(currentPlayerPkg)) return "Apple Music";
        if ("com.google.android.apps.youtube.music".equals(currentPlayerPkg)) return "YT Music";
        return currentPlayerPkg.isEmpty() ? "未检测到播放" : currentPlayerPkg;
    }

    public boolean hasActiveTrack() {
        return !currentTitle.isEmpty();
    }

    public boolean isCurrentlyPlaying() {
        return !currentTitle.isEmpty() && isPlayingState(currentPlaybackState);
    }

    public boolean isPausedTrack() {
        return activeController != null && !currentTitle.isEmpty() && !isPlayingState(currentPlaybackState);
    }

    public boolean resumePlayback() {
        MediaController mc = activeController;
        if (mc == null) {
            return false;
        }
        try {
            mc.getTransportControls().play();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "resumePlayback play() failed", t);
            try {
                mc.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY));
                mc.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY));
                return true;
            } catch (Throwable t2) {
                Log.w(TAG, "resumePlayback media key fallback failed", t2);
                return false;
            }
        }
    }

    public String getTrackTitleArtist() {
        if (currentTitle.isEmpty()) return "";
        return getPlayerDisplayName() + " · " + currentTitle
                + (currentArtist.isEmpty() ? "" : (" - " + currentArtist));
    }

    public String getTrackSummary() {
        if (currentTitle.isEmpty()) return "当前无目标音乐播放";
        String stateTag = isPlayingState(currentPlaybackState) ? "▶ " : "⏸ ";
        return stateTag + getPlayerDisplayName() + " · " + currentTitle
                + (currentArtist.isEmpty() ? "" : (" - " + currentArtist));
    }

    public String getLyricSourceStatus() {
        return lyricSourceStatus;
    }

    public String getCurrentPrimaryLine() {
        return currentPrimaryLine;
    }

    private void notifyUi() {
        final UiListener l = uiListener;
        if (l != null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    l.onEngineStateChanged();
                }
            });
        }
    }

    private final class ControllerCallback extends MediaController.Callback {
        private final MediaController controller;

        ControllerCallback(MediaController controller) {
            this.controller = controller;
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (isPlayingState(state) && controller != activeController) {
                setActiveController(controller);
            } else if (controller == activeController) {
                handlePlaybackState(state);
                if (!isPlayingState(state)) {
                    selectBestController();
                }
            }
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            if (controller == activeController) {
                handleMetadata(metadata);
            } else if (activeController == null && metadata != null) {
                setActiveController(controller);
            }
        }

        @Override
        public void onSessionDestroyed() {
            callbacks.remove(controller);
            if (controller == activeController) {
                selectBestController();
            }
        }
    }
}
