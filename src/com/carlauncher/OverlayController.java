package com.carlauncher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class OverlayController {

    private static final String TAG = "CarLyrics";
    // WindowManager.LayoutParams.TYPE_PRESENTATION (FIRST_SYSTEM_WINDOW + 37 = 2037, @hide in SDK).
    // Non-system-alert window type for public presentation secondary displays; immune to
    // AOSP's global mForceHideNonSystemOverlayWindow when the phone locks.
    private static final int TYPE_PRESENTATION_WINDOW = WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW + 37;
    private static final long A11Y_UPGRADE_RETRY_DELAY_MS = 650L;
    private static final int LYRIC_TEXT_COLOR = Color.WHITE;
    private static final float LYRIC_TEXT_ALPHA = 1.0f;
    private static final long PROMOTE_DURATION_MS = 420L;
    private static final long CROSSFADE_DURATION_MS = 280L;
    private static final long FADE_IN_DURATION_MS = 240L;
    private static final long FADE_OUT_DURATION_MS = 220L;
    private static final long TRANSITION_WATCHDOG_EXTRA_MS = 280L;
    private static final Interpolator PROMOTE_INTERPOLATOR = new PathInterpolator(0.35f, 0.0f, 0.20f, 1.0f);
    private static final Interpolator CROSSFADE_INTERPOLATOR = new PathInterpolator(0.40f, 0.0f, 0.20f, 1.0f);

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final DisplayManager displayManager;

    private Display carDisplay;
    private int carDisplayId = Display.INVALID_DISPLAY;
    private boolean phonePreviewMode = false;

    private WindowManager attachedWm;
    private Presentation attachedPresentation;
    private OverlayRootLayout overlayRoot;
    private LyricStageLayout pillContainer;
    private LinearLayout linesColumn;
    private OutlinedTextView primaryLineView;
    private OutlinedTextView secondaryLineView;
    private LinearLayout exitingColumn;
    private OutlinedTextView exitingPrimaryView;
    private OutlinedTextView exitingSecondaryView;
    private WindowManager.LayoutParams currentParams;
    private Context attachedContext;
    private Display attachedDisplay;
    private int effectiveTextMaxWidthPx = 0;

    private ValueAnimator activeTransition;
    private ViewTreeObserver.OnPreDrawListener pendingPreDraw;
    private Runnable transitionWatchdog;
    private boolean fadingOut = false;
    private int transitionGeneration = 0;

    private int requestedDisplayId = Display.INVALID_DISPLAY;
    private int actualAttachedDisplayId = Display.INVALID_DISPLAY;
    private int attachedWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    private int attachedDisplayFlags = 0;
    private int a11yFailedDisplayId = Display.INVALID_DISPLAY;
    private int a11yRetryScheduledDisplayId = Display.INVALID_DISPLAY;
    private Runnable a11yUpgradeRetryRunnable;
    private String attachMethod = "未挂载";
    private String lastError = "";
    private String presentationProbeError = "";
    private boolean isShowingContent = false;

    private String lastPrimaryText = "";
    private String lastSecondaryText = "";
    private Runnable onDiagChanged;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
            if (displayId != Display.DEFAULT_DISPLAY) {
                Log.i(TAG, "Display added: #" + displayId);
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
                Log.i(TAG, "Car display removed: #" + displayId);
                carDisplay = null;
                carDisplayId = Display.INVALID_DISPLAY;
                if (requestedDisplayId == displayId) {
                    detach();
                }
                notifyDiag();
            }
        }

        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId == requestedDisplayId && overlayRoot != null) {
                applyLayoutSettings();
            }
        }
    };

    public OverlayController(Context context) {
        this.appContext = context.getApplicationContext();
        this.displayManager = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }
    }

    public void setOnDiagChanged(Runnable r) {
        this.onDiagChanged = r;
    }

    public boolean hasOverlayPermission() {
        return Settings.canDrawOverlays(appContext);
    }

    public int getCarDisplayId() {
        return carDisplayId;
    }

    public int getActualAttachedDisplayId() {
        return actualAttachedDisplayId;
    }

    public boolean isAttached() {
        return overlayRoot != null && (attachedWm != null || attachedPresentation != null);
    }

    public boolean isLockscreenProofAttached() {
        return isAttached() && isLockscreenImmuneType(attachedWindowType);
    }

    private static boolean isLockscreenImmuneType(int type) {
        return type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                || type == TYPE_PRESENTATION_WINDOW
                || type == WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION;
    }

    public void onAccessibilityStateChanged() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                a11yFailedDisplayId = Display.INVALID_DISPLAY;
                a11yRetryScheduledDisplayId = Display.INVALID_DISPLAY;
                cancelA11yUpgradeRetry();
                if (phonePreviewMode || !LyricPrefs.isEnabled(appContext)) {
                    notifyDiag();
                    return;
                }
                if (carDisplay != null) {
                    boolean a11yReady = CarBackAccessibilityService.getInstance() != null;
                    boolean needUpgrade = a11yReady
                            && (!isAttached()
                                    || attachedWindowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
                    boolean lostA11y = !a11yReady
                            && isAttached()
                            && attachedWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                    if (needUpgrade || lostA11y) {
                        attachToDisplay(carDisplay, null);
                    }
                }
                notifyDiag();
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
                if (phonePreviewMode || !LyricPrefs.isEnabled(appContext)) return;
                if (carDisplay == null || carDisplayId != displayId) return;
                if (CarBackAccessibilityService.getInstance() == null) return;
                if (isAttached() && attachedWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                    return;
                }
                a11yFailedDisplayId = Display.INVALID_DISPLAY;
                attachToDisplay(carDisplay, null);
            }
        };
        mainHandler.postDelayed(a11yUpgradeRetryRunnable, A11Y_UPGRADE_RETRY_DELAY_MS);
    }

    public boolean isPhonePreviewMode() {
        return phonePreviewMode;
    }

    public void setPhonePreviewMode(final boolean enabled, final Activity optionalActivity) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                phonePreviewMode = enabled;
                if (enabled) {
                    Display defaultDisplay = displayManager != null
                            ? displayManager.getDisplay(Display.DEFAULT_DISPLAY)
                            : null;
                    if (defaultDisplay != null) {
                        attachToDisplay(defaultDisplay, optionalActivity);
                        if (lastPrimaryText.isEmpty()) {
                            updateLyrics("♪ 悬浮歌词预览（已开启点击穿透）", "播放 Apple Music / YT Music 将自动同步歌词", true);
                        } else {
                            updateLyrics(lastPrimaryText, lastSecondaryText, true);
                        }
                    }
                } else {
                    if (carDisplay != null && LyricPrefs.isEnabled(appContext)) {
                        attachToDisplay(carDisplay, optionalActivity);
                    } else {
                        detach();
                    }
                }
                notifyDiag();
            }
        });
    }

    public void remountDisplay(final Display display, final Activity optionalActivity) {
        if (display == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                int targetId = display.getDisplayId();
                if (targetId != Display.DEFAULT_DISPLAY) {
                    phonePreviewMode = false;
                    carDisplay = display;
                    carDisplayId = targetId;
                }
                detach();
                if (LyricPrefs.isEnabled(appContext) || phonePreviewMode) {
                    attachToDisplay(display, optionalActivity);
                }
                notifyDiag();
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
                int newId = display.getDisplayId();
                boolean changed = (carDisplayId != newId);
                carDisplay = display;
                carDisplayId = newId;
                Log.i(TAG, "Captured car display #" + newId + " name=" + display.getName());
                if (LyricPrefs.isEnabled(appContext) && !phonePreviewMode) {
                    boolean canUpgradeA11y = CarBackAccessibilityService.getInstance() != null
                            && attachedWindowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            && a11yFailedDisplayId != newId;
                    boolean lostA11y = attachedWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            && CarBackAccessibilityService.getInstance() == null;
                    if (changed || !isAttached() || requestedDisplayId != newId || canUpgradeA11y || lostA11y) {
                        attachToDisplay(display, optionalActivity);
                    }
                }
                notifyDiag();
            }
        });
    }

    public void tryAttachBestDisplay(final Activity optionalActivity) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!LyricPrefs.isEnabled(appContext) && !phonePreviewMode) {
                    detach();
                    notifyDiag();
                    return;
                }
                if (phonePreviewMode) {
                    Display d0 = displayManager != null ? displayManager.getDisplay(Display.DEFAULT_DISPLAY) : null;
                    if (d0 != null) {
                        attachToDisplay(d0, optionalActivity);
                    }
                    notifyDiag();
                    return;
                }
                if (carDisplay != null) {
                    attachToDisplay(carDisplay, optionalActivity);
                } else if (displayManager != null) {
                    Display[] displays = displayManager.getDisplays();
                    for (Display d : displays) {
                        if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                            carDisplay = d;
                            carDisplayId = d.getDisplayId();
                            attachToDisplay(d, optionalActivity);
                            break;
                        }
                    }
                }
                notifyDiag();
            }
        });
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
            applyLayoutSettings();
            return;
        }

        if (!isSecondary && !hasOverlayPermission()) {
            lastError = "未授予悬浮窗权限";
            attachMethod = "等待权限";
            notifyDiag();
            return;
        }

        detach();

        lastError = "";
        presentationProbeError = "";
        requestedDisplayId = targetId;
        actualAttachedDisplayId = Display.INVALID_DISPLAY;
        attachedDisplayFlags = targetDisplay.getFlags();

        // Tier 1 (Car display + Accessibility connected): TYPE_ACCESSIBILITY_OVERLAY (Layer 31).
        // 100% immune to AOSP's global mForceHideNonSystemOverlayWindow when the phone locks,
        // regardless of virtual display flags.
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
            // AMS may still be registering the display's overlay token right after onDisplayAdded.
            scheduleA11yUpgradeRetry(targetId);
        }

        // Tier 2 (Car display, zero extra permissions): TYPE_PRESENTATION / TYPE_PRIVATE_PRESENTATION
        // (Layer 3, above all normal app windows). Not a system-alert window type, so AOSP's
        // global mForceHideNonSystemOverlayWindow will NOT hide it when the phone locks.
        if (isSecondary) {
            Display presDisplay = findPresentationDisplay(targetDisplay);
            boolean inPresCategory = (presDisplay != null);
            Display effectivePresDisp = presDisplay != null ? presDisplay : targetDisplay;
            int presType = 0;
            String presLabel = null;
            if ((attachedDisplayFlags & Display.FLAG_PRIVATE) != 0) {
                presType = WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION;
                presLabel = "PrivatePresentation";
            } else if ((attachedDisplayFlags & Display.FLAG_PRESENTATION) != 0 || inPresCategory) {
                presType = TYPE_PRESENTATION_WINDOW;
                presLabel = "Presentation";
            }
            if (presType != 0) {
                StringBuilder probeErr = new StringBuilder();
                probeErr.append("cat=").append(inPresCategory ? "Y" : "N");

                // P1: Official API 31+ createWindowContext(display, TYPE_PRESENTATION)
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        Context winCtx = appContext.createWindowContext(effectivePresDisp, presType, null);
                        WindowManager wm = winCtx.getSystemService(WindowManager.class);
                        if (wm != null && addOverlayView(winCtx, wm, effectivePresDisp, presType, presLabel)) {
                            return;
                        }
                        probeErr.append(" P1=nullWM");
                    } catch (Throwable t) {
                        probeErr.append(" P1=").append(formatShortError(t));
                        Log.w(TAG, "Tier 2a (" + presLabel + " WindowContext) failed on display #" + targetId, t);
                    }
                }

                // P2: createDisplayContext(display) + TYPE_PRESENTATION
                try {
                    Context dispCtx = appContext.createDisplayContext(effectivePresDisp);
                    WindowManager wm = (WindowManager) dispCtx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null && addOverlayView(dispCtx, wm, effectivePresDisp, presType, presLabel)) {
                        return;
                    }
                    probeErr.append(" P2=nullWM");
                } catch (Throwable t) {
                    probeErr.append(" P2=").append(formatShortError(t));
                    Log.w(TAG, "Tier 2b (" + presLabel + " DisplayContext) failed on display #" + targetId, t);
                }

                // P3: Official SDK android.app.Presentation dialog with Application context
                try {
                    if (addOverlayViaPresentation(appContext, effectivePresDisp, presType, presLabel + "(Dlg)")) {
                        return;
                    }
                    probeErr.append(" P3=false");
                } catch (Throwable t) {
                    probeErr.append(" P3=").append(formatShortError(t));
                    Log.w(TAG, "Tier 2c (" + presLabel + " Dialog/App) failed on display #" + targetId, t);
                }

                // P4: Official SDK android.app.Presentation dialog with Activity context
                if (optionalActivity != null && !optionalActivity.isFinishing()) {
                    try {
                        if (addOverlayViaPresentation(optionalActivity, effectivePresDisp, presType, presLabel + "(ActDlg)")) {
                            return;
                        }
                        probeErr.append(" P4=false");
                    } catch (Throwable t) {
                        probeErr.append(" P4=").append(formatShortError(t));
                        Log.w(TAG, "Tier 2d (" + presLabel + " Dialog/Act) failed on display #" + targetId, t);
                    }
                }

                presentationProbeError = probeErr.toString();
            } else {
                presentationProbeError = "noPresFlag(cat=N)";
            }
        }

        // Tier 3 (Phone preview #0, or car display fallback): TYPE_APPLICATION_OVERLAY
        if (!hasOverlayPermission()) {
            lastError = "未授予悬浮窗权限";
            attachMethod = "等待权限";
            notifyDiag();
            return;
        }

        // Strategy 1: Official API 31+ createWindowContext(display, TYPE_APPLICATION_OVERLAY, null)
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

        // Strategy 2: createDisplayContext(display) -> WindowManager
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

        // Strategy 3: Activity's WindowManager if activity is on the exact targetDisplay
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
        notifyDiag();
    }

    private boolean addOverlayView(
            Context ctx, WindowManager wm, final Display targetDisplay,
            final int windowType, final String method) {
        OverlayRootLayout root = buildOverlayView(ctx, targetDisplay);
        WindowManager.LayoutParams lp = buildLayoutParams(ctx, targetDisplay, windowType, root);

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                Display attachedDisp = v.getDisplay();
                actualAttachedDisplayId = attachedDisp != null ? attachedDisp.getDisplayId() : Display.INVALID_DISPLAY;
                Log.i(TAG, "Overlay attached via " + method + " type=" + windowType
                        + " requested=#" + targetDisplay.getDisplayId()
                        + " actual=#" + actualAttachedDisplayId
                        + " flags=0x" + Integer.toHexString(targetDisplay.getFlags()));
                notifyDiag();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                // no-op
            }
        });

        wm.addView(root, lp);
        this.attachedPresentation = null;
        this.attachedWm = wm;
        this.overlayRoot = root;
        this.attachedContext = ctx;
        this.attachedDisplay = targetDisplay;
        this.currentParams = lp;
        this.attachedWindowType = windowType;
        this.attachedDisplayFlags = targetDisplay.getFlags();
        this.attachMethod = method;
        this.lastError = "";

        applyCurrentTextToViews();
        notifyDiag();
        return true;
    }

    private Display findPresentationDisplay(Display targetDisplay) {
        if (displayManager == null || targetDisplay == null) return null;
        try {
            Display[] presDisplays = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
            if (presDisplays == null) return null;
            int targetId = targetDisplay.getDisplayId();
            for (Display d : presDisplays) {
                if (d != null && d.getDisplayId() == targetId) {
                    return d;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String formatShortError(Throwable t) {
        if (t == null) return "null";
        String name = t.getClass().getSimpleName();
        String msg = t.getMessage();
        if (msg == null || msg.isEmpty()) return name;
        msg = msg.replace('\n', ' ').trim();
        if (msg.length() > 72) {
            msg = msg.substring(0, 72) + "…";
        }
        return name + ":" + msg;
    }

    private boolean addOverlayViaPresentation(
            Context outerCtx, final Display targetDisplay, final int windowType, final String method) {
        LyricPresentation pres = new LyricPresentation(outerCtx, targetDisplay);
        pres.create();
        Window win = pres.getWindow();
        if (win == null) {
            try { pres.dismiss(); } catch (Throwable ignored) {}
            return false;
        }
        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        win.setDimAmount(0f);

        Context presCtx = pres.getContext();
        OverlayRootLayout root = buildOverlayView(presCtx, targetDisplay);
        pres.setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View decor = win.getDecorView();
        if (decor != null) {
            decor.setPadding(0, 0, 0, 0);
            decor.setBackground(null);
        }

        WindowManager.LayoutParams lp = win.getAttributes();
        lp.width = computeFixedWindowWidth(presCtx, targetDisplay);
        lp.height = computeFixedWindowHeight(presCtx, targetDisplay);
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = (lp.flags & ~WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }
        applyPositionToParams(presCtx, targetDisplay, lp, root);
        win.setAttributes(lp);

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                Display attachedDisp = v.getDisplay();
                actualAttachedDisplayId = attachedDisp != null ? attachedDisp.getDisplayId() : Display.INVALID_DISPLAY;
                Log.i(TAG, "Overlay attached via " + method + " type=" + windowType
                        + " requested=#" + targetDisplay.getDisplayId()
                        + " actual=#" + actualAttachedDisplayId
                        + " flags=0x" + Integer.toHexString(targetDisplay.getFlags()));
                notifyDiag();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                // no-op
            }
        });

        try {
            pres.show();
        } catch (Throwable t) {
            try { pres.dismiss(); } catch (Throwable ignored) {}
            throw t;
        }

        this.attachedPresentation = pres;
        this.attachedWm = null;
        this.overlayRoot = root;
        this.attachedContext = presCtx;
        this.attachedDisplay = targetDisplay;
        this.currentParams = lp;
        this.attachedWindowType = windowType;
        this.attachedDisplayFlags = targetDisplay.getFlags();
        this.attachMethod = method;
        this.lastError = "";

        applyCurrentTextToViews();
        notifyDiag();
        return true;
    }

    private int computeDisplayWidth(Context ctx, Display targetDisplay) {
        int dispWidth = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                WindowManager wm = ctx.getSystemService(WindowManager.class);
                if (wm != null) {
                    Rect bounds = wm.getMaximumWindowMetrics().getBounds();
                    dispWidth = bounds.width();
                }
            } catch (Throwable ignored) {}
        }
        int resWidth = ctx.getResources().getDisplayMetrics().widthPixels;
        if (resWidth > dispWidth) {
            dispWidth = resWidth;
        }
        if (dispWidth <= 0 && targetDisplay != null) {
            DisplayMetrics dm = new DisplayMetrics();
            targetDisplay.getRealMetrics(dm);
            dispWidth = dm.widthPixels;
        }
        return Math.max(dp(ctx, 260), dispWidth);
    }

    private int computeDisplayHeight(Context ctx, Display targetDisplay) {
        int dispH = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                WindowManager wm = ctx.getSystemService(WindowManager.class);
                if (wm != null) {
                    dispH = wm.getMaximumWindowMetrics().getBounds().height();
                }
            } catch (Throwable ignored) {}
        }
        if (dispH <= 0 && targetDisplay != null) {
            DisplayMetrics dm = new DisplayMetrics();
            targetDisplay.getRealMetrics(dm);
            dispH = dm.heightPixels;
        }
        if (dispH <= 0) {
            dispH = ctx.getResources().getDisplayMetrics().heightPixels;
        }
        return Math.max(dp(ctx, 180), dispH);
    }

    private int computeScreenMaxPillWidth(Context ctx, Display targetDisplay) {
        int dispWidth = computeDisplayWidth(ctx, targetDisplay);
        int maxPillWidth = (int) (dispWidth * 0.86f);
        return Math.max(dp(ctx, 260), maxPillWidth);
    }

    private int computeFixedWindowWidth(Context ctx, Display targetDisplay) {
        int screenMaxW = computeScreenMaxPillWidth(ctx, targetDisplay);
        int innerPadH = pillContainer != null
                ? (pillContainer.getPaddingLeft() + pillContainer.getPaddingRight())
                : dp(ctx, 36);
        int textMaxW = effectiveTextMaxWidthPx > 0
                ? effectiveTextMaxWidthPx
                : Math.max(dp(ctx, 160), screenMaxW - innerPadH);
        int desiredW = textMaxW + innerPadH;
        return Math.max(dp(ctx, 180), Math.min(screenMaxW, desiredW));
    }

    private void updateMaxPillWidth(Context ctx, Display targetDisplay) {
        int maxWindowW = computeScreenMaxPillWidth(ctx, targetDisplay);
        int innerPadH = pillContainer != null
                ? (pillContainer.getPaddingLeft() + pillContainer.getPaddingRight())
                : 0;
        int screenTextMaxW = Math.max(dp(ctx, 160), maxWindowW - innerPadH);

        int limitSp = LyricPrefs.getMaxWidthSp(appContext);
        int textMaxW;
        if (limitSp > 0) {
            int textPadH = primaryLineView != null
                    ? (primaryLineView.getPaddingLeft() + primaryLineView.getPaddingRight())
                    : dp(ctx, 10);
            int limitPx = spToPx(ctx, limitSp) + textPadH;
            textMaxW = Math.max(dp(ctx, 100), Math.min(screenTextMaxW, limitPx));
        } else {
            textMaxW = screenTextMaxW;
        }

        effectiveTextMaxWidthPx = textMaxW;
        if (primaryLineView != null) {
            primaryLineView.setMaxWidth(textMaxW);
        }
        if (secondaryLineView != null) {
            secondaryLineView.setMaxWidth(textMaxW);
        }
        if (exitingPrimaryView != null) {
            exitingPrimaryView.setMaxWidth(textMaxW);
        }
        if (exitingSecondaryView != null) {
            exitingSecondaryView.setMaxWidth(textMaxW);
        }
    }

    private boolean willPrimaryWrap(String text) {
        if (text == null || text.isEmpty() || primaryLineView == null) {
            return false;
        }
        if (text.indexOf('\n') >= 0) {
            return true;
        }
        int availW = effectiveTextMaxWidthPx
                - primaryLineView.getCompoundPaddingLeft()
                - primaryLineView.getCompoundPaddingRight();
        if (availW <= 0) {
            return false;
        }
        TextPaint tp = primaryLineView.getPaint();
        if (tp == null) {
            return false;
        }
        StaticLayout layout = StaticLayout.Builder
                .obtain(text, 0, text.length(), tp, availW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(primaryLineView.getIncludeFontPadding())
                .setLineSpacing(primaryLineView.getLineSpacingExtra(), primaryLineView.getLineSpacingMultiplier())
                .setBreakStrategy(primaryLineView.getBreakStrategy())
                .setHyphenationFrequency(primaryLineView.getHyphenationFrequency())
                .setEllipsize(TextUtils.TruncateAt.END)
                .setEllipsizedWidth(availW)
                .setMaxLines(2)
                .build();
        return layout.getLineCount() > 1;
    }

    private boolean shouldShowSecondary(String primaryText, String secondaryText) {
        if (!LyricPrefs.isTwoLines(appContext)) {
            return false;
        }
        if (secondaryText == null || secondaryText.isEmpty()) {
            return false;
        }
        return !willPrimaryWrap(primaryText);
    }

    private int computeFixedWindowHeight(Context ctx, Display targetDisplay) {
        int sp = LyricPrefs.getFontSizeSp(appContext);
        // Reserve room for strictly <= 2 visual lines + pill padding + smooth animation travel.
        int neededDp = Math.round(sp * 2.7f + 56f);
        int desiredPx = dp(ctx, Math.max(116, neededDp));
        int dispH = computeDisplayHeight(ctx, targetDisplay);
        if (dispH > 0) {
            desiredPx = Math.min(desiredPx, Math.max(dp(ctx, 110), dispH - dp(ctx, 12)));
        }
        return desiredPx;
    }

    private int computeTopHeadroomPx(Context ctx) {
        int pos = LyricPrefs.getPosition(appContext);
        if (pos == LyricPrefs.POS_BOTTOM) {
            return 0;
        }
        int yOffDp = LyricPrefs.getYOffsetDp(appContext);
        int phoneStatusExtra = (requestedDisplayId == Display.DEFAULT_DISPLAY) ? 36 : 0;
        int baseYDp = yOffDp + phoneStatusExtra + (pos == LyricPrefs.POS_UPPER_MID ? 80 : 0);
        return Math.min(dp(ctx, 16), dp(ctx, Math.max(0, baseYDp)));
    }

    private void applyPillAnchorInWrapper() {
        if (pillContainer == null) return;
        FrameLayout.LayoutParams lp = (pillContainer.getLayoutParams() instanceof FrameLayout.LayoutParams)
                ? (FrameLayout.LayoutParams) pillContainer.getLayoutParams()
                : new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        pillContainer.setLayoutParams(lp);
    }

    private OverlayRootLayout buildOverlayView(Context ctx, Display targetDisplay) {
        OverlayRootLayout wrapper = new OverlayRootLayout(ctx);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);

        pillContainer = new LyricStageLayout(ctx);

        linesColumn = new LinearLayout(ctx);
        linesColumn.setOrientation(LinearLayout.VERTICAL);
        linesColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        linesColumn.setClipChildren(false);
        linesColumn.setClipToPadding(false);

        int textPadH = dp(ctx, 5);
        int textPadV = dp(ctx, 2);

        primaryLineView = new OutlinedTextView(ctx);
        primaryLineView.setTextColor(LYRIC_TEXT_COLOR);
        primaryLineView.setAlpha(LYRIC_TEXT_ALPHA);
        primaryLineView.setTypeface(Typeface.DEFAULT_BOLD);
        primaryLineView.setGravity(Gravity.CENTER);
        primaryLineView.setMaxLines(2);
        primaryLineView.setEllipsize(TextUtils.TruncateAt.END);
        primaryLineView.setPadding(textPadH, textPadV, textPadH, textPadV);

        secondaryLineView = new OutlinedTextView(ctx);
        secondaryLineView.setTextColor(LYRIC_TEXT_COLOR);
        secondaryLineView.setAlpha(LYRIC_TEXT_ALPHA);
        secondaryLineView.setTypeface(Typeface.DEFAULT_BOLD);
        secondaryLineView.setGravity(Gravity.CENTER);
        secondaryLineView.setMaxLines(1);
        secondaryLineView.setEllipsize(TextUtils.TruncateAt.END);
        secondaryLineView.setPadding(textPadH, dp(ctx, 1), textPadH, dp(ctx, 1));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(ctx, 2);

        exitingColumn = new LinearLayout(ctx);
        exitingColumn.setOrientation(LinearLayout.VERTICAL);
        exitingColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        exitingColumn.setClipChildren(false);
        exitingColumn.setClipToPadding(false);
        exitingColumn.setVisibility(View.GONE);

        exitingPrimaryView = new OutlinedTextView(ctx);
        exitingPrimaryView.setTextColor(LYRIC_TEXT_COLOR);
        exitingPrimaryView.setAlpha(LYRIC_TEXT_ALPHA);
        exitingPrimaryView.setTypeface(Typeface.DEFAULT_BOLD);
        exitingPrimaryView.setGravity(Gravity.CENTER);
        exitingPrimaryView.setMaxLines(2);
        exitingPrimaryView.setEllipsize(TextUtils.TruncateAt.END);
        exitingPrimaryView.setPadding(textPadH, textPadV, textPadH, textPadV);

        exitingSecondaryView = new OutlinedTextView(ctx);
        exitingSecondaryView.setTextColor(LYRIC_TEXT_COLOR);
        exitingSecondaryView.setAlpha(LYRIC_TEXT_ALPHA);
        exitingSecondaryView.setTypeface(Typeface.DEFAULT_BOLD);
        exitingSecondaryView.setGravity(Gravity.CENTER);
        exitingSecondaryView.setMaxLines(1);
        exitingSecondaryView.setEllipsize(TextUtils.TruncateAt.END);
        exitingSecondaryView.setPadding(textPadH, dp(ctx, 1), textPadH, dp(ctx, 1));
        exitingSecondaryView.setVisibility(View.GONE);
        LinearLayout.LayoutParams exitSubLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        exitSubLp.topMargin = dp(ctx, 2);

        linesColumn.addView(primaryLineView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        linesColumn.addView(secondaryLineView, subLp);

        exitingColumn.addView(exitingPrimaryView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        exitingColumn.addView(exitingSecondaryView, exitSubLp);

        pillContainer.addView(linesColumn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        pillContainer.addView(exitingColumn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        pillContainer.bindChildren(linesColumn, exitingColumn);

        wrapper.addView(pillContainer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        wrapper.setVisibility(View.GONE);

        applyFontSettings(ctx);
        applyBackgroundStyle(ctx);
        applyPillAnchorInWrapper();
        updateMaxPillWidth(ctx, targetDisplay);
        return wrapper;
    }

    private void applyBackgroundStyle(Context ctx) {
        if (pillContainer == null) return;
        int alphaPct = LyricPrefs.getBgAlphaPct(appContext);
        int sp = LyricPrefs.getFontSizeSp(appContext);
        if (alphaPct <= 0) {
            pillContainer.setBackground(null);
            pillContainer.setIncludeGhostInWidth(true);
            pillContainer.setClipChildren(false);
            pillContainer.setClipToPadding(false);
            pillContainer.setClipToOutline(false);
            int padH = dp(ctx, 6);
            int padV = dp(ctx, 1);
            pillContainer.setPadding(padH, padV, padH, padV);
            float primaryStrokeW = Math.max(3f, dp(ctx, sp >= 32 ? 4 : 3));
            int outlineShadowColor = Color.argb(235, 0, 0, 0);
            if (primaryLineView != null) {
                primaryLineView.setOutlineStyle(true, primaryStrokeW, outlineShadowColor);
                primaryLineView.setShadowLayer(6f, 0f, 2f, outlineShadowColor);
            }
            if (exitingPrimaryView != null) {
                exitingPrimaryView.setOutlineStyle(true, primaryStrokeW, outlineShadowColor);
                exitingPrimaryView.setShadowLayer(6f, 0f, 2f, outlineShadowColor);
            }
            float secondaryStrokeW = Math.max(2f, dp(ctx, sp >= 32 ? 3 : 2));
            if (secondaryLineView != null) {
                secondaryLineView.setOutlineStyle(true, secondaryStrokeW, outlineShadowColor);
                secondaryLineView.setShadowLayer(5f, 0f, 1.5f, outlineShadowColor);
            }
            if (exitingSecondaryView != null) {
                exitingSecondaryView.setOutlineStyle(true, secondaryStrokeW, outlineShadowColor);
                exitingSecondaryView.setShadowLayer(5f, 0f, 1.5f, outlineShadowColor);
            }
        } else {
            int alpha = (int) (alphaPct * 2.55f);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(Color.argb(alpha, 14, 18, 26));
            gd.setCornerRadius(dp(ctx, 18));
            int strokeAlpha = Math.max(20, (int) (alphaPct * 0.75f));
            gd.setStroke(Math.max(1, dp(ctx, 1)), Color.argb(strokeAlpha, 255, 255, 255));
            pillContainer.setBackground(gd);
            pillContainer.setIncludeGhostInWidth(false);
            pillContainer.setClipChildren(true);
            pillContainer.setClipToPadding(false);
            pillContainer.setClipToOutline(true);
            int padH = dp(ctx, 18);
            int padV = dp(ctx, 6);
            pillContainer.setPadding(padH, padV, padH, padV);
            int pillShadowColor = Color.argb(210, 0, 0, 0);
            if (primaryLineView != null) {
                primaryLineView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                primaryLineView.setShadowLayer(4f, 0f, 1.5f, pillShadowColor);
            }
            if (exitingPrimaryView != null) {
                exitingPrimaryView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                exitingPrimaryView.setShadowLayer(4f, 0f, 1.5f, pillShadowColor);
            }
            if (secondaryLineView != null) {
                secondaryLineView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                secondaryLineView.setShadowLayer(3.5f, 0f, 1.5f, pillShadowColor);
            }
            if (exitingSecondaryView != null) {
                exitingSecondaryView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                exitingSecondaryView.setShadowLayer(3.5f, 0f, 1.5f, pillShadowColor);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private WindowManager.LayoutParams buildLayoutParams(
            Context ctx, Display targetDisplay, int windowType, OverlayRootLayout targetRoot) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (targetDisplay != null && targetDisplay.getDisplayId() != Display.DEFAULT_DISPLAY
                && windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
            flags |= WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED;
        }

        // Use tight fixed pixel bounds matching the configured max lyric width so lyric updates
        // NEVER trigger WindowManager.relayoutWindow() while preserving full-screen X/Y reach.
        int fixedW = computeFixedWindowWidth(ctx, targetDisplay);
        int fixedH = computeFixedWindowHeight(ctx, targetDisplay);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                fixedW,
                fixedH,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }
        applyPositionToParams(ctx, targetDisplay, lp, targetRoot);
        return lp;
    }

    private void applyPositionToParams(
            Context ctx, Display targetDisplay, WindowManager.LayoutParams lp, OverlayRootLayout targetRoot) {
        int dispW = computeDisplayWidth(ctx, targetDisplay);
        int dispH = computeDisplayHeight(ctx, targetDisplay);
        int winW = Math.max(1, lp.width);
        int winH = Math.max(1, lp.height);

        int pos = LyricPrefs.getPosition(appContext);
        int yOffDp = LyricPrefs.getYOffsetDp(appContext);
        int xOffDp = LyricPrefs.getXOffsetDp(appContext);
        int phoneStatusExtra = (requestedDisplayId == Display.DEFAULT_DISPLAY) ? 36 : 0;

        // Split horizontal offset into WindowManager lp.x (up to display edge) + residual inner shift
        // inside OverlayRootLayout, so the lyric pill can slide all the way to both screen edges even
        // when the fixed window box hits the display boundary.
        int desiredX = dp(ctx, xOffDp);
        int maxWinShiftX = dispW > winW ? (dispW - winW) / 2 : 0;
        int winX = Math.max(-maxWinShiftX, Math.min(maxWinShiftX, desiredX));
        int innerShiftX = desiredX - winX;

        int topHeadroom = computeTopHeadroomPx(ctx);
        boolean anchorBottom = (pos == LyricPrefs.POS_BOTTOM);
        int maxWinY = dispH > winH ? (dispH - winH) : 0;
        int winY;
        int innerShiftY;
        if (anchorBottom) {
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            int desiredY = Math.max(0, dp(ctx, yOffDp));
            winY = Math.min(desiredY, maxWinY);
            innerShiftY = -(desiredY - winY);
        } else {
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            int baseYDp = yOffDp + phoneStatusExtra + (pos == LyricPrefs.POS_UPPER_MID ? 80 : 0);
            int desiredY = Math.max(0, dp(ctx, baseYDp) - topHeadroom);
            winY = Math.min(desiredY, maxWinY);
            innerShiftY = desiredY - winY;
        }

        lp.x = winX;
        lp.y = winY;
        if (targetRoot != null) {
            targetRoot.setPositioning(innerShiftX, innerShiftY, anchorBottom, topHeadroom);
        }
    }

    private void applyFontSettings(Context ctx) {
        if (primaryLineView == null || secondaryLineView == null) return;
        int sp = LyricPrefs.getFontSizeSp(appContext);
        primaryLineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (exitingPrimaryView != null) {
            exitingPrimaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }
        int subSp = Math.max(12, Math.round(sp * 0.72f));
        int subTopMargin = dp(ctx, sp >= 30 ? 3 : 2);
        secondaryLineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp);
        LinearLayout.LayoutParams subLp = (LinearLayout.LayoutParams) secondaryLineView.getLayoutParams();
        if (subLp != null) {
            subLp.topMargin = subTopMargin;
            secondaryLineView.setLayoutParams(subLp);
        }
        if (exitingSecondaryView != null) {
            exitingSecondaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp);
            LinearLayout.LayoutParams exitSubLp = (LinearLayout.LayoutParams) exitingSecondaryView.getLayoutParams();
            if (exitSubLp != null) {
                exitSubLp.topMargin = subTopMargin;
                exitingSecondaryView.setLayoutParams(exitSubLp);
            }
        }
    }

    public void applyLayoutSettings() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!LyricPrefs.isEnabled(appContext) && !phonePreviewMode) {
                    detach();
                    notifyDiag();
                    return;
                }
                if (overlayRoot == null || (attachedWm == null && attachedPresentation == null)
                        || attachedContext == null || currentParams == null) {
                    return;
                }
                cancelActiveTransition();
                applyFontSettings(attachedContext);
                applyBackgroundStyle(attachedContext);
                applyPillAnchorInWrapper();
                updateMaxPillWidth(attachedContext, attachedDisplay);
                syncWindowBoundsAndPosition();
                applyCurrentTextToViews();
            }
        });
    }

    public void updateLyrics(final String primary, final String secondary, final boolean visible) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                String nextPrimary = primary == null ? "" : primary;
                String nextSecondary = secondary == null ? "" : secondary;
                boolean nextVisible = visible && !nextPrimary.isEmpty();

                if (!nextVisible && !isShowingContent && fadingOut) {
                    return;
                }

                if (nextVisible == isShowingContent
                        && nextPrimary.equals(lastPrimaryText)
                        && nextSecondary.equals(lastSecondaryText)
                        && overlayRoot != null
                        && ((overlayRoot.getVisibility() == View.VISIBLE) == nextVisible)) {
                    return;
                }

                boolean wasVisible = isShowingContent
                        && !fadingOut
                        && overlayRoot != null
                        && overlayRoot.getVisibility() == View.VISIBLE;
                boolean wasFadingOut = fadingOut && pillContainer != null;
                float resumeAlpha = wasFadingOut ? Math.max(0f, Math.min(1f, pillContainer.getAlpha())) : 0f;

                boolean twoLines = LyricPrefs.isTwoLines(appContext);
                boolean prevSecondaryVisible = secondaryLineView != null
                        && secondaryLineView.getVisibility() == View.VISIBLE;
                boolean shouldPromote = wasVisible && nextVisible
                        && twoLines
                        && primaryLineView != null
                        && secondaryLineView != null
                        && exitingColumn != null
                        && exitingPrimaryView != null
                        && linesColumn != null
                        && prevSecondaryVisible
                        && !lastSecondaryText.isEmpty()
                        && nextPrimary.equals(lastSecondaryText)
                        && !willPrimaryWrap(nextPrimary);

                String prevPrimary = lastPrimaryText;
                String prevSecondary = lastSecondaryText;
                lastPrimaryText = nextPrimary;
                lastSecondaryText = nextSecondary;
                isShowingContent = nextVisible;

                if (overlayRoot == null || pillContainer == null || linesColumn == null
                        || primaryLineView == null || secondaryLineView == null) {
                    cancelActiveTransition();
                    applyCurrentTextToViews();
                    return;
                }

                if (shouldPromote) {
                    applyPromotedLineTransition(prevPrimary);
                } else if (wasVisible && nextVisible) {
                    applyCrossFadeTransition(prevPrimary, prevSecondary, prevSecondaryVisible);
                } else if (!wasVisible && nextVisible) {
                    applyVisibilityFadeIn(resumeAlpha);
                } else if (wasVisible && !nextVisible) {
                    applyVisibilityFadeOut();
                } else {
                    cancelActiveTransition();
                    applyCurrentTextToViews();
                }
            }
        });
    }

    private void clearTransitionWatchdog() {
        if (transitionWatchdog != null) {
            mainHandler.removeCallbacks(transitionWatchdog);
            transitionWatchdog = null;
        }
    }

    private void scheduleTransitionWatchdog(final int gen, long timeoutMs, final boolean hideOnComplete) {
        clearTransitionWatchdog();
        transitionWatchdog = new Runnable() {
            @Override
            public void run() {
                if (gen != transitionGeneration) return;
                transitionWatchdog = null;
                if (pendingPreDraw != null && pillContainer != null) {
                    try {
                        ViewTreeObserver vto = pillContainer.getViewTreeObserver();
                        if (vto != null && vto.isAlive()) {
                            vto.removeOnPreDrawListener(pendingPreDraw);
                        }
                    } catch (Throwable ignored) {}
                    pendingPreDraw = null;
                }
                if (activeTransition != null) {
                    try {
                        activeTransition.cancel();
                    } catch (Throwable ignored) {}
                    activeTransition = null;
                }
                fadingOut = false;
                resetLineVisualState();
                if (hideOnComplete && !isShowingContent && overlayRoot != null) {
                    overlayRoot.setVisibility(View.GONE);
                }
            }
        };
        mainHandler.postDelayed(transitionWatchdog, timeoutMs);
    }

    private void cancelActiveTransition() {
        transitionGeneration++;
        fadingOut = false;
        clearTransitionWatchdog();
        if (pendingPreDraw != null && pillContainer != null) {
            try {
                ViewTreeObserver vto = pillContainer.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnPreDrawListener(pendingPreDraw);
                }
            } catch (Throwable ignored) {}
            pendingPreDraw = null;
        }
        if (activeTransition != null) {
            try {
                activeTransition.cancel();
            } catch (Throwable ignored) {}
            activeTransition = null;
        }
        resetLineVisualState();
    }

    private static void setViewLayerType(View v, int layerType) {
        if (v != null && v.getLayerType() != layerType) {
            v.setLayerType(layerType, null);
        }
    }

    private void setPromoteHardwareLayers(boolean enabled) {
        int layerType = enabled ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        setViewLayerType(primaryLineView, layerType);
        setViewLayerType(secondaryLineView, layerType);
        setViewLayerType(exitingPrimaryView, layerType);
    }

    private void setCrossFadeHardwareLayers(boolean enabled) {
        int layerType = enabled ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        setViewLayerType(linesColumn, layerType);
        setViewLayerType(exitingColumn, layerType);
    }

    private void setPillHardwareLayer(boolean enabled) {
        int layerType = enabled ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        setViewLayerType(pillContainer, layerType);
    }

    private void clearAllHardwareLayers() {
        setViewLayerType(pillContainer, View.LAYER_TYPE_NONE);
        setViewLayerType(linesColumn, View.LAYER_TYPE_NONE);
        setViewLayerType(exitingColumn, View.LAYER_TYPE_NONE);
        setViewLayerType(primaryLineView, View.LAYER_TYPE_NONE);
        setViewLayerType(secondaryLineView, View.LAYER_TYPE_NONE);
        setViewLayerType(exitingPrimaryView, View.LAYER_TYPE_NONE);
        setViewLayerType(exitingSecondaryView, View.LAYER_TYPE_NONE);
    }

    private void resetLineVisualState() {
        clearAllHardwareLayers();
        if (pillContainer != null) {
            pillContainer.setAlpha(1f);
        }
        if (linesColumn != null) {
            linesColumn.setTranslationX(0f);
            linesColumn.setTranslationY(0f);
            linesColumn.setAlpha(1f);
        }
        if (primaryLineView != null) {
            primaryLineView.setTranslationX(0f);
            primaryLineView.setTranslationY(0f);
            primaryLineView.setScaleX(1f);
            primaryLineView.setScaleY(1f);
            primaryLineView.setAlpha(LYRIC_TEXT_ALPHA);
            primaryLineView.setTextColor(LYRIC_TEXT_COLOR);
        }
        if (secondaryLineView != null) {
            secondaryLineView.setTranslationX(0f);
            secondaryLineView.setTranslationY(0f);
            secondaryLineView.setAlpha(LYRIC_TEXT_ALPHA);
            secondaryLineView.setTextColor(LYRIC_TEXT_COLOR);
        }
        if (exitingColumn != null) {
            exitingColumn.setTranslationX(0f);
            exitingColumn.setTranslationY(0f);
            exitingColumn.setAlpha(0f);
            exitingColumn.setVisibility(View.GONE);
        }
        if (exitingPrimaryView != null) {
            exitingPrimaryView.setTranslationX(0f);
            exitingPrimaryView.setTranslationY(0f);
            exitingPrimaryView.setScaleX(1f);
            exitingPrimaryView.setScaleY(1f);
            exitingPrimaryView.setAlpha(LYRIC_TEXT_ALPHA);
            exitingPrimaryView.setTextColor(LYRIC_TEXT_COLOR);
            exitingPrimaryView.setVisibility(View.VISIBLE);
        }
        if (exitingSecondaryView != null) {
            exitingSecondaryView.setTranslationX(0f);
            exitingSecondaryView.setTranslationY(0f);
            exitingSecondaryView.setAlpha(LYRIC_TEXT_ALPHA);
            exitingSecondaryView.setTextColor(LYRIC_TEXT_COLOR);
            exitingSecondaryView.setVisibility(View.GONE);
        }
    }

    /**
     * Smoothly glides the previous secondary lyric line up into the primary slot
     * using pure GPU RenderNode transforms inside a fixed-size overlay window
     * (zero WindowManager relayouts or per-frame text re-rasterization).
     */
    private void applyPromotedLineTransition(final String exitingPrimaryText) {
        if (overlayRoot == null || pillContainer == null || linesColumn == null
                || primaryLineView == null || secondaryLineView == null
                || exitingColumn == null || exitingPrimaryView == null || attachedContext == null) {
            cancelActiveTransition();
            applyCurrentTextToViews();
            return;
        }

        // Snapshot true wrapper-relative screen Y centers before mutating text
        cancelActiveTransition();
        final int gen = transitionGeneration;

        final int oldPillLeft = pillContainer.getLeft();
        final int oldColLeft = linesColumn.getLeft();
        final int oldPillTop = pillContainer.getTop();
        final int oldColTop = linesColumn.getTop();
        final float oldPrimaryScreenX = oldPillLeft + oldColLeft
                + primaryLineView.getLeft() + primaryLineView.getWidth() * 0.5f;
        final float oldSecondaryScreenX = oldPillLeft + oldColLeft
                + secondaryLineView.getLeft() + secondaryLineView.getWidth() * 0.5f;
        final float oldPrimaryScreenY = oldPillTop + oldColTop
                + primaryLineView.getTop() + primaryLineView.getHeight() * 0.5f;
        final float oldSecondaryScreenY = oldPillTop + oldColTop
                + secondaryLineView.getTop() + secondaryLineView.getHeight() * 0.5f;
        final float fallbackLineH = Math.max(dp(attachedContext, 24), primaryLineView.getLineHeight());

        final int sp = LyricPrefs.getFontSizeSp(appContext);
        final int subSp = Math.max(12, Math.round(sp * 0.72f));
        final float startScale = Math.max(0.55f, Math.min(0.95f, (float) subSp / (float) Math.max(1, sp)));
        final boolean hasNextSecondary = shouldShowSecondary(lastPrimaryText, lastSecondaryText);

        // Update texts without calling WindowManager.updateViewLayout()
        primaryLineView.setText(lastPrimaryText);
        if (hasNextSecondary) {
            secondaryLineView.setText(lastSecondaryText);
            secondaryLineView.setVisibility(View.VISIBLE);
        } else {
            secondaryLineView.setVisibility(View.GONE);
        }

        if (exitingSecondaryView != null) {
            exitingSecondaryView.setVisibility(View.GONE);
        }
        final boolean hasExitingPrimary = exitingPrimaryText != null && !exitingPrimaryText.isEmpty();
        if (hasExitingPrimary) {
            exitingPrimaryView.setText(exitingPrimaryText);
            exitingPrimaryView.setAlpha(1f);
            exitingPrimaryView.setVisibility(View.VISIBLE);
            exitingColumn.setTranslationY(0f);
            exitingColumn.setAlpha(1f);
            exitingColumn.setVisibility(View.VISIBLE);
        } else {
            exitingColumn.setVisibility(View.GONE);
        }

        overlayRoot.setVisibility(View.VISIBLE);

        final ViewTreeObserver vto = pillContainer.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) {
            resetLineVisualState();
            return;
        }

        scheduleTransitionWatchdog(gen, PROMOTE_DURATION_MS + TRANSITION_WATCHDOG_EXTRA_MS, false);

        pendingPreDraw = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (pillContainer != null) {
                    ViewTreeObserver curVto = pillContainer.getViewTreeObserver();
                    if (curVto != null && curVto.isAlive()) {
                        curVto.removeOnPreDrawListener(this);
                    }
                }
                pendingPreDraw = null;
                if (gen != transitionGeneration || primaryLineView == null || secondaryLineView == null
                        || exitingColumn == null || exitingPrimaryView == null
                        || linesColumn == null || attachedContext == null) {
                    return true;
                }

                int newPillLeft = pillContainer.getLeft();
                int newColLeft = linesColumn.getLeft();
                int newPillTop = pillContainer.getTop();
                int newColTop = linesColumn.getTop();
                float newPrimaryScreenX = newPillLeft + newColLeft
                        + primaryLineView.getLeft() + primaryLineView.getWidth() * 0.5f;
                final float startDx = oldSecondaryScreenX > 0f ? (oldSecondaryScreenX - newPrimaryScreenX) : 0f;
                float newPrimaryScreenY = newPillTop + newColTop
                        + primaryLineView.getTop() + primaryLineView.getHeight() * 0.5f;
                float rawStartDy = oldSecondaryScreenY > 0f
                        ? (oldSecondaryScreenY - newPrimaryScreenY)
                        : (fallbackLineH * 0.92f);
                final float startDy = Math.max(-fallbackLineH * 1.5f, Math.min(rawStartDy, fallbackLineH * 2.5f));

                float newExitingScreenX = newPillLeft + exitingColumn.getLeft()
                        + exitingPrimaryView.getLeft() + exitingPrimaryView.getWidth() * 0.5f;
                final float exitStartX = oldPrimaryScreenX > 0f ? (oldPrimaryScreenX - newExitingScreenX) : 0f;
                float newExitingScreenY = newPillTop + exitingColumn.getTop()
                        + exitingPrimaryView.getTop() + exitingPrimaryView.getHeight() * 0.5f;
                final float exitStartY = oldPrimaryScreenY > 0f
                        ? (oldPrimaryScreenY - newExitingScreenY)
                        : 0f;
                final float exitTravel = Math.max(dp(attachedContext, 20), Math.max(fallbackLineH * 0.65f, Math.abs(startDy) * 0.72f));
                final float exitEndY = exitStartY - exitTravel;
                final float subStartY = Math.max(dp(attachedContext, 10), Math.min(dp(attachedContext, 22), Math.max(fallbackLineH * 0.45f, Math.abs(startDy) * 0.48f)));

                primaryLineView.setPivotX(primaryLineView.getWidth() * 0.5f);
                primaryLineView.setPivotY(primaryLineView.getHeight() * 0.5f);
                exitingPrimaryView.setPivotX(exitingPrimaryView.getWidth() * 0.5f);
                exitingPrimaryView.setPivotY(exitingPrimaryView.getHeight() * 0.5f);

                // Cache views into GPU hardware textures for zero CPU redraws during animation
                setPromoteHardwareLayers(true);

                // Apply frame-0 state matching pre-transition screen positions (zero flash / jump)
                primaryLineView.setTranslationX(startDx);
                primaryLineView.setTranslationY(startDy);
                primaryLineView.setScaleX(startScale);
                primaryLineView.setScaleY(startScale);
                primaryLineView.setAlpha(LYRIC_TEXT_ALPHA);

                if (hasExitingPrimary) {
                    exitingColumn.setAlpha(1f);
                    exitingPrimaryView.setTranslationX(exitStartX);
                    exitingPrimaryView.setTranslationY(exitStartY);
                    exitingPrimaryView.setScaleX(1f);
                    exitingPrimaryView.setScaleY(1f);
                    exitingPrimaryView.setAlpha(1f);
                }

                if (hasNextSecondary) {
                    secondaryLineView.setTranslationY(subStartY);
                    secondaryLineView.setAlpha(0f);
                }

                ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(PROMOTE_DURATION_MS);
                anim.setInterpolator(PROMOTE_INTERPOLATOR);
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator animation) {
                        if (gen != transitionGeneration || primaryLineView == null
                                || secondaryLineView == null || exitingPrimaryView == null) {
                            return;
                        }
                        float p = (Float) animation.getAnimatedValue();
                        float linearT = animation.getAnimatedFraction();

                        // 1. Old primary line glides up & dissolves cleanly
                        if (hasExitingPrimary) {
                            float exitFade = Math.min(1f, linearT / 0.58f);
                            float exitAlpha = 1f - exitFade * exitFade;
                            exitingPrimaryView.setTranslationX(exitStartX);
                            exitingPrimaryView.setTranslationY(lerp(exitStartY, exitEndY, p));
                            float exitScale = lerp(1f, 0.94f, p);
                            exitingPrimaryView.setScaleX(exitScale);
                            exitingPrimaryView.setScaleY(exitScale);
                            exitingPrimaryView.setAlpha(Math.max(0f, exitAlpha));
                        }

                        // 2. Promoted line smoothly glides up and scales up via GPU layer
                        primaryLineView.setTranslationX(lerp(startDx, 0f, p));
                        primaryLineView.setTranslationY(lerp(startDy, 0f, p));
                        float sc = lerp(startScale, 1f, p);
                        primaryLineView.setScaleX(sc);
                        primaryLineView.setScaleY(sc);
                        primaryLineView.setAlpha(LYRIC_TEXT_ALPHA);

                        // 3. New secondary line rises gently underneath with subtle stagger
                        if (hasNextSecondary) {
                            float subRaw = Math.max(0f, Math.min(1f, (linearT - 0.18f) / 0.82f));
                            float subEase = PROMOTE_INTERPOLATOR.getInterpolation(subRaw);
                            secondaryLineView.setTranslationY(lerp(subStartY, 0f, subEase));
                            secondaryLineView.setAlpha(subEase * LYRIC_TEXT_ALPHA);
                        }
                    }
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (gen != transitionGeneration) return;
                        activeTransition = null;
                        clearTransitionWatchdog();
                        resetLineVisualState();
                    }
                });
                activeTransition = anim;
                anim.start();
                return true;
            }
        };
        vto.addOnPreDrawListener(pendingPreDraw);
    }

    /**
     * Smooth GPU cross-fade for all non-promotion lyric changes (bilingual lyrics,
     * single-line mode, track changes, seek jumps, lyric source switches).
     */
    private void applyCrossFadeTransition(
            final String prevPrimary, final String prevSecondary, final boolean prevSecondaryVisible) {
        if (overlayRoot == null || pillContainer == null || linesColumn == null
                || primaryLineView == null || secondaryLineView == null
                || exitingColumn == null || exitingPrimaryView == null || exitingSecondaryView == null) {
            cancelActiveTransition();
            applyCurrentTextToViews();
            return;
        }

        cancelActiveTransition();
        final int gen = transitionGeneration;

        final float oldColCenterX = pillContainer.getLeft() + linesColumn.getLeft() + linesColumn.getWidth() * 0.5f;
        final int oldColTopScreen = pillContainer.getTop() + linesColumn.getTop();
        final boolean clippedPill = LyricPrefs.getBgAlphaPct(appContext) > 0;

        // Populate incoming lyric lines
        primaryLineView.setText(lastPrimaryText);
        if (shouldShowSecondary(lastPrimaryText, lastSecondaryText)) {
            secondaryLineView.setText(lastSecondaryText);
            secondaryLineView.setVisibility(View.VISIBLE);
        } else {
            secondaryLineView.setVisibility(View.GONE);
        }

        // Populate outgoing ghost column (1 or 2 lines)
        final boolean hasExiting = prevPrimary != null && !prevPrimary.isEmpty();
        if (hasExiting) {
            exitingPrimaryView.setText(prevPrimary);
            exitingPrimaryView.setAlpha(LYRIC_TEXT_ALPHA);
            exitingPrimaryView.setVisibility(View.VISIBLE);
            if (prevSecondaryVisible && prevSecondary != null && !prevSecondary.isEmpty()) {
                exitingSecondaryView.setText(prevSecondary);
                exitingSecondaryView.setAlpha(LYRIC_TEXT_ALPHA);
                exitingSecondaryView.setVisibility(View.VISIBLE);
            } else {
                exitingSecondaryView.setVisibility(View.GONE);
            }
            exitingColumn.setTranslationY(0f);
            exitingColumn.setAlpha(1f);
            exitingColumn.setVisibility(View.VISIBLE);
        } else {
            exitingColumn.setVisibility(View.GONE);
        }

        overlayRoot.setVisibility(View.VISIBLE);

        final ViewTreeObserver vto = pillContainer.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) {
            resetLineVisualState();
            return;
        }

        scheduleTransitionWatchdog(gen, CROSSFADE_DURATION_MS + TRANSITION_WATCHDOG_EXTRA_MS, false);

        pendingPreDraw = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (pillContainer != null) {
                    ViewTreeObserver curVto = pillContainer.getViewTreeObserver();
                    if (curVto != null && curVto.isAlive()) {
                        curVto.removeOnPreDrawListener(this);
                    }
                }
                pendingPreDraw = null;
                if (gen != transitionGeneration || linesColumn == null || exitingColumn == null
                        || pillContainer == null) {
                    return true;
                }

                if (hasExiting) {
                    int newExitTopScreen = pillContainer.getTop() + exitingColumn.getTop();
                    float exitStartX = 0f;
                    float exitStartY;
                    if (clippedPill) {
                        // Inside a rounded background pill, center the outgoing block so it never jumps outside clip bounds.
                        exitStartY = (linesColumn.getHeight() - exitingColumn.getHeight()) * 0.5f;
                    } else {
                        // Lock outgoing lines to their exact pre-transition screen coordinates (zero jump).
                        float newExitCenterX = pillContainer.getLeft() + exitingColumn.getLeft() + exitingColumn.getWidth() * 0.5f;
                        exitStartX = oldColCenterX > 0f ? (oldColCenterX - newExitCenterX) : 0f;
                        exitStartY = oldColTopScreen - newExitTopScreen;
                    }
                    exitingColumn.setTranslationX(exitStartX);
                    exitingColumn.setTranslationY(exitStartY);
                    exitingColumn.setAlpha(1f);
                }

                setCrossFadeHardwareLayers(true);
                linesColumn.setAlpha(0f);

                ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(CROSSFADE_DURATION_MS);
                anim.setInterpolator(CROSSFADE_INTERPOLATOR);
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator animation) {
                        if (gen != transitionGeneration || linesColumn == null || exitingColumn == null) {
                            return;
                        }
                        float p = (Float) animation.getAnimatedValue();
                        linesColumn.setAlpha(p);
                        if (hasExiting) {
                            exitingColumn.setAlpha(1f - p);
                        }
                    }
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (gen != transitionGeneration) return;
                        activeTransition = null;
                        clearTransitionWatchdog();
                        resetLineVisualState();
                    }
                });
                activeTransition = anim;
                anim.start();
                return true;
            }
        };
        vto.addOnPreDrawListener(pendingPreDraw);
    }

    /**
     * Smooth GPU fade-in when lyrics first appear or resume after pause hide.
     */
    private void applyVisibilityFadeIn(final float startAlpha) {
        if (overlayRoot == null || pillContainer == null || primaryLineView == null || secondaryLineView == null) {
            cancelActiveTransition();
            applyCurrentTextToViews();
            return;
        }

        cancelActiveTransition();
        final int gen = transitionGeneration;

        primaryLineView.setText(lastPrimaryText);
        if (shouldShowSecondary(lastPrimaryText, lastSecondaryText)) {
            secondaryLineView.setText(lastSecondaryText);
            secondaryLineView.setVisibility(View.VISIBLE);
        } else {
            secondaryLineView.setVisibility(View.GONE);
        }

        final float fromAlpha = Math.max(0f, Math.min(0.95f, startAlpha));
        setPillHardwareLayer(true);
        pillContainer.setAlpha(fromAlpha);
        overlayRoot.setVisibility(View.VISIBLE);

        final ViewTreeObserver vto = pillContainer.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) {
            resetLineVisualState();
            return;
        }

        scheduleTransitionWatchdog(gen, FADE_IN_DURATION_MS + TRANSITION_WATCHDOG_EXTRA_MS, false);

        pendingPreDraw = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (pillContainer != null) {
                    ViewTreeObserver curVto = pillContainer.getViewTreeObserver();
                    if (curVto != null && curVto.isAlive()) {
                        curVto.removeOnPreDrawListener(this);
                    }
                }
                pendingPreDraw = null;
                if (gen != transitionGeneration || pillContainer == null) {
                    return true;
                }

                ValueAnimator anim = ValueAnimator.ofFloat(fromAlpha, 1f);
                anim.setDuration(FADE_IN_DURATION_MS);
                anim.setInterpolator(CROSSFADE_INTERPOLATOR);
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator animation) {
                        if (gen != transitionGeneration || pillContainer == null) return;
                        pillContainer.setAlpha((Float) animation.getAnimatedValue());
                    }
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (gen != transitionGeneration) return;
                        activeTransition = null;
                        clearTransitionWatchdog();
                        resetLineVisualState();
                    }
                });
                activeTransition = anim;
                anim.start();
                return true;
            }
        };
        vto.addOnPreDrawListener(pendingPreDraw);
        pillContainer.invalidate();
    }

    /**
     * Smooth GPU fade-out when playback pauses/stops or enters an instrumental break.
     */
    private void applyVisibilityFadeOut() {
        if (overlayRoot == null || pillContainer == null) {
            cancelActiveTransition();
            applyCurrentTextToViews();
            return;
        }

        cancelActiveTransition();
        final int gen = transitionGeneration;
        fadingOut = true;

        final float fromAlpha = Math.max(0.05f, Math.min(1f, pillContainer.getAlpha()));
        setPillHardwareLayer(true);
        scheduleTransitionWatchdog(gen, FADE_OUT_DURATION_MS + TRANSITION_WATCHDOG_EXTRA_MS, true);

        ValueAnimator anim = ValueAnimator.ofFloat(fromAlpha, 0f);
        anim.setDuration(FADE_OUT_DURATION_MS);
        anim.setInterpolator(CROSSFADE_INTERPOLATOR);
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                if (gen != transitionGeneration || pillContainer == null) return;
                pillContainer.setAlpha((Float) animation.getAnimatedValue());
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (gen != transitionGeneration) return;
                activeTransition = null;
                fadingOut = false;
                clearTransitionWatchdog();
                resetLineVisualState();
                if (!isShowingContent && overlayRoot != null) {
                    overlayRoot.setVisibility(View.GONE);
                }
            }
        });
        activeTransition = anim;
        anim.start();
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private void applyCurrentTextToViews() {
        if (overlayRoot == null || primaryLineView == null || secondaryLineView == null) return;
        if (!isShowingContent) {
            overlayRoot.setVisibility(View.GONE);
            return;
        }
        resetLineVisualState();
        primaryLineView.setText(lastPrimaryText);
        if (shouldShowSecondary(lastPrimaryText, lastSecondaryText)) {
            secondaryLineView.setText(lastSecondaryText);
            secondaryLineView.setVisibility(View.VISIBLE);
        } else {
            secondaryLineView.setVisibility(View.GONE);
        }
        overlayRoot.setVisibility(View.VISIBLE);
    }

    private void syncWindowBoundsAndPosition() {
        if (overlayRoot == null || attachedContext == null || currentParams == null) {
            return;
        }
        if (attachedPresentation != null) {
            Window win = attachedPresentation.getWindow();
            if (win != null) {
                WindowManager.LayoutParams lp = win.getAttributes();
                lp.width = computeFixedWindowWidth(attachedContext, attachedDisplay);
                lp.height = computeFixedWindowHeight(attachedContext, attachedDisplay);
                applyPositionToParams(attachedContext, attachedDisplay, lp, overlayRoot);
                try {
                    win.setAttributes(lp);
                    currentParams = lp;
                } catch (Throwable t) {
                    Log.w(TAG, "Presentation setAttributes err", t);
                }
            }
            return;
        }
        if (attachedWm == null) {
            return;
        }
        currentParams.width = computeFixedWindowWidth(attachedContext, attachedDisplay);
        currentParams.height = computeFixedWindowHeight(attachedContext, attachedDisplay);
        applyPositionToParams(attachedContext, attachedDisplay, currentParams, overlayRoot);
        try {
            attachedWm.updateViewLayout(overlayRoot, currentParams);
        } catch (Throwable t) {
            Log.w(TAG, "updateViewLayout err", t);
        }
    }

    public void detach() {
        Runnable task = new Runnable() {
            @Override
            public void run() {
                cancelActiveTransition();
                cancelA11yUpgradeRetry();
                if (attachedPresentation != null) {
                    try {
                        attachedPresentation.dismiss();
                    } catch (Throwable ignored) {}
                    attachedPresentation = null;
                } else if (overlayRoot != null && attachedWm != null) {
                    try {
                        attachedWm.removeViewImmediate(overlayRoot);
                    } catch (Throwable ignored) {}
                }
                overlayRoot = null;
                pillContainer = null;
                linesColumn = null;
                primaryLineView = null;
                secondaryLineView = null;
                exitingColumn = null;
                exitingPrimaryView = null;
                exitingSecondaryView = null;
                attachedWm = null;
                attachedContext = null;
                attachedDisplay = null;
                effectiveTextMaxWidthPx = 0;
                currentParams = null;
                requestedDisplayId = Display.INVALID_DISPLAY;
                actualAttachedDisplayId = Display.INVALID_DISPLAY;
                attachedWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                attachedDisplayFlags = 0;
                attachMethod = "未挂载";
                notifyDiag();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            mainHandler.post(task);
        }
    }

    public String getDiagSummary() {
        if (!isAttached()) {
            if (!hasOverlayPermission()) {
                return "未授悬浮窗权限";
            }
            if (!lastError.isEmpty()) {
                return "挂载失败: " + lastError;
            }
            if (carDisplayId != Display.INVALID_DISPLAY) {
                return "已发现车机屏 #" + carDisplayId + " (未挂载)";
            }
            return "待连接车机屏 (可在手机屏预览)";
        }
        String target = requestedDisplayId == Display.DEFAULT_DISPLAY ? "手机屏 #0" : ("车机屏 #" + requestedDisplayId);
        String detail;
        String extraLine = "";
        if (requestedDisplayId != Display.DEFAULT_DISPLAY) {
            String flagsHex = "f=0x" + Integer.toHexString(attachedDisplayFlags);
            if (isLockscreenImmuneType(attachedWindowType)) {
                detail = attachMethod + "·锁屏保活 " + flagsHex;
            } else {
                detail = attachMethod + " " + flagsHex;
                if (!presentationProbeError.isEmpty()) {
                    extraLine = "\nPres失败: " + presentationProbeError;
                }
            }
        } else {
            detail = attachMethod;
        }
        if (actualAttachedDisplayId == Display.INVALID_DISPLAY) {
            return "已挂载 " + target + " [" + detail + "]" + extraLine;
        }
        if (actualAttachedDisplayId == requestedDisplayId) {
            return "已挂载 " + target + " ✓ [" + detail + "]" + extraLine;
        }
        return "请求 #" + requestedDisplayId + " 但系统重定向至 #" + actualAttachedDisplayId + " [" + detail + "]" + extraLine;
    }

    private void notifyDiag() {
        if (onDiagChanged != null) {
            mainHandler.post(onDiagChanged);
        }
    }

    private static int dp(Context ctx, int val) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, ctx.getResources().getDisplayMetrics());
    }

    private static int spToPx(Context ctx, int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, val, ctx.getResources().getDisplayMetrics()));
    }

    private static final class LyricPresentation extends Presentation {
        LyricPresentation(Context outerContext, Display display) {
            super(outerContext, display, android.R.style.Theme_Translucent_NoTitleBar);
            setCancelable(false);
            setCanceledOnTouchOutside(false);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            Window win = getWindow();
            if (win != null) {
                try {
                    win.requestFeature(Window.FEATURE_NO_TITLE);
                } catch (Throwable ignored) {}
            }
        }
    }

    private static final class OverlayRootLayout extends FrameLayout {
        private int innerShiftXPx = 0;
        private int innerShiftYPx = 0;
        private boolean anchorBottom = false;
        private int topHeadroomPx = 0;

        OverlayRootLayout(Context context) {
            super(context);
        }

        void setPositioning(int shiftX, int shiftY, boolean bottom, int topHeadroom) {
            if (this.innerShiftXPx == shiftX
                    && this.innerShiftYPx == shiftY
                    && this.anchorBottom == bottom
                    && this.topHeadroomPx == topHeadroom) {
                return;
            }
            this.innerShiftXPx = shiftX;
            this.innerShiftYPx = shiftY;
            this.anchorBottom = bottom;
            this.topHeadroomPx = topHeadroom;
            requestLayout();
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int padL = getPaddingLeft();
            int padT = getPaddingTop();
            int padR = getPaddingRight();
            int padB = getPaddingBottom();
            int availW = Math.max(0, (right - left) - padL - padR);
            int availH = Math.max(0, (bottom - top) - padT - padB);

            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();

                int maxShiftX = Math.max(0, (availW - cw) / 2);
                int shiftX = Math.max(-maxShiftX, Math.min(maxShiftX, innerShiftXPx));
                int l = padL + (availW - cw) / 2 + shiftX;

                int t;
                if (anchorBottom) {
                    int baseT = padT + Math.max(0, availH - ch);
                    t = Math.max(padT, Math.min(baseT, baseT + innerShiftYPx));
                } else {
                    int baseT = padT + topHeadroomPx;
                    int maxT = Math.max(baseT, padT + availH - ch);
                    t = Math.max(padT, Math.min(maxT, baseT + innerShiftYPx));
                }
                child.layout(l, t, l + cw, t + ch);
            }
        }
    }

    private static final class LyricStageLayout extends FrameLayout {
        private View contentView;
        private View ghostView;
        private boolean includeGhostInWidth = false;

        LyricStageLayout(Context context) {
            super(context);
        }

        void bindChildren(View content, View ghost) {
            this.contentView = content;
            this.ghostView = ghost;
        }

        void setIncludeGhostInWidth(boolean include) {
            this.includeGhostInWidth = include;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int padH = getPaddingLeft() + getPaddingRight();
            int padV = getPaddingTop() + getPaddingBottom();
            int availW = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE
                    : Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - padH);
            int childWSpec = availW == Integer.MAX_VALUE
                    ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    : MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST);
            int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);

            int contentW = 0;
            int contentH = 0;
            if (contentView != null && contentView.getVisibility() != GONE) {
                contentView.measure(childWSpec, childHSpec);
                contentW = contentView.getMeasuredWidth();
                contentH = contentView.getMeasuredHeight();
            }

            int ghostW = 0;
            if (ghostView != null && ghostView.getVisibility() != GONE) {
                // Measure with UNSPECIFIED width so TextView's own maxWidth preserves
                // its exact pre-exit line wrapping without re-wrapping mid-fade-out.
                int ghostWSpec = includeGhostInWidth
                        ? childWSpec
                        : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                ghostView.measure(ghostWSpec, childHSpec);
                ghostW = ghostView.getMeasuredWidth();
            }

            int desiredW = (includeGhostInWidth ? Math.max(contentW, ghostW) : contentW) + padH;
            int desiredH = contentH + padV;
            setMeasuredDimension(
                    resolveSize(desiredW, widthMeasureSpec),
                    resolveSize(desiredH, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int padL = getPaddingLeft();
            int padT = getPaddingTop();
            int padR = getPaddingRight();
            int innerW = Math.max(0, (right - left) - padL - padR);

            if (contentView != null && contentView.getVisibility() != GONE) {
                int cw = contentView.getMeasuredWidth();
                int ch = contentView.getMeasuredHeight();
                int l = padL + (innerW - cw) / 2;
                contentView.layout(l, padT, l + cw, padT + ch);
            }
            if (ghostView != null && ghostView.getVisibility() != GONE) {
                int gw = ghostView.getMeasuredWidth();
                int gh = ghostView.getMeasuredHeight();
                int l = padL + (innerW - gw) / 2;
                ghostView.layout(l, padT, l + gw, padT + gh);
            }
        }
    }

    private static final class OutlinedTextView extends TextView {
        private boolean outlineEnabled = false;
        private float outlineWidthPx = 4f;
        private int outlineColor = Color.argb(235, 0, 0, 0);

        OutlinedTextView(Context context) {
            super(context);
        }

        void setOutlineStyle(boolean enabled, float widthPx, int color) {
            this.outlineEnabled = enabled;
            this.outlineWidthPx = widthPx;
            this.outlineColor = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Layout layout = getLayout();
            if (outlineEnabled && layout != null) {
                TextPaint tp = getPaint();
                Paint.Style origStyle = tp.getStyle();
                float origStrokeWidth = tp.getStrokeWidth();
                Paint.Join origJoin = tp.getStrokeJoin();
                int origColor = tp.getColor();
                float origShadowRadius = getShadowRadius();
                float origShadowDx = getShadowDx();
                float origShadowDy = getShadowDy();
                int origShadowColor = getShadowColor();

                int availH = getHeight() - getExtendedPaddingTop() - getExtendedPaddingBottom();
                int extraY = Math.max(0, (availH - layout.getHeight()) / 2);

                canvas.save();
                canvas.translate(getCompoundPaddingLeft() - getScrollX(),
                        getExtendedPaddingTop() + extraY - getScrollY());
                tp.setStyle(Paint.Style.STROKE);
                tp.setStrokeJoin(Paint.Join.ROUND);
                tp.setStrokeWidth(outlineWidthPx);
                tp.setColor(outlineColor);
                layout.draw(canvas);
                canvas.restore();

                tp.setStyle(origStyle);
                tp.setStrokeWidth(origStrokeWidth);
                tp.setStrokeJoin(origJoin);
                tp.setColor(origColor);
                tp.clearShadowLayer();
                super.onDraw(canvas);
                if (origShadowRadius > 0f) {
                    tp.setShadowLayer(origShadowRadius, origShadowDx, origShadowDy, origShadowColor);
                }
                return;
            }
            super.onDraw(canvas);
        }
    }
}
