package com.carlauncher;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity implements LyricsEngine.UiListener, SettingsSheet.Host {

    private static final String PREFS_NAME = "car_launcher_prefs";
    private static final String KEY_PINNED = "pinned_pkgs";
    private static final String KEY_SAME_TASK = "launch_same_task";
    private static final String KEY_LAUNCH_MODE = "launch_mode";

    private static final int LAUNCH_MODE_NEW_TASK = 0;
    private static final int LAUNCH_MODE_SAME_TASK = 1;
    private static final int LAUNCH_MODE_SAFE_BOUNDS = 2;

    private final List<AppItem> allApps = new ArrayList<>();
    private final List<AppItem> filteredApps = new ArrayList<>();
    private final Set<String> pinnedPkgs = new HashSet<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService updateExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private LyricsEngine lyricsEngine;
    private BackOverlayController backOverlay;
    private SettingsSheet settingsSheet;

    private LinearLayout rootLayout;
    private AppAdapter adapter;
    private GridView gridView;
    private EditText searchBox;
    private ImageView clearSearchBtn;

    // Header & status views
    private TextView displaySubtitleView;

    // Main-screen floating lyrics toggle (moved OUT of settings!)
    private LinearLayout lyricsToggleTile;
    private TextView lyricsTileTitleView;
    private TextView lyricsTileSubView;
    private UiKit.M3Switch mainLyricsSwitch;

    // Main-screen floating back toggle
    private LinearLayout backToggleTile;
    private TextView backTileTitleView;
    private TextView backTileSubView;
    private ImageView backTileIconView;
    private UiKit.BackArrowDrawable backArrowDrawable;

    // Merged contextual Preview / Mount action
    private TextView displayActionBtn;

    // Conditional permission banner
    private LinearLayout permBannerCard;
    private TextView grantOverlayBtn;
    private TextView grantNotifBtn;
    private TextView grantA11yBtn;

    // Live media surface views
    private UiKit.MusicNoteDrawable musicNoteDrawable;
    private TextView mediaTrackView;
    private TextView mediaLyricView;
    private View resumePlayBtn;
    private View switchSourceView;
    private UiKit.SwapSourceDrawable swapSourceDrawable;

    // Persistent UI state
    private File pendingInstallApk;
    private AlertDialog activeUpdateDialog;
    private int launchMode = LAUNCH_MODE_NEW_TASK;
    private boolean checkingUpdate = false;
    private boolean switchingSource = false;
    private boolean builtWideLayout = false;
    private int builtDensityDpi = 0;
    private int lastInsetLeft = 0;
    private int lastInsetTop = 0;
    private int lastInsetRight = 0;
    private int lastInsetBottom = 0;

    static class AppItem {
        final String label;
        final String packageName;
        final String activityName;
        final Drawable icon;

        AppItem(String label, String packageName, String activityName, Drawable icon) {
            this.label = label;
            this.packageName = packageName;
            this.activityName = activityName;
            this.icon = icon;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getWindow() != null) {
            getWindow().setStatusBarColor(UiKit.SURFACE);
            getWindow().setNavigationBarColor(UiKit.SURFACE);
        }
        lyricsEngine = LyricsEngine.getInstance(getApplicationContext());
        backOverlay = BackOverlayController.getInstance(getApplicationContext());
        settingsSheet = new SettingsSheet(this, this);
        loadPrefs();
        buildUi("");
        captureDisplayAndAttach(getIntent());
        updateAllUi();
        loadAppsAsync();
        Intent launchIntent = getIntent();
        if (launchIntent != null && AppUpdater.ACTION_INSTALL_RESULT.equals(launchIntent.getAction())) {
            handleUpdateInstallResult(launchIntent);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && AppUpdater.ACTION_INSTALL_RESULT.equals(intent.getAction())) {
            handleUpdateInstallResult(intent);
            return;
        }
        setIntent(intent);
        captureDisplayAndAttach(intent);
        rebuildIfLayoutChanged();
        updateAllUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        lyricsEngine.setUiListener(this);
        backOverlay.setOnStateChanged(new Runnable() {
            @Override
            public void run() {
                updateAllUi();
            }
        });
        CarBackAccessibilityService.setStateListener(new CarBackAccessibilityService.ServiceStateListener() {
            @Override
            public void onAccessibilityStateChanged() {
                updateAllUi();
            }
        });
        captureDisplayAndAttach(getIntent());
        backOverlay.onLauncherResumed(getCurrentDisplayId());
        rebuildIfLayoutChanged();
        postUpdateCarSafeInsets();
        updateGridColumns();
        updateAllUi();
        if (pendingInstallApk != null && pendingInstallApk.exists()
                && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingInstallApk;
            pendingInstallApk = null;
            commitApkInstall(apk);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        lyricsEngine.setUiListener(null);
        backOverlay.setOnStateChanged(null);
        CarBackAccessibilityService.setStateListener(null);
        backOverlay.onLauncherPaused(getCurrentDisplayId());
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        captureDisplayAndAttach(getIntent());
        boolean wasSheetOpen = settingsSheet != null && settingsSheet.isShowing();
        if (wasSheetOpen) {
            settingsSheet.dismiss();
        }
        rebuildIfLayoutChanged();
        postUpdateCarSafeInsets();
        updateGridColumns();
        updateAllUi();
        if (wasSheetOpen && settingsSheet != null) {
            settingsSheet.show();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (settingsSheet != null) settingsSheet.dismiss();
        dismissActiveUpdateDialog();
        lyricsEngine.setUiListener(null);
        backOverlay.setOnStateChanged(null);
        CarBackAccessibilityService.setStateListener(null);
        executor.shutdownNow();
        updateExecutor.shutdownNow();
    }

    @Override
    public void onEngineStateChanged() {
        updateAllUi();
    }

    // =========================================================================
    // SettingsSheet.Host implementation
    // =========================================================================

    @Override
    public boolean isWideLayout() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenWidthDp > 0) {
            return cfg.screenWidthDp >= 600;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.density > 0f && (dm.widthPixels / dm.density) >= 600f;
    }

    @Override
    public int getLaunchMode() {
        return launchMode;
    }

    @Override
    public void setLaunchMode(int mode) {
        launchMode = (mode >= 0 && mode <= 2) ? mode : LAUNCH_MODE_NEW_TASK;
        savePrefs();
    }

    @Override
    public String getDiagText() {
        OverlayController oc = lyricsEngine.getOverlayController();
        boolean hasOverlay = oc.hasOverlayPermission();
        boolean hasNotif = lyricsEngine.hasNotificationListenerPermission();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return "悬浮窗:" + (hasOverlay ? "✓" : "✗")
                + " · 通知:" + (hasNotif ? (lyricsEngine.isListenerBound() ? "✓已连" : "✓") : "✗")
                + " · " + backOverlay.getDiagShort()
                + "\n" + oc.getDiagSummary() + " (" + dm.widthPixels + "×" + dm.heightPixels + ")";
    }

    @Override
    public String getVersionName() {
        return AppUpdater.getCurrentVersionName(this);
    }

    @Override
    public boolean isCheckingUpdate() {
        return checkingUpdate;
    }

    @Override
    public void onLyricsSettingsChanged() {
        lyricsEngine.onSettingsChanged(this);
        updateAllUi();
    }

    @Override
    public void onSourcePrefChanged() {
        lyricsEngine.refetchCurrentWithPreferredSource();
        updateAllUi();
        int pref = LyricPrefs.getPreferredSource(this);
        String label = pref == LyricPrefs.SOURCE_LYRICSPLUS_FIRST ? "默认词源：LyricsPlus 优先"
                : (pref == LyricPrefs.SOURCE_LRCLIB_FIRST ? "默认词源：LRCLIB 优先" : "默认词源：网易云优先");
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onLyricsPlusUrlChanged() {
        lyricsEngine.onLyricsPlusUrlChanged();
        updateAllUi();
    }

    @Override
    public void onBackModeChanged() {
        backOverlay.onSettingsChanged(this);
        updateAllUi();
    }

    @Override
    public void onRemountCurrentDisplay() {
        handleMergedDisplayAction(true);
    }

    @Override
    public void onResetBackPosition() {
        backOverlay.resetPosition(this);
        Toast.makeText(this, "已复位左上角返回键位置", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onClearLyricCache() {
        lyricsEngine.clearLyricCache();
        Toast.makeText(this, "已清空歌词缓存并重新匹配", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onCheckUpdateRequested() {
        startCheckUpdate();
    }

    // =========================================================================
    // LAYOUT METRICS & PREFS
    // =========================================================================

    private int getScreenWidthDp() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenWidthDp > 0) return cfg.screenWidthDp;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.density > 0f ? Math.round(dm.widthPixels / dm.density) : 360;
    }

    private void rebuildIfLayoutChanged() {
        boolean wantWide = isWideLayout();
        int curDpi = getResources().getDisplayMetrics().densityDpi;
        if (rootLayout == null || wantWide != builtWideLayout || curDpi != builtDensityDpi) {
            String query = (searchBox != null && searchBox.getText() != null)
                    ? searchBox.getText().toString() : "";
            buildUi(query);
            applyFilter(query);
        }
    }

    private void captureDisplayAndAttach(Intent intent) {
        Display disp = getDisplay();
        if ((disp == null || disp.getDisplayId() == Display.DEFAULT_DISPLAY) && intent != null) {
            int extraId = intent.getIntExtra("displayId", -1);
            if (extraId > Display.DEFAULT_DISPLAY) {
                DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) {
                    Display d = dm.getDisplay(extraId);
                    if (d != null) disp = d;
                }
            }
        }
        lyricsEngine.onActivityDisplayDetected(disp, this);
        if (disp != null && disp.getDisplayId() != Display.DEFAULT_DISPLAY) {
            backOverlay.setCarDisplay(disp, this);
        }
    }

    private void postUpdateCarSafeInsets() {
        if (rootLayout == null) return;
        rootLayout.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || rootLayout == null) return;
                int displayId = getCurrentDisplayId();
                if (displayId <= Display.DEFAULT_DISPLAY) return;
                int[] loc = new int[2];
                rootLayout.getLocationOnScreen(loc);
                int left = Math.max(lastInsetLeft, Math.max(0, loc[0]));
                int top = Math.max(lastInsetTop, Math.max(0, loc[1]));
                if (left == 0 && lastInsetRight == 0) {
                    Rect safe = computeSafeLaunchBounds();
                    if (safe != null && safe.left > 0) {
                        left = safe.left;
                    }
                }
                backOverlay.updateCarSafeInsets(displayId, left, top);
            }
        });
    }

    private int dp(int value) {
        return UiKit.dp(this, value);
    }

    private void loadPrefs() {
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        Set<String> saved = sp.getStringSet(KEY_PINNED, null);
        pinnedPkgs.clear();
        if (saved != null) {
            pinnedPkgs.addAll(saved);
        }
        if (sp.contains(KEY_LAUNCH_MODE)) {
            int m = sp.getInt(KEY_LAUNCH_MODE, LAUNCH_MODE_NEW_TASK);
            launchMode = (m >= 0 && m <= 2) ? m : LAUNCH_MODE_NEW_TASK;
        } else {
            launchMode = sp.getBoolean(KEY_SAME_TASK, false)
                    ? LAUNCH_MODE_SAME_TASK : LAUNCH_MODE_NEW_TASK;
        }
    }

    private void savePrefs() {
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        sp.edit()
                .putStringSet(KEY_PINNED, new HashSet<>(pinnedPkgs))
                .putInt(KEY_LAUNCH_MODE, launchMode)
                .putBoolean(KEY_SAME_TASK, launchMode == LAUNCH_MODE_SAME_TASK)
                .apply();
    }

    // =========================================================================
    // MATERIAL 3 EXPRESSIVE UI CONSTRUCTION
    // =========================================================================

    private void buildUi(String initialQuery) {
        final boolean wide = isWideLayout();
        builtWideLayout = wide;
        builtDensityDpi = getResources().getDisplayMetrics().densityDpi;

        final LinearLayout root = new LinearLayout(this);
        rootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.SURFACE);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);

        final int padH = dp(wide ? 16 : 16);
        final int padTop = dp(wide ? 10 : 12);
        final int padBottom = dp(6);
        root.setPadding(padH, padTop, padH, padBottom);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int insetLeft;
                int insetTop;
                int insetRight;
                int insetBottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets sys = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    insetLeft = sys.left;
                    insetTop = sys.top;
                    insetRight = sys.right;
                    insetBottom = sys.bottom;
                } else {
                    insetLeft = insets.getSystemWindowInsetLeft();
                    insetTop = insets.getSystemWindowInsetTop();
                    insetRight = insets.getSystemWindowInsetRight();
                    insetBottom = insets.getSystemWindowInsetBottom();
                }
                lastInsetLeft = insetLeft;
                lastInsetTop = insetTop;
                lastInsetRight = insetRight;
                lastInsetBottom = insetBottom;
                v.setPadding(padH + insetLeft, padTop + insetTop, padH + insetRight, padBottom + insetBottom);
                postUpdateCarSafeInsets();
                return insets;
            }
        });

        createPermissionChips();

        if (wide) {
            buildWideCockpitBar(root, initialQuery);
            buildPermissionBanner(root, true);
        } else {
            buildPortraitTopAppBar(root);
            buildPermissionBanner(root, false);
            buildPortraitQuickTiles(root);
            buildPortraitMediaCard(root);
            buildPortraitSearchBar(root, initialQuery);
        }

        buildAppGrid(root, wide);

        setContentView(root);
        root.requestApplyInsets();
        updateGridColumns();
    }

    private void createPermissionChips() {
        grantOverlayBtn = UiKit.makeTonalButton(this, "悬浮窗", UiKit.WARN_CHIP, UiKit.ON_WARN_CONTAINER,
                12f, 12, 14, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openOverlayPermissionSettings();
                    }
                });
        grantNotifBtn = UiKit.makeTonalButton(this, "通知读取", UiKit.WARN_CHIP, UiKit.ON_WARN_CONTAINER,
                12f, 12, 14, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openNotificationPermissionSettings();
                    }
                });
        grantA11yBtn = UiKit.makeTonalButton(this, "无障碍", UiKit.WARN_CHIP, UiKit.ON_WARN_CONTAINER,
                12f, 12, 14, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAccessibilitySettings();
                    }
                });
    }

    private LinearLayout buildBrandStack(boolean wide) {
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        brand.setClickable(true);
        brand.setFocusable(true);
        brand.setBackground(UiKit.rippleTonalBg(this, Color.TRANSPARENT, 12));
        brand.setPadding(dp(2), dp(2), dp(6), dp(2));
        brand.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettingsSheet();
            }
        });

        TextView titleView = new TextView(this);
        titleView.setText(getTitle());
        titleView.setTextColor(UiKit.ON_SURFACE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, wide ? 15.5f : 19f);
        titleView.setTypeface(UiKit.mediumTypeface());
        titleView.setSingleLine(true);
        titleView.setIncludeFontPadding(false);
        brand.addView(titleView);

        displaySubtitleView = new TextView(this);
        displaySubtitleView.setTextColor(UiKit.ON_SURFACE_VARIANT);
        displaySubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, wide ? 10.5f : 11.5f);
        displaySubtitleView.setSingleLine(true);
        displaySubtitleView.setEllipsize(TextUtils.TruncateAt.END);
        displaySubtitleView.setIncludeFontPadding(false);
        displaySubtitleView.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        brand.addView(displaySubtitleView, subLp);
        return brand;
    }

    private View buildSearchBarView(String initialQuery, int heightPx, String hint) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(UiKit.tonalBg(this, UiKit.SURFACE_CONTAINER, 22));
        bar.setPadding(dp(12), 0, dp(6), 0);

        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageDrawable(new UiKit.SearchIconDrawable(UiKit.ON_SURFACE_MUTED, dp(16)));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        iconLp.rightMargin = dp(8);
        bar.addView(searchIcon, iconLp);

        searchBox = new EditText(this);
        searchBox.setHint(hint);
        searchBox.setHintTextColor(UiKit.ON_SURFACE_MUTED);
        searchBox.setTextColor(UiKit.ON_SURFACE);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        searchBox.setSingleLine(true);
        searchBox.setIncludeFontPadding(false);
        searchBox.setBackground(null);
        searchBox.setPadding(0, 0, dp(4), 0);
        if (initialQuery != null && !initialQuery.isEmpty()) {
            searchBox.setText(initialQuery);
            searchBox.setSelection(initialQuery.length());
        }
        bar.addView(searchBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        clearSearchBtn = UiKit.makeIconButton(this,
                new UiKit.ClearIconDrawable(UiKit.ON_SURFACE_VARIANT, dp(14)),
                28, Color.TRANSPARENT, "清空搜索", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        searchBox.setText("");
                    }
                });
        clearSearchBtn.setVisibility((initialQuery != null && !initialQuery.isEmpty()) ? View.VISIBLE : View.GONE);
        bar.addView(clearSearchBtn);

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String text = s == null ? "" : s.toString();
                clearSearchBtn.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilter(text);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        bar.setMinimumHeight(heightPx);
        return bar;
    }

    /**
     * Car Landscape (>= 600dp): ONE unified, balanced Material 3 cockpit bar —
     * zero second row, zero empty middle gap, zero wireframe capsules.
     */
    private void buildWideCockpitBar(LinearLayout root, String initialQuery) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        barLp.bottomMargin = dp(10);
        root.addView(bar, barLp);

        // 1. Brand + display subtitle
        bar.addView(buildBrandStack(true), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Center-left Live Media Surface (fills middle proportionally, zero dead gap)
        LinearLayout mediaPill = new LinearLayout(this);
        mediaPill.setOrientation(LinearLayout.HORIZONTAL);
        mediaPill.setGravity(Gravity.CENTER_VERTICAL);
        mediaPill.setBackground(UiKit.tonalBg(this, UiKit.SURFACE_CONTAINER, 22));
        mediaPill.setPadding(dp(12), 0, dp(6), 0);

        musicNoteDrawable = new UiKit.MusicNoteDrawable(UiKit.ON_SURFACE_MUTED, dp(16));
        ImageView musicIv = new ImageView(this);
        musicIv.setImageDrawable(musicNoteDrawable);
        LinearLayout.LayoutParams mIconLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        mIconLp.rightMargin = dp(8);
        mediaPill.addView(musicIv, mIconLp);

        LinearLayout mediaTextCol = new LinearLayout(this);
        mediaTextCol.setOrientation(LinearLayout.VERTICAL);
        mediaTextCol.setGravity(Gravity.CENTER_VERTICAL);

        mediaTrackView = new TextView(this);
        mediaTrackView.setTextColor(UiKit.ON_SURFACE);
        mediaTrackView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mediaTrackView.setSingleLine(true);
        mediaTrackView.setEllipsize(TextUtils.TruncateAt.END);
        mediaTrackView.setIncludeFontPadding(false);
        mediaTextCol.addView(mediaTrackView);

        mediaLyricView = new TextView(this);
        mediaLyricView.setTextColor(UiKit.PRIMARY);
        mediaLyricView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        mediaLyricView.setSingleLine(true);
        mediaLyricView.setEllipsize(TextUtils.TruncateAt.END);
        mediaLyricView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lyLp.topMargin = dp(2);
        mediaTextCol.addView(mediaLyricView, lyLp);

        mediaPill.addView(mediaTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        resumePlayBtn = buildResumePlayButton();
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        rpLp.leftMargin = dp(6);
        mediaPill.addView(resumePlayBtn, rpLp);

        swapSourceDrawable = new UiKit.SwapSourceDrawable(UiKit.ON_SURFACE_VARIANT, dp(16));
        ImageView swapBtn = UiKit.makeIconButton(this, swapSourceDrawable, 32, Color.TRANSPARENT,
                "切换歌词源", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        triggerSwitchLyricSource();
                    }
                });
        switchSourceView = swapBtn;
        LinearLayout.LayoutParams swBtnLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        swBtnLp.leftMargin = dp(2);
        mediaPill.addView(swapBtn, swBtnLp);

        LinearLayout.LayoutParams mediaLp = new LinearLayout.LayoutParams(0, dp(42), 1.20f);
        mediaLp.leftMargin = dp(10);
        bar.addView(mediaPill, mediaLp);

        // 3. Center-right M3 Search Bar (fills remaining middle balance)
        View searchBar = buildSearchBarView(initialQuery, dp(42), "搜索应用...");
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0, dp(42), 0.72f);
        searchLp.leftMargin = dp(8);
        bar.addView(searchBar, searchLp);

        // 4. Right Quick Controls: Lyrics M3 Switch + Back Mode + Merged Display Action + Refresh + Settings
        int ctrlH = dp(40);

        // 4a. Floating Lyrics Switch (moved OUT of settings!)
        lyricsToggleTile = new LinearLayout(this);
        lyricsToggleTile.setOrientation(LinearLayout.HORIZONTAL);
        lyricsToggleTile.setGravity(Gravity.CENTER_VERTICAL);
        lyricsToggleTile.setPadding(dp(11), 0, dp(7), 0);
        lyricsToggleTile.setClickable(true);
        lyricsToggleTile.setFocusable(true);
        lyricsToggleTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleLyricsEnabled();
            }
        });

        lyricsTileTitleView = new TextView(this);
        lyricsTileTitleView.setText("歌词");
        lyricsTileTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lyricsTileTitleView.setTypeface(UiKit.mediumTypeface());
        lyricsTileTitleView.setSingleLine(true);
        lyricsTileTitleView.setIncludeFontPadding(false);
        lyricsToggleTile.addView(lyricsTileTitleView);
        lyricsTileSubView = null;

        mainLyricsSwitch = new UiKit.M3Switch(this);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(38), dp(22));
        swLp.leftMargin = dp(7);
        lyricsToggleTile.addView(mainLyricsSwitch, swLp);

        LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctrlH);
        ltLp.leftMargin = dp(10);
        bar.addView(lyricsToggleTile, ltLp);

        // 4b. Floating Back Button mode toggle
        backToggleTile = new LinearLayout(this);
        backToggleTile.setOrientation(LinearLayout.HORIZONTAL);
        backToggleTile.setGravity(Gravity.CENTER_VERTICAL);
        backToggleTile.setPadding(dp(10), 0, dp(11), 0);
        backToggleTile.setClickable(true);
        backToggleTile.setFocusable(true);
        backToggleTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleBackButtonMode();
            }
        });

        backArrowDrawable = new UiKit.BackArrowDrawable(UiKit.ON_SUCCESS_CONTAINER, dp(14));
        backTileIconView = new ImageView(this);
        backTileIconView.setImageDrawable(backArrowDrawable);
        LinearLayout.LayoutParams bIconLp = new LinearLayout.LayoutParams(dp(14), dp(14));
        bIconLp.rightMargin = dp(5);
        backToggleTile.addView(backTileIconView, bIconLp);

        backTileTitleView = new TextView(this);
        backTileTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        backTileTitleView.setTypeface(UiKit.mediumTypeface());
        backTileTitleView.setSingleLine(true);
        backTileTitleView.setIncludeFontPadding(false);
        backToggleTile.addView(backTileTitleView);
        backTileSubView = null;

        LinearLayout.LayoutParams btLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctrlH);
        btLp.leftMargin = dp(6);
        bar.addView(backToggleTile, btLp);

        // 4c. Merged contextual Preview / Mount button (auto-hides on mounted car display)
        displayActionBtn = UiKit.makeTonalButton(this, "", UiKit.SURFACE_CONTAINER, UiKit.ON_SURFACE_VARIANT,
                12f, 14, 20, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        handleMergedDisplayAction(false);
                    }
                });
        LinearLayout.LayoutParams daLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctrlH);
        daLp.leftMargin = dp(6);
        bar.addView(displayActionBtn, daLp);

        // 4d. Borderless circular M3 IconButtons: Refresh & Settings
        ImageView refreshBtn = UiKit.makeIconButton(this,
                new UiKit.RefreshIconDrawable(UiKit.ON_SURFACE_VARIANT, dp(19)),
                38, Color.TRANSPARENT, "刷新", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        triggerRefreshAll();
                    }
                });
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        refLp.leftMargin = dp(4);
        bar.addView(refreshBtn, refLp);

        ImageView settingsBtn = UiKit.makeIconButton(this,
                new UiKit.SettingsGearDrawable(UiKit.ON_SURFACE, dp(19)),
                38, Color.TRANSPARENT, "设置", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openSettingsSheet();
                    }
                });
        bar.addView(settingsBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
    }

    /**
     * Phone Portrait (< 600dp): Material 3 Top App Bar + 2 Quick Setting Tiles +
     * Media Card + Pill Search Bar — zero horizontal scroll, zero wireframe boxes.
     */
    private void buildPortraitTopAppBar(LinearLayout root) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.bottomMargin = dp(12);
        root.addView(bar, barLp);

        bar.addView(buildBrandStack(false), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Merged contextual Preview / Mount tonal button
        displayActionBtn = UiKit.makeTonalButton(this, "", UiKit.SURFACE_CONTAINER, UiKit.ON_SURFACE,
                12f, 14, 17, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        handleMergedDisplayAction(false);
                    }
                });
        LinearLayout.LayoutParams daLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        daLp.rightMargin = dp(4);
        bar.addView(displayActionBtn, daLp);

        ImageView refreshBtn = UiKit.makeIconButton(this,
                new UiKit.RefreshIconDrawable(UiKit.ON_SURFACE_VARIANT, dp(19)),
                38, Color.TRANSPARENT, "刷新", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        triggerRefreshAll();
                    }
                });
        bar.addView(refreshBtn);

        ImageView settingsBtn = UiKit.makeIconButton(this,
                new UiKit.SettingsGearDrawable(UiKit.ON_SURFACE, dp(20)),
                38, Color.TRANSPARENT, "设置", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openSettingsSheet();
                    }
                });
        bar.addView(settingsBtn);
    }

    private void buildPortraitQuickTiles(LinearLayout root) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        rowLp.bottomMargin = dp(10);
        root.addView(row, rowLp);

        // Tile 1: Floating Lyrics (with real M3 Switch!)
        lyricsToggleTile = new LinearLayout(this);
        lyricsToggleTile.setOrientation(LinearLayout.HORIZONTAL);
        lyricsToggleTile.setGravity(Gravity.CENTER_VERTICAL);
        lyricsToggleTile.setPadding(dp(14), 0, dp(12), 0);
        lyricsToggleTile.setClickable(true);
        lyricsToggleTile.setFocusable(true);
        lyricsToggleTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleLyricsEnabled();
            }
        });

        LinearLayout lText = new LinearLayout(this);
        lText.setOrientation(LinearLayout.VERTICAL);
        lyricsTileTitleView = new TextView(this);
        lyricsTileTitleView.setText("悬浮歌词");
        lyricsTileTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        lyricsTileTitleView.setTypeface(UiKit.mediumTypeface());
        lyricsTileTitleView.setSingleLine(true);
        lyricsTileTitleView.setIncludeFontPadding(false);
        lText.addView(lyricsTileTitleView);

        lyricsTileSubView = new TextView(this);
        lyricsTileSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lyricsTileSubView.setSingleLine(true);
        lyricsTileSubView.setEllipsize(TextUtils.TruncateAt.END);
        lyricsTileSubView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lsLp.topMargin = dp(3);
        lText.addView(lyricsTileSubView, lsLp);

        lyricsToggleTile.addView(lText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mainLyricsSwitch = new UiKit.M3Switch(this);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(42), dp(24));
        swLp.leftMargin = dp(6);
        lyricsToggleTile.addView(mainLyricsSwitch, swLp);

        row.addView(lyricsToggleTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Tile 2: Floating Back Button
        backToggleTile = new LinearLayout(this);
        backToggleTile.setOrientation(LinearLayout.HORIZONTAL);
        backToggleTile.setGravity(Gravity.CENTER_VERTICAL);
        backToggleTile.setPadding(dp(14), 0, dp(12), 0);
        backToggleTile.setClickable(true);
        backToggleTile.setFocusable(true);
        backToggleTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleBackButtonMode();
            }
        });

        LinearLayout bText = new LinearLayout(this);
        bText.setOrientation(LinearLayout.VERTICAL);
        backTileTitleView = new TextView(this);
        backTileTitleView.setText("悬浮返回");
        backTileTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        backTileTitleView.setTypeface(UiKit.mediumTypeface());
        backTileTitleView.setSingleLine(true);
        backTileTitleView.setIncludeFontPadding(false);
        bText.addView(backTileTitleView);

        backTileSubView = new TextView(this);
        backTileSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        backTileSubView.setSingleLine(true);
        backTileSubView.setEllipsize(TextUtils.TruncateAt.END);
        backTileSubView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bsLp.topMargin = dp(3);
        bText.addView(backTileSubView, bsLp);

        backToggleTile.addView(bText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        backArrowDrawable = new UiKit.BackArrowDrawable(UiKit.ON_SUCCESS_CONTAINER, dp(16));
        backTileIconView = new ImageView(this);
        backTileIconView.setImageDrawable(backArrowDrawable);
        backTileIconView.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        biLp.leftMargin = dp(6);
        backToggleTile.addView(backTileIconView, biLp);

        LinearLayout.LayoutParams rightTileLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rightTileLp.leftMargin = dp(10);
        row.addView(backToggleTile, rightTileLp);
    }

    private void buildPortraitMediaCard(LinearLayout root) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.tonalBg(this, UiKit.SURFACE_CONTAINER, 18));
        card.setPadding(dp(12), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(10);
        root.addView(card, cardLp);

        musicNoteDrawable = new UiKit.MusicNoteDrawable(UiKit.ON_SURFACE_MUTED, dp(17));
        ImageView musicIv = new ImageView(this);
        musicIv.setImageDrawable(musicNoteDrawable);
        LinearLayout.LayoutParams mIconLp = new LinearLayout.LayoutParams(dp(17), dp(17));
        mIconLp.rightMargin = dp(10);
        card.addView(musicIv, mIconLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        mediaTrackView = new TextView(this);
        mediaTrackView.setTextColor(UiKit.ON_SURFACE);
        mediaTrackView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mediaTrackView.setSingleLine(true);
        mediaTrackView.setEllipsize(TextUtils.TruncateAt.END);
        mediaTrackView.setIncludeFontPadding(false);
        col.addView(mediaTrackView);

        mediaLyricView = new TextView(this);
        mediaLyricView.setTextColor(UiKit.PRIMARY);
        mediaLyricView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mediaLyricView.setSingleLine(true);
        mediaLyricView.setEllipsize(TextUtils.TruncateAt.END);
        mediaLyricView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lyLp.topMargin = dp(3);
        col.addView(mediaLyricView, lyLp);

        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        resumePlayBtn = buildResumePlayButton();
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        rpLp.leftMargin = dp(8);
        card.addView(resumePlayBtn, rpLp);

        swapSourceDrawable = null;
        TextView swapBtn = UiKit.makeTonalButton(this, switchingSource ? "换源中…" : "换词源",
                UiKit.SURFACE_CONTAINER_HIGH, UiKit.ON_SURFACE_VARIANT, 11.5f, 10, 14,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        triggerSwitchLyricSource();
                    }
                });
        swapBtn.setEnabled(!switchingSource);
        switchSourceView = swapBtn;
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
        sbLp.leftMargin = dp(6);
        card.addView(swapBtn, sbLp);
    }

    private View buildResumePlayButton() {
        ImageView btn = UiKit.makeIconButton(this,
                new UiKit.PlayIconDrawable(UiKit.SUCCESS, dp(14)),
                28, UiKit.SUCCESS_CONTAINER, "继续播放", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        triggerResumePlayback();
                    }
                });
        btn.setVisibility(View.GONE);
        return btn;
    }

    private void buildPortraitSearchBar(LinearLayout root, String initialQuery) {
        View searchBar = buildSearchBarView(initialQuery, dp(42), "搜索应用名或包名（长按置顶）");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        lp.bottomMargin = dp(10);
        root.addView(searchBar, lp);
    }

    /**
     * Conditional Material 3 Banner: disappears cleanly once required permissions are active.
     * In car landscape: message on left + actions aligned right (balanced, zero gap).
     */
    private void buildPermissionBanner(LinearLayout root, boolean wide) {
        permBannerCard = new LinearLayout(this);
        permBannerCard.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (wide) {
            permBannerCard.setGravity(Gravity.CENTER_VERTICAL);
        }
        permBannerCard.setBackground(UiKit.tonalBg(this, UiKit.WARN_CONTAINER, 16));
        permBannerCard.setPadding(dp(12), dp(wide ? 7 : 9), dp(10), dp(wide ? 7 : 9));
        permBannerCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(wide ? 8 : 10);
        root.addView(permBannerCard, lp);

        TextView msg = new TextView(this);
        msg.setText(wide ? "请开启必要权限以启用悬浮歌词与返回键" : "待开启权限");
        msg.setTextColor(UiKit.ON_WARN_CONTAINER);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        msg.setTypeface(UiKit.mediumTypeface());
        msg.setSingleLine(true);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        msg.setIncludeFontPadding(false);
        msg.setCompoundDrawablesRelative(new UiKit.DotDrawable(UiKit.WARN, dp(7)), null, null, null);
        msg.setCompoundDrawablePadding(dp(7));

        if (wide) {
            permBannerCard.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            int chipH = dp(28);
            actions.addView(grantOverlayBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
            LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, chipH);
            g2.leftMargin = dp(6);
            actions.addView(grantNotifBtn, g2);
            LinearLayout.LayoutParams g3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, chipH);
            g3.leftMargin = dp(6);
            actions.addView(grantA11yBtn, g3);
            permBannerCard.addView(actions);
        } else {
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.bottomMargin = dp(7);
            permBannerCard.addView(msg, mLp);

            UiKit.FlowLayout flow = new UiKit.FlowLayout(this, 8, 6);
            int chipH = dp(30);
            flow.addView(grantOverlayBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
            flow.addView(grantNotifBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
            flow.addView(grantA11yBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
            permBannerCard.addView(flow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void buildAppGrid(LinearLayout root, boolean wide) {
        gridView = new GridView(this);
        gridView.setVerticalSpacing(dp(wide ? 6 : 8));
        gridView.setHorizontalSpacing(dp(wide ? 6 : 6));
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gridView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        gridView.setDrawSelectorOnTop(false);
        gridView.setVerticalScrollBarEnabled(false);
        adapter = new AppAdapter(wide);
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < filteredApps.size()) {
                    launchApp(filteredApps.get(position));
                }
            }
        });
        gridView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < filteredApps.size()) {
                    AppItem item = filteredApps.get(position);
                    if (pinnedPkgs.contains(item.packageName)) {
                        pinnedPkgs.remove(item.packageName);
                        Toast.makeText(MainActivity.this, "已取消置顶: " + item.label, Toast.LENGTH_SHORT).show();
                    } else {
                        pinnedPkgs.add(item.packageName);
                        Toast.makeText(MainActivity.this, "已置顶: " + item.label, Toast.LENGTH_SHORT).show();
                    }
                    savePrefs();
                    sortAllApps();
                    applyFilter(searchBox.getText() == null ? "" : searchBox.getText().toString());
                    return true;
                }
                return false;
            }
        });
        root.addView(gridView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // =========================================================================
    // ACTIONS & STATE BINDING
    // =========================================================================

    private void openSettingsSheet() {
        if (settingsSheet != null) {
            settingsSheet.show();
        }
    }

    private void triggerRefreshAll() {
        loadAppsAsync();
        lyricsEngine.onSettingsChanged(this);
        backOverlay.onSettingsChanged(this);
        Toast.makeText(this, "已刷新应用与悬浮状态", Toast.LENGTH_SHORT).show();
    }

    private void toggleLyricsEnabled() {
        boolean next = !LyricPrefs.isEnabled(this);
        LyricPrefs.setEnabled(this, next);
        lyricsEngine.onSettingsChanged(this);
        updateAllUi();
    }

    private void cycleBackButtonMode() {
        int cur = LyricPrefs.getBackButtonMode(this);
        int next = (cur + 1) % 3;
        LyricPrefs.setBackButtonMode(this, next);
        backOverlay.onSettingsChanged(this);
        updateAllUi();
        String msg;
        if (next == LyricPrefs.BACK_MODE_AUTO) {
            msg = "悬浮返回键：打开子应用自动显示（单击返回，长按回桌面）";
        } else if (next == LyricPrefs.BACK_MODE_ALWAYS) {
            msg = "悬浮返回键：始终显示（可拖动位置）";
        } else {
            msg = "悬浮返回键：已关闭";
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /**
     * Unified contextual Preview / Mount action:
     * - On Phone (#0): toggles phone preview ON/OFF (or forces ON when forceMount=true from Settings).
     * - On Car (#10000+): re-attaches overlays to car display and turns off phone preview.
     */
    private void handleMergedDisplayAction(boolean forceMount) {
        OverlayController oc = lyricsEngine.getOverlayController();
        Display d = getDisplay();
        boolean onCarDisplay = d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY;
        if (!onCarDisplay && !oc.hasOverlayPermission()) {
            Toast.makeText(this, "请先开启悬浮窗权限", Toast.LENGTH_SHORT).show();
            return;
        }
        if (onCarDisplay) {
            if (forceMount) {
                oc.remountDisplay(d, this);
            } else {
                oc.setPhonePreviewMode(false, this);
                oc.setCarDisplay(d, this);
            }
            backOverlay.setPhonePreviewMode(false, this);
            backOverlay.setCarDisplay(d, this);
            Toast.makeText(this, "已挂载悬浮窗至车机屏 #" + d.getDisplayId(), Toast.LENGTH_SHORT).show();
        } else {
            boolean nextPreview = forceMount ? true : !oc.isPhonePreviewMode();
            oc.setPhonePreviewMode(nextPreview, this);
            backOverlay.setPhonePreviewMode(nextPreview, this);
            Toast.makeText(this, nextPreview ? "已开启手机屏悬浮预览" : "已关闭手机屏预览", Toast.LENGTH_SHORT).show();
        }
        updateAllUi();
    }

    private void triggerResumePlayback() {
        boolean ok = lyricsEngine.resumePlayback();
        if (!ok) {
            Toast.makeText(this, "无法恢复播放，请在音乐应用内点击播放", Toast.LENGTH_SHORT).show();
        }
    }

    private void triggerSwitchLyricSource() {
        if (switchingSource) return;
        switchingSource = true;
        updateAllUi();
        lyricsEngine.switchLyricSource(new LyricsEngine.SwitchCallback() {
            @Override
            public void onResult(boolean switched, String message) {
                switchingSource = false;
                if (isFinishing() || isDestroyed()) return;
                updateAllUi();
                if (message != null && !message.isEmpty()) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void openOverlayPermissionSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            Toast.makeText(this, "请手动在系统设置中开启悬浮窗权限", Toast.LENGTH_LONG).show();
        }
    }

    private void openNotificationPermissionSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "请手动在系统设置中开启通知使用权", Toast.LENGTH_LONG).show();
        }
    }

    private void openAccessibilitySettings() {
        try {
            Toast.makeText(this,
                    "请在已下载应用中开启「Car+助手 悬浮返回键」（如受限请先在应用信息右上角允许受限设置）",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "请手动在系统无障碍设置中开启「Car+助手 悬浮返回键」", Toast.LENGTH_LONG).show();
        }
    }

    private void updateAllUi() {
        if (displaySubtitleView == null) return;
        OverlayController oc = lyricsEngine.getOverlayController();
        int displayId = getCurrentDisplayId();
        boolean isCarDisplay = displayId != Display.DEFAULT_DISPLAY;

        boolean hasOverlay = oc.hasOverlayPermission();
        boolean hasNotif = lyricsEngine.hasNotificationListenerPermission();
        int backMode = LyricPrefs.getBackButtonMode(this);
        boolean a11yConn = CarBackAccessibilityService.isConnected();
        boolean a11yEn = CarBackAccessibilityService.isEnabledInSettings(this);
        boolean needA11y = backMode != LyricPrefs.BACK_MODE_OFF && !a11yConn;
        boolean anyMissingPerm = !hasOverlay || !hasNotif || needA11y;
        boolean previewOn = oc.isPhonePreviewMode();

        // 1. Clean brand subtitle + status dot (no pill border!)
        String subText;
        int dotColor;
        if (anyMissingPerm) {
            subText = (isCarDisplay ? ("车机 #" + displayId) : "手机屏") + " · 待授权";
            dotColor = UiKit.WARN;
        } else if (isCarDisplay) {
            subText = oc.isAttached() ? ("车机 #" + displayId + " · 就绪") : ("车机 #" + displayId + " · 未挂载");
            dotColor = oc.isAttached() ? UiKit.SUCCESS : UiKit.WARN;
        } else {
            subText = previewOn ? "手机屏 · 预览中" : "手机屏 · 就绪";
            dotColor = previewOn ? UiKit.SUCCESS : UiKit.PRIMARY;
        }
        displaySubtitleView.setText(subText);
        displaySubtitleView.setCompoundDrawablesRelative(new UiKit.DotDrawable(dotColor, dp(6)), null, null, null);
        displaySubtitleView.setCompoundDrawablePadding(dp(5));

        // 2. Main-screen Floating Lyrics toggle tile + real M3 Switch
        boolean lyricsOn = LyricPrefs.isEnabled(this);
        if (mainLyricsSwitch != null) {
            mainLyricsSwitch.setChecked(lyricsOn, true);
        }
        if (lyricsToggleTile != null) {
            int radius = builtWideLayout ? 20 : 18;
            lyricsToggleTile.setBackground(UiKit.rippleTonalBg(
                    this, lyricsOn ? UiKit.PRIMARY_CONTAINER : UiKit.SURFACE_CONTAINER, radius));
            lyricsTileTitleView.setTextColor(lyricsOn ? UiKit.ON_PRIMARY_CONTAINER : UiKit.ON_SURFACE);
            if (lyricsTileSubView != null) {
                lyricsTileSubView.setText(lyricsOn ? "已开启" : "已关闭");
                lyricsTileSubView.setTextColor(lyricsOn
                        ? Color.parseColor("#A7C4F0") : UiKit.ON_SURFACE_MUTED);
            }
        }

        // 3. Main-screen Floating Back mode toggle
        if (backToggleTile != null) {
            int radius = builtWideLayout ? 20 : 18;
            int bgFill;
            int titleCol;
            int subCol;
            int iconCol;
            String wideLabel;
            String portSub;
            if (backMode == LyricPrefs.BACK_MODE_AUTO) {
                bgFill = UiKit.SUCCESS_CONTAINER;
                titleCol = UiKit.ON_SUCCESS_CONTAINER;
                subCol = Color.parseColor("#8EDCB6");
                iconCol = UiKit.SUCCESS;
                wideLabel = "子应用";
                portSub = "子应用显示";
            } else if (backMode == LyricPrefs.BACK_MODE_ALWAYS) {
                bgFill = UiKit.TEAL_CONTAINER;
                titleCol = UiKit.ON_TEAL_CONTAINER;
                subCol = Color.parseColor("#8ED5F5");
                iconCol = UiKit.TEAL;
                wideLabel = "始终";
                portSub = "始终显示";
            } else {
                bgFill = UiKit.SURFACE_CONTAINER;
                titleCol = UiKit.ON_SURFACE_VARIANT;
                subCol = UiKit.ON_SURFACE_MUTED;
                iconCol = UiKit.ON_SURFACE_MUTED;
                wideLabel = "已关";
                portSub = "已关闭";
            }
            backToggleTile.setBackground(UiKit.rippleTonalBg(this, bgFill, radius));
            if (backArrowDrawable != null) {
                backArrowDrawable.setColor(iconCol);
            }
            if (builtWideLayout) {
                backTileTitleView.setText(wideLabel);
                backTileTitleView.setTextColor(titleCol);
            } else {
                backTileTitleView.setTextColor(titleCol);
                if (backTileSubView != null) {
                    backTileSubView.setText(portSub);
                    backTileSubView.setTextColor(subCol);
                }
                if (backTileIconView != null) {
                    int circleFill = backMode == LyricPrefs.BACK_MODE_OFF
                            ? UiKit.SURFACE_CONTAINER_HIGH
                            : Color.argb(46, Color.red(iconCol), Color.green(iconCol), Color.blue(iconCol));
                    backTileIconView.setBackground(UiKit.tonalBg(this, circleFill, 15));
                }
            }
        }

        // 4. Merged contextual Preview / Mount button
        if (displayActionBtn != null) {
            int radius = builtWideLayout ? 20 : 17;
            if (isCarDisplay) {
                boolean needMount = hasOverlay && (!oc.isAttached() || previewOn);
                displayActionBtn.setVisibility(needMount ? View.VISIBLE : View.GONE);
                displayActionBtn.setText("挂载车机");
                displayActionBtn.setTextColor(UiKit.ON_WARN_CONTAINER);
                displayActionBtn.setBackground(UiKit.rippleTonalBg(this, UiKit.WARN_CONTAINER, radius));
            } else {
                displayActionBtn.setVisibility(View.VISIBLE);
                displayActionBtn.setText(previewOn ? "预览中" : "预览");
                displayActionBtn.setTextColor(previewOn ? UiKit.ON_PRIMARY_CONTAINER : UiKit.ON_SURFACE_VARIANT);
                displayActionBtn.setBackground(UiKit.rippleTonalBg(
                        this, previewOn ? UiKit.PRIMARY_CONTAINER : UiKit.SURFACE_CONTAINER, radius));
            }
        }

        // 5. Conditional Permission Banner
        if (permBannerCard != null) {
            permBannerCard.setVisibility(anyMissingPerm ? View.VISIBLE : View.GONE);
            grantOverlayBtn.setVisibility(hasOverlay ? View.GONE : View.VISIBLE);
            grantNotifBtn.setVisibility(hasNotif ? View.GONE : View.VISIBLE);
            grantA11yBtn.setVisibility(needA11y ? View.VISIBLE : View.GONE);
            grantA11yBtn.setText(a11yEn ? "检查无障碍" : "无障碍");
        }

        // 6. Live Media Surface
        boolean hasTrack = lyricsEngine.hasActiveTrack();
        boolean playing = lyricsEngine.isCurrentlyPlaying();
        String primaryLine = lyricsEngine.getCurrentPrimaryLine();
        String srcStatus = lyricsEngine.getLyricSourceStatus();

        if (musicNoteDrawable != null) {
            musicNoteDrawable.setColor(hasTrack
                    ? (playing ? UiKit.SUCCESS : UiKit.WARN)
                    : UiKit.ON_SURFACE_MUTED);
        }

        if (hasTrack) {
            String titleLine = (playing ? "" : "已暂停 · ") + lyricsEngine.getTrackTitleArtist();
            if (srcStatus != null && !srcStatus.isEmpty() && !"等待播放".equals(srcStatus)) {
                titleLine = titleLine + "  ·  " + srcStatus;
            }
            mediaTrackView.setText(titleLine);
            mediaTrackView.setTextColor(UiKit.ON_SURFACE);
            mediaTrackView.setTypeface(UiKit.mediumTypeface());

            if (primaryLine != null && !primaryLine.isEmpty()) {
                mediaLyricView.setVisibility(View.VISIBLE);
                mediaLyricView.setText(primaryLine);
            } else {
                mediaLyricView.setVisibility(View.GONE);
            }
        } else {
            mediaTrackView.setText(builtWideLayout
                    ? "等待音乐播放 · AM / YTM 自动同步歌词"
                    : "暂无音乐播放 · 支持 AM / YTM");
            mediaTrackView.setTextColor(UiKit.ON_SURFACE_MUTED);
            mediaTrackView.setTypeface(android.graphics.Typeface.DEFAULT);
            mediaLyricView.setVisibility(View.GONE);
        }

        if (resumePlayBtn != null) {
            resumePlayBtn.setVisibility(lyricsEngine.isPausedTrack() ? View.VISIBLE : View.GONE);
        }

        if (switchSourceView != null) {
            switchSourceView.setEnabled(!switchingSource);
            if (switchSourceView instanceof TextView) {
                TextView tv = (TextView) switchSourceView;
                tv.setText(switchingSource ? "换源中…" : "换词源");
                tv.setTextColor(hasTrack ? UiKit.ON_PRIMARY_CONTAINER : UiKit.ON_SURFACE_VARIANT);
                tv.setBackground(UiKit.rippleTonalBg(
                        this, hasTrack ? UiKit.PRIMARY_CONTAINER : UiKit.SURFACE_CONTAINER_HIGH, 14));
            } else if (swapSourceDrawable != null) {
                swapSourceDrawable.setColor(switchingSource
                        ? UiKit.ON_SURFACE_MUTED
                        : (hasTrack ? UiKit.PRIMARY : UiKit.ON_SURFACE_VARIANT));
            }
        }

        // 7. Keep Settings Sheet live-synced if currently open
        if (settingsSheet != null && settingsSheet.isShowing()) {
            settingsSheet.refreshState();
        }
    }

    // =========================================================================
    // DISPLAY & SAFE BOUNDS
    // =========================================================================

    private Rect computeSafeLaunchBounds() {
        int fullW = 0;
        int fullH = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            Rect b = getWindowManager().getMaximumWindowMetrics().getBounds();
            fullW = b.width();
            fullH = b.height();
        } else {
            Display d = getDisplay();
            if (d != null) {
                DisplayMetrics real = new DisplayMetrics();
                d.getRealMetrics(real);
                fullW = real.widthPixels;
                fullH = real.heightPixels;
            }
        }
        if (fullW <= 0 || fullH <= 0) return null;
        int left = lastInsetLeft;
        int top = lastInsetTop;
        int right = fullW - lastInsetRight;
        int bottom = fullH - lastInsetBottom;
        if (left == 0 && lastInsetRight == 0) {
            int appW = getResources().getDisplayMetrics().widthPixels;
            if (appW > 0 && appW < fullW) {
                left = fullW - appW;
            }
        }
        if (left == 0 && top == 0 && right == fullW && bottom == fullH) {
            return null;
        }
        if (right - left < 200 || bottom - top < 200) {
            return null;
        }
        return new Rect(left, top, right, bottom);
    }

    private int getCurrentDisplayId() {
        Display d = getDisplay();
        return d != null ? d.getDisplayId() : Display.DEFAULT_DISPLAY;
    }

    // =========================================================================
    // IN-APP UPDATER
    // =========================================================================

    private void dismissActiveUpdateDialog() {
        if (activeUpdateDialog != null) {
            try {
                if (activeUpdateDialog.isShowing()) {
                    activeUpdateDialog.dismiss();
                }
            } catch (Throwable ignored) {}
            activeUpdateDialog = null;
        }
    }

    private void openUrlExternal(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开浏览器: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void startCheckUpdate() {
        if (checkingUpdate) return;
        checkingUpdate = true;
        if (settingsSheet != null) settingsSheet.refreshState();
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final AppUpdater.ReleaseInfo info = AppUpdater.checkLatestRelease(MainActivity.this);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            checkingUpdate = false;
                            if (isFinishing() || isDestroyed()) return;
                            if (settingsSheet != null) settingsSheet.refreshState();
                            handleCheckUpdateResult(info);
                        }
                    });
                } catch (final Throwable t) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            checkingUpdate = false;
                            if (isFinishing() || isDestroyed()) return;
                            if (settingsSheet != null) settingsSheet.refreshState();
                            Toast.makeText(MainActivity.this,
                                    "检查更新失败: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        });
    }

    private void handleCheckUpdateResult(final AppUpdater.ReleaseInfo info) {
        String curVer = AppUpdater.getCurrentVersionName(this);
        if (!info.hasUpdate) {
            Toast.makeText(this, "当前已是最新版本 (v" + curVer + ")", Toast.LENGTH_SHORT).show();
            return;
        }

        dismissActiveUpdateDialog();
        if (!info.packageMatched) {
            String msg = "当前版本: v" + curVer
                    + "\n最新版本: " + info.tagName
                    + "\n当前包名: " + getPackageName()
                    + "\n\n当前包名未匹配到官方 Release 中的安装包，无法直接覆盖升级，可打开 Release 页面查看或自行编译。";
            activeUpdateDialog = new AlertDialog.Builder(this)
                    .setTitle("发现新版本 " + info.tagName)
                    .setMessage(msg)
                    .setPositiveButton("打开发布页", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            openUrlExternal(info.htmlUrl);
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }

        StringBuilder msg = new StringBuilder();
        msg.append("当前版本: v").append(curVer)
                .append("\n最新版本: ").append(info.tagName)
                .append("\n安装包: ").append(info.apkName);
        if (info.apkSizeBytes > 0) {
            msg.append(" (").append(AppUpdater.formatBytes(info.apkSizeBytes)).append(")");
        }
        if (getCurrentDisplayId() != Display.DEFAULT_DISPLAY) {
            msg.append("\n\n提示：下载完成后系统安装确认弹窗可能会在手机端显示。");
        }
        if (info.releaseNotes != null && !info.releaseNotes.isEmpty()) {
            String notes = info.releaseNotes;
            if (notes.length() > 600) {
                notes = notes.substring(0, 600) + "\n…";
            }
            msg.append("\n\n更新说明：\n").append(notes);
        }

        activeUpdateDialog = new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + info.tagName)
                .setMessage(msg.toString())
                .setPositiveButton("立即更新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startDownloadAndInstall(info);
                    }
                })
                .setNeutralButton("浏览器打开", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openUrlExternal(info.htmlUrl);
                    }
                })
                .setNegativeButton("稍后", null)
                .show();
    }

    private void startDownloadAndInstall(final AppUpdater.ReleaseInfo info) {
        dismissActiveUpdateDialog();
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(16), dp(22), dp(8));

        final TextView progressText = new TextView(this);
        progressText.setText("正在连接 GitHub 下载 " + info.apkName + "…");
        progressText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        box.addView(progressText);

        final ProgressBar progressBar = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = dp(12);
        box.addView(progressBar, pbLp);

        activeUpdateDialog = new AlertDialog.Builder(this)
                .setTitle("正在下载 " + info.tagName)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        cancelled.set(true);
                    }
                })
                .show();

        final long[] lastUiUpdate = new long[]{0L};
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File apkFile = AppUpdater.downloadAndVerifyApk(
                            MainActivity.this, info, cancelled,
                            new AppUpdater.DownloadProgressListener() {
                                @Override
                                public void onProgress(final long downloaded, final long total) {
                                    long now = android.os.SystemClock.uptimeMillis();
                                    if (now - lastUiUpdate[0] < 80 && downloaded < total) {
                                        return;
                                    }
                                    lastUiUpdate[0] = now;
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (isFinishing() || isDestroyed()) return;
                                            if (total > 0) {
                                                int pct = (int) Math.min(100L, (downloaded * 100L) / total);
                                                progressBar.setIndeterminate(false);
                                                progressBar.setProgress(pct);
                                                progressText.setText("已下载 " + AppUpdater.formatBytes(downloaded)
                                                        + " / " + AppUpdater.formatBytes(total) + " (" + pct + "%)");
                                            } else {
                                                progressText.setText("已下载 " + AppUpdater.formatBytes(downloaded));
                                            }
                                        }
                                    });
                                }
                            });
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            dismissActiveUpdateDialog();
                            triggerInstallWithPermissionCheck(apkFile);
                        }
                    });
                } catch (final Throwable t) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            dismissActiveUpdateDialog();
                            if (cancelled.get()) {
                                Toast.makeText(MainActivity.this, "已取消下载", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            activeUpdateDialog = new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("下载更新失败")
                                    .setMessage(t.getMessage() != null ? t.getMessage() : t.toString())
                                    .setPositiveButton("重试", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface dialog, int which) {
                                            startDownloadAndInstall(info);
                                        }
                                    })
                                    .setNeutralButton("浏览器下载", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface dialog, int which) {
                                            openUrlExternal(info.apkDownloadUrl);
                                        }
                                    })
                                    .setNegativeButton("关闭", null)
                                    .show();
                        }
                    });
                }
            }
        });
    }

    private void triggerInstallWithPermissionCheck(final File apkFile) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apkFile;
            dismissActiveUpdateDialog();
            activeUpdateDialog = new AlertDialog.Builder(this)
                    .setTitle("需要允许安装未知应用")
                    .setMessage("安装包已下载并校验通过。请先在系统设置中开启「允许来自此来源的应用」，返回本页后会自动继续安装。")
                    .setPositiveButton("去授权", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Throwable t) {
                                Toast.makeText(MainActivity.this, "请手动在应用信息中开启「安装未知应用」权限", Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            pendingInstallApk = null;
                        }
                    })
                    .show();
            return;
        }
        pendingInstallApk = null;
        commitApkInstall(apkFile);
    }

    private void commitApkInstall(final File apkFile) {
        Toast.makeText(this, "校验通过，正在调起系统安装…", Toast.LENGTH_SHORT).show();
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    AppUpdater.installApkViaSession(MainActivity.this, apkFile);
                } catch (final Throwable t) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            Toast.makeText(MainActivity.this,
                                    "调起安装失败: " + (t.getMessage() != null ? t.getMessage() : t.toString()),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void handleUpdateInstallResult(Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm;
            if (Build.VERSION.SDK_INT >= 33) {
                confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            } else {
                confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            }
            if (confirm != null) {
                try {
                    startActivity(confirm);
                } catch (Throwable t) {
                    Toast.makeText(this, "打开系统安装确认失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            AppUpdater.cleanupCachedUpdate(this);
            Toast.makeText(this, "升级安装成功", Toast.LENGTH_LONG).show();
        } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(this, "已取消更新安装", Toast.LENGTH_SHORT).show();
        } else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            dismissActiveUpdateDialog();
            activeUpdateDialog = new AlertDialog.Builder(this)
                    .setTitle("安装冲突")
                    .setMessage("签名或包状态冲突，无法直接覆盖安装。请确认当前为同一正式签名版本，或检查系统分身/多用户空间是否残留旧版。\n\n"
                            + (detail != null ? detail : ""))
                    .setPositiveButton("知道了", null)
                    .show();
        } else {
            Toast.makeText(this,
                    "更新安装失败 (" + status + "): " + (detail != null ? detail : "未知错误"),
                    Toast.LENGTH_LONG).show();
        }
    }

    // =========================================================================
    // APP GRID & LAUNCHING (Clean Borderless Modern Launcher Tiles)
    // =========================================================================

    private void updateGridColumns() {
        if (gridView == null) return;
        int widthDp = getScreenWidthDp();
        int cols = Math.max(4, Math.min(7, widthDp / 105));
        gridView.setNumColumns(cols);
    }

    private void loadAppsAsync() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                PackageManager pm = getPackageManager();
                Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> list = pm.queryIntentActivities(mainIntent, 0);
                String selfPkg = getPackageName();
                Set<String> seen = new HashSet<>();
                final List<AppItem> loaded = new ArrayList<>();
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (selfPkg.equals(pkg) || !seen.add(pkg)) continue;
                    CharSequence labelCs = ri.loadLabel(pm);
                    String label = labelCs != null ? labelCs.toString() : pkg;
                    Drawable icon = null;
                    try {
                        icon = ri.loadIcon(pm);
                    } catch (Throwable ignored) {}
                    loaded.add(new AppItem(label, pkg, ri.activityInfo.name, icon));
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        allApps.clear();
                        allApps.addAll(loaded);
                        sortAllApps();
                        applyFilter(searchBox != null && searchBox.getText() != null
                                ? searchBox.getText().toString() : "");
                    }
                });
            }
        });
    }

    private void sortAllApps() {
        final Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(allApps, new Comparator<AppItem>() {
            @Override
            public int compare(AppItem a, AppItem b) {
                boolean pa = pinnedPkgs.contains(a.packageName);
                boolean pb = pinnedPkgs.contains(b.packageName);
                if (pa != pb) return pa ? -1 : 1;
                return collator.compare(a.label, b.label);
            }
        });
    }

    private void applyFilter(String rawQuery) {
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        filteredApps.clear();
        for (AppItem item : allApps) {
            if (q.isEmpty()
                    || item.label.toLowerCase(Locale.ROOT).contains(q)
                    || item.packageName.toLowerCase(Locale.ROOT).contains(q)) {
                filteredApps.add(item);
            }
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void launchApp(AppItem item) {
        try {
            PackageManager pm = getPackageManager();
            Intent intent = pm.getLaunchIntentForPackage(item.packageName);
            if (intent == null) {
                intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_LAUNCHER);
                intent.setClassName(item.packageName, item.activityName);
            }
            int displayId = getCurrentDisplayId();
            if (launchMode == LAUNCH_MODE_SAME_TASK) {
                intent.setFlags(0);
                startActivity(intent);
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ActivityOptions opts = ActivityOptions.makeBasic();
                opts.setLaunchDisplayId(displayId);
                if (launchMode == LAUNCH_MODE_SAFE_BOUNDS && displayId != Display.DEFAULT_DISPLAY) {
                    Rect safe = computeSafeLaunchBounds();
                    if (safe != null) {
                        opts.setLaunchBounds(safe);
                    }
                }
                startActivity(intent, opts.toBundle());
            }
            if (displayId != Display.DEFAULT_DISPLAY) {
                backOverlay.onChildAppLaunched(displayId, item.packageName, this);
            }
        } catch (Throwable t) {
            Toast.makeText(this, "启动失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private class AppAdapter extends BaseAdapter {
        private final boolean wide;

        AppAdapter(boolean wide) {
            this.wide = wide;
        }

        @Override
        public int getCount() {
            return filteredApps.size();
        }

        @Override
        public Object getItem(int position) {
            return filteredApps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout cell;
            ImageView iconView;
            TextView labelView;
            if (convertView == null) {
                cell = new LinearLayout(MainActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(dp(6), dp(wide ? 10 : 12), dp(6), dp(wide ? 10 : 12));
                // Clean borderless Material 3 launcher cell — no boxy wireframes!
                cell.setBackground(UiKit.rippleTonalBg(MainActivity.this, Color.TRANSPARENT, 18));

                iconView = new ImageView(MainActivity.this);
                int iconSize = dp(wide ? 48 : 52);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
                iconLp.bottomMargin = dp(7);
                cell.addView(iconView, iconLp);

                labelView = new TextView(MainActivity.this);
                labelView.setTextColor(UiKit.ON_SURFACE);
                labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                labelView.setGravity(Gravity.CENTER);
                labelView.setSingleLine(true);
                labelView.setEllipsize(TextUtils.TruncateAt.END);
                labelView.setIncludeFontPadding(false);
                cell.addView(labelView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                cell = (LinearLayout) convertView;
                iconView = (ImageView) cell.getChildAt(0);
                labelView = (TextView) cell.getChildAt(1);
            }
            AppItem item = filteredApps.get(position);
            iconView.setImageDrawable(item.icon);
            if (pinnedPkgs.contains(item.packageName)) {
                SpannableString ss = new SpannableString("★ " + item.label);
                ss.setSpan(new ForegroundColorSpan(UiKit.PIN_GOLD), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                labelView.setText(ss);
            } else {
                labelView.setText(item.label);
            }
            return cell;
        }
    }
}
