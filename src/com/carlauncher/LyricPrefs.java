package com.carlauncher;

import android.content.Context;
import android.content.SharedPreferences;

public final class LyricPrefs {

    private static final String PREFS = "car_lyrics_prefs";

    public static final int POS_TOP = 0;
    public static final int POS_BOTTOM = 1;
    public static final int POS_UPPER_MID = 2;

    public static final int SOURCE_NETEASE_FIRST = 0;
    public static final int SOURCE_LRCLIB_FIRST = 1;
    public static final int SOURCE_LYRICSPLUS_FIRST = 2;

    public static final int BACK_MODE_AUTO = 0;
    public static final int BACK_MODE_ALWAYS = 1;
    public static final int BACK_MODE_OFF = 2;

    private static final String KEY_ENABLED = "lyrics_enabled";
    private static final String KEY_ONLY_AM_YTM = "only_am_ytm";
    private static final String KEY_POSITION = "overlay_position";
    private static final String KEY_Y_OFFSET_DP = "overlay_y_offset_dp";
    private static final String KEY_X_OFFSET_DP = "overlay_x_offset_dp";
    private static final String KEY_TWO_LINES = "overlay_two_lines";
    private static final String KEY_TRAD_TO_SIMP = "lyrics_trad_to_simp";
    private static final String KEY_FONT_SP = "overlay_font_sp";
    private static final String KEY_MAX_WIDTH_SP = "overlay_max_width_sp";
    private static final String KEY_OFFSET_MS = "lyrics_offset_ms";
    private static final String KEY_ALPHA_PCT = "overlay_alpha_pct";
    private static final String KEY_SOURCE_PREF = "lyrics_source_pref";
    private static final String KEY_LYRICSPLUS_URL = "lyricsplus_custom_url";
    private static final String KEY_BACK_MODE = "back_overlay_mode";
    private static final String KEY_BACK_X_PX = "back_overlay_x_px";
    private static final String KEY_BACK_Y_PX = "back_overlay_y_px";
    private static final String KEY_CAR_DOCK_LEFT_PX = "car_dock_left_px";

    public static final int MIN_FONT_SP = 14;
    public static final int MAX_FONT_SP = 48;
    public static final int DEFAULT_FONT_SP = 26;

    public static final int MAX_WIDTH_AUTO = 0;
    public static final int MIN_MAX_WIDTH_SP = 160;
    public static final int MAX_MAX_WIDTH_SP = 960;
    public static final int DEFAULT_MAX_WIDTH_SP = 600;
    public static final int WIDTH_STEP_SP = 20;

    private LyricPrefs() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static boolean isOnlyAppleAndYt(Context ctx) {
        return sp(ctx).getBoolean(KEY_ONLY_AM_YTM, true);
    }

    public static void setOnlyAppleAndYt(Context ctx, boolean only) {
        sp(ctx).edit().putBoolean(KEY_ONLY_AM_YTM, only).apply();
    }

    public static int getPosition(Context ctx) {
        return sp(ctx).getInt(KEY_POSITION, POS_TOP);
    }

    public static void setPosition(Context ctx, int pos) {
        sp(ctx).edit().putInt(KEY_POSITION, pos).apply();
    }

    public static int getYOffsetDp(Context ctx) {
        return sp(ctx).getInt(KEY_Y_OFFSET_DP, 8);
    }

    public static void setYOffsetDp(Context ctx, int dp) {
        int clamped = Math.max(0, Math.min(500, dp));
        sp(ctx).edit().putInt(KEY_Y_OFFSET_DP, clamped).apply();
    }

    public static int getXOffsetDp(Context ctx) {
        return sp(ctx).getInt(KEY_X_OFFSET_DP, 0);
    }

    public static void setXOffsetDp(Context ctx, int dp) {
        int clamped = Math.max(-800, Math.min(800, dp));
        sp(ctx).edit().putInt(KEY_X_OFFSET_DP, clamped).apply();
    }

    public static boolean isTwoLines(Context ctx) {
        return sp(ctx).getBoolean(KEY_TWO_LINES, true);
    }

    public static void setTwoLines(Context ctx, boolean twoLines) {
        sp(ctx).edit().putBoolean(KEY_TWO_LINES, twoLines).apply();
    }

    public static boolean isTradToSimp(Context ctx) {
        return sp(ctx).getBoolean(KEY_TRAD_TO_SIMP, true);
    }

    public static void setTradToSimp(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean(KEY_TRAD_TO_SIMP, enabled).apply();
    }

    public static int getFontSizeSp(Context ctx) {
        int raw = sp(ctx).getInt(KEY_FONT_SP, DEFAULT_FONT_SP);
        return Math.max(MIN_FONT_SP, Math.min(MAX_FONT_SP, raw));
    }

    public static void setFontSizeSp(Context ctx, int spVal) {
        int clamped = Math.max(MIN_FONT_SP, Math.min(MAX_FONT_SP, spVal));
        sp(ctx).edit().putInt(KEY_FONT_SP, clamped).apply();
    }

    public static int getMaxWidthSp(Context ctx) {
        int raw = sp(ctx).getInt(KEY_MAX_WIDTH_SP, DEFAULT_MAX_WIDTH_SP);
        if (raw <= 0) {
            return MAX_WIDTH_AUTO;
        }
        return Math.max(MIN_MAX_WIDTH_SP, Math.min(MAX_MAX_WIDTH_SP, raw));
    }

    public static void setMaxWidthSp(Context ctx, int spVal) {
        int safe = spVal <= 0
                ? MAX_WIDTH_AUTO
                : Math.max(MIN_MAX_WIDTH_SP, Math.min(MAX_MAX_WIDTH_SP, spVal));
        sp(ctx).edit().putInt(KEY_MAX_WIDTH_SP, safe).apply();
    }

    public static int getOffsetMs(Context ctx) {
        return sp(ctx).getInt(KEY_OFFSET_MS, 0);
    }

    public static void setOffsetMs(Context ctx, int ms) {
        int clamped = Math.max(-5000, Math.min(5000, ms));
        sp(ctx).edit().putInt(KEY_OFFSET_MS, clamped).apply();
    }

    public static int getBgAlphaPct(Context ctx) {
        int raw = sp(ctx).getInt(KEY_ALPHA_PCT, 76);
        return Math.max(0, Math.min(95, raw));
    }

    public static void setBgAlphaPct(Context ctx, int pct) {
        int clamped = Math.max(0, Math.min(95, pct));
        sp(ctx).edit().putInt(KEY_ALPHA_PCT, clamped).apply();
    }

    public static int getPreferredSource(Context ctx) {
        int val = sp(ctx).getInt(KEY_SOURCE_PREF, SOURCE_NETEASE_FIRST);
        if (val == SOURCE_LRCLIB_FIRST || val == SOURCE_LYRICSPLUS_FIRST) {
            return val;
        }
        return SOURCE_NETEASE_FIRST;
    }

    public static void setPreferredSource(Context ctx, int pref) {
        int safe = (pref == SOURCE_LRCLIB_FIRST || pref == SOURCE_LYRICSPLUS_FIRST)
                ? pref : SOURCE_NETEASE_FIRST;
        sp(ctx).edit().putInt(KEY_SOURCE_PREF, safe).apply();
    }

    public static String getLyricsPlusUrl(Context ctx) {
        String raw = sp(ctx).getString(KEY_LYRICSPLUS_URL, "");
        String norm = normalizeLyricsPlusBaseUrl(raw);
        return norm == null ? "" : norm;
    }

    public static boolean setLyricsPlusUrl(Context ctx, String rawUrl) {
        String norm = normalizeLyricsPlusBaseUrl(rawUrl);
        if (norm == null) {
            return false;
        }
        if (norm.isEmpty()) {
            sp(ctx).edit().remove(KEY_LYRICSPLUS_URL).apply();
        } else {
            sp(ctx).edit().putString(KEY_LYRICSPLUS_URL, norm).apply();
        }
        return true;
    }

    /**
     * Normalizes a user-supplied LyricsPlus server base URL.
     * Returns "" for blank input (meaning built-in public mirrors), a clean "https://host[:port][/path]"
     * string for valid HTTPS URLs, or null if invalid / non-HTTPS.
     */
    public static String normalizeLyricsPlusBaseUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (!s.contains("://")) {
            s = "https://" + s;
        }
        if (!s.regionMatches(true, 0, "https://", 0, 8)) {
            return null;
        }
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        String[] suffixes = new String[]{"/v2/lyrics/get", "/v1/lyrics/get", "/v1/ttml/get"};
        for (String suf : suffixes) {
            if (lower.endsWith(suf)) {
                s = s.substring(0, s.length() - suf.length());
                while (s.endsWith("/")) {
                    s = s.substring(0, s.length() - 1);
                }
                break;
            }
        }
        try {
            java.net.URL parsed = new java.net.URL(s);
            String host = parsed.getHost();
            if (!"https".equalsIgnoreCase(parsed.getProtocol())
                    || host == null || host.isEmpty() || host.contains(" ") || !host.contains(".")) {
                return null;
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    public static int getBackButtonMode(Context ctx) {
        int val = sp(ctx).getInt(KEY_BACK_MODE, BACK_MODE_OFF);
        return (val >= BACK_MODE_AUTO && val <= BACK_MODE_OFF) ? val : BACK_MODE_OFF;
    }

    public static void setBackButtonMode(Context ctx, int mode) {
        int safe = (mode >= BACK_MODE_AUTO && mode <= BACK_MODE_OFF) ? mode : BACK_MODE_AUTO;
        sp(ctx).edit().putInt(KEY_BACK_MODE, safe).apply();
    }

    public static int getBackButtonXPx(Context ctx) {
        return sp(ctx).getInt(KEY_BACK_X_PX, -1);
    }

    public static int getBackButtonYPx(Context ctx) {
        return sp(ctx).getInt(KEY_BACK_Y_PX, -1);
    }

    public static void setBackButtonPosPx(Context ctx, int xPx, int yPx) {
        sp(ctx).edit()
                .putInt(KEY_BACK_X_PX, Math.max(0, xPx))
                .putInt(KEY_BACK_Y_PX, Math.max(0, yPx))
                .apply();
    }

    public static void resetBackButtonPos(Context ctx) {
        sp(ctx).edit()
                .remove(KEY_BACK_X_PX)
                .remove(KEY_BACK_Y_PX)
                .apply();
    }

    public static int getCarDockLeftPx(Context ctx) {
        return Math.max(0, sp(ctx).getInt(KEY_CAR_DOCK_LEFT_PX, 0));
    }

    public static void setCarDockLeftPx(Context ctx, int px) {
        sp(ctx).edit().putInt(KEY_CAR_DOCK_LEFT_PX, Math.max(0, px)).apply();
    }
}
