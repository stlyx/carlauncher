package com.carlauncher;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public final class BackOverlayController {

    private static final String TAG = "CarBackOverlay";
    private static final int TYPE_PRESENTATION_WINDOW = WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW + 37;
    private static final long A11Y_UPGRADE_RETRY_DELAY_MS = 650L;
    private static final long LONG_PRESS_MS = 520L;
    private static final long IDLE_DIM_DELAY_MS = 3000L;
    private static final float IDLE_ALPHA = 0.68f;
    private static final int BUTTON_SIZE_DP = 46;

    private static final Set<String> CAR_DESKTOP_PACKAGES = new HashSet<>(Arrays.asList(
            "com.oplus.ocar",
            "com.coloros.ocar",
            "com.oplus.carlink",
            "com.oplus.ocar.launcher"
    ));

    private static final Set<String> TRANSIENT_SYSTEM_PACKAGES = new HashSet<>(Arrays.asList(
            "com.android.systemui",
            "com.oplus.systemui",
            "com.coloros.systemui"
    ));

    private static final Set<String> NATIVE_CAR_MAP_PACKAGES = new HashSet<>(Arrays.asList(
            "com.autonavi.minimap",
            "com.baidu.BaiduMap",
            "com.tencent.map"
    ));

    private static volatile BackOverlayController instance;

    public static BackOverlayController getInstance(Context context) {
        if (instance == null) {
            synchronized (BackOverlayController.class) {
                if (instance == null) {
                    instance = new BackOverlayController(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final DisplayManager displayManager;

    private Display carDisplay;
    private int carDisplayId = Display.INVALID_DISPLAY;
    private int carSafeLeftPx = 0;
    private int carSafeTopPx = 0;
    private boolean phonePreviewMode = false;

    private boolean launcherForegroundOnCar = false;
    private boolean childAppActiveOnCar = false;
    private String lastLaunchedChildPkg = "";

    private WindowManager attachedWm;
    private FrameLayout overlayRoot;
    private BackButtonView buttonView;
    private WindowManager.LayoutParams currentParams;
    private Context attachedContext;
    private Display attachedDisplay;

    private int requestedDisplayId = Display.INVALID_DISPLAY;
    private int actualAttachedDisplayId = Display.INVALID_DISPLAY;
    private int attachedWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    private int a11yFailedDisplayId = Display.INVALID_DISPLAY;
    private int a11yRetryScheduledDisplayId = Display.INVALID_DISPLAY;
    private Runnable a11yUpgradeRetryRunnable;
    private String attachMethod = "未挂载";
    private String lastError = "";
    private volatile boolean suppressSyntheticTouch = false;
    private Runnable onStateChanged;

    private final Runnable idleDimRunnable = new Runnable() {
        @Override
        public void run() {
            if (buttonView != null && overlayRoot != null && overlayRoot.getVisibility() == View.VISIBLE) {
                buttonView.animate().alpha(IDLE_ALPHA).setDuration(240L).start();
            }
        }
    };

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
            if (displayId != Display.DEFAULT_DISPLAY && displayManager != null) {
                Display d = displayManager.getDisplay(displayId);
                if (d != null && carDisplay == null) {
                    setCarDisplay(d, null);
                }
            }
        }

        @Override
        public void onDisplayRemoved(int displayId) {
            if (displayId == a11yFailedDisplayId) {
                a11yFailedDisplayId = Display.INVALID_DISPLAY;
            }
            if (displayId == a11yRetryScheduledDisplayId) {
                a11yRetryScheduledDisplayId = Display.INVALID_DISPLAY;
                cancelA11yUpgradeRetry();
            }
            if (displayId == carDisplayId) {
                carDisplay = null;
                carDisplayId = Display.INVALID_DISPLAY;
                launcherForegroundOnCar = false;
                childAppActiveOnCar = false;
                lastLaunchedChildPkg = "";
                if (requestedDisplayId == displayId) {
                    detach();
                }
                notifyStateChanged();
            }
        }

        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId == requestedDisplayId && overlayRoot != null) {
                applyPositionAndUpdate();
            }
        }
    };

    private BackOverlayController(Context context) {
        this.appContext = context;
        this.carSafeLeftPx = LyricPrefs.getCarDockLeftPx(context);
        this.displayManager = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }
    }

    public void setOnStateChanged(Runnable listener) {
        this.onStateChanged = listener;
    }

    public boolean hasOverlayPermission() {
        return Settings.canDrawOverlays(appContext);
    }

    public int getCarDisplayId() {
        return carDisplayId;
    }

    public boolean isAttached() {
        return overlayRoot != null && attachedWm != null;
    }

    public void setPhonePreviewMode(final boolean enabled, final Activity optionalActivity) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                phonePreviewMode = enabled;
                syncAttachment(optionalActivity);
            }
        });
    }

    public void setCarDisplay(final Display display, final Activity optionalActivity) {
        if (display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                carDisplay = display;
                carDisplayId = display.getDisplayId();
                syncAttachment(optionalActivity);
            }
        });
    }

    public void updateCarSafeInsets(final int displayId, final int leftPx, final int topPx) {
        if (displayId <= Display.DEFAULT_DISPLAY) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                boolean changed = false;
                if (leftPx >= 0 && leftPx != carSafeLeftPx) {
                    carSafeLeftPx = leftPx;
                    LyricPrefs.setCarDockLeftPx(appContext, leftPx);
                    changed = true;
                }
                if (topPx >= 0 && topPx != carSafeTopPx) {
                    carSafeTopPx = topPx;
                    changed = true;
                }
                if (changed && isAttached() && requestedDisplayId == displayId
                        && LyricPrefs.getBackButtonXPx(appContext) < 0) {
                    applyPositionAndUpdate();
                }
            }
        });
    }

    public void onLauncherResumed(final int displayId) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (displayId > Display.DEFAULT_DISPLAY) {
                    launcherForegroundOnCar = true;
                    childAppActiveOnCar = false;
                    refreshVisibility();
                }
            }
        });
    }

    public void onLauncherPaused(final int displayId) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (displayId > Display.DEFAULT_DISPLAY) {
                    launcherForegroundOnCar = false;
                    refreshVisibility();
                }
            }
        });
    }

    public void onChildAppLaunched(final int displayId, final String targetPackage, final Activity optionalActivity) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (displayId <= Display.DEFAULT_DISPLAY) return;
                launcherForegroundOnCar = false;
                childAppActiveOnCar = true;
                lastLaunchedChildPkg = targetPackage == null ? "" : targetPackage;
                if (carDisplay == null && displayManager != null) {
                    Display d = displayManager.getDisplay(displayId);
                    if (d != null) {
                        carDisplay = d;
                        carDisplayId = displayId;
                    }
                }
                syncAttachment(optionalActivity);
                refreshVisibility();
            }
        });
    }

    public void onCarForegroundPackageChanged(final int displayId, final String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (displayId != carDisplayId || displayId <= Display.DEFAULT_DISPLAY) {
                    return;
                }
                if (pkg.equals(appContext.getPackageName())) {
                    launcherForegroundOnCar = true;
                    childAppActiveOnCar = false;
                } else if (CAR_DESKTOP_PACKAGES.contains(pkg)) {
                    launcherForegroundOnCar = false;
                    childAppActiveOnCar = false;
                } else if (TRANSIENT_SYSTEM_PACKAGES.contains(pkg)) {
                    // Keep existing visibility when transient system UI (e.g. toast/volume) appears.
                    return;
                } else if (NATIVE_CAR_MAP_PACKAGES.contains(pkg) && !pkg.equals(lastLaunchedChildPkg)) {
                    // User switched to native car navigation via dock bar; hide auto back button.
                    launcherForegroundOnCar = false;
                    childAppActiveOnCar = false;
                } else {
                    launcherForegroundOnCar = false;
                    if (pkg.equals(lastLaunchedChildPkg) || childAppActiveOnCar) {
                        childAppActiveOnCar = true;
                    }
                }
                refreshVisibility();
            }
        });
    }

    public void onSettingsChanged(final Activity optionalActivity) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                syncAttachment(optionalActivity);
                if (isAttached()) {
                    applyPositionAndUpdate();
                    refreshVisibility();
                }
                notifyStateChanged();
            }
        });
    }

    public void resetPosition(final Activity optionalActivity) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                LyricPrefs.resetBackButtonPos(appContext);
                if (isAttached()) {
                    applyPositionAndUpdate();
                    wakeButtonAlpha();
                } else {
                    syncAttachment(optionalActivity);
                }
                notifyStateChanged();
            }
        });
    }

    public void onAccessibilityStateChanged() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                a11yFailedDisplayId = Display.INVALID_DISPLAY;
                a11yRetryScheduledDisplayId = Display.INVALID_DISPLAY;
                cancelA11yUpgradeRetry();
                syncAttachment(null);
            }
        });
    }

    private void cancelA11yUpgradeRetry() {
        if (a11yUpgradeRetryRunnable != null) {
            mainHandler.removeCallbacks(a11yUpgradeRetryRunnable);
            a11yUpgradeRetryRunnable = null;
        }
    }

    private void scheduleA11yUpgradeRetry(final int displayId) {
        if (displayId <= Display.DEFAULT_DISPLAY || a11yRetryScheduledDisplayId == displayId) {
            return;
        }
        a11yRetryScheduledDisplayId = displayId;
        cancelA11yUpgradeRetry();
        a11yUpgradeRetryRunnable = new Runnable() {
            @Override
            public void run() {
                a11yUpgradeRetryRunnable = null;
                if (phonePreviewMode || LyricPrefs.getBackButtonMode(appContext) == LyricPrefs.BACK_MODE_OFF) return;
                if (carDisplay == null || carDisplayId != displayId) return;
                if (CarBackAccessibilityService.getInstance() == null) return;
                if (isAttached() && attachedWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                    return;
                }
                a11yFailedDisplayId = Display.INVALID_DISPLAY;
                attachToDisplay(carDisplay, null);
                refreshVisibility();
            }
        };
        mainHandler.postDelayed(a11yUpgradeRetryRunnable, A11Y_UPGRADE_RETRY_DELAY_MS);
    }

    private void syncAttachment(Activity optionalActivity) {
        int mode = LyricPrefs.getBackButtonMode(appContext);
        if (mode == LyricPrefs.BACK_MODE_OFF) {
            detach();
            notifyStateChanged();
            return;
        }
        if (phonePreviewMode) {
            Display d0 = displayManager != null ? displayManager.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (d0 != null) {
                attachToDisplay(d0, optionalActivity);
            }
            refreshVisibility();
            notifyStateChanged();
            return;
        }
        Display target = carDisplay;
        if (target == null && displayManager != null) {
            Display[] displays = displayManager.getDisplays();
            for (Display d : displays) {
                if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                    carDisplay = d;
                    carDisplayId = d.getDisplayId();
                    target = d;
                    break;
                }
            }
        }
        if (target != null) {
            attachToDisplay(target, optionalActivity);
        } else {
            detach();
        }
        refreshVisibility();
        notifyStateChanged();
    }

    private void attachToDisplay(Display targetDisplay, Activity optionalActivity) {
        if (targetDisplay == null) return;

        int targetId = targetDisplay.getDisplayId();
        boolean isSecondary = (targetId != Display.DEFAULT_DISPLAY);
        CarBackAccessibilityService a11y = isSecondary ? CarBackAccessibilityService.getInstance() : null;
        boolean wantA11yUpgrade = isSecondary
                && a11y != null
                && attachedWindowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                && a11yFailedDisplayId != targetId;
        boolean lostA11y = attachedWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                && CarBackAccessibilityService.getInstance() == null;

        if (isAttached() && requestedDisplayId == targetId && !wantA11yUpgrade && !lostA11y) {
            applyPositionAndUpdate();
            refreshVisibility();
            return;
        }

        if (!isSecondary && !hasOverlayPermission()) {
            lastError = "未授予悬浮窗权限";
            attachMethod = "等待权限";
            notifyStateChanged();
            return;
        }

        detach();

        lastError = "";
        requestedDisplayId = targetId;
        actualAttachedDisplayId = Display.INVALID_DISPLAY;

        // Tier 1 (Car display + Accessibility): TYPE_ACCESSIBILITY_OVERLAY (lockscreen-immune)
        if (isSecondary && a11y != null && a11yFailedDisplayId != targetId) {
            boolean a11yOk = false;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    Context winCtx = a11y.createWindowContext(
                            targetDisplay, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null);
                    WindowManager wm = winCtx.getSystemService(WindowManager.class);
                    if (wm != null && addOverlayView(
                            winCtx, wm, targetDisplay,
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, "A11yOverlay")) {
                        a11yOk = true;
                    }
                } catch (Throwable t) {
                    lastError = "A1:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                    Log.w(TAG, "Tier 1a (A11y WindowContext) failed on display #" + targetId, t);
                }
            }
            if (!a11yOk) {
                try {
                    Context dispCtx = a11y.createDisplayContext(targetDisplay);
                    WindowManager wm = (WindowManager) dispCtx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null && addOverlayView(
                            dispCtx, wm, targetDisplay,
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, "A11yOverlay")) {
                        a11yOk = true;
                    }
                } catch (Throwable t) {
                    lastError = "A2:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                    Log.w(TAG, "Tier 1b (A11y DisplayContext) failed on display #" + targetId, t);
                }
            }
            if (a11yOk) {
                a11yFailedDisplayId = Display.INVALID_DISPLAY;
                a11yRetryScheduledDisplayId = Display.INVALID_DISPLAY;
                return;
            }
            a11yFailedDisplayId = targetId;
            scheduleA11yUpgradeRetry(targetId);
        }

        // Tier 2 (Car display): TYPE_PRESENTATION / TYPE_PRIVATE_PRESENTATION (lockscreen-immune)
        if (isSecondary) {
            int dispFlags = targetDisplay.getFlags();
            int presType = 0;
            String presLabel = null;
            if ((dispFlags & Display.FLAG_PRIVATE) != 0) {
                presType = WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION;
                presLabel = "PrivatePresentation";
            } else if ((dispFlags & Display.FLAG_PRESENTATION) != 0) {
                presType = TYPE_PRESENTATION_WINDOW;
                presLabel = "Presentation";
            }
            if (presType != 0) {
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        Context winCtx = appContext.createWindowContext(targetDisplay, presType, null);
                        WindowManager wm = winCtx.getSystemService(WindowManager.class);
                        if (wm != null && addOverlayView(winCtx, wm, targetDisplay, presType, presLabel)) {
                            return;
                        }
                    } catch (Throwable t) {
                        lastError = "P1:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                        Log.w(TAG, "Tier 2a (" + presLabel + " WindowContext) failed on display #" + targetId, t);
                    }
                }
                try {
                    Context dispCtx = appContext.createDisplayContext(targetDisplay);
                    WindowManager wm = (WindowManager) dispCtx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null && addOverlayView(dispCtx, wm, targetDisplay, presType, presLabel)) {
                        return;
                    }
                } catch (Throwable t) {
                    lastError = "P2:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                    Log.w(TAG, "Tier 2b (" + presLabel + " DisplayContext) failed on display #" + targetId, t);
                }
            }
        }

        // Tier 3: TYPE_APPLICATION_OVERLAY fallback
        if (!hasOverlayPermission()) {
            lastError = "未授予悬浮窗权限";
            attachMethod = "等待权限";
            notifyStateChanged();
            return;
        }

        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Context winCtx = appContext.createWindowContext(
                        targetDisplay, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                WindowManager wm = winCtx.getSystemService(WindowManager.class);
                if (wm != null && addOverlayView(
                        winCtx, wm, targetDisplay,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, "WindowContext(API31+)")) {
                    return;
                }
            } catch (Throwable t) {
                lastError = "S1:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                Log.w(TAG, "Strategy 1 failed on display #" + targetId, t);
            }
        }

        try {
            Context dispCtx = appContext.createDisplayContext(targetDisplay);
            WindowManager wm = (WindowManager) dispCtx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && addOverlayView(
                    dispCtx, wm, targetDisplay,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, "DisplayContext")) {
                return;
            }
        } catch (Throwable t) {
            lastError = "S2:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            Log.w(TAG, "Strategy 2 failed on display #" + targetId, t);
        }

        if (optionalActivity != null && !optionalActivity.isFinishing()) {
            Display actDisp = optionalActivity.getDisplay();
            if (actDisp != null && actDisp.getDisplayId() == targetId) {
                try {
                    WindowManager wm = optionalActivity.getWindowManager();
                    Context dispCtx = appContext.createDisplayContext(targetDisplay);
                    if (wm != null && addOverlayView(
                            dispCtx, wm, targetDisplay,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, "ActivityWM")) {
                        return;
                    }
                } catch (Throwable t) {
                    lastError = "S3:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                    Log.w(TAG, "Strategy 3 failed on display #" + targetId, t);
                }
            }
        }

        attachMethod = "挂载失败";
        notifyStateChanged();
    }

    private boolean addOverlayView(
            Context ctx, WindowManager wm, final Display targetDisplay,
            final int windowType, final String method) {
        int btnSize = dp(ctx, BUTTON_SIZE_DP);
        FrameLayout root = new FrameLayout(ctx);
        BackButtonView btn = new BackButtonView(ctx);
        btn.setContentDescription("返回");
        root.addView(btn, new FrameLayout.LayoutParams(btnSize, btnSize));
        root.setVisibility(View.GONE);

        WindowManager.LayoutParams lp = buildLayoutParams(ctx, targetDisplay, btnSize, windowType);
        setupTouchHandling(btn, ctx);

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                Display d = v.getDisplay();
                actualAttachedDisplayId = d != null ? d.getDisplayId() : Display.INVALID_DISPLAY;
                Log.i(TAG, "Back overlay attached via " + method + " type=" + windowType
                        + " requested=#" + targetDisplay.getDisplayId()
                        + " actual=#" + actualAttachedDisplayId);
                notifyStateChanged();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                // no-op
            }
        });

        wm.addView(root, lp);
        this.attachedWm = wm;
        this.overlayRoot = root;
        this.buttonView = btn;
        this.attachedContext = ctx;
        this.attachedDisplay = targetDisplay;
        this.currentParams = lp;
        this.attachedWindowType = windowType;
        this.attachMethod = method;
        this.lastError = "";

        refreshVisibility();
        notifyStateChanged();
        return true;
    }

    @SuppressWarnings("deprecation")
    private WindowManager.LayoutParams buildLayoutParams(
            Context ctx, Display targetDisplay, int btnSize, int windowType) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (targetDisplay != null && targetDisplay.getDisplayId() != Display.DEFAULT_DISPLAY) {
            flags |= WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED;
        }

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                btnSize,
                btnSize,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.LEFT | Gravity.TOP;
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }
        applyPositionToParams(ctx, targetDisplay, lp);
        return lp;
    }

    private void applyPositionToParams(Context ctx, Display targetDisplay, WindowManager.LayoutParams lp) {
        int[] dispSize = getDisplayBoundsPx(ctx, targetDisplay);
        int dispW = dispSize[0];
        int dispH = dispSize[1];
        int btnW = lp.width > 0 ? lp.width : dp(ctx, BUTTON_SIZE_DP);
        int btnH = lp.height > 0 ? lp.height : dp(ctx, BUTTON_SIZE_DP);

        int x;
        int y;
        if (targetDisplay != null && targetDisplay.getDisplayId() == Display.DEFAULT_DISPLAY) {
            x = dp(ctx, 14);
            y = dp(ctx, 56);
        } else {
            int savedX = LyricPrefs.getBackButtonXPx(appContext);
            int savedY = LyricPrefs.getBackButtonYPx(appContext);
            if (savedX >= 0 && savedY >= 0) {
                x = savedX;
                y = savedY;
            } else {
                x = Math.max(0, carSafeLeftPx) + dp(ctx, 14);
                y = Math.max(0, carSafeTopPx) + dp(ctx, 14);
            }
        }

        if (dispW > btnW) {
            x = Math.max(0, Math.min(dispW - btnW, x));
        } else {
            x = Math.max(0, x);
        }
        if (dispH > btnH) {
            y = Math.max(0, Math.min(dispH - btnH, y));
        } else {
            y = Math.max(0, y);
        }
        lp.x = x;
        lp.y = y;
    }

    private void applyPositionAndUpdate() {
        if (overlayRoot == null || attachedWm == null || attachedContext == null || currentParams == null) {
            return;
        }
        applyPositionToParams(attachedContext, attachedDisplay, currentParams);
        try {
            attachedWm.updateViewLayout(overlayRoot, currentParams);
        } catch (Throwable t) {
            Log.w(TAG, "updateViewLayout err", t);
        }
    }

    private void refreshVisibility() {
        if (overlayRoot == null) return;
        int mode = LyricPrefs.getBackButtonMode(appContext);
        boolean shouldShow;
        if (mode == LyricPrefs.BACK_MODE_OFF) {
            shouldShow = false;
        } else if (mode == LyricPrefs.BACK_MODE_ALWAYS || phonePreviewMode) {
            shouldShow = true;
        } else {
            shouldShow = childAppActiveOnCar && !launcherForegroundOnCar;
        }

        int targetVis = shouldShow ? View.VISIBLE : View.GONE;
        boolean visChanged = overlayRoot.getVisibility() != targetVis;
        if (currentParams != null && attachedWm != null) {
            int desiredFlags = shouldShow
                    ? (currentParams.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                    : (currentParams.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            if (desiredFlags != currentParams.flags) {
                currentParams.flags = desiredFlags;
                try {
                    attachedWm.updateViewLayout(overlayRoot, currentParams);
                } catch (Throwable ignored) {}
            }
        }
        if (visChanged) {
            overlayRoot.setVisibility(targetVis);
            if (shouldShow) {
                wakeButtonAlpha();
            } else {
                mainHandler.removeCallbacks(idleDimRunnable);
            }
        }
    }

    private void wakeButtonAlpha() {
        mainHandler.removeCallbacks(idleDimRunnable);
        if (buttonView != null) {
            buttonView.animate().cancel();
            buttonView.setAlpha(1.0f);
        }
        mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS);
    }

    private void setupTouchHandling(final BackButtonView btn, final Context ctx) {
        final float touchSlopPx = dp(ctx, 10);
        btn.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private int startLpX;
            private int startLpY;
            private boolean dragging;
            private boolean longPressed;

            private final Runnable longPressRunnable = new Runnable() {
                @Override
                public void run() {
                    if (!dragging && !suppressSyntheticTouch) {
                        longPressed = true;
                        btn.setPressedVisual(false);
                        btn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        returnToCarLauncher();
                    }
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (suppressSyntheticTouch) {
                    return true;
                }
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    startLpX = currentParams != null ? currentParams.x : 0;
                    startLpY = currentParams != null ? currentParams.y : 0;
                    dragging = false;
                    longPressed = false;
                    wakeButtonAlpha();
                    btn.setPressedVisual(true);
                    mainHandler.removeCallbacks(longPressRunnable);
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                    return true;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (longPressed) return true;
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > touchSlopPx) {
                        dragging = true;
                        mainHandler.removeCallbacks(longPressRunnable);
                    }
                    if (dragging && currentParams != null && attachedWm != null && overlayRoot != null) {
                        int[] dispSize = getDisplayBoundsPx(ctx, attachedDisplay);
                        int maxX = Math.max(0, dispSize[0] - currentParams.width);
                        int maxY = Math.max(0, dispSize[1] - currentParams.height);
                        int newX = Math.max(0, Math.min(maxX, startLpX + Math.round(dx)));
                        int newY = Math.max(0, Math.min(maxY, startLpY + Math.round(dy)));
                        if (newX != currentParams.x || newY != currentParams.y) {
                            currentParams.x = newX;
                            currentParams.y = newY;
                            try {
                                attachedWm.updateViewLayout(overlayRoot, currentParams);
                            } catch (Throwable ignored) {}
                        }
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_UP) {
                    mainHandler.removeCallbacks(longPressRunnable);
                    btn.setPressedVisual(false);
                    wakeButtonAlpha();
                    if (dragging) {
                        if (currentParams != null && requestedDisplayId != Display.DEFAULT_DISPLAY) {
                            LyricPrefs.setBackButtonPosPx(appContext, currentParams.x, currentParams.y);
                        }
                    } else if (!longPressed) {
                        handleBackTap();
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    mainHandler.removeCallbacks(longPressRunnable);
                    btn.setPressedVisual(false);
                    wakeButtonAlpha();
                    return true;
                }
                return false;
            }
        });
    }

    private void handleBackTap() {
        final int targetId = actualAttachedDisplayId != Display.INVALID_DISPLAY
                ? actualAttachedDisplayId
                : requestedDisplayId;
        CarBackAccessibilityService a11y = CarBackAccessibilityService.getInstance();
        if (a11y == null) {
            if (targetId != Display.DEFAULT_DISPLAY) {
                returnToCarLauncher();
                Toast.makeText(appContext,
                        "未启用无障碍，已回到 Car+助手（开启「无障碍」后可在子应用内逐级返回）",
                        Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(appContext,
                        "请先在设置中开启「Car+助手 悬浮返回键」无障碍服务",
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }

        CarBackAccessibilityService.FocusBridge bridge = new CarBackAccessibilityService.FocusBridge() {
            @Override
            public void setTemporarilyFocusable(boolean focusable) {
                setOverlayTemporarilyFocusable(focusable);
            }

            @Override
            public float[] getButtonCenterOnScreen() {
                if (overlayRoot == null || currentParams == null) return null;
                int w = overlayRoot.getWidth() > 0 ? overlayRoot.getWidth() : currentParams.width;
                int h = overlayRoot.getHeight() > 0 ? overlayRoot.getHeight() : currentParams.height;
                int[] loc = new int[2];
                overlayRoot.getLocationOnScreen(loc);
                float cx = loc[0] > 0 || loc[1] > 0 ? (loc[0] + w / 2f) : (currentParams.x + w / 2f);
                float cy = loc[0] > 0 || loc[1] > 0 ? (loc[1] + h / 2f) : (currentParams.y + h / 2f);
                return new float[]{cx, cy};
            }
        };

        a11y.performBackOnDisplay(targetId, bridge, new CarBackAccessibilityService.BackCallback() {
            @Override
            public void onBackResult(boolean dispatched, String hintMessage) {
                if (!dispatched && hintMessage != null && !hintMessage.isEmpty()) {
                    Toast.makeText(appContext, hintMessage, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void setOverlayTemporarilyFocusable(boolean focusable) {
        if (overlayRoot == null || attachedWm == null || currentParams == null) {
            suppressSyntheticTouch = false;
            return;
        }
        if (focusable) {
            suppressSyntheticTouch = true;
            currentParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        } else {
            currentParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        }
        try {
            attachedWm.updateViewLayout(overlayRoot, currentParams);
        } catch (Throwable t) {
            Log.w(TAG, "toggle focusable err", t);
        }
        if (!focusable) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    suppressSyntheticTouch = false;
                }
            }, 25L);
        }
    }

    public void returnToCarLauncher() {
        int targetId = carDisplayId != Display.INVALID_DISPLAY
                ? carDisplayId
                : (requestedDisplayId != Display.INVALID_DISPLAY ? requestedDisplayId : Display.DEFAULT_DISPLAY);
        try {
            Intent intent = new Intent(appContext, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(targetId);
            appContext.startActivity(intent, opts.toBundle());
        } catch (Throwable t) {
            Log.w(TAG, "returnToCarLauncher err", t);
            Toast.makeText(appContext, "返回 Car+助手 失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public void detach() {
        Runnable task = new Runnable() {
            @Override
            public void run() {
                mainHandler.removeCallbacks(idleDimRunnable);
                cancelA11yUpgradeRetry();
                suppressSyntheticTouch = false;
                if (overlayRoot != null && attachedWm != null) {
                    try {
                        attachedWm.removeViewImmediate(overlayRoot);
                    } catch (Throwable ignored) {}
                }
                overlayRoot = null;
                buttonView = null;
                attachedWm = null;
                attachedContext = null;
                attachedDisplay = null;
                currentParams = null;
                requestedDisplayId = Display.INVALID_DISPLAY;
                actualAttachedDisplayId = Display.INVALID_DISPLAY;
                attachedWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                attachMethod = "未挂载";
                notifyStateChanged();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            mainHandler.post(task);
        }
    }

    public String getDiagShort() {
        boolean a11yConn = CarBackAccessibilityService.isConnected();
        int mode = LyricPrefs.getBackButtonMode(appContext);
        if (mode == LyricPrefs.BACK_MODE_OFF) {
            return a11yConn ? "返回键:关 · 无障碍:✓已连" : "返回键:关";
        }
        boolean a11yEn = CarBackAccessibilityService.isEnabledInSettings(appContext);
        String a11yStr = a11yConn ? "无障碍:✓已连" : (a11yEn ? "无障碍:✓待连" : "无障碍:✗");
        return a11yStr;
    }

    private int[] getDisplayBoundsPx(Context ctx, Display targetDisplay) {
        int w = 0;
        int h = 0;
        if (Build.VERSION.SDK_INT >= 30 && ctx != null) {
            try {
                WindowManager wm = ctx.getSystemService(WindowManager.class);
                if (wm != null) {
                    Rect b = wm.getMaximumWindowMetrics().getBounds();
                    w = b.width();
                    h = b.height();
                }
            } catch (Throwable ignored) {}
        }
        if ((w <= 0 || h <= 0) && targetDisplay != null) {
            DisplayMetrics dm = new DisplayMetrics();
            targetDisplay.getRealMetrics(dm);
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        if ((w <= 0 || h <= 0) && ctx != null) {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        return new int[]{Math.max(1, w), Math.max(1, h)};
    }

    private void notifyStateChanged() {
        final Runnable r = onStateChanged;
        if (r != null) {
            mainHandler.post(r);
        }
    }

    private static int dp(Context ctx, int val) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, ctx.getResources().getDisplayMetrics());
    }

    private static final class BackButtonView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrowPath = new Path();
        private final float strokePx;
        private boolean pressedVisual = false;

        BackButtonView(Context context) {
            super(context);
            float density = context.getResources().getDisplayMetrics().density;
            this.strokePx = Math.max(2f, density * 1.4f);

            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(Color.parseColor("#CC141A24"));

            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(strokePx);
            borderPaint.setColor(Color.parseColor("#88FFFFFF"));

            arrowPaint.setStyle(Paint.Style.STROKE);
            arrowPaint.setStrokeCap(Paint.Cap.ROUND);
            arrowPaint.setStrokeJoin(Paint.Join.ROUND);
            arrowPaint.setStrokeWidth(Math.max(3f, density * 2.5f));
            arrowPaint.setColor(Color.WHITE);
        }

        void setPressedVisual(boolean pressed) {
            if (this.pressedVisual == pressed) return;
            this.pressedVisual = pressed;
            bgPaint.setColor(Color.parseColor(pressed ? "#EE2D486E" : "#CC141A24"));
            setScaleX(pressed ? 0.92f : 1.0f);
            setScaleY(pressed ? 0.92f : 1.0f);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float radius = Math.min(w, h) * 0.5f - strokePx;

            canvas.drawCircle(cx, cy, radius, bgPaint);
            canvas.drawCircle(cx, cy, radius, borderPaint);

            // Crisp left arrow (←) centered optically
            float halfShaft = radius * 0.40f;
            float headSize = radius * 0.30f;
            float tipX = cx - halfShaft;
            float tailX = cx + halfShaft;

            arrowPath.reset();
            arrowPath.moveTo(tipX + headSize, cy - headSize);
            arrowPath.lineTo(tipX, cy);
            arrowPath.lineTo(tipX + headSize, cy + headSize);
            canvas.drawPath(arrowPath, arrowPaint);
            canvas.drawLine(tipX + strokePx * 0.5f, cy, tailX, cy, arrowPaint);
        }
    }
}
