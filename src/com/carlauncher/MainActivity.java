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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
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
    private TextView statusView;
    private EditText searchBox;
    private Button modeBtn;
    private Button lyricPanelBtn;
    private Button backModeTopBtn;
    private Button checkUpdateBtn;
    private File pendingInstallApk;
    private AlertDialog activeUpdateDialog;
    private int launchMode = LAUNCH_MODE_NEW_TASK;
    private boolean lyricPanelVisible = false;
    private int lastInsetLeft = 0;
    private int lastInsetTop = 0;
    private int lastInsetRight = 0;
    private int lastInsetBottom = 0;

    // Lyrics bar & settings UI
    private TextView lyricPermDiagView;
    private TextView lyricTrackPreviewView;
    private LinearLayout permButtonsRow;
    private LinearLayout lyricSettingsCard;
    private Button grantOverlayBtn;
    private Button grantNotifBtn;
    private Button grantA11yBtn;
    private Button phonePreviewBtn;
    private Button switchSourceBtn;
    private Button toggleEnableBtn;
    private Button toggleScopeBtn;
    private Button sourcePrefBtn;
    private Button posBtn;
    private Button bgBtn;
    private Button yMinusBtn;
    private Button yPlusBtn;
    private Button xMinusBtn;
    private Button xPlusBtn;
    private Button posResetBtn;
    private Button backResetPosBtn;
    private Button linesBtn;
    private Button fontMinusBtn;
    private Button fontBtn;
    private Button fontPlusBtn;
    private Button offsetMinusBtn;
    private Button offsetResetBtn;
    private Button offsetPlusBtn;
    private TextView offsetLabelView;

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
        lyricsEngine = LyricsEngine.getInstance(getApplicationContext());
        backOverlay = BackOverlayController.getInstance(getApplicationContext());
        loadPrefs();
        buildUi();
        captureDisplayAndAttach(getIntent());
        updateStatusText();
        updateLyricsUi();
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
        updateStatusText();
        updateLyricsUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        lyricsEngine.setUiListener(this);
        backOverlay.setOnStateChanged(new Runnable() {
            @Override
            public void run() {
                updateLyricsUi();
            }
        });
        CarBackAccessibilityService.setStateListener(new CarBackAccessibilityService.ServiceStateListener() {
            @Override
            public void onAccessibilityStateChanged() {
                updateLyricsUi();
            }
        });
        captureDisplayAndAttach(getIntent());
        backOverlay.onLauncherResumed(getCurrentDisplayId());
        postUpdateCarSafeInsets();
        updateStatusText();
        updateGridColumns();
        updateLyricsUi();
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
        postUpdateCarSafeInsets();
        updateStatusText();
        updateGridColumns();
        updateLyricsUi();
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
        updateLyricsUi();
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
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private Button makePillButton(String text, int bgColor, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(11), dp(4), dp(11), dp(4));
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setBackground(roundBg(bgColor, 10));
        b.setOnClickListener(listener);
        return b;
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

    private void buildUi() {
        final LinearLayout root = new LinearLayout(this);
        rootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#111318"));
        final int padH = dp(14);
        final int padTop = dp(12);
        final int padBottom = dp(8);
        root.setPadding(padH, padTop, padH, padBottom);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int insetLeft = 0;
                int insetTop = 0;
                int insetRight = 0;
                int insetBottom = 0;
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

        // 1. Header title + Action buttons (two clean rows so portrait phone buttons are never clipped)
        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#E8EAED"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = dp(8);
        root.addView(statusView, titleLp);

        HorizontalScrollView topBtnScroll = new HorizontalScrollView(this);
        topBtnScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBtnScroll.addView(topBar);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(8);
        root.addView(topBtnScroll, topLp);

        lyricPanelBtn = makePillButton("悬浮设置", Color.parseColor("#2E4A7D"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lyricPanelVisible = !lyricPanelVisible;
                lyricSettingsCard.setVisibility(lyricPanelVisible ? View.VISIBLE : View.GONE);
                lyricPanelBtn.setText(lyricPanelVisible ? "收起设置" : "悬浮设置");
            }
        });
        LinearLayout.LayoutParams btnLp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        topBar.addView(lyricPanelBtn, btnLp1);

        backModeTopBtn = makePillButton("", Color.parseColor("#2A5C48"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = LyricPrefs.getBackButtonMode(MainActivity.this);
                int next = (cur + 1) % 3;
                LyricPrefs.setBackButtonMode(MainActivity.this, next);
                backOverlay.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
                String msg;
                if (next == LyricPrefs.BACK_MODE_AUTO) {
                    msg = "左上角返回键：打开子应用自动显示（单击返回，长按回 Car+助手，可拖动）";
                } else if (next == LyricPrefs.BACK_MODE_ALWAYS) {
                    msg = "左上角返回键：始终显示（可直接拖动调整位置）";
                } else {
                    msg = "左上角返回键：已关闭";
                }
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams btnLp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        btnLp2.leftMargin = dp(8);
        topBar.addView(backModeTopBtn, btnLp2);

        modeBtn = makePillButton("", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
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
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
        updateModeButtonText();
        LinearLayout.LayoutParams btnLp3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        btnLp3.leftMargin = dp(8);
        topBar.addView(modeBtn, btnLp3);

        Button refreshBtn = makePillButton("刷新", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadAppsAsync();
                lyricsEngine.onSettingsChanged(MainActivity.this);
                backOverlay.onSettingsChanged(MainActivity.this);
            }
        });
        LinearLayout.LayoutParams btnLp4 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        btnLp4.leftMargin = dp(8);
        topBar.addView(refreshBtn, btnLp4);

        checkUpdateBtn = makePillButton("检查更新", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCheckUpdate();
            }
        });
        LinearLayout.LayoutParams btnLp5 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        btnLp5.leftMargin = dp(8);
        topBar.addView(checkUpdateBtn, btnLp5);

        // 2. Compact Lyrics Status Strip
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(roundBg(Color.parseColor("#181D27"), 12));
        statusCard.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams statusCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusCardLp.bottomMargin = dp(8);
        root.addView(statusCard, statusCardLp);

        lyricPermDiagView = new TextView(this);
        lyricPermDiagView.setTextColor(Color.parseColor("#9AB4D6"));
        lyricPermDiagView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lyricPermDiagView.setSingleLine(true);
        lyricPermDiagView.setEllipsize(TextUtils.TruncateAt.END);
        statusCard.addView(lyricPermDiagView);

        lyricTrackPreviewView = new TextView(this);
        lyricTrackPreviewView.setTextColor(Color.parseColor("#F1F3F4"));
        lyricTrackPreviewView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lyricTrackPreviewView.setSingleLine(true);
        lyricTrackPreviewView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trackLp.topMargin = dp(3);
        statusCard.addView(lyricTrackPreviewView, trackLp);

        // Permission & Quick test buttons row
        HorizontalScrollView permScroll = new HorizontalScrollView(this);
        permScroll.setHorizontalScrollBarEnabled(false);
        permButtonsRow = new LinearLayout(this);
        permButtonsRow.setOrientation(LinearLayout.HORIZONTAL);
        permButtonsRow.setGravity(Gravity.CENTER_VERTICAL);
        permScroll.addView(permButtonsRow);
        LinearLayout.LayoutParams permLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        permLp.topMargin = dp(6);
        statusCard.addView(permScroll, permLp);

        grantOverlayBtn = makePillButton("1.授权悬浮窗", Color.parseColor("#A85519"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "请手动在系统设置中开启悬浮窗权限", Toast.LENGTH_LONG).show();
                }
            }
        });

        grantNotifBtn = makePillButton("2.授权通知读取", Color.parseColor("#A85519"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "请手动在系统设置中开启通知使用权", Toast.LENGTH_LONG).show();
                }
            }
        });

        grantA11yBtn = makePillButton("3.授权无障碍", Color.parseColor("#A85519"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Toast.makeText(MainActivity.this,
                            "请在已下载应用中开启「Car+助手 悬浮返回键」（如受限请先在应用信息右上角允许受限设置）",
                            Toast.LENGTH_LONG).show();
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "请手动在系统无障碍设置中开启「Car+助手 悬浮返回键」", Toast.LENGTH_LONG).show();
                }
            }
        });

        phonePreviewBtn = makePillButton("手机屏预览", Color.parseColor("#30405A"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                OverlayController oc = lyricsEngine.getOverlayController();
                if (!oc.hasOverlayPermission()) {
                    Toast.makeText(MainActivity.this, "请先点「1.授权悬浮窗」", Toast.LENGTH_SHORT).show();
                    return;
                }
                boolean nextPreview = !oc.isPhonePreviewMode();
                oc.setPhonePreviewMode(nextPreview, MainActivity.this);
                backOverlay.setPhonePreviewMode(nextPreview, MainActivity.this);
                updateLyricsUi();
            }
        });

        Button attachNowBtn = makePillButton("挂载到当前屏", Color.parseColor("#2A5C48"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                OverlayController oc = lyricsEngine.getOverlayController();
                if (!oc.hasOverlayPermission()) {
                    Toast.makeText(MainActivity.this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show();
                    return;
                }
                Display d = getDisplay();
                if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                    oc.setPhonePreviewMode(false, MainActivity.this);
                    oc.setCarDisplay(d, MainActivity.this);
                    backOverlay.setPhonePreviewMode(false, MainActivity.this);
                    backOverlay.setCarDisplay(d, MainActivity.this);
                    Toast.makeText(MainActivity.this, "尝试挂载至车机屏 #" + d.getDisplayId(), Toast.LENGTH_SHORT).show();
                } else {
                    oc.setPhonePreviewMode(true, MainActivity.this);
                    backOverlay.setPhonePreviewMode(true, MainActivity.this);
                    Toast.makeText(MainActivity.this, "当前在手机屏，已开启预览", Toast.LENGTH_SHORT).show();
                }
                updateLyricsUi();
            }
        });

        switchSourceBtn = makePillButton("换歌词源", Color.parseColor("#3B4D70"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchSourceBtn.setEnabled(false);
                switchSourceBtn.setText("换源中…");
                lyricsEngine.switchLyricSource(new LyricsEngine.SwitchCallback() {
                    @Override
                    public void onResult(boolean switched, String message) {
                        if (isFinishing() || isDestroyed()) return;
                        switchSourceBtn.setEnabled(true);
                        switchSourceBtn.setText("换歌词源");
                        updateLyricsUi();
                        if (message != null && !message.isEmpty()) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });

        addRowBtn(permButtonsRow, grantOverlayBtn, false);
        addRowBtn(permButtonsRow, grantNotifBtn, true);
        addRowBtn(permButtonsRow, grantA11yBtn, true);
        addRowBtn(permButtonsRow, phonePreviewBtn, true);
        addRowBtn(permButtonsRow, attachNowBtn, true);
        addRowBtn(permButtonsRow, switchSourceBtn, true);

        // 3. Collapsible Lyrics Settings Card
        lyricSettingsCard = new LinearLayout(this);
        lyricSettingsCard.setOrientation(LinearLayout.VERTICAL);
        lyricSettingsCard.setBackground(roundBg(Color.parseColor("#1D2330"), 12));
        lyricSettingsCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        lyricSettingsCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(8);
        root.addView(lyricSettingsCard, cardLp);

        // Settings Row 1: Enable, Scope, Position anchor, Background style
        HorizontalScrollView row1Scroll = new HorizontalScrollView(this);
        row1Scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1Scroll.addView(row1);
        lyricSettingsCard.addView(row1Scroll);

        toggleEnableBtn = makePillButton("", Color.parseColor("#2A5C48"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setEnabled(MainActivity.this, !LyricPrefs.isEnabled(MainActivity.this));
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        toggleScopeBtn = makePillButton("", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setOnlyAppleAndYt(MainActivity.this, !LyricPrefs.isOnlyAppleAndYt(MainActivity.this));
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        sourcePrefBtn = makePillButton("", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = LyricPrefs.getPreferredSource(MainActivity.this);
                int next = (cur == LyricPrefs.SOURCE_NETEASE_FIRST)
                        ? LyricPrefs.SOURCE_LRCLIB_FIRST : LyricPrefs.SOURCE_NETEASE_FIRST;
                LyricPrefs.setPreferredSource(MainActivity.this, next);
                lyricsEngine.refetchCurrentWithPreferredSource();
                updateLyricsUi();
                Toast.makeText(MainActivity.this,
                        next == LyricPrefs.SOURCE_NETEASE_FIRST ? "默认词源: 网易云优先" : "默认词源: LRCLIB 优先",
                        Toast.LENGTH_SHORT).show();
            }
        });
        posBtn = makePillButton("", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = (LyricPrefs.getPosition(MainActivity.this) + 1) % 3;
                LyricPrefs.setPosition(MainActivity.this, next);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        bgBtn = makePillButton("", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = LyricPrefs.getBgAlphaPct(MainActivity.this);
                int next;
                if (cur > 55) {
                    next = 0;   // Deep -> None (transparent + outline)
                } else if (cur <= 0) {
                    next = 45;  // None -> Light
                } else {
                    next = 76;  // Light -> Deep
                }
                LyricPrefs.setBgAlphaPct(MainActivity.this, next);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });

        addRowBtn(row1, toggleEnableBtn, false);
        addRowBtn(row1, toggleScopeBtn, true);
        addRowBtn(row1, sourcePrefBtn, true);
        addRowBtn(row1, posBtn, true);
        addRowBtn(row1, bgBtn, true);

        // Settings Row 2: Up/Down/Left/Right fine-tuning & Reset
        HorizontalScrollView row2Scroll = new HorizontalScrollView(this);
        row2Scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2Scroll.addView(row2);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(8);
        lyricSettingsCard.addView(row2Scroll, r2Lp);

        yMinusBtn = makePillButton("上移", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int delta = LyricPrefs.getPosition(MainActivity.this) == LyricPrefs.POS_BOTTOM ? 10 : -10;
                LyricPrefs.setYOffsetDp(MainActivity.this, LyricPrefs.getYOffsetDp(MainActivity.this) + delta);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        yPlusBtn = makePillButton("下移", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int delta = LyricPrefs.getPosition(MainActivity.this) == LyricPrefs.POS_BOTTOM ? -10 : 10;
                LyricPrefs.setYOffsetDp(MainActivity.this, LyricPrefs.getYOffsetDp(MainActivity.this) + delta);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        xMinusBtn = makePillButton("左移", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setXOffsetDp(MainActivity.this, LyricPrefs.getXOffsetDp(MainActivity.this) - 20);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        xPlusBtn = makePillButton("右移", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setXOffsetDp(MainActivity.this, LyricPrefs.getXOffsetDp(MainActivity.this) + 20);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        posResetBtn = makePillButton("", Color.parseColor("#263447"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setXOffsetDp(MainActivity.this, 0);
                LyricPrefs.setYOffsetDp(MainActivity.this, 0);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        backResetPosBtn = makePillButton("复位返回键", Color.parseColor("#263447"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                backOverlay.resetPosition(MainActivity.this);
                Toast.makeText(MainActivity.this, "已复位左上角返回键位置", Toast.LENGTH_SHORT).show();
            }
        });

        addRowBtn(row2, yMinusBtn, false);
        addRowBtn(row2, yPlusBtn, true);
        addRowBtn(row2, xMinusBtn, true);
        addRowBtn(row2, xPlusBtn, true);
        addRowBtn(row2, posResetBtn, true);
        addRowBtn(row2, backResetPosBtn, true);

        // Settings Row 3: Lines, Font (- / size / +), Time Sync Offset, Clear Cache
        HorizontalScrollView row3Scroll = new HorizontalScrollView(this);
        row3Scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        row3Scroll.addView(row3);
        LinearLayout.LayoutParams r3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3Lp.topMargin = dp(8);
        lyricSettingsCard.addView(row3Scroll, r3Lp);

        linesBtn = makePillButton("", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setTwoLines(MainActivity.this, !LyricPrefs.isTwoLines(MainActivity.this));
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        fontMinusBtn = makePillButton("字号-", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setFontSizeSp(MainActivity.this, LyricPrefs.getFontSizeSp(MainActivity.this) - 2);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        fontBtn = makePillButton("", Color.parseColor("#263447"), new View.OnClickListener() {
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
                updateLyricsUi();
            }
        });
        fontPlusBtn = makePillButton("字号+", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setFontSizeSp(MainActivity.this, LyricPrefs.getFontSizeSp(MainActivity.this) + 2);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        offsetMinusBtn = makePillButton("-0.2s", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setOffsetMs(MainActivity.this, LyricPrefs.getOffsetMs(MainActivity.this) - 200);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        offsetLabelView = new TextView(this);
        offsetLabelView.setTextColor(Color.parseColor("#DCE8F8"));
        offsetLabelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        offsetLabelView.setPadding(dp(8), dp(6), dp(8), dp(6));
        offsetLabelView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setOffsetMs(MainActivity.this, 0);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        offsetPlusBtn = makePillButton("+0.2s", Color.parseColor("#2A3142"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setOffsetMs(MainActivity.this, LyricPrefs.getOffsetMs(MainActivity.this) + 200);
                lyricsEngine.onSettingsChanged(MainActivity.this);
                updateLyricsUi();
            }
        });
        offsetResetBtn = makePillButton("清缓存", Color.parseColor("#4A2B2B"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lyricsEngine.clearLyricCache();
                Toast.makeText(MainActivity.this, "已清空歌词缓存并重新匹配", Toast.LENGTH_SHORT).show();
            }
        });

        addRowBtn(row3, linesBtn, false);
        addRowBtn(row3, fontMinusBtn, true);
        addRowBtn(row3, fontBtn, true);
        addRowBtn(row3, fontPlusBtn, true);
        addRowBtn(row3, offsetMinusBtn, true);
        row3.addView(offsetLabelView);
        addRowBtn(row3, offsetPlusBtn, false);
        addRowBtn(row3, offsetResetBtn, true);

        // 4. Search box
        searchBox = new EditText(this);
        searchBox.setHint("搜索应用名或包名（长按图标可置顶）");
        searchBox.setHintTextColor(Color.parseColor("#8A93A5"));
        searchBox.setTextColor(Color.WHITE);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchBox.setSingleLine(true);
        searchBox.setPadding(dp(14), dp(8), dp(14), dp(8));
        searchBox.setBackground(roundBg(Color.parseColor("#1D212B"), 12));
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.bottomMargin = dp(10);
        root.addView(searchBox, searchLp);

        // 5. App GridView
        gridView = new GridView(this);
        gridView.setVerticalSpacing(dp(10));
        gridView.setHorizontalSpacing(dp(10));
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter = new AppAdapter();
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

        setContentView(root);
        updateGridColumns();
    }

    private void addRowBtn(LinearLayout row, Button btn, boolean leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        if (leftMargin) lp.leftMargin = dp(8);
        row.addView(btn, lp);
    }

    private void updateLyricsUi() {
        if (lyricPermDiagView == null) return;
        OverlayController oc = lyricsEngine.getOverlayController();
        boolean hasOverlay = oc.hasOverlayPermission();
        boolean hasNotif = lyricsEngine.hasNotificationListenerPermission();

        String permStr = "悬浮窗:" + (hasOverlay ? "✓" : "✗")
                + " · 通知:" + (hasNotif ? (lyricsEngine.isListenerBound() ? "✓已连" : "✓") : "✗")
                + " · " + backOverlay.getDiagShort()
                + " · " + oc.getDiagSummary();
        lyricPermDiagView.setText(permStr);

        String primary = lyricsEngine.getCurrentPrimaryLine();
        String trackLine = lyricsEngine.getTrackSummary() + " [" + lyricsEngine.getLyricSourceStatus() + "]";
        if (!primary.isEmpty()) {
            trackLine = trackLine + " → " + primary;
        }
        lyricTrackPreviewView.setText(trackLine);

        int backMode = LyricPrefs.getBackButtonMode(this);
        if (backModeTopBtn != null) {
            if (backMode == LyricPrefs.BACK_MODE_AUTO) {
                backModeTopBtn.setText("返回:子应用");
                backModeTopBtn.setBackground(roundBg(Color.parseColor("#2A5C48"), 10));
            } else if (backMode == LyricPrefs.BACK_MODE_ALWAYS) {
                backModeTopBtn.setText("返回:始终");
                backModeTopBtn.setBackground(roundBg(Color.parseColor("#2E5C70"), 10));
            } else {
                backModeTopBtn.setText("返回:关");
                backModeTopBtn.setBackground(roundBg(Color.parseColor("#2A3142"), 10));
            }
        }

        boolean a11yConn = CarBackAccessibilityService.isConnected();
        boolean a11yEn = CarBackAccessibilityService.isEnabledInSettings(this);
        grantOverlayBtn.setVisibility(hasOverlay ? View.GONE : View.VISIBLE);
        grantNotifBtn.setVisibility(hasNotif ? View.GONE : View.VISIBLE);
        if (grantA11yBtn != null) {
            boolean needA11yBtn = backMode != LyricPrefs.BACK_MODE_OFF && !a11yConn;
            grantA11yBtn.setVisibility(needA11yBtn ? View.VISIBLE : View.GONE);
            grantA11yBtn.setText(a11yEn ? "3.无障碍(检查)" : "3.授权无障碍");
        }
        phonePreviewBtn.setText(oc.isPhonePreviewMode() ? "关闭预览" : "手机屏预览");
        phonePreviewBtn.setBackground(roundBg(
                oc.isPhonePreviewMode() ? Color.parseColor("#2E6B50") : Color.parseColor("#30405A"), 10));

        boolean enabled = LyricPrefs.isEnabled(this);
        toggleEnableBtn.setText(enabled ? "悬浮歌词: 开" : "悬浮歌词: 关");
        toggleEnableBtn.setBackground(roundBg(
                enabled ? Color.parseColor("#2A5C48") : Color.parseColor("#4A3030"), 10));

        boolean onlyAmYt = LyricPrefs.isOnlyAppleAndYt(this);
        toggleScopeBtn.setText(onlyAmYt ? "范围: AM/YTM" : "范围: 全部音乐");

        int srcPref = LyricPrefs.getPreferredSource(this);
        sourcePrefBtn.setText(srcPref == LyricPrefs.SOURCE_LRCLIB_FIRST ? "优先: LRCLIB" : "优先: 网易云");

        int pos = LyricPrefs.getPosition(this);
        String posName = pos == LyricPrefs.POS_BOTTOM ? "底部" : (pos == LyricPrefs.POS_UPPER_MID ? "中上" : "顶部");
        posBtn.setText("位置: " + posName);

        int bgAlpha = LyricPrefs.getBgAlphaPct(this);
        String bgLabel = bgAlpha <= 0 ? "无" : (bgAlpha <= 55 ? "浅" : "深");
        bgBtn.setText("背景: " + bgLabel);
        bgBtn.setBackground(roundBg(
                bgAlpha <= 0 ? Color.parseColor("#2E5C4E") : Color.parseColor("#2A3142"), 10));

        int xOff = LyricPrefs.getXOffsetDp(this);
        int yOff = LyricPrefs.getYOffsetDp(this);
        String xStr = (xOff > 0 ? "+" : "") + xOff;
        posResetBtn.setText("复位 X:" + xStr + " Y:" + yOff);

        linesBtn.setText(LyricPrefs.isTwoLines(this) ? "双行歌词" : "单行歌词");

        int fontSp = LyricPrefs.getFontSizeSp(this);
        fontBtn.setText(fontSp + "sp");

        int offMs = LyricPrefs.getOffsetMs(this);
        String sign = offMs > 0 ? "+" : "";
        offsetLabelView.setText("偏移 " + sign + String.format(Locale.US, "%.1fs", offMs / 1000.0));
    }

    private void updateModeButtonText() {
        if (launchMode == LAUNCH_MODE_SAME_TASK) {
            modeBtn.setText("同栈");
        } else if (launchMode == LAUNCH_MODE_SAFE_BOUNDS) {
            modeBtn.setText("避让栏");
        } else {
            modeBtn.setText("同屏");
        }
    }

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

    private void updateStatusText() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int displayId = getCurrentDisplayId();
        String where = displayId == Display.DEFAULT_DISPLAY ? "手机屏" : ("车机屏 #" + displayId);
        statusView.setText(getTitle() + " v" + AppUpdater.getCurrentVersionName(this)
                + " · " + where + " (" + dm.widthPixels + "x" + dm.heightPixels + ")");
    }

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
        if (checkUpdateBtn == null) return;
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
                            if (isFinishing() || isDestroyed()) return;
                            checkUpdateBtn.setEnabled(true);
                            checkUpdateBtn.setText("检查更新");
                            handleCheckUpdateResult(info);
                        }
                    });
                } catch (final Throwable t) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            checkUpdateBtn.setEnabled(true);
                            checkUpdateBtn.setText("检查更新");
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

    private void updateGridColumns() {
        if (gridView == null) return;
        int widthDp = getResources().getConfiguration().screenWidthDp;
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
                        applyFilter(searchBox.getText() == null ? "" : searchBox.getText().toString());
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
        adapter.notifyDataSetChanged();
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
                cell.setPadding(dp(6), dp(10), dp(6), dp(10));
                cell.setBackground(roundBg(Color.parseColor("#1B1F29"), 14));

                iconView = new ImageView(MainActivity.this);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(48), dp(48));
                iconLp.bottomMargin = dp(6);
                cell.addView(iconView, iconLp);

                labelView = new TextView(MainActivity.this);
                labelView.setTextColor(Color.parseColor("#F1F3F4"));
                labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                labelView.setGravity(Gravity.CENTER);
                labelView.setSingleLine(true);
                labelView.setEllipsize(TextUtils.TruncateAt.END);
                cell.addView(labelView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                cell = (LinearLayout) convertView;
                iconView = (ImageView) cell.getChildAt(0);
                labelView = (TextView) cell.getChildAt(1);
            }
            AppItem item = filteredApps.get(position);
            iconView.setImageDrawable(item.icon);
            boolean pinned = pinnedPkgs.contains(item.packageName);
            labelView.setText(pinned ? ("★ " + item.label) : item.label);
            return cell;
        }
    }
}
