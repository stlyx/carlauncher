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
import android.graphics.Typeface;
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

public class MainActivity extends Activity implements LyricsEngine.UiListener {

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
    private LinearLayout rootLayout;
    private AppAdapter adapter;
    private GridView gridView;
    private EditText searchBox;
    private ImageView clearSearchBtn;

    // Header & primary control views
    private TextView displayStatusChip;
    private TextView modeBtn;
    private TextView lyricPanelBtn;
    private TextView backModeTopBtn;
    private TextView checkUpdateBtn;
    private TextView phonePreviewBtn;
    private TextView inlineMountBtn;

    // Permission alert banner
    private LinearLayout permAlertCard;
    private TextView grantOverlayBtn;
    private TextView grantNotifBtn;
    private TextView grantA11yBtn;

    // Live media strip views
    private UiKit.MusicNoteDrawable musicNoteDrawable;
    private TextView mediaTrackView;
    private TextView mediaLyricView;
    private TextView sourceBadgeView;
    private TextView switchSourceBtn;

    // Collapsible settings drawer views
    private View lyricSettingsContainer;
    private TextView lyricPermDiagView;
    private TextView toggleEnableBtn;
    private TextView toggleScopeBtn;
    private TextView sourcePrefBtn;
    private TextView posBtn;
    private TextView bgBtn;
    private TextView posResetBtn;
    private TextView linesBtn;
    private TextView fontBtn;
    private TextView offsetLabelView;

    // Persistent UI state across responsive rebuilds
    private File pendingInstallApk;
    private AlertDialog activeUpdateDialog;
    private int launchMode = LAUNCH_MODE_NEW_TASK;
    private boolean lyricPanelVisible = false;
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
            getWindow().setStatusBarColor(UiKit.BG_ROOT);
            getWindow().setNavigationBarColor(UiKit.BG_ROOT);
        }
        lyricsEngine = LyricsEngine.getInstance(getApplicationContext());
        backOverlay = BackOverlayController.getInstance(getApplicationContext());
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
        rebuildIfLayoutChanged();
        postUpdateCarSafeInsets();
        updateGridColumns();
        updateAllUi();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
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

    private boolean isWideLayout() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenWidthDp > 0) {
            return cfg.screenWidthDp >= 600;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.density > 0f && (dm.widthPixels / dm.density) >= 600f;
    }

    private int getScreenWidthDp() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenWidthDp > 0) return cfg.screenWidthDp;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.density > 0f ? Math.round(dm.widthPixels / dm.density) : 360;
    }

    private int getScreenHeightDp() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenHeightDp > 0) return cfg.screenHeightDp;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.density > 0f ? Math.round(dm.heightPixels / dm.density) : 640;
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
    // UI CONSTRUCTION (RESPONSIVE CAR LANDSCAPE + PHONE PORTRAIT)
    // =========================================================================

    private void buildUi(String initialQuery) {
        final boolean wide = isWideLayout();
        builtWideLayout = wide;
        builtDensityDpi = getResources().getDisplayMetrics().densityDpi;

        final LinearLayout root = new LinearLayout(this);
        rootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG_ROOT);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);

        final int padH = dp(wide ? 14 : 12);
        final int padTop = dp(wide ? 8 : 10);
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

        createSharedControls(wide);

        if (wide) {
            buildWideHeader(root, initialQuery);
            buildPermAlertBanner(root, true);
            buildMediaStrip(root, true);
            buildSettingsDrawer(root, true);
        } else {
            buildPortraitHeader(root);
            buildPermAlertBanner(root, false);
            buildMediaStrip(root, false);
            buildSettingsDrawer(root, false);
            buildPortraitSearchBar(root, initialQuery);
        }

        buildAppGrid(root, wide);

        setContentView(root);
        root.requestApplyInsets();
        updateGridColumns();
    }

    private void createSharedControls(final boolean wide) {
        displayStatusChip = UiKit.makePill(this, "", UiKit.STYLE_GHOST, 11, 9, 13, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSettingsPanel();
            }
        });

        lyricPanelBtn = UiKit.makePill(this, "", UiKit.STYLE_PRIMARY_OFF, wide ? 12 : 11,
                wide ? 10 : 4, 10, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        toggleSettingsPanel();
                    }
                });

        backModeTopBtn = UiKit.makePill(this, "", UiKit.STYLE_SUCCESS, wide ? 12 : 11,
                wide ? 10 : 4, 10, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        cycleBackButtonMode();
                    }
                });

        modeBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, wide ? 12 : 11,
                wide ? 10 : 4, 10, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        cycleLaunchMode();
                    }
                });

        checkUpdateBtn = UiKit.makePill(this, checkingUpdate ? "检查中…" : "更新",
                UiKit.STYLE_GHOST, wide ? 12 : 11, wide ? 10 : 9, 10, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startCheckUpdate();
                    }
                });
        checkUpdateBtn.setEnabled(!checkingUpdate);

        phonePreviewBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, 11,
                wide ? 9 : 4, wide ? 8 : 10, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        togglePhonePreview();
                    }
                });

        inlineMountBtn = UiKit.makePill(this, "重挂载", UiKit.STYLE_WARN, 11,
                wide ? 9 : 4, wide ? 8 : 10, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        remountCurrentDisplay();
                    }
                });

        grantOverlayBtn = UiKit.makePill(this, "1.悬浮窗", UiKit.STYLE_WARN, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlayPermissionSettings();
            }
        });

        grantNotifBtn = UiKit.makePill(this, "2.通知读取", UiKit.STYLE_WARN, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNotificationPermissionSettings();
            }
        });

        grantA11yBtn = UiKit.makePill(this, "3.无障碍", UiKit.STYLE_WARN, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAccessibilitySettings();
            }
        });

        switchSourceBtn = UiKit.makePill(this, switchingSource ? "换源中…" : "换词源",
                UiKit.STYLE_NEUTRAL, 11, 9, 8, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        triggerSwitchLyricSource();
                    }
                });
        switchSourceBtn.setEnabled(!switchingSource);
    }

    private View buildSearchBoxView(String initialQuery, int heightPx, String hint) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(UiKit.cardBg(this, UiKit.BG_SURFACE, UiKit.BORDER_SUBTLE, 10));
        box.setPadding(dp(10), 0, dp(6), 0);

        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageDrawable(new UiKit.SearchIconDrawable(UiKit.TEXT_MUTED, dp(15)));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        iconLp.rightMargin = dp(7);
        box.addView(searchIcon, iconLp);

        searchBox = new EditText(this);
        searchBox.setHint(hint);
        searchBox.setHintTextColor(UiKit.TEXT_MUTED);
        searchBox.setTextColor(UiKit.TEXT_PRIMARY);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        searchBox.setSingleLine(true);
        searchBox.setIncludeFontPadding(false);
        searchBox.setBackground(null);
        searchBox.setPadding(0, 0, dp(4), 0);
        if (initialQuery != null && !initialQuery.isEmpty()) {
            searchBox.setText(initialQuery);
            searchBox.setSelection(initialQuery.length());
        }
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        box.addView(searchBox, editLp);

        clearSearchBtn = new ImageView(this);
        clearSearchBtn.setImageDrawable(new UiKit.ClearIconDrawable(UiKit.TEXT_SECONDARY, dp(14)));
        clearSearchBtn.setScaleType(ImageView.ScaleType.CENTER);
        clearSearchBtn.setBackground(UiKit.rippleCardBg(this, Color.TRANSPARENT, 0, 12));
        clearSearchBtn.setContentDescription("清空搜索");
        clearSearchBtn.setVisibility((initialQuery != null && !initialQuery.isEmpty()) ? View.VISIBLE : View.GONE);
        clearSearchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchBox.setText("");
            }
        });
        box.addView(clearSearchBtn, new LinearLayout.LayoutParams(dp(26), dp(26)));

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String text = s == null ? "" : s.toString();
                clearSearchBtn.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilter(text);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        box.setMinimumHeight(heightPx);
        return box;
    }

    private ImageView buildRefreshIconButton(int sizePx) {
        ImageView btn = new ImageView(this);
        btn.setImageDrawable(new UiKit.RefreshIconDrawable(Color.parseColor("#CBD5E1"), dp(16)));
        btn.setScaleType(ImageView.ScaleType.CENTER);
        btn.setBackground(UiKit.rippleCardBg(this, Color.parseColor("#171E2C"), Color.parseColor("#283348"), 10));
        btn.setContentDescription("刷新应用与悬浮状态");
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadAppsAsync();
                lyricsEngine.onSettingsChanged(MainActivity.this);
                backOverlay.onSettingsChanged(MainActivity.this);
                Toast.makeText(MainActivity.this, "已刷新应用列表与悬浮状态", Toast.LENGTH_SHORT).show();
            }
        });
        btn.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return btn;
    }

    /**
     * Wide (Car Landscape >= 600dp): Single unified cockpit toolbar combining
     * Brand + Status Badge + Inline Search + Right Action Cluster.
     */
    private void buildWideHeader(LinearLayout root, String initialQuery) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        barLp.bottomMargin = dp(6);
        root.addView(bar, barLp);

        // Brand title
        TextView titleView = new TextView(this);
        titleView.setText(getTitle());
        titleView.setTextColor(UiKit.TEXT_PRIMARY);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleView.setSingleLine(true);
        titleView.setIncludeFontPadding(false);
        bar.addView(titleView);

        // Version tag on roomy landscape widths
        if (getScreenWidthDp() >= 740) {
            TextView verView = new TextView(this);
            verView.setText("v" + AppUpdater.getCurrentVersionName(this));
            verView.setTextColor(UiKit.TEXT_MUTED);
            verView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            verView.setSingleLine(true);
            verView.setIncludeFontPadding(false);
            LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            verLp.leftMargin = dp(5);
            bar.addView(verView, verLp);
        }

        // Display & readiness chip
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
        chipLp.leftMargin = dp(8);
        bar.addView(displayStatusChip, chipLp);

        // Inline search bar filling middle space
        View searchView = buildSearchBoxView(initialQuery, dp(34), "搜索应用或包名 · 长按置顶");
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        searchLp.leftMargin = dp(10);
        searchLp.rightMargin = dp(10);
        bar.addView(searchView, searchLp);

        // Right control cluster
        int h = dp(34);
        int gap = dp(6);

        bar.addView(backModeTopBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h));

        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h);
        modeLp.leftMargin = gap;
        bar.addView(modeBtn, modeLp);

        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h);
        settingsLp.leftMargin = gap;
        bar.addView(lyricPanelBtn, settingsLp);

        ImageView refreshBtn = buildRefreshIconButton(h);
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(h, h);
        refLp.leftMargin = gap;
        bar.addView(refreshBtn, refLp);

        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h);
        updLp.leftMargin = gap;
        bar.addView(checkUpdateBtn, updLp);
    }

    /**
     * Narrow (Phone Portrait < 600dp): Clean Brand/Utility row + symmetrical
     * 4-column quick-control row with ZERO horizontal scrolling.
     */
    private void buildPortraitHeader(LinearLayout root) {
        // Row 1: Brand + Version + Display Chip + Refresh + Update
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        topLp.bottomMargin = dp(8);
        root.addView(topRow, topLp);

        TextView titleView = new TextView(this);
        titleView.setText(getTitle());
        titleView.setTextColor(UiKit.TEXT_PRIMARY);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleView.setSingleLine(true);
        titleView.setIncludeFontPadding(false);
        topRow.addView(titleView);

        TextView verView = new TextView(this);
        verView.setText("v" + AppUpdater.getCurrentVersionName(this));
        verView.setTextColor(UiKit.TEXT_MUTED);
        verView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        verView.setSingleLine(true);
        verView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        verLp.leftMargin = dp(5);
        topRow.addView(verView, verLp);

        View spacer = new View(this);
        topRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        int utilH = dp(30);
        topRow.addView(displayStatusChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));

        ImageView refreshBtn = buildRefreshIconButton(utilH);
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(utilH, utilH);
        refLp.leftMargin = dp(6);
        topRow.addView(refreshBtn, refLp);

        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, utilH);
        updLp.leftMargin = dp(6);
        topRow.addView(checkUpdateBtn, updLp);

        // Row 2: 4 equal-weight primary action pills (zero horizontal scroll)
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        actionLp.bottomMargin = dp(8);
        root.addView(actionRow, actionLp);

        int btnH = dp(36);
        int gap = dp(6);

        actionRow.addView(lyricPanelBtn, new LinearLayout.LayoutParams(0, btnH, 1f));

        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, btnH, 1f);
        lp2.leftMargin = gap;
        actionRow.addView(backModeTopBtn, lp2);

        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, btnH, 1f);
        lp3.leftMargin = gap;
        actionRow.addView(modeBtn, lp3);

        // 4th slot: phone preview on phone display, or quick remount if on narrow car window
        LinearLayout.LayoutParams lp4 = new LinearLayout.LayoutParams(0, btnH, 1f);
        lp4.leftMargin = gap;
        actionRow.addView(phonePreviewBtn, lp4);

        LinearLayout.LayoutParams lp4Alt = new LinearLayout.LayoutParams(0, btnH, 1f);
        lp4Alt.leftMargin = gap;
        inlineMountBtn.setVisibility(View.GONE);
        actionRow.addView(inlineMountBtn, lp4Alt);
    }

    /**
     * Conditional permission alert strip: automatically disappears once all
     * required permissions are granted. Uses FlowLayout so it never scrolls horizontally.
     */
    private void buildPermAlertBanner(LinearLayout root, boolean wide) {
        permAlertCard = new LinearLayout(this);
        permAlertCard.setOrientation(LinearLayout.VERTICAL);
        permAlertCard.setBackground(UiKit.cardBg(this, Color.parseColor("#241910"), Color.parseColor("#8A4412"), 10));
        permAlertCard.setPadding(dp(10), dp(6), dp(10), dp(6));
        permAlertCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(wide ? 6 : 8);
        root.addView(permAlertCard, cardLp);

        UiKit.FlowLayout flow = new UiKit.FlowLayout(this, 6, 6);
        permAlertCard.addView(flow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView label = new TextView(this);
        label.setText("待授权");
        label.setTextColor(Color.parseColor("#FCD34D"));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setIncludeFontPadding(false);
        label.setCompoundDrawablesRelative(new UiKit.DotDrawable(UiKit.DOT_AMBER, dp(7)), null, null, null);
        label.setCompoundDrawablePadding(dp(5));
        flow.addView(label, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));

        flow.addView(grantOverlayBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));
        flow.addView(grantNotifBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));
        flow.addView(grantA11yBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));
    }

    /**
     * Live Media & Lyrics strip: single sleek line in car landscape, compact 1-2 line card in portrait.
     */
    private void buildMediaStrip(LinearLayout root, boolean wide) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (wide) {
            card.setGravity(Gravity.CENTER_VERTICAL);
        }
        card.setBackground(UiKit.cardBg(this, UiKit.BG_SURFACE, UiKit.BORDER_SUBTLE, 10));
        card.setPadding(dp(10), dp(wide ? 5 : 7), dp(10), dp(wide ? 5 : 7));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(wide ? 6 : 8);
        root.addView(card, cardLp);

        musicNoteDrawable = new UiKit.MusicNoteDrawable(UiKit.DOT_MUTED, dp(15));
        ImageView musicIcon = new ImageView(this);
        musicIcon.setImageDrawable(musicNoteDrawable);

        mediaTrackView = new TextView(this);
        mediaTrackView.setTextColor(UiKit.TEXT_PRIMARY);
        mediaTrackView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mediaTrackView.setSingleLine(true);
        mediaTrackView.setEllipsize(TextUtils.TruncateAt.END);
        mediaTrackView.setIncludeFontPadding(false);

        mediaLyricView = new TextView(this);
        mediaLyricView.setTextColor(UiKit.TEXT_LYRIC);
        mediaLyricView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mediaLyricView.setSingleLine(true);
        mediaLyricView.setEllipsize(TextUtils.TruncateAt.END);
        mediaLyricView.setIncludeFontPadding(false);

        sourceBadgeView = new TextView(this);
        sourceBadgeView.setTextColor(Color.parseColor("#9DB5D8"));
        sourceBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        sourceBadgeView.setSingleLine(true);
        sourceBadgeView.setEllipsize(TextUtils.TruncateAt.END);
        sourceBadgeView.setGravity(Gravity.CENTER);
        sourceBadgeView.setIncludeFontPadding(false);
        sourceBadgeView.setPadding(dp(7), 0, dp(7), 0);
        sourceBadgeView.setBackground(UiKit.cardBg(this, Color.parseColor("#1D2638"), Color.parseColor("#2E3D58"), 6));
        sourceBadgeView.setMaxWidth(dp(120));

        if (wide) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(15), dp(15));
            iconLp.rightMargin = dp(7);
            card.addView(musicIcon, iconLp);

            LinearLayout infoRow = new LinearLayout(this);
            infoRow.setOrientation(LinearLayout.HORIZONTAL);
            infoRow.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(infoRow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            mediaTrackView.setMaxWidth(dp(getScreenWidthDp() >= 900 ? 290 : 210));
            infoRow.addView(mediaTrackView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams lyricLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lyricLp.leftMargin = dp(8);
            infoRow.addView(mediaLyricView, lyricLp);

            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(24));
            badgeLp.leftMargin = dp(8);
            card.addView(sourceBadgeView, badgeLp);

            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            swLp.leftMargin = dp(6);
            card.addView(switchSourceBtn, swLp);

            LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            prevLp.leftMargin = dp(6);
            card.addView(phonePreviewBtn, prevLp);

            LinearLayout.LayoutParams mntLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            mntLp.leftMargin = dp(6);
            card.addView(inlineMountBtn, mntLp);
        } else {
            LinearLayout topLine = new LinearLayout(this);
            topLine.setOrientation(LinearLayout.HORIZONTAL);
            topLine.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(topLine, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(15), dp(15));
            iconLp.rightMargin = dp(6);
            topLine.addView(musicIcon, iconLp);

            topLine.addView(mediaTrackView, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(23));
            badgeLp.leftMargin = dp(6);
            topLine.addView(sourceBadgeView, badgeLp);

            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            swLp.leftMargin = dp(6);
            topLine.addView(switchSourceBtn, swLp);

            LinearLayout.LayoutParams lyricLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lyricLp.topMargin = dp(4);
            lyricLp.leftMargin = dp(21);
            card.addView(mediaLyricView, lyricLp);
        }
    }

    /**
     * Collapsible Settings Drawer: logically grouped with segmented controls
     * and FlowLayout wrapping (zero horizontal scroll in both modes).
     */
    private void buildSettingsDrawer(LinearLayout root, boolean wide) {
        int maxDrawerH = dp(wide ? Math.max(150, Math.min(220, getScreenHeightDp() / 2)) : 340);
        UiKit.MaxHeightScrollView scroll = new UiKit.MaxHeightScrollView(this, maxDrawerH);
        scroll.setVisibility(lyricPanelVisible ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.bottomMargin = dp(wide ? 6 : 8);
        root.addView(scroll, scrollLp);
        lyricSettingsContainer = scroll;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.cardBg(this, UiKit.BG_PANEL, UiKit.BORDER_PANEL, 12));
        card.setPadding(dp(10), dp(8), dp(10), dp(8));
        scroll.addView(card, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1. Diagnostics readout + Maintenance buttons
        lyricPermDiagView = new TextView(this);
        lyricPermDiagView.setTextColor(Color.parseColor("#8CA6CC"));
        lyricPermDiagView.setTextSize(TypedValue.COMPLEX_UNIT_SP, wide ? 11.5f : 11f);
        lyricPermDiagView.setIncludeFontPadding(false);
        if (wide) {
            lyricPermDiagView.setSingleLine(true);
            lyricPermDiagView.setEllipsize(TextUtils.TruncateAt.END);
        } else {
            lyricPermDiagView.setMaxLines(2);
            lyricPermDiagView.setEllipsize(TextUtils.TruncateAt.END);
        }

        TextView drawerMountBtn = UiKit.makePill(this, "挂载当前屏", UiKit.STYLE_GHOST, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                remountCurrentDisplay();
            }
        });
        TextView backResetPosBtn = UiKit.makePill(this, "复位返回键", UiKit.STYLE_GHOST, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                backOverlay.resetPosition(MainActivity.this);
                Toast.makeText(MainActivity.this, "已复位左上角返回键位置", Toast.LENGTH_SHORT).show();
            }
        });
        TextView clearCacheBtn = UiKit.makePill(this, "清歌词缓存", UiKit.STYLE_DANGER, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lyricsEngine.clearLyricCache();
                Toast.makeText(MainActivity.this, "已清空歌词缓存并重新匹配", Toast.LENGTH_SHORT).show();
            }
        });

        // Core toggles
        toggleEnableBtn = UiKit.makePill(this, "", UiKit.STYLE_SUCCESS, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setEnabled(MainActivity.this, !LyricPrefs.isEnabled(MainActivity.this));
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateAllUi();
            }
        });
        toggleScopeBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setOnlyAppleAndYt(MainActivity.this, !LyricPrefs.isOnlyAppleAndYt(MainActivity.this));
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateAllUi();
            }
        });
        sourcePrefBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = LyricPrefs.getPreferredSource(MainActivity.this);
                int next = (cur == LyricPrefs.SOURCE_NETEASE_FIRST)
                        ? LyricPrefs.SOURCE_LRCLIB_FIRST : LyricPrefs.SOURCE_NETEASE_FIRST;
                LyricPrefs.setPreferredSource(MainActivity.this, next);
                lyricsEngine.refetchCurrentWithPreferredSource();
                updateAllUi();
                Toast.makeText(MainActivity.this,
                        next == LyricPrefs.SOURCE_NETEASE_FIRST ? "默认词源: 网易云优先" : "默认词源: LRCLIB 优先",
                        Toast.LENGTH_SHORT).show();
            }
        });
        linesBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setTwoLines(MainActivity.this, !LyricPrefs.isTwoLines(MainActivity.this));
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateAllUi();
            }
        });
        posBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = (LyricPrefs.getPosition(MainActivity.this) + 1) % 3;
                LyricPrefs.setPosition(MainActivity.this, next);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateAllUi();
            }
        });
        bgBtn = UiKit.makePill(this, "", UiKit.STYLE_NEUTRAL, 11, 9, 8, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = LyricPrefs.getBgAlphaPct(MainActivity.this);
                int next = (cur > 55) ? 0 : (cur <= 0 ? 45 : 76);
                LyricPrefs.setBgAlphaPct(MainActivity.this, next);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateAllUi();
            }
        });

        int segH = dp(30);

        // Segmented Font Stepper: [ A- | 26sp | A+ ]
        LinearLayout fontStepper = UiKit.makeSegmentedContainer(this, segH);
        TextView fontMinus = UiKit.makeSegmentButton(this, "字-", UiKit.TEXT_PRIMARY, 11, 34, 8, true, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setFontSizeSp(MainActivity.this, LyricPrefs.getFontSizeSp(MainActivity.this) - 2);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        fontBtn = UiKit.makeSegmentButton(this, "", UiKit.TEXT_LYRIC, 11, 46, 8, false, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int cur = LyricPrefs.getFontSizeSp(MainActivity.this);
                        int[] presets = new int[]{18, 24, 30, 36, 42, 48};
                        int next = presets[0];
                        for (int p : presets) {
                            if (p > cur) {
                                next = p;
                                break;
                            }
                        }
                        LyricPrefs.setFontSizeSp(MainActivity.this, next);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        TextView fontPlus = UiKit.makeSegmentButton(this, "字+", UiKit.TEXT_PRIMARY, 11, 34, 8, false, true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setFontSizeSp(MainActivity.this, LyricPrefs.getFontSizeSp(MainActivity.this) + 2);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        fontStepper.addView(fontMinus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fontStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
        fontStepper.addView(fontBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fontStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
        fontStepper.addView(fontPlus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Segmented Time Sync Stepper: [ -0.2s | 0.0s | +0.2s ]
        LinearLayout syncStepper = UiKit.makeSegmentedContainer(this, segH);
        TextView offsetMinus = UiKit.makeSegmentButton(this, "-0.2s", UiKit.TEXT_PRIMARY, 11, 44, 7, true, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setOffsetMs(MainActivity.this, LyricPrefs.getOffsetMs(MainActivity.this) - 200);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        offsetLabelView = UiKit.makeSegmentButton(this, "", UiKit.TEXT_LYRIC, 11, 56, 7, false, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setOffsetMs(MainActivity.this, 0);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        TextView offsetPlus = UiKit.makeSegmentButton(this, "+0.2s", UiKit.TEXT_PRIMARY, 11, 44, 7, false, true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setOffsetMs(MainActivity.this, LyricPrefs.getOffsetMs(MainActivity.this) + 200);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        syncStepper.addView(offsetMinus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        syncStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
        syncStepper.addView(offsetLabelView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        syncStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
        syncStepper.addView(offsetPlus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Segmented Position Nudge: [ ↑ | ↓ | ← | → | 复位 X:0 Y:8 ]
        LinearLayout posStepper = UiKit.makeSegmentedContainer(this, segH);
        TextView yMinus = UiKit.makeSegmentButton(this, "↑", UiKit.TEXT_PRIMARY, 13, 34, 8, true, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int delta = LyricPrefs.getPosition(MainActivity.this) == LyricPrefs.POS_BOTTOM ? 10 : -10;
                        LyricPrefs.setYOffsetDp(MainActivity.this, LyricPrefs.getYOffsetDp(MainActivity.this) + delta);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        TextView yPlus = UiKit.makeSegmentButton(this, "↓", UiKit.TEXT_PRIMARY, 13, 34, 8, false, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int delta = LyricPrefs.getPosition(MainActivity.this) == LyricPrefs.POS_BOTTOM ? -10 : 10;
                        LyricPrefs.setYOffsetDp(MainActivity.this, LyricPrefs.getYOffsetDp(MainActivity.this) + delta);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        TextView xMinus = UiKit.makeSegmentButton(this, "←", UiKit.TEXT_PRIMARY, 13, 34, 8, false, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setXOffsetDp(MainActivity.this, LyricPrefs.getXOffsetDp(MainActivity.this) - 20);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        TextView xPlus = UiKit.makeSegmentButton(this, "→", UiKit.TEXT_PRIMARY, 13, 34, 8, false, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setXOffsetDp(MainActivity.this, LyricPrefs.getXOffsetDp(MainActivity.this) + 20);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });
        posResetBtn = UiKit.makeSegmentButton(this, "", UiKit.TEXT_LYRIC, 11, 76, 8, false, true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setXOffsetDp(MainActivity.this, 0);
                        LyricPrefs.setYOffsetDp(MainActivity.this, 0);
                        lyricsEngine.onSettingsChanged(MainActivity.this);
                        updateAllUi();
                    }
                });

        if (wide) {
            posStepper.addView(yMinus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(yPlus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(xMinus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(xPlus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(posResetBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Wide Row 1: Diag summary (left) + Maintenance pills (right)
            LinearLayout diagRow = new LinearLayout(this);
            diagRow.setOrientation(LinearLayout.HORIZONTAL);
            diagRow.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(diagRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            diagRow.addView(lyricPermDiagView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams m1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            m1.leftMargin = dp(8);
            diagRow.addView(drawerMountBtn, m1);
            LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            m2.leftMargin = dp(6);
            diagRow.addView(backResetPosBtn, m2);
            LinearLayout.LayoutParams m3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            m3.leftMargin = dp(6);
            diagRow.addView(clearCacheBtn, m3);

            // Subtle divider
            View div = new View(this);
            div.setBackgroundColor(UiKit.BORDER_SUBTLE);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            divLp.topMargin = dp(7);
            divLp.bottomMargin = dp(7);
            card.addView(div, divLp);

            // Wide Row 2: Core toggles (FlowLayout, weight=1) + Font Stepper (right)
            LinearLayout row2 = new LinearLayout(this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(row2, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            UiKit.FlowLayout toggleFlow = new UiKit.FlowLayout(this, 6, 6);
            toggleFlow.addView(toggleEnableBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(toggleScopeBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(sourcePrefBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(linesBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(posBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(bgBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            row2.addView(toggleFlow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH);
            fLp.leftMargin = dp(8);
            row2.addView(fontStepper, fLp);

            // Wide Row 3: Position Nudge (left) + Time Sync (right)
            LinearLayout row3 = new LinearLayout(this);
            row3.setOrientation(LinearLayout.HORIZONTAL);
            row3.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams r3Lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            r3Lp.topMargin = dp(7);
            card.addView(row3, r3Lp);

            TextView posTag = makeSectionTag("微调");
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ptLp.rightMargin = dp(6);
            row3.addView(posTag, ptLp);
            row3.addView(posStepper, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));

            View flexGap = new View(this);
            row3.addView(flexGap, new LinearLayout.LayoutParams(0, 1, 1f));

            TextView syncTag = makeSectionTag("同步");
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stLp.leftMargin = dp(8);
            stLp.rightMargin = dp(6);
            row3.addView(syncTag, stLp);
            row3.addView(syncStepper, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
        } else {
            // Portrait: Swiss-grid aligned rows (ZERO horizontal scroll, zero ragged rows)
            card.addView(lyricPermDiagView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            View div = new View(this);
            div.setBackgroundColor(UiKit.BORDER_SUBTLE);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            divLp.topMargin = dp(6);
            divLp.bottomMargin = dp(7);
            card.addView(div, divLp);

            // Row 1: Core lyrics behavior pills
            UiKit.FlowLayout toggleFlow = new UiKit.FlowLayout(this, 6, 6);
            toggleFlow.addView(toggleEnableBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(toggleScopeBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(sourcePrefBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            toggleFlow.addView(linesBtn, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            card.addView(toggleFlow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Row 2: Position + Background (left) & Font Stepper (right)
            LinearLayout styleRow = new LinearLayout(this);
            styleRow.setOrientation(LinearLayout.HORIZONTAL);
            styleRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, segH);
            srLp.topMargin = dp(7);
            card.addView(styleRow, srLp);

            styleRow.addView(posBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH));
            LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH);
            bgLp.leftMargin = dp(6);
            styleRow.addView(bgBtn, bgLp);

            View styleSpacer = new View(this);
            styleRow.addView(styleSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

            LinearLayout.LayoutParams fontLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, segH);
            fontLp.leftMargin = dp(6);
            styleRow.addView(fontStepper, fontLp);

            // Row 3: Full-width position nudge bar
            posStepper.addView(yMinus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(yPlus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(xMinus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(xPlus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            posStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            posStepper.addView(posResetBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.5f));
            LinearLayout.LayoutParams posLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, segH);
            posLp.topMargin = dp(7);
            card.addView(posStepper, posLp);

            // Row 4: Full-width time sync row
            LinearLayout syncRow = new LinearLayout(this);
            syncRow.setOrientation(LinearLayout.HORIZONTAL);
            syncRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams syncRowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, segH);
            syncRowLp.topMargin = dp(7);
            card.addView(syncRow, syncRowLp);

            TextView syncTag = makeSectionTag("歌词同步");
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stLp.rightMargin = dp(8);
            syncRow.addView(syncTag, stLp);

            // Make sync stepper segments fill remaining width cleanly
            syncStepper.removeAllViews();
            syncStepper.addView(offsetMinus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            syncStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            syncStepper.addView(offsetLabelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.3f));
            syncStepper.addView(UiKit.makeVerticalDivider(this, dp(16)));
            syncStepper.addView(offsetPlus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            syncRow.addView(syncStepper, new LinearLayout.LayoutParams(0, segH, 1f));

            // Row 5: 3 equal-width maintenance actions
            LinearLayout maintRow = new LinearLayout(this);
            maintRow.setOrientation(LinearLayout.HORIZONTAL);
            maintRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mfLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
            mfLp.topMargin = dp(7);
            card.addView(maintRow, mfLp);

            maintRow.addView(drawerMountBtn, new LinearLayout.LayoutParams(0, dp(30), 1f));
            LinearLayout.LayoutParams mr2 = new LinearLayout.LayoutParams(0, dp(30), 1f);
            mr2.leftMargin = dp(6);
            maintRow.addView(backResetPosBtn, mr2);
            LinearLayout.LayoutParams mr3 = new LinearLayout.LayoutParams(0, dp(30), 1f);
            mr3.leftMargin = dp(6);
            maintRow.addView(clearCacheBtn, mr3);
        }
    }

    private TextView makeSectionTag(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(UiKit.TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private void buildPortraitSearchBar(LinearLayout root, String initialQuery) {
        View searchView = buildSearchBoxView(initialQuery, dp(38), "搜索应用名或包名（长按图标置顶）");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        lp.bottomMargin = dp(8);
        root.addView(searchView, lp);
    }

    private void buildAppGrid(LinearLayout root, boolean wide) {
        gridView = new GridView(this);
        gridView.setVerticalSpacing(dp(wide ? 8 : 10));
        gridView.setHorizontalSpacing(dp(wide ? 8 : 10));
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
    // CONTROL ACTIONS & STATE UPDATES
    // =========================================================================

    private void toggleSettingsPanel() {
        lyricPanelVisible = !lyricPanelVisible;
        if (lyricSettingsContainer != null) {
            lyricSettingsContainer.setVisibility(lyricPanelVisible ? View.VISIBLE : View.GONE);
        }
        updateSettingsButtonStyle();
    }

    private void cycleBackButtonMode() {
        int cur = LyricPrefs.getBackButtonMode(this);
        int next = (cur + 1) % 3;
        LyricPrefs.setBackButtonMode(this, next);
        backOverlay.onSettingsChanged(this);
        updateAllUi();
        String msg;
        if (next == LyricPrefs.BACK_MODE_AUTO) {
            msg = "左上角返回键：打开子应用自动显示（单击返回，长按回 Car+助手，可拖动）";
        } else if (next == LyricPrefs.BACK_MODE_ALWAYS) {
            msg = "左上角返回键：始终显示（可直接拖动调整位置）";
        } else {
            msg = "左上角返回键：已关闭";
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void cycleLaunchMode() {
        launchMode = (launchMode + 1) % 3;
        savePrefs();
        updateModeButtonText();
        String msg;
        if (launchMode == LAUNCH_MODE_SAME_TASK) {
            msg = "已切为同栈启动（防弹回手机）";
        } else if (launchMode == LAUNCH_MODE_SAFE_BOUNDS) {
            Rect safe = computeSafeLaunchBounds();
            msg = safe != null
                    ? ("已切为避让栏启动（安全区 " + safe.left + "," + safe.top + "-" + safe.right + "," + safe.bottom + "）")
                    : "已切为避让栏启动（当前屏无侧栏边距）";
        } else {
            msg = "已切为同屏新任务启动";
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void togglePhonePreview() {
        OverlayController oc = lyricsEngine.getOverlayController();
        if (!oc.hasOverlayPermission()) {
            Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean nextPreview = !oc.isPhonePreviewMode();
        oc.setPhonePreviewMode(nextPreview, this);
        backOverlay.setPhonePreviewMode(nextPreview, this);
        updateAllUi();
    }

    private void remountCurrentDisplay() {
        OverlayController oc = lyricsEngine.getOverlayController();
        if (!oc.hasOverlayPermission()) {
            Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show();
            return;
        }
        Display d = getDisplay();
        if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
            oc.setPhonePreviewMode(false, this);
            oc.setCarDisplay(d, this);
            backOverlay.setPhonePreviewMode(false, this);
            backOverlay.setCarDisplay(d, this);
            Toast.makeText(this, "尝试挂载至车机屏 #" + d.getDisplayId(), Toast.LENGTH_SHORT).show();
        } else {
            oc.setPhonePreviewMode(true, this);
            backOverlay.setPhonePreviewMode(true, this);
            Toast.makeText(this, "当前在手机屏，已开启预览", Toast.LENGTH_SHORT).show();
        }
        updateAllUi();
    }

    private void triggerSwitchLyricSource() {
        if (switchSourceBtn == null) return;
        switchingSource = true;
        switchSourceBtn.setEnabled(false);
        switchSourceBtn.setText("换源中…");
        lyricsEngine.switchLyricSource(new LyricsEngine.SwitchCallback() {
            @Override
            public void onResult(boolean switched, String message) {
                switchingSource = false;
                if (isFinishing() || isDestroyed()) return;
                if (switchSourceBtn != null) {
                    switchSourceBtn.setEnabled(true);
                    switchSourceBtn.setText("换词源");
                }
                updateAllUi();
                if (message != null && !message.isEmpty()) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void openOverlayPermissionSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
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
        if (displayStatusChip == null) return;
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

        // 1. Display & readiness status chip
        String dispLabel = isCarDisplay ? ("车机 #" + displayId) : "手机屏";
        int chipStyle;
        int chipDot;
        if (anyMissingPerm) {
            chipStyle = UiKit.STYLE_WARN;
            chipDot = UiKit.DOT_AMBER;
        } else if (isCarDisplay) {
            if (oc.isAttached()) {
                chipStyle = UiKit.STYLE_SUCCESS;
                chipDot = UiKit.DOT_GREEN;
            } else {
                chipStyle = UiKit.STYLE_WARN;
                chipDot = UiKit.DOT_AMBER;
            }
        } else {
            chipStyle = oc.isPhonePreviewMode() ? UiKit.STYLE_SUCCESS : UiKit.STYLE_GHOST;
            chipDot = oc.isPhonePreviewMode() ? UiKit.DOT_GREEN : UiKit.DOT_BLUE;
        }
        displayStatusChip.setText(dispLabel);
        UiKit.applyPillStyle(this, displayStatusChip, chipStyle, 13, chipDot);

        // 2. Settings toggle button & Launch mode button
        updateSettingsButtonStyle();
        updateModeButtonText();

        // 3. Back button mode pill
        if (backMode == LyricPrefs.BACK_MODE_AUTO) {
            backModeTopBtn.setText(builtWideLayout ? "返回:子应用" : "返回·子应用");
            UiKit.applyPillStyle(this, backModeTopBtn, UiKit.STYLE_SUCCESS, 10,
                    builtWideLayout ? UiKit.DOT_GREEN : 0);
        } else if (backMode == LyricPrefs.BACK_MODE_ALWAYS) {
            backModeTopBtn.setText(builtWideLayout ? "返回:始终" : "返回·始终");
            UiKit.applyPillStyle(this, backModeTopBtn, UiKit.STYLE_TEAL, 10,
                    builtWideLayout ? UiKit.DOT_TEAL : 0);
        } else {
            backModeTopBtn.setText(builtWideLayout ? "返回:关" : "返回·关");
            UiKit.applyPillStyle(this, backModeTopBtn, UiKit.STYLE_NEUTRAL, 10, 0);
        }

        // 4. Contextual Phone Preview vs Inline Remount
        boolean previewOn = oc.isPhonePreviewMode();
        if (builtWideLayout) {
            // Car landscape: show preview only on phone or when active; show remount only if unmounted
            boolean showPreview = !isCarDisplay || previewOn;
            phonePreviewBtn.setVisibility(showPreview ? View.VISIBLE : View.GONE);
            phonePreviewBtn.setText(previewOn ? "关预览" : "手机预览");
            UiKit.applyPillStyle(this, phonePreviewBtn,
                    previewOn ? UiKit.STYLE_SUCCESS : UiKit.STYLE_NEUTRAL, 8,
                    previewOn ? UiKit.DOT_GREEN : 0);

            boolean showRemount = isCarDisplay && hasOverlay && !oc.isAttached();
            inlineMountBtn.setVisibility(showRemount ? View.VISIBLE : View.GONE);
        } else {
            // Portrait: 4th equal-weight button slot
            if (isCarDisplay) {
                phonePreviewBtn.setVisibility(View.GONE);
                inlineMountBtn.setVisibility(View.VISIBLE);
                inlineMountBtn.setText("挂载当前屏");
                UiKit.applyPillStyle(this, inlineMountBtn,
                        oc.isAttached() ? UiKit.STYLE_NEUTRAL : UiKit.STYLE_WARN, 10, 0);
            } else {
                inlineMountBtn.setVisibility(View.GONE);
                phonePreviewBtn.setVisibility(View.VISIBLE);
                phonePreviewBtn.setText(previewOn ? "关闭预览" : "手机预览");
                UiKit.applyPillStyle(this, phonePreviewBtn,
                        previewOn ? UiKit.STYLE_SUCCESS : UiKit.STYLE_NEUTRAL, 10, 0);
            }
        }

        // 5. Conditional Permission Alert Banner
        if (permAlertCard != null) {
            permAlertCard.setVisibility(anyMissingPerm ? View.VISIBLE : View.GONE);
            grantOverlayBtn.setVisibility(hasOverlay ? View.GONE : View.VISIBLE);
            grantNotifBtn.setVisibility(hasNotif ? View.GONE : View.VISIBLE);
            grantA11yBtn.setVisibility(needA11y ? View.VISIBLE : View.GONE);
            grantA11yBtn.setText(a11yEn ? "3.无障碍(检查)" : "3.无障碍");
        }

        // 6. Live Media & Lyrics Strip
        boolean hasTrack = lyricsEngine.hasActiveTrack();
        boolean playing = lyricsEngine.isCurrentlyPlaying();
        String primaryLine = lyricsEngine.getCurrentPrimaryLine();
        String srcStatus = lyricsEngine.getLyricSourceStatus();

        if (musicNoteDrawable != null) {
            musicNoteDrawable.setColor(hasTrack
                    ? (playing ? UiKit.DOT_GREEN : UiKit.DOT_AMBER)
                    : UiKit.DOT_MUTED);
        }

        if (hasTrack) {
            String prefix = playing ? "" : "已暂停 · ";
            mediaTrackView.setText(prefix + lyricsEngine.getTrackTitleArtist());
            mediaTrackView.setTextColor(UiKit.TEXT_PRIMARY);
            mediaTrackView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

            if (primaryLine != null && !primaryLine.isEmpty()) {
                mediaLyricView.setVisibility(View.VISIBLE);
                mediaLyricView.setText(builtWideLayout ? ("|  " + primaryLine) : primaryLine);
            } else {
                mediaLyricView.setVisibility(View.GONE);
            }

            if (srcStatus != null && !srcStatus.isEmpty() && !"等待播放".equals(srcStatus)) {
                sourceBadgeView.setVisibility(View.VISIBLE);
                sourceBadgeView.setText(srcStatus);
            } else {
                sourceBadgeView.setVisibility(View.GONE);
            }
        } else {
            mediaTrackView.setText(builtWideLayout
                    ? "等待播放音乐 · Apple Music / YT Music 自动同步悬浮歌词"
                    : "等待播放音乐 · 支持 AM / YTM 悬浮歌词");
            mediaTrackView.setTextColor(UiKit.TEXT_MUTED);
            mediaTrackView.setTypeface(Typeface.DEFAULT);
            mediaLyricView.setVisibility(View.GONE);
            sourceBadgeView.setVisibility(View.GONE);
        }

        if (builtWideLayout && mediaTrackView != null) {
            // Allow idle text to span full width without artificial clamp
            mediaTrackView.setMaxWidth(hasTrack && primaryLine != null && !primaryLine.isEmpty()
                    ? dp(getScreenWidthDp() >= 900 ? 300 : 215)
                    : Integer.MAX_VALUE);
        }

        if (switchSourceBtn != null) {
            switchSourceBtn.setText(switchingSource ? "换源中…" : "换词源");
            switchSourceBtn.setEnabled(!switchingSource);
            UiKit.applyPillStyle(this, switchSourceBtn,
                    hasTrack ? UiKit.STYLE_PRIMARY_OFF : UiKit.STYLE_GHOST, 8, 0);
        }

        // 7. Settings Drawer internals
        if (lyricPermDiagView != null) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            String permStr = "悬浮窗:" + (hasOverlay ? "✓" : "✗")
                    + " · 通知:" + (hasNotif ? (lyricsEngine.isListenerBound() ? "✓已连" : "✓") : "✗")
                    + " · " + backOverlay.getDiagShort()
                    + " · " + oc.getDiagSummary()
                    + " · " + dm.widthPixels + "x" + dm.heightPixels;
            lyricPermDiagView.setText(permStr);
        }

        boolean enabled = LyricPrefs.isEnabled(this);
        toggleEnableBtn.setText(enabled ? "歌词:开" : "歌词:关");
        UiKit.applyPillStyle(this, toggleEnableBtn,
                enabled ? UiKit.STYLE_SUCCESS : UiKit.STYLE_DANGER, 8,
                enabled ? UiKit.DOT_GREEN : UiKit.DOT_RED);

        boolean onlyAmYt = LyricPrefs.isOnlyAppleAndYt(this);
        toggleScopeBtn.setText(onlyAmYt ? "范围:AM/YTM" : "范围:全部音乐");

        int srcPref = LyricPrefs.getPreferredSource(this);
        sourcePrefBtn.setText(srcPref == LyricPrefs.SOURCE_LRCLIB_FIRST ? "优先:LRCLIB" : "优先:网易云");

        linesBtn.setText(LyricPrefs.isTwoLines(this) ? "双行歌词" : "单行歌词");

        int pos = LyricPrefs.getPosition(this);
        String posName = pos == LyricPrefs.POS_BOTTOM ? "底部" : (pos == LyricPrefs.POS_UPPER_MID ? "中上" : "顶部");
        posBtn.setText("位置:" + posName);

        int bgAlpha = LyricPrefs.getBgAlphaPct(this);
        String bgLabel = bgAlpha <= 0 ? "无" : (bgAlpha <= 55 ? "浅" : "深");
        bgBtn.setText("背景:" + bgLabel);
        UiKit.applyPillStyle(this, bgBtn,
                bgAlpha <= 0 ? UiKit.STYLE_TEAL : UiKit.STYLE_NEUTRAL, 8, 0);

        int xOff = LyricPrefs.getXOffsetDp(this);
        int yOff = LyricPrefs.getYOffsetDp(this);
        String xStr = (xOff > 0 ? "+" : "") + xOff;
        posResetBtn.setText("复位 X:" + xStr + " Y:" + yOff);

        fontBtn.setText(LyricPrefs.getFontSizeSp(this) + "sp");

        int offMs = LyricPrefs.getOffsetMs(this);
        String sign = offMs > 0 ? "+" : "";
        offsetLabelView.setText(sign + String.format(Locale.US, "%.1fs", offMs / 1000.0));
    }

    private void updateSettingsButtonStyle() {
        if (lyricPanelBtn == null) return;
        UiKit.applyPillStyle(this, lyricPanelBtn,
                lyricPanelVisible ? UiKit.STYLE_PRIMARY_ON : UiKit.STYLE_PRIMARY_OFF, 10, 0);
        int chevronColor = lyricPanelVisible ? Color.WHITE : Color.parseColor("#93C5FD");
        Drawable chevron = new UiKit.ChevronDrawable(chevronColor, dp(10), lyricPanelVisible);
        String label = lyricPanelVisible ? "收起设置" : "悬浮设置";
        lyricPanelBtn.setText(UiKit.textWithTrailingDrawable(label, chevron, dp(builtWideLayout ? 4 : 3)));
    }

    private void updateModeButtonText() {
        if (modeBtn == null) return;
        if (builtWideLayout) {
            if (launchMode == LAUNCH_MODE_SAME_TASK) {
                modeBtn.setText("同栈");
            } else if (launchMode == LAUNCH_MODE_SAFE_BOUNDS) {
                modeBtn.setText("避让栏");
            } else {
                modeBtn.setText("同屏");
            }
        } else {
            if (launchMode == LAUNCH_MODE_SAME_TASK) {
                modeBtn.setText("启动·同栈");
            } else if (launchMode == LAUNCH_MODE_SAFE_BOUNDS) {
                modeBtn.setText("避让栏");
            } else {
                modeBtn.setText("启动·同屏");
            }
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
        if (checkUpdateBtn == null || checkingUpdate) return;
        checkingUpdate = true;
        checkUpdateBtn.setEnabled(false);
        checkUpdateBtn.setText("检查中…");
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
                            if (checkUpdateBtn != null) {
                                checkUpdateBtn.setEnabled(true);
                                checkUpdateBtn.setText("更新");
                            }
                            handleCheckUpdateResult(info);
                        }
                    });
                } catch (final Throwable t) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            checkingUpdate = false;
                            if (isFinishing() || isDestroyed()) return;
                            if (checkUpdateBtn != null) {
                                checkUpdateBtn.setEnabled(true);
                                checkUpdateBtn.setText("更新");
                            }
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
                                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + getPackageName()));
                                startActivity(i);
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
    // APP GRID & LAUNCHING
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
                cell.setPadding(dp(6), dp(wide ? 8 : 10), dp(6), dp(wide ? 8 : 10));
                cell.setBackground(UiKit.rippleCardBg(
                        MainActivity.this, UiKit.BG_TILE, UiKit.BORDER_TILE, 13));

                iconView = new ImageView(MainActivity.this);
                int iconSize = dp(wide ? 44 : 48);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
                iconLp.bottomMargin = dp(5);
                cell.addView(iconView, iconLp);

                labelView = new TextView(MainActivity.this);
                labelView.setTextColor(UiKit.TEXT_PRIMARY);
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
                ss.setSpan(new ForegroundColorSpan(UiKit.TEXT_PIN), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                labelView.setText(ss);
            } else {
                labelView.setText(item.label);
            }
            return cell;
        }
    }
}
