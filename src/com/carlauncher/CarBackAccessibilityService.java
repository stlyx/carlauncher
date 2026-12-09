package com.carlauncher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;
import java.util.Locale;

public class CarBackAccessibilityService extends AccessibilityService {

    private static final String TAG = "CarBackA11y";

    public interface FocusBridge {
        void setTemporarilyFocusable(boolean focusable);
        float[] getButtonCenterOnScreen();
    }

    public interface BackCallback {
        void onBackResult(boolean dispatched, String hintMessage);
    }

    public interface ServiceStateListener {
        void onAccessibilityStateChanged();
    }

    private static volatile CarBackAccessibilityService instance;
    private static volatile ServiceStateListener stateListener;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean backInFlight = false;
    private boolean foregroundScanScheduled = false;

    private final Runnable foregroundScanRunnable = new Runnable() {
        @Override
        public void run() {
            foregroundScanScheduled = false;
            reportCarForegroundPackage();
        }
    };

    public static CarBackAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isConnected() {
        return instance != null;
    }

    public static void setStateListener(ServiceStateListener listener) {
        stateListener = listener;
    }

    public static boolean isEnabledInSettings(Context ctx) {
        if (ctx == null) return false;
        try {
            int enabled = Settings.Secure.getInt(
                    ctx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (enabled != 1) return false;
            String flat = Settings.Secure.getString(
                    ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (flat == null || flat.isEmpty()) return false;
            ComponentName expected = new ComponentName(ctx, CarBackAccessibilityService.class);
            String full = expected.flattenToString();
            String shortName = expected.flattenToShortString();
            String explicit = ctx.getPackageName() + "/" + CarBackAccessibilityService.class.getName();

            TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
            splitter.setString(flat);
            while (splitter.hasNext()) {
                String comp = splitter.next();
                if (full.equalsIgnoreCase(comp)
                        || shortName.equalsIgnoreCase(comp)
                        || explicit.equalsIgnoreCase(comp)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "CarBackAccessibilityService connected");
        notifyStateChanged();
        scheduleForegroundScan();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            scheduleForegroundScan();
        }
    }

    @Override
    public void onInterrupt() {
        // no-op
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) {
            instance = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        backInFlight = false;
        Log.i(TAG, "CarBackAccessibilityService unbound");
        notifyStateChanged();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        backInFlight = false;
        notifyStateChanged();
        super.onDestroy();
    }

    private void notifyStateChanged() {
        final ServiceStateListener l = stateListener;
        if (l != null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    l.onAccessibilityStateChanged();
                }
            });
        }
        Context appCtx = getApplicationContext();
        BackOverlayController.getInstance(appCtx).onAccessibilityStateChanged();
        LyricsEngine.getInstance(appCtx).onAccessibilityStateChanged();
    }

    private void scheduleForegroundScan() {
        if (foregroundScanScheduled) return;
        foregroundScanScheduled = true;
        mainHandler.postDelayed(foregroundScanRunnable, 90L);
    }

    public void requestForegroundRefresh() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                reportCarForegroundPackage();
            }
        });
    }

    private void reportCarForegroundPackage() {
        if (Build.VERSION.SDK_INT < 30) return;
        BackOverlayController controller = BackOverlayController.getInstance(getApplicationContext());
        int carDisplayId = controller.getCarDisplayId();
        if (carDisplayId <= Display.DEFAULT_DISPLAY) return;

        String topPkg = findTopAppPackageOnDisplay(carDisplayId);
        if (topPkg != null && !topPkg.isEmpty()) {
            controller.onCarForegroundPackageChanged(carDisplayId, topPkg);
        }
    }

    public void performBackOnDisplay(
            final int targetDisplayId,
            final FocusBridge bridge,
            final BackCallback callback) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                performBackOnMainThread(targetDisplayId, bridge, callback);
            }
        });
    }

    private void performBackOnMainThread(
            final int targetDisplayId,
            final FocusBridge bridge,
            final BackCallback callback) {
        if (backInFlight) {
            return;
        }
        if (targetDisplayId <= Display.DEFAULT_DISPLAY || Build.VERSION.SDK_INT < 30) {
            boolean ok = safeGlobalBack();
            finishCallback(callback, ok, ok ? null : "系统未响应返回操作");
            return;
        }

        DisplayFocusState focusState = inspectDisplayFocus(targetDisplayId);
        Log.d(TAG, "performBack target=#" + targetDisplayId
                + " a11yHasTarget=" + focusState.targetDisplayPresent
                + " activeDisplay=#" + focusState.activeDisplayId);

        // Fast path: car display already holds top focus, no other display is active,
        // or the OEM hides the virtual display from AccessibilityWindowManager.
        if (!focusState.targetDisplayPresent
                || focusState.activeDisplayId == targetDisplayId
                || focusState.activeDisplayId == Display.INVALID_DISPLAY) {
            boolean ok = safeGlobalBack();
            finishCallback(callback, ok, ok ? null : "系统未响应返回操作");
            return;
        }

        // Another display (usually phone #0) currently holds global input focus.
        // Recover focus to targetDisplayId safely by briefly making our own overlay button
        // focusable and tapping its own center via setDisplayId(targetDisplayId), then restoring
        // FLAG_NOT_FOCUSABLE so focus returns to the child app on targetDisplayId.
        if (bridge == null) {
            boolean clicked = tryClickInAppBackNode(targetDisplayId);
            finishCallback(callback, clicked,
                    clicked ? null : "请先轻触车机应用画面再点返回（长按回 Car+助手）");
            return;
        }

        final float[] center = bridge.getButtonCenterOnScreen();
        if (center == null || center.length < 2 || center[0] <= 0f || center[1] <= 0f) {
            boolean clicked = tryClickInAppBackNode(targetDisplayId);
            finishCallback(callback, clicked,
                    clicked ? null : "请先轻触车机应用画面再点返回（长按回 Car+助手）");
            return;
        }

        backInFlight = true;
        final boolean[] completed = new boolean[]{false};

        final Runnable watchdog = new Runnable() {
            @Override
            public void run() {
                if (completed[0]) return;
                completed[0] = true;
                safeSetFocusable(bridge, false);
                backInFlight = false;
                boolean clicked = tryClickInAppBackNode(targetDisplayId);
                finishCallback(callback, clicked,
                        clicked ? null : "请先轻触车机应用画面再点返回（长按回 Car+助手）");
            }
        };
        mainHandler.postDelayed(watchdog, 450L);

        safeSetFocusable(bridge, true);

        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (completed[0]) return;
                boolean dispatched = dispatchSelfFocusTap(targetDisplayId, center[0], center[1], new Runnable() {
                    @Override
                    public void run() {
                        if (completed[0]) return;
                        safeSetFocusable(bridge, false);
                        mainHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (completed[0]) return;
                                completed[0] = true;
                                mainHandler.removeCallbacks(watchdog);
                                backInFlight = false;

                                DisplayFocusState after = inspectDisplayFocus(targetDisplayId);
                                if (!after.targetDisplayPresent
                                        || after.activeDisplayId == targetDisplayId
                                        || after.activeDisplayId == Display.INVALID_DISPLAY) {
                                    boolean ok = safeGlobalBack();
                                    finishCallback(callback, ok, ok ? null : "系统未响应返回操作");
                                } else {
                                    boolean clicked = tryClickInAppBackNode(targetDisplayId);
                                    finishCallback(callback, clicked,
                                            clicked ? null : "请先轻触车机应用画面再点返回（长按回 Car+助手）");
                                }
                            }
                        }, 45L);
                    }
                });

                if (!dispatched && !completed[0]) {
                    completed[0] = true;
                    mainHandler.removeCallbacks(watchdog);
                    safeSetFocusable(bridge, false);
                    backInFlight = false;
                    boolean clicked = tryClickInAppBackNode(targetDisplayId);
                    finishCallback(callback, clicked,
                            clicked ? null : "请先轻触车机应用画面再点返回（长按回 Car+助手）");
                }
            }
        }, 35L);
    }

    private void safeSetFocusable(FocusBridge bridge, boolean focusable) {
        try {
            bridge.setTemporarilyFocusable(focusable);
        } catch (Throwable t) {
            Log.w(TAG, "setTemporarilyFocusable(" + focusable + ") err", t);
        }
    }

    private boolean safeGlobalBack() {
        try {
            return performGlobalAction(GLOBAL_ACTION_BACK);
        } catch (Throwable t) {
            Log.w(TAG, "GLOBAL_ACTION_BACK err", t);
            return false;
        }
    }

    private boolean dispatchSelfFocusTap(int displayId, float x, float y, final Runnable onDone) {
        if (Build.VERSION.SDK_INT < 30) return false;
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0L, 15L);
            GestureDescription gesture = new GestureDescription.Builder()
                    .setDisplayId(displayId)
                    .addStroke(stroke)
                    .build();
            return dispatchGesture(gesture, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    mainHandler.post(onDone);
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    mainHandler.post(onDone);
                }
            }, mainHandler);
        } catch (Throwable t) {
            Log.w(TAG, "dispatchSelfFocusTap err", t);
            return false;
        }
    }

    private static final class DisplayFocusState {
        boolean targetDisplayPresent;
        int activeDisplayId = Display.INVALID_DISPLAY;
    }

    private DisplayFocusState inspectDisplayFocus(int targetDisplayId) {
        DisplayFocusState state = new DisplayFocusState();
        if (Build.VERSION.SDK_INT < 30) {
            return state;
        }
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
            if (all == null) return state;
            List<AccessibilityWindowInfo> targetList = all.get(targetDisplayId);
            state.targetDisplayPresent = targetList != null && !targetList.isEmpty();

            for (int i = 0; i < all.size(); i++) {
                int dispId = all.keyAt(i);
                List<AccessibilityWindowInfo> wins = all.valueAt(i);
                if (wins == null) continue;
                for (AccessibilityWindowInfo w : wins) {
                    if (w != null && w.isActive()) {
                        state.activeDisplayId = dispId;
                        break;
                    }
                }
                if (state.activeDisplayId != Display.INVALID_DISPLAY) {
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "inspectDisplayFocus err", t);
        }
        return state;
    }

    private String findTopAppPackageOnDisplay(int displayId) {
        if (Build.VERSION.SDK_INT < 30) return null;
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
            if (all == null) return null;
            List<AccessibilityWindowInfo> wins = all.get(displayId);
            if (wins == null || wins.isEmpty()) return null;

            AccessibilityWindowInfo bestWin = null;
            int bestLayer = Integer.MIN_VALUE;
            for (AccessibilityWindowInfo w : wins) {
                if (w == null) continue;
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                if (w.getLayer() > bestLayer) {
                    bestLayer = w.getLayer();
                    bestWin = w;
                }
            }
            if (bestWin == null) return null;
            AccessibilityNodeInfo root = bestWin.getRoot();
            if (root == null) return null;
            try {
                CharSequence pkg = root.getPackageName();
                return pkg != null ? pkg.toString() : null;
            } finally {
                recycleNode(root);
            }
        } catch (Throwable t) {
            Log.w(TAG, "findTopAppPackageOnDisplay err", t);
            return null;
        }
    }

    private boolean tryClickInAppBackNode(int displayId) {
        if (Build.VERSION.SDK_INT < 30) return false;
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
            if (all == null) return false;
            List<AccessibilityWindowInfo> wins = all.get(displayId);
            if (wins == null || wins.isEmpty()) return false;

            AccessibilityWindowInfo bestWin = null;
            int bestLayer = Integer.MIN_VALUE;
            for (AccessibilityWindowInfo w : wins) {
                if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                if (w.getLayer() > bestLayer) {
                    bestLayer = w.getLayer();
                    bestWin = w;
                }
            }
            if (bestWin == null) return false;
            Rect winBounds = new Rect();
            bestWin.getBoundsInScreen(winBounds);
            AccessibilityNodeInfo root = bestWin.getRoot();
            if (root == null) return false;
            try {
                int[] visited = new int[]{0};
                return searchAndClickBackNode(root, winBounds, 0, visited);
            } finally {
                recycleNode(root);
            }
        } catch (Throwable t) {
            Log.w(TAG, "tryClickInAppBackNode err", t);
            return false;
        }
    }

    private boolean searchAndClickBackNode(
            AccessibilityNodeInfo node, Rect winBounds, int depth, int[] visited) {
        if (node == null || depth > 12 || visited[0] >= 120) return false;
        visited[0]++;

        if (node.isVisibleToUser() && isBackLabel(node)) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            boolean inTopHalf = winBounds.height() <= 0
                    || bounds.centerY() <= winBounds.top + (winBounds.height() / 2);
            if (inTopHalf) {
                AccessibilityNodeInfo target = findClickableSelfOrParent(node);
                if (target != null) {
                    boolean clicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    if (target != node) {
                        recycleNode(target);
                    }
                    if (clicked) {
                        return true;
                    }
                }
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (searchAndClickBackNode(child, winBounds, depth + 1, visited)) {
                    return true;
                }
            } finally {
                recycleNode(child);
            }
        }
        return false;
    }

    private static boolean isBackLabel(AccessibilityNodeInfo node) {
        if (matchesBackString(node.getContentDescription())) return true;
        return matchesBackString(node.getText());
    }

    private static boolean matchesBackString(CharSequence cs) {
        if (cs == null) return false;
        String s = cs.toString().trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.length() > 16) return false;
        return "返回".equals(s)
                || "返回上一页".equals(s)
                || "返回上一级".equals(s)
                || "转到上一层级".equals(s)
                || "向上导航".equals(s)
                || "后退".equals(s)
                || "back".equals(s)
                || "go back".equals(s)
                || "navigate up".equals(s);
    }

    private static AccessibilityNodeInfo findClickableSelfOrParent(AccessibilityNodeInfo node) {
        if (node.isClickable()) return node;
        AccessibilityNodeInfo cur = node.getParent();
        int hops = 0;
        while (cur != null && hops < 3) {
            if (cur.isClickable()) {
                return cur;
            }
            AccessibilityNodeInfo next = cur.getParent();
            recycleNode(cur);
            cur = next;
            hops++;
        }
        if (cur != null) {
            recycleNode(cur);
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static void recycleNode(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < 33) {
            try {
                node.recycle();
            } catch (Throwable ignored) {}
        }
    }

    private static void finishCallback(BackCallback callback, boolean ok, String hint) {
        if (callback != null) {
            callback.onBackResult(ok, hint);
        }
    }
}
