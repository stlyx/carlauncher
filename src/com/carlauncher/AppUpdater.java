package com.carlauncher;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AppUpdater {

    private static final String TAG = "CarUpdater";
    private static final String REPO = "stlyx/carlauncher";
    private static final String API_LATEST_URL = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String WEB_LATEST_URL = "https://github.com/" + REPO + "/releases/latest";
    private static final String DOWNLOAD_BASE_URL = "https://github.com/" + REPO + "/releases/download/";
    private static final String DEFAULT_PRIMARY_PKG = "com.maxmpz.audioplayer";

    public static final String ACTION_INSTALL_RESULT = "com.carlauncher.action.UPDATE_INSTALL_RESULT";

    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_REDIRECTS = 6;

    private AppUpdater() {}

    public static final class ReleaseInfo {
        public final String tagName;
        public final String versionName;
        public final String releaseNotes;
        public final String htmlUrl;
        public final String apkName;
        public final String apkDownloadUrl;
        public final long apkSizeBytes;
        public final String sha256DownloadUrl;
        public final boolean hasUpdate;
        public final boolean packageMatched;

        ReleaseInfo(String tagName, String versionName, String releaseNotes, String htmlUrl,
                    String apkName, String apkDownloadUrl, long apkSizeBytes,
                    String sha256DownloadUrl, boolean hasUpdate, boolean packageMatched) {
            this.tagName = tagName;
            this.versionName = versionName;
            this.releaseNotes = releaseNotes;
            this.htmlUrl = htmlUrl;
            this.apkName = apkName;
            this.apkDownloadUrl = apkDownloadUrl;
            this.apkSizeBytes = apkSizeBytes;
            this.sha256DownloadUrl = sha256DownloadUrl;
            this.hasUpdate = hasUpdate;
            this.packageMatched = packageMatched;
        }
    }

    public interface DownloadProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    public static String getCurrentVersionName(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "0.0.0";
        } catch (Throwable t) {
            return "0.0.0";
        }
    }

    public static long getCurrentVersionCode(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pi.getLongVersionCode();
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static ReleaseInfo checkLatestRelease(Context context) throws IOException {
        String currentVersion = getCurrentVersionName(context);
        String pkg = context.getPackageName();
        String ua = "CarLauncher/" + currentVersion + " (Android)";

        try {
            return checkViaGitHubApi(currentVersion, pkg, ua);
        } catch (IOException apiErr) {
            Log.w(TAG, "GitHub API failed, trying web redirect fallback: " + apiErr.getMessage());
            try {
                return checkViaWebRedirect(currentVersion, pkg, ua);
            } catch (IOException webErr) {
                throw apiErr;
            }
        }
    }

    private static ReleaseInfo checkViaGitHubApi(String currentVersion, String pkg, String ua) throws IOException {
        HttpURLConnection conn = openHttpsWithRedirects(API_LATEST_URL, ua, "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("GitHub API HTTP " + code);
            }
            String body = readStreamUtf8(conn.getInputStream());
            JSONObject json = new JSONObject(body);
            String tag = json.optString("tag_name", "").trim();
            if (tag.isEmpty()) {
                throw new IOException("未获取到最新版本号");
            }
            String ver = stripVersionPrefix(tag);
            String notes = json.optString("body", "").trim();
            String htmlUrl = json.optString("html_url", WEB_LATEST_URL);
            JSONArray assets = json.optJSONArray("assets");

            String exactSuffix = "-" + pkg + ".apk";
            String legacyName = "CarLauncher-" + tag + ".apk";

            String matchedName = "";
            String matchedUrl = "";
            long matchedSize = -1L;

            if (assets != null) {
                // 1. Exact match by package name suffix: CarLauncher-vX.Y.Z-<pkg>.apk
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (name.endsWith(exactSuffix)) {
                        matchedName = name;
                        matchedUrl = a.optString("browser_download_url", "");
                        matchedSize = a.optLong("size", -1L);
                        break;
                    }
                }
                // 2. Legacy compatibility for com.maxmpz.audioplayer (CarLauncher-vX.Y.Z.apk)
                if (matchedUrl.isEmpty() && DEFAULT_PRIMARY_PKG.equals(pkg)) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "");
                        if (name.equals(legacyName)) {
                            matchedName = name;
                            matchedUrl = a.optString("browser_download_url", "");
                            matchedSize = a.optLong("size", -1L);
                            break;
                        }
                    }
                }
            }

            String shaUrl = "";
            if (!matchedName.isEmpty() && assets != null) {
                String shaName = matchedName + ".sha256";
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    if (shaName.equals(a.optString("name", ""))) {
                        shaUrl = a.optString("browser_download_url", "");
                        break;
                    }
                }
            }

            boolean hasUpdate = compareVersions(ver, currentVersion) > 0;
            boolean pkgMatched = !matchedUrl.isEmpty();
            return new ReleaseInfo(tag, ver, notes, htmlUrl, matchedName, matchedUrl,
                    matchedSize, shaUrl, hasUpdate, pkgMatched);
        } catch (IOException ioe) {
            throw ioe;
        } catch (Throwable t) {
            throw new IOException("解析发布信息失败: " + t.getMessage(), t);
        } finally {
            conn.disconnect();
        }
    }

    private static ReleaseInfo checkViaWebRedirect(String currentVersion, String pkg, String ua) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(WEB_LATEST_URL).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", ua);
        try {
            int code = conn.getResponseCode();
            String loc = conn.getHeaderField("Location");
            if ((code < 300 || code >= 400) || loc == null || !loc.contains("/releases/tag/")) {
                throw new IOException("无法读取最新 Release 跳转 (HTTP " + code + ")");
            }
            int idx = loc.lastIndexOf("/releases/tag/");
            String tag = loc.substring(idx + "/releases/tag/".length()).trim();
            int qIdx = tag.indexOf('?');
            if (qIdx >= 0) tag = tag.substring(0, qIdx);
            if (tag.isEmpty()) {
                throw new IOException("跳转地址中未找到版本标签");
            }
            String ver = stripVersionPrefix(tag);
            boolean hasUpdate = compareVersions(ver, currentVersion) > 0;

            String candidateName = "CarLauncher-" + tag + "-" + pkg + ".apk";
            String candidateUrl = DOWNLOAD_BASE_URL + tag + "/" + candidateName;
            boolean exists = headExists(candidateUrl, ua);
            if (!exists && DEFAULT_PRIMARY_PKG.equals(pkg)) {
                candidateName = "CarLauncher-" + tag + ".apk";
                candidateUrl = DOWNLOAD_BASE_URL + tag + "/" + candidateName;
                exists = headExists(candidateUrl, ua);
            }
            String shaUrl = exists ? (candidateUrl + ".sha256") : "";
            return new ReleaseInfo(tag, ver, "", loc,
                    exists ? candidateName : "", exists ? candidateUrl : "",
                    -1L, shaUrl, hasUpdate, exists);
        } finally {
            conn.disconnect();
        }
    }

    private static boolean headExists(String urlStr, String ua) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", ua);
            int code = conn.getResponseCode();
            return code == 200 || (code >= 300 && code < 400);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static File downloadAndVerifyApk(Context context, ReleaseInfo info,
                                            AtomicBoolean cancelled,
                                            DownloadProgressListener listener) throws IOException {
        if (info == null || info.apkDownloadUrl == null || info.apkDownloadUrl.isEmpty()) {
            throw new IOException("缺少 APK 下载地址");
        }
        String ua = "CarLauncher/" + getCurrentVersionName(context) + " (Android)";

        File updateDir = new File(context.getCacheDir(), "updates");
        if (!updateDir.exists()) {
            updateDir.mkdirs();
        }
        File tmpFile = new File(updateDir, "update.apk.tmp");
        File finalFile = new File(updateDir, "update.apk");
        if (tmpFile.exists()) tmpFile.delete();
        if (finalFile.exists()) finalFile.delete();

        HttpURLConnection conn = openHttpsWithRedirects(info.apkDownloadUrl, ua, "*/*");
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("下载失败 (HTTP " + code + ")");
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = info.apkSizeBytes;
            }
            MessageDigest md;
            try {
                md = MessageDigest.getInstance("SHA-256");
            } catch (Exception e) {
                throw new IOException("SHA-256 不可用", e);
            }

            long downloaded = 0L;
            byte[] buf = new byte[16384];
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmpFile)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        tmpFile.delete();
                        throw new IOException("已取消下载");
                    }
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    downloaded += n;
                    if (listener != null) {
                        listener.onProgress(downloaded, total);
                    }
                }
                out.flush();
            }

            if (downloaded <= 0) {
                tmpFile.delete();
                throw new IOException("下载文件为空");
            }

            // Verify SHA-256 against release .sha256 asset if present
            if (info.sha256DownloadUrl != null && !info.sha256DownloadUrl.isEmpty()) {
                String expectedSha = fetchExpectedSha256(info.sha256DownloadUrl, ua);
                if (expectedSha != null && !expectedSha.isEmpty()) {
                    String actualSha = bytesToHex(md.digest());
                    if (!expectedSha.equalsIgnoreCase(actualSha)) {
                        tmpFile.delete();
                        throw new IOException("SHA-256 校验不匹配，安装包可能已损坏");
                    }
                }
            }

            // Verify APK archive matches current package name
            PackageInfo archiveInfo = context.getPackageManager()
                    .getPackageArchiveInfo(tmpFile.getAbsolutePath(), 0);
            if (archiveInfo == null || archiveInfo.packageName == null) {
                tmpFile.delete();
                throw new IOException("下载的文件不是有效的 Android 安装包");
            }
            if (!context.getPackageName().equals(archiveInfo.packageName)) {
                tmpFile.delete();
                throw new IOException("安装包包名不匹配 (" + archiveInfo.packageName + ")");
            }
            long curCode = getCurrentVersionCode(context);
            long newCode = archiveInfo.getLongVersionCode();
            if (curCode > 0 && newCode < curCode) {
                tmpFile.delete();
                throw new IOException("目标安装包版本号低于当前版本，无法降级覆盖");
            }

            if (!tmpFile.renameTo(finalFile)) {
                throw new IOException("保存安装包失败");
            }
            return finalFile;
        } finally {
            conn.disconnect();
        }
    }

    private static String fetchExpectedSha256(String shaUrl, String ua) throws IOException {
        HttpURLConnection conn = openHttpsWithRedirects(shaUrl, ua, "text/plain");
        try {
            int code = conn.getResponseCode();
            if (code == 404) {
                return null;
            }
            if (code != 200) {
                throw new IOException("获取 SHA-256 校验文件失败 (HTTP " + code + ")");
            }
            String text = readStreamUtf8(conn.getInputStream()).trim();
            if (text.isEmpty()) return null;
            String token = text.split("\\s+")[0].trim();
            if (token.matches("[0-9a-fA-F]{64}")) {
                return token;
            }
            return null;
        } finally {
            conn.disconnect();
        }
    }

    public static void installApkViaSession(Activity activity, File apkFile) throws IOException {
        if (apkFile == null || !apkFile.exists() || apkFile.length() <= 0) {
            throw new IOException("安装包不存在");
        }
        PackageInstaller pi = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(activity.getPackageName());
        params.setSize(apkFile.length());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }

        int sessionId = pi.createSession(params);
        PackageInstaller.Session session = null;
        try {
            session = pi.openSession(sessionId);
            try (InputStream in = new FileInputStream(apkFile);
                 OutputStream out = session.openWrite("update.apk", 0, apkFile.length())) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }

            Intent callbackIntent = new Intent(activity, MainActivity.class);
            callbackIntent.setAction(ACTION_INSTALL_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent statusPi = PendingIntent.getActivity(activity, sessionId, callbackIntent, flags);
            session.commit(statusPi.getIntentSender());
            session.close();
            session = null;
        } catch (Throwable t) {
            if (session != null) {
                try {
                    session.abandon();
                } catch (Throwable ignored) {}
                try {
                    session.close();
                } catch (Throwable ignored) {}
            }
            if (t instanceof IOException) {
                throw (IOException) t;
            }
            throw new IOException("提交安装会话失败: " + t.getMessage(), t);
        }
    }

    public static void cleanupCachedUpdate(Context context) {
        try {
            File updateDir = new File(context.getCacheDir(), "updates");
            if (updateDir.exists()) {
                File[] files = updateDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        f.delete();
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static HttpURLConnection openHttpsWithRedirects(String urlStr, String ua, String accept) throws IOException {
        String current = urlStr;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            URL url = new URL(current);
            if (!"https".equalsIgnoreCase(url.getProtocol())) {
                throw new IOException("仅允许 HTTPS 下载地址");
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", ua);
            if (accept != null) {
                conn.setRequestProperty("Accept", accept);
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("重定向缺少目标地址");
                }
                current = new URL(url, loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("重定向次数过多");
    }

    private static String readStreamUtf8(InputStream is) throws IOException {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    public static String stripVersionPrefix(String raw) {
        if (raw == null) return "0.0.0";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        return s;
    }

    public static int compareVersions(String v1, String v2) {
        int[] a = parseVersionParts(v1);
        int[] b = parseVersionParts(v2);
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int va = i < a.length ? a[i] : 0;
            int vb = i < b.length ? b[i] : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int[] parseVersionParts(String raw) {
        String s = stripVersionPrefix(raw);
        int cut = s.indexOf('-');
        if (cut >= 0) s = s.substring(0, cut);
        cut = s.indexOf('+');
        if (cut >= 0) s = s.substring(0, cut);
        if (s.isEmpty()) return new int[]{0};
        String[] parts = s.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                nums[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (NumberFormatException ignored) {
                nums[i] = 0;
            }
        }
        return nums;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) return "";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private static String bytesToHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
