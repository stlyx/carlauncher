package com.carlauncher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class OverlayController {

    private static final String TAG = "CarLyrics";
    private static final int SECONDARY_TEXT_COLOR = Color.parseColor("#E0EBF8");
    private static final long PROMOTE_DURATION_MS = 320L;
    private static final Interpolator PROMOTE_INTERPOLATOR = new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f);

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final DisplayManager displayManager;

    private Display carDisplay;
    private int carDisplayId = Display.INVALID_DISPLAY;
    private boolean phonePreviewMode = false;

    private WindowManager attachedWm;
    private View overlayRoot;
    private LyricStageLayout pillContainer;
    private LinearLayout linesColumn;
    private OutlinedTextView primaryLineView;
    private OutlinedTextView secondaryLineView;
    private OutlinedTextView exitingPrimaryView;
    private WindowManager.LayoutParams currentParams;
    private Context attachedContext;
    private Display attachedDisplay;

    private ValueAnimator activeTransition;
    private ViewTreeObserver.OnPreDrawListener pendingPreDraw;
    private int transitionGeneration = 0;

    private int requestedDisplayId = Display.INVALID_DISPLAY;
    private int actualAttachedDisplayId = Display.INVALID_DISPLAY;
    private String attachMethod = "未挂载";
    private String lastError = "";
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
        return overlayRoot != null && attachedWm != null;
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
                    if (changed || !isAttached() || requestedDisplayId != newId) {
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
        if (!hasOverlayPermission()) {
            lastError = "未授予悬浮窗权限";
            attachMethod = "等待权限";
            notifyDiag();
            return;
        }

        int targetId = targetDisplay.getDisplayId();
        if (isAttached() && requestedDisplayId == targetId) {
            applyLayoutSettings();
            return;
        }

        detach();

        lastError = "";
        requestedDisplayId = targetId;
        actualAttachedDisplayId = Display.INVALID_DISPLAY;

        // Strategy 1: Official API 31+ createWindowContext(display, TYPE_APPLICATION_OVERLAY, null)
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Context winCtx = appContext.createWindowContext(
                        targetDisplay, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                WindowManager wm = winCtx.getSystemService(WindowManager.class);
                if (wm != null && addOverlayView(winCtx, wm, targetDisplay, "WindowContext(API31+)")) {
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
            if (wm != null && addOverlayView(dispCtx, wm, targetDisplay, "DisplayContext")) {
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
                    if (wm != null && addOverlayView(dispCtx, wm, targetDisplay, "ActivityWM")) {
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

    private boolean addOverlayView(Context ctx, WindowManager wm, final Display targetDisplay, final String method) {
        LinearLayout root = buildOverlayView(ctx, targetDisplay);
        WindowManager.LayoutParams lp = buildLayoutParams(ctx);

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                Display attachedDisp = v.getDisplay();
                actualAttachedDisplayId = attachedDisp != null ? attachedDisp.getDisplayId() : Display.INVALID_DISPLAY;
                Log.i(TAG, "Overlay attached via " + method
                        + " requested=#" + targetDisplay.getDisplayId()
                        + " actual=#" + actualAttachedDisplayId);
                notifyDiag();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                // no-op
            }
        });

        wm.addView(root, lp);
        this.attachedWm = wm;
        this.overlayRoot = root;
        this.attachedContext = ctx;
        this.attachedDisplay = targetDisplay;
        this.currentParams = lp;
        this.attachMethod = method;
        this.lastError = "";

        applyCurrentTextToViews();
        notifyDiag();
        return true;
    }

    private int computeMaxPillWidth(Context ctx, Display targetDisplay) {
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
        int maxPillWidth = (int) (dispWidth * 0.86f);
        return Math.max(dp(ctx, 260), maxPillWidth);
    }

    private void updateMaxPillWidth(Context ctx, Display targetDisplay) {
        int maxWindowW = computeMaxPillWidth(ctx, targetDisplay);
        int innerPadH = pillContainer != null
                ? (pillContainer.getPaddingLeft() + pillContainer.getPaddingRight())
                : 0;
        int textMaxW = Math.max(dp(ctx, 200), maxWindowW - innerPadH);
        if (primaryLineView != null) {
            primaryLineView.setMaxWidth(textMaxW);
        }
        if (secondaryLineView != null) {
            secondaryLineView.setMaxWidth(textMaxW);
        }
        if (exitingPrimaryView != null) {
            exitingPrimaryView.setMaxWidth(textMaxW);
        }
    }

    private LinearLayout buildOverlayView(Context ctx, Display targetDisplay) {
        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setGravity(Gravity.CENTER_HORIZONTAL);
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
        primaryLineView.setTextColor(Color.WHITE);
        primaryLineView.setTypeface(Typeface.DEFAULT_BOLD);
        primaryLineView.setGravity(Gravity.CENTER);
        primaryLineView.setMaxLines(2);
        primaryLineView.setEllipsize(TextUtils.TruncateAt.END);
        primaryLineView.setPadding(textPadH, textPadV, textPadH, textPadV);

        secondaryLineView = new OutlinedTextView(ctx);
        secondaryLineView.setTextColor(SECONDARY_TEXT_COLOR);
        secondaryLineView.setTypeface(Typeface.DEFAULT_BOLD);
        secondaryLineView.setGravity(Gravity.CENTER);
        secondaryLineView.setMaxLines(2);
        secondaryLineView.setEllipsize(TextUtils.TruncateAt.END);
        secondaryLineView.setPadding(textPadH, dp(ctx, 1), textPadH, dp(ctx, 1));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(ctx, 2);

        exitingPrimaryView = new OutlinedTextView(ctx);
        exitingPrimaryView.setTextColor(Color.WHITE);
        exitingPrimaryView.setTypeface(Typeface.DEFAULT_BOLD);
        exitingPrimaryView.setGravity(Gravity.CENTER);
        exitingPrimaryView.setMaxLines(2);
        exitingPrimaryView.setEllipsize(TextUtils.TruncateAt.END);
        exitingPrimaryView.setPadding(textPadH, textPadV, textPadH, textPadV);
        exitingPrimaryView.setVisibility(View.GONE);

        linesColumn.addView(primaryLineView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        linesColumn.addView(secondaryLineView, subLp);

        pillContainer.addView(linesColumn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        pillContainer.addView(exitingPrimaryView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        pillContainer.bindChildren(linesColumn, exitingPrimaryView);

        wrapper.addView(pillContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wrapper.setVisibility(View.GONE);

        applyFontSettings(ctx);
        applyBackgroundStyle(ctx, wrapper);
        updateMaxPillWidth(ctx, targetDisplay);
        return wrapper;
    }

    private void applyBackgroundStyle(Context ctx, View rootView) {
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
            if (rootView != null) {
                rootView.setPadding(0, dp(ctx, 10), 0, 0);
            }
            float primaryStrokeW = Math.max(3f, dp(ctx, sp >= 32 ? 4 : 3));
            if (primaryLineView != null) {
                primaryLineView.setOutlineStyle(true, primaryStrokeW, Color.argb(235, 0, 0, 0));
                primaryLineView.setShadowLayer(6f, 0f, 2f, Color.argb(235, 0, 0, 0));
            }
            if (exitingPrimaryView != null) {
                exitingPrimaryView.setOutlineStyle(true, primaryStrokeW, Color.argb(235, 0, 0, 0));
                exitingPrimaryView.setShadowLayer(6f, 0f, 2f, Color.argb(235, 0, 0, 0));
            }
            if (secondaryLineView != null) {
                float strokeW = Math.max(2f, dp(ctx, sp >= 32 ? 3 : 2));
                secondaryLineView.setOutlineStyle(true, strokeW, Color.argb(220, 0, 0, 0));
                secondaryLineView.setShadowLayer(5f, 0f, 1.5f, Color.argb(220, 0, 0, 0));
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
            if (rootView != null) {
                rootView.setPadding(0, 0, 0, 0);
            }
            if (primaryLineView != null) {
                primaryLineView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                primaryLineView.setShadowLayer(4f, 0f, 1.5f, Color.argb(210, 0, 0, 0));
            }
            if (exitingPrimaryView != null) {
                exitingPrimaryView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                exitingPrimaryView.setShadowLayer(4f, 0f, 1.5f, Color.argb(210, 0, 0, 0));
            }
            if (secondaryLineView != null) {
                secondaryLineView.setOutlineStyle(false, 0f, Color.TRANSPARENT);
                secondaryLineView.setShadowLayer(3f, 0f, 1f, Color.argb(180, 0, 0, 0));
            }
        }
    }

    private WindowManager.LayoutParams buildLayoutParams(Context ctx) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }
        applyPositionToParams(ctx, lp);
        return lp;
    }

    private void applyPositionToParams(Context ctx, WindowManager.LayoutParams lp) {
        int pos = LyricPrefs.getPosition(appContext);
        int yOffDp = LyricPrefs.getYOffsetDp(appContext);
        int xOffDp = LyricPrefs.getXOffsetDp(appContext);
        int phoneStatusExtra = (requestedDisplayId == Display.DEFAULT_DISPLAY) ? 36 : 0;
        int topHeadroomPx = (LyricPrefs.getBgAlphaPct(appContext) <= 0) ? dp(ctx, 10) : 0;
        if (pos == LyricPrefs.POS_BOTTOM) {
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(ctx, yOffDp);
        } else if (pos == LyricPrefs.POS_UPPER_MID) {
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = Math.max(0, dp(ctx, yOffDp + phoneStatusExtra + 80) - topHeadroomPx);
        } else {
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = Math.max(0, dp(ctx, yOffDp + phoneStatusExtra) - topHeadroomPx);
        }
        lp.x = dp(ctx, xOffDp);
    }

    private void applyFontSettings(Context ctx) {
        if (primaryLineView == null || secondaryLineView == null) return;
        int sp = LyricPrefs.getFontSizeSp(appContext);
        primaryLineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (exitingPrimaryView != null) {
            exitingPrimaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }
        int subSp = Math.max(12, Math.round(sp * 0.72f));
        secondaryLineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp);
        LinearLayout.LayoutParams subLp = (LinearLayout.LayoutParams) secondaryLineView.getLayoutParams();
        if (subLp != null) {
            subLp.topMargin = dp(ctx, sp >= 30 ? 3 : 2);
            secondaryLineView.setLayoutParams(subLp);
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
                if (overlayRoot == null || attachedWm == null || attachedContext == null || currentParams == null) {
                    return;
                }
                cancelActiveTransition();
                applyFontSettings(attachedContext);
                applyBackgroundStyle(attachedContext, overlayRoot);
                updateMaxPillWidth(attachedContext, attachedDisplay);
                applyCurrentTextToViews();
                if (!isShowingContent) {
                    applyPositionToParams(attachedContext, currentParams);
                    try {
                        attachedWm.updateViewLayout(overlayRoot, currentParams);
                    } catch (Throwable t) {
                        Log.w(TAG, "updateViewLayout err", t);
                    }
                }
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

                if (nextVisible == isShowingContent
                        && nextPrimary.equals(lastPrimaryText)
                        && nextSecondary.equals(lastSecondaryText)
                        && overlayRoot != null
                        && ((overlayRoot.getVisibility() == View.VISIBLE) == nextVisible)) {
                    return;
                }

                boolean twoLines = LyricPrefs.isTwoLines(appContext);
                boolean shouldPromote = isShowingContent && nextVisible
                        && twoLines
                        && overlayRoot != null
                        && overlayRoot.getVisibility() == View.VISIBLE
                        && primaryLineView != null
                        && secondaryLineView != null
                        && exitingPrimaryView != null
                        && linesColumn != null
                        && secondaryLineView.getVisibility() == View.VISIBLE
                        && !lastSecondaryText.isEmpty()
                        && nextPrimary.equals(lastSecondaryText);

                String prevPrimary = lastPrimaryText;
                lastPrimaryText = nextPrimary;
                lastSecondaryText = nextSecondary;
                isShowingContent = nextVisible;

                if (shouldPromote) {
                    applyPromotedLineTransition(prevPrimary);
                } else {
                    cancelActiveTransition();
                    applyCurrentTextToViews();
                }
            }
        });
    }

    private void cancelActiveTransition() {
        transitionGeneration++;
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

    private void resetLineVisualState() {
        if (primaryLineView != null) {
            primaryLineView.setTranslationY(0f);
            primaryLineView.setScaleX(1f);
            primaryLineView.setScaleY(1f);
            primaryLineView.setAlpha(1f);
            primaryLineView.setTextColor(Color.WHITE);
        }
        if (secondaryLineView != null) {
            secondaryLineView.setTranslationY(0f);
            secondaryLineView.setAlpha(1f);
        }
        if (exitingPrimaryView != null) {
            exitingPrimaryView.setTranslationY(0f);
            exitingPrimaryView.setScaleX(1f);
            exitingPrimaryView.setScaleY(1f);
            exitingPrimaryView.setAlpha(0f);
            exitingPrimaryView.setVisibility(View.GONE);
        }
    }

    /**
     * Smoothly glides the previous secondary lyric line up into the primary slot
     * (interpolating position, scale, opacity, and brightness) while gently fading
     * out the old primary line and revealing the new secondary line underneath.
     */
    private void applyPromotedLineTransition(final String exitingPrimaryText) {
        if (overlayRoot == null || pillContainer == null || linesColumn == null
                || primaryLineView == null || secondaryLineView == null
                || exitingPrimaryView == null || attachedContext == null) {
            cancelActiveTransition();
            applyCurrentTextToViews();
            return;
        }

        // Snapshot resting layout geometry before mutating text
        cancelActiveTransition();
        final int gen = transitionGeneration;

        final float oldPrimaryCenterY = primaryLineView.getTop() + primaryLineView.getHeight() * 0.5f;
        final float oldSecondaryCenterY = secondaryLineView.getTop() + secondaryLineView.getHeight() * 0.5f;
        final int oldStageHeight = linesColumn.getHeight();
        final float fallbackLineH = Math.max(dp(attachedContext, 24), primaryLineView.getLineHeight());

        final int sp = LyricPrefs.getFontSizeSp(appContext);
        final int subSp = Math.max(12, Math.round(sp * 0.72f));
        final float startScale = Math.max(0.55f, Math.min(0.95f, (float) subSp / (float) Math.max(1, sp)));
        final boolean isBottomAnchored = LyricPrefs.getPosition(appContext) == LyricPrefs.POS_BOTTOM;
        final boolean hasNextSecondary = LyricPrefs.isTwoLines(appContext) && !lastSecondaryText.isEmpty();

        // Populate new primary/secondary + ghost exiting primary
        primaryLineView.setText(lastPrimaryText);
        if (hasNextSecondary) {
            secondaryLineView.setText(lastSecondaryText);
            secondaryLineView.setVisibility(View.VISIBLE);
        } else {
            secondaryLineView.setVisibility(View.GONE);
        }

        if (exitingPrimaryText != null && !exitingPrimaryText.isEmpty()) {
            exitingPrimaryView.setText(exitingPrimaryText);
            exitingPrimaryView.setAlpha(1f);
            exitingPrimaryView.setVisibility(View.VISIBLE);
        } else {
            exitingPrimaryView.setVisibility(View.GONE);
        }

        overlayRoot.setVisibility(View.VISIBLE);
        syncWindowWidthAndLayout();

        final ViewTreeObserver vto = pillContainer.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) {
            resetLineVisualState();
            return;
        }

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
                        || exitingPrimaryView == null || linesColumn == null || attachedContext == null) {
                    return true;
                }

                int newStageHeight = linesColumn.getHeight();
                float stageShiftY = isBottomAnchored ? (float) (oldStageHeight - newStageHeight) : 0f;

                float newPrimaryCenterY = primaryLineView.getTop() + primaryLineView.getHeight() * 0.5f;
                float rawStartDy = (oldSecondaryCenterY - stageShiftY) - newPrimaryCenterY;
                if (oldSecondaryCenterY <= 0f || rawStartDy < fallbackLineH * 0.30f) {
                    rawStartDy = fallbackLineH * 0.92f;
                }
                final float startDy = Math.min(rawStartDy, fallbackLineH * 2.2f);

                float exitingCenterNow = exitingPrimaryView.getHeight() * 0.5f;
                final float exitStartY = (oldPrimaryCenterY - stageShiftY) - exitingCenterNow;
                final float exitEndY = exitStartY - Math.max(dp(attachedContext, 14), startDy * 0.68f);
                final float subStartY = Math.max(dp(attachedContext, 9), Math.min(dp(attachedContext, 20), startDy * 0.45f));

                primaryLineView.setPivotX(primaryLineView.getWidth() * 0.5f);
                primaryLineView.setPivotY(primaryLineView.getHeight() * 0.5f);
                exitingPrimaryView.setPivotX(exitingPrimaryView.getWidth() * 0.5f);
                exitingPrimaryView.setPivotY(exitingPrimaryView.getHeight() * 0.5f);

                // Apply frame-0 visual state immediately before the first draw (zero flash)
                primaryLineView.setTranslationY(startDy);
                primaryLineView.setScaleX(startScale);
                primaryLineView.setScaleY(startScale);
                primaryLineView.setAlpha(0.86f);
                primaryLineView.setTextColor(SECONDARY_TEXT_COLOR);

                if (exitingPrimaryView.getVisibility() == View.VISIBLE) {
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

                        // 1. Old primary line drifts upward & fades out swiftly
                        if (exitingPrimaryView.getVisibility() == View.VISIBLE) {
                            float exitFade = Math.min(1f, linearT / 0.62f);
                            float exitAlpha = 1f - exitFade * exitFade;
                            exitingPrimaryView.setTranslationY(lerp(exitStartY, exitEndY, p));
                            float exitScale = lerp(1f, 0.94f, p);
                            exitingPrimaryView.setScaleX(exitScale);
                            exitingPrimaryView.setScaleY(exitScale);
                            exitingPrimaryView.setAlpha(Math.max(0f, exitAlpha));
                        }

                        // 2. Promoted secondary line glides up into primary slot, scaling & brightening
                        primaryLineView.setTranslationY(lerp(startDy, 0f, p));
                        float sc = lerp(startScale, 1f, p);
                        primaryLineView.setScaleX(sc);
                        primaryLineView.setScaleY(sc);
                        primaryLineView.setAlpha(lerp(0.86f, 1f, p));
                        primaryLineView.setTextColor(blendColor(SECONDARY_TEXT_COLOR, Color.WHITE, p));

                        // 3. New secondary line rises gently into place with a slight stagger
                        if (hasNextSecondary) {
                            float subRaw = Math.max(0f, Math.min(1f, (linearT - 0.14f) / 0.86f));
                            float subEase = PROMOTE_INTERPOLATOR.getInterpolation(subRaw);
                            secondaryLineView.setTranslationY(lerp(subStartY, 0f, subEase));
                            secondaryLineView.setAlpha(subEase);
                        }
                    }
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (gen != transitionGeneration) return;
                        activeTransition = null;
                        resetLineVisualState();
                        syncWindowWidthAndLayout();
                    }
                });
                activeTransition = anim;
                anim.start();
                return true;
            }
        };
        vto.addOnPreDrawListener(pendingPreDraw);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static int blendColor(int c1, int c2, float t) {
        float inv = 1f - t;
        int a = Math.round(Color.alpha(c1) * inv + Color.alpha(c2) * t);
        int r = Math.round(Color.red(c1) * inv + Color.red(c2) * t);
        int g = Math.round(Color.green(c1) * inv + Color.green(c2) * t);
        int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * t);
        return Color.argb(a, r, g, b);
    }

    private void applyCurrentTextToViews() {
        if (overlayRoot == null || primaryLineView == null || secondaryLineView == null) return;
        if (!isShowingContent) {
            overlayRoot.setVisibility(View.GONE);
            return;
        }
        resetLineVisualState();
        primaryLineView.setText(lastPrimaryText);
        boolean twoLines = LyricPrefs.isTwoLines(appContext);
        if (twoLines && !lastSecondaryText.isEmpty()) {
            secondaryLineView.setText(lastSecondaryText);
            secondaryLineView.setVisibility(View.VISIBLE);
        } else {
            secondaryLineView.setVisibility(View.GONE);
        }
        overlayRoot.setVisibility(View.VISIBLE);
        syncWindowWidthAndLayout();
    }

    private void syncWindowWidthAndLayout() {
        if (overlayRoot == null || pillContainer == null || attachedWm == null
                || attachedContext == null || currentParams == null) {
            return;
        }
        int maxWindowW = computeMaxPillWidth(attachedContext, attachedDisplay);
        updateMaxPillWidth(attachedContext, attachedDisplay);

        // Using an explicit pixel width (instead of WRAP_CONTENT) bypasses Android
        // ViewRootImpl.measureHierarchy()'s 320dp dialog-width clamp on overlay windows.
        int wSpec = View.MeasureSpec.makeMeasureSpec(maxWindowW, View.MeasureSpec.AT_MOST);
        int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        pillContainer.measure(wSpec, hSpec);
        int measuredW = pillContainer.getMeasuredWidth();
        int desiredW = measuredW > 0
                ? Math.min(maxWindowW, measuredW + dp(attachedContext, 4))
                : maxWindowW;
        currentParams.width = desiredW;
        applyPositionToParams(attachedContext, currentParams);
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
                if (overlayRoot != null && attachedWm != null) {
                    try {
                        attachedWm.removeViewImmediate(overlayRoot);
                    } catch (Throwable ignored) {}
                }
                overlayRoot = null;
                pillContainer = null;
                linesColumn = null;
                primaryLineView = null;
                secondaryLineView = null;
                exitingPrimaryView = null;
                attachedWm = null;
                attachedContext = null;
                attachedDisplay = null;
                currentParams = null;
                requestedDisplayId = Display.INVALID_DISPLAY;
                actualAttachedDisplayId = Display.INVALID_DISPLAY;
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
        if (!hasOverlayPermission()) {
            return "未授悬浮窗权限";
        }
        if (!isAttached()) {
            if (!lastError.isEmpty()) {
                return "挂载失败: " + lastError;
            }
            if (carDisplayId != Display.INVALID_DISPLAY) {
                return "已发现车机屏 #" + carDisplayId + " (未挂载)";
            }
            return "待连接车机屏 (可在手机屏预览)";
        }
        String target = requestedDisplayId == Display.DEFAULT_DISPLAY ? "手机屏 #0" : ("车机屏 #" + requestedDisplayId);
        if (actualAttachedDisplayId == Display.INVALID_DISPLAY) {
            return "已挂载 " + target + " [" + attachMethod + "]";
        }
        if (actualAttachedDisplayId == requestedDisplayId) {
            return "已挂载 " + target + " ✓ [" + attachMethod + "]";
        }
        return "请求 #" + requestedDisplayId + " 但系统重定向至 #" + actualAttachedDisplayId + " [" + attachMethod + "]";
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
