package com.carlauncher;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

public class LyricNotificationListener extends NotificationListenerService {

    private static final String TAG = "CarLyrics";

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "LyricNotificationListener onCreate");
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "LyricNotificationListener connected");
        LyricsEngine.getInstance(getApplicationContext()).onNotificationListenerConnected();
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.i(TAG, "LyricNotificationListener disconnected");
        LyricsEngine.getInstance(getApplicationContext()).onNotificationListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if ("com.apple.android.music".equals(pkg)
                || "com.google.android.apps.youtube.music".equals(pkg)) {
            LyricsEngine.getInstance(getApplicationContext()).refreshSessionsIfAllowed();
        }
    }
}
