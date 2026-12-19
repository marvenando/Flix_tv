package pk.cinejoy.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight In-App Updater for GitHub Releases or custom version.json endpoints.
 * Supports both:
 *  - https://github.com/<owner>/<repo>  (auto-converted to GitHub Releases API)
 *  - https://api.github.com/repos/<owner>/<repo>/releases/latest
 *  - https://.../version.json  ({ versionCode, versionName, apkUrl, changelog, sha256 })
 */
public final class AppUpdater {

    private static final String TAG = "CineJoyUpdate";
    private static final String PREFS_NAME = "cinejoy_prefs";
    private static final String KEY_UPDATE_URL = "update_source_url";

    // Optional: set default GitHub repo URL here once created (e.g. "https://github.com/user/cinejoy-tv")
    public static final String DEFAULT_UPDATE_URL = "https://github.com/marvenando/Flix_tv";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static final class UpdateInfo {
        public final int versionCode;
        public final String versionName;
        public final String apkUrl;
        public final String changelog;
        public final String sha256;

        UpdateInfo(int versionCode, String versionName, String apkUrl, String changelog, String sha256) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.changelog = changelog;
            this.sha256 = sha256;
        }
    }

    private AppUpdater() {}

    public static String getConfiguredUrl(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String saved = prefs.getString(KEY_UPDATE_URL, "");
        if (saved != null && saved.trim().length() > 0) {
            return saved.trim();
        }
        return DEFAULT_UPDATE_URL;
    }

    public static void setConfiguredUrl(Context ctx, String rawUrl) {
        String clean = (rawUrl == null) ? "" : rawUrl.trim();
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_UPDATE_URL, clean).apply();
    }

    public static int getCurrentVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    public static String getCurrentVersionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return (pi.versionName != null) ? pi.versionName : "0.0";
        } catch (Exception e) {
            return "0.0";
        }
    }

    public static void cleanupOldApkAsync(final Context ctx) {
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File f = ApkFileProvider.getUpdateApkFile(appCtx);
                    if (f.exists()) {
                        f.delete();
                    }
                } catch (Exception ignored) {}
            }
        }).start();
    }

    private static String normalizeUpdateEndpoint(String raw) {
        if (raw == null) return "";
        String url = raw.trim();
        if (url.length() == 0) return "";
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        // Convert plain GitHub repo URL to Releases API latest endpoint
        Matcher m = Pattern.compile("^https?://github\\.com/([^/\\s]+)/([^/\\s#?]+?)(?:\\.git)?/?(?:releases.*)?$", Pattern.CASE_INSENSITIVE).matcher(url);
        if (m.find()) {
            return "https://api.github.com/repos/" + m.group(1) + "/" + m.group(2) + "/releases/latest";
        }
        return url;
    }

    private static boolean isHttpsUrl(String url) {
        return url != null && url.toLowerCase(Locale.US).startsWith("https://");
    }

    private static int compareVersionNames(String a, String b) {
        String ca = (a == null) ? "" : a.trim().replaceFirst("^[vV]", "");
        String cb = (b == null) ? "" : b.trim().replaceFirst("^[vV]", "");
        String[] pa = ca.split("[^0-9]+");
        String[] pb = cb.split("[^0-9]+");
        int max = Math.max(pa.length, pb.length);
        for (int i = 0; i < max; i++) {
            int va = (i < pa.length && pa[i].length() > 0) ? safeParseInt(pa[i]) : 0;
            int vb = (i < pb.length && pb[i].length() > 0) ? safeParseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int safeParseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    public static void showConfigDialog(final Activity activity, final boolean isEnglish, final boolean checkAfterSave) {
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://github.com/username/cinejoy-tv");
        String current = getConfiguredUrl(activity);
        input.setText(current);
        input.setSelection(input.getText().length());
        input.setSingleLine(true);

        int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
        FrameLayout wrap = new FrameLayout(activity);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);

        new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(isEnglish ? "Update Source URL" : "Sumber Update (GitHub)")
                .setMessage(isEnglish
                        ? "Enter your GitHub repository URL or version.json HTTPS URL:"
                        : "Masukkan URL repository GitHub atau URL HTTPS version.json:")
                .setView(wrap)
                .setPositiveButton(isEnglish ? "Save & Check" : "Simpan & Cek", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String val = input.getText().toString().trim();
                        if (val.length() > 0 && !isHttpsUrl(normalizeUpdateEndpoint(val))) {
                            Toast.makeText(activity,
                                    isEnglish ? "Only HTTPS URLs are allowed" : "Hanya URL HTTPS yang diizinkan",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        setConfiguredUrl(activity, val);
                        if (checkAfterSave && val.length() > 0) {
                            checkForUpdate(activity, isEnglish, false);
                        }
                    }
                })
                .setNegativeButton(isEnglish ? "Cancel" : "Batal", null)
                .show();
    }

    public static void checkForUpdate(final Activity activity, final boolean isEnglish, final boolean silent) {
        final String rawUrl = getConfiguredUrl(activity);
        if (rawUrl.length() == 0) {
            if (!silent) {
                showConfigDialog(activity, isEnglish, true);
            }
            return;
        }
        final String endpoint = normalizeUpdateEndpoint(rawUrl);
        if (!isHttpsUrl(endpoint)) {
            if (!silent) {
                Toast.makeText(activity,
                        isEnglish ? "Invalid update URL (must be HTTPS)" : "URL update tidak valid (harus HTTPS)",
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }

        if (!silent) {
            Toast.makeText(activity,
                    isEnglish ? "Checking for updates..." : "Memeriksa pembaruan...",
                    Toast.LENGTH_SHORT).show();
        }

        final Context appCtx = activity.getApplicationContext();
        final int curCode = getCurrentVersionCode(appCtx);
        final String curName = getCurrentVersionName(appCtx);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String jsonText = httpGet(endpoint);
                    if (jsonText == null || jsonText.trim().length() == 0) {
                        throw new Exception("Empty response");
                    }
                    final UpdateInfo info = parseUpdateInfo(jsonText);
                    if (info == null || !isHttpsUrl(info.apkUrl)) {
                        throw new Exception("No HTTPS APK URL found");
                    }

                    boolean hasUpdate;
                    if (info.versionCode > 0 && curCode > 0) {
                        hasUpdate = info.versionCode > curCode;
                    } else {
                        hasUpdate = compareVersionNames(info.versionName, curName) > 0;
                    }

                    final boolean updateAvailable = hasUpdate;
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            if (updateAvailable) {
                                showUpdateAvailableDialog(activity, info, curName, isEnglish);
                            } else if (!silent) {
                                new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                                        .setTitle(isEnglish ? "Up to Date" : "Sudah Versi Terbaru")
                                        .setMessage((isEnglish ? "Current version: v" : "Versi aktif: v") + curName + " (" + curCode + ")")
                                        .setPositiveButton("OK", null)
                                        .setNeutralButton(isEnglish ? "Change URL" : "Ubah URL", new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dialog, int which) {
                                                showConfigDialog(activity, isEnglish, true);
                                            }
                                        })
                                        .show();
                            }
                        }
                    });
                } catch (final Exception e) {
                    Log.w(TAG, "Update check failed: " + e.getMessage());
                    if (!silent) {
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                if (activity.isFinishing() || activity.isDestroyed()) return;
                                new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                                        .setTitle(isEnglish ? "Update Check Failed" : "Gagal Cek Update")
                                        .setMessage(e.getClass().getSimpleName() + ": " + e.getMessage())
                                        .setPositiveButton("OK", null)
                                        .setNeutralButton(isEnglish ? "Change URL" : "Ubah URL", new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dialog, int which) {
                                                showConfigDialog(activity, isEnglish, true);
                                            }
                                        })
                                        .show();
                            }
                        });
                    }
                }
            }
        }).start();
    }

    private static UpdateInfo parseUpdateInfo(String jsonText) throws Exception {
        JSONObject root = new JSONObject(jsonText);

        // Case 1: custom version.json format
        if (root.has("apkUrl")) {
            int code = root.optInt("versionCode", 0);
            String name = root.optString("versionName", "").trim();
            String apkUrl = root.optString("apkUrl", "").trim();
            String changelog = root.optString("changelog", "").trim();
            String sha256 = root.optString("sha256", "").trim().toLowerCase(Locale.US);
            return new UpdateInfo(code, name, apkUrl, changelog, sha256);
        }

        // Case 2: GitHub Releases API (/releases/latest)
        if (root.has("tag_name") && root.has("assets")) {
            String tag = root.optString("tag_name", "").trim();
            String body = root.optString("body", "").trim();
            JSONArray assets = root.optJSONArray("assets");
            String apkUrl = "";
            String sha256 = "";
            String versionJsonUrl = "";
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String aName = a.optString("name", "").toLowerCase(Locale.US);
                    String dlUrl = a.optString("browser_download_url", "").trim();
                    if (aName.equals("version.json") && isHttpsUrl(dlUrl)) {
                        versionJsonUrl = dlUrl;
                    } else if (aName.endsWith(".apk") && isHttpsUrl(dlUrl) && apkUrl.length() == 0) {
                        apkUrl = dlUrl;
                        String digest = a.optString("digest", "");
                        if (digest.toLowerCase(Locale.US).startsWith("sha256:")) {
                            sha256 = digest.substring(7).trim().toLowerCase(Locale.US);
                        }
                    }
                }
            }
            if (versionJsonUrl.length() > 0) {
                try {
                    String meta = httpGet(versionJsonUrl);
                    if (meta != null && meta.trim().length() > 0) {
                        UpdateInfo parsed = parseUpdateInfo(meta);
                        if (parsed != null && isHttpsUrl(parsed.apkUrl)) {
                            return parsed;
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (apkUrl.length() > 0) {
                return new UpdateInfo(0, tag.replaceFirst("^[vV]", ""), apkUrl, body, sha256);
            }
        }
        return null;
    }

    private static void showUpdateAvailableDialog(final Activity activity, final UpdateInfo info, String curName, final boolean isEnglish) {
        StringBuilder msg = new StringBuilder();
        msg.append(isEnglish ? "Current: v" : "Versi sekarang: v").append(curName).append("\n");
        msg.append(isEnglish ? "Latest: v" : "Versi terbaru: v").append(info.versionName);
        if (info.versionCode > 0) {
            msg.append(" (").append(info.versionCode).append(")");
        }
        if (info.changelog != null && info.changelog.length() > 0) {
            String notes = info.changelog.length() > 400
                    ? info.changelog.substring(0, 400) + "..."
                    : info.changelog;
            msg.append("\n\n").append(notes);
        }

        new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(isEnglish ? "Update Available" : "Update Tersedia")
                .setMessage(msg.toString())
                .setPositiveButton(isEnglish ? "Download & Install" : "Unduh & Install", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        downloadAndInstall(activity, info, isEnglish);
                    }
                })
                .setNegativeButton(isEnglish ? "Later" : "Nanti", null)
                .show();
    }

    private static void downloadAndInstall(final Activity activity, final UpdateInfo info, final boolean isEnglish) {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * d);
        box.setPadding(pad, (int) (12 * d), pad, (int) (8 * d));

        final TextView statusTv = new TextView(activity);
        statusTv.setText(isEnglish ? "Connecting..." : "Menghubungkan...");
        statusTv.setTextSize(14f);
        box.addView(statusTv);

        final ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (10 * d));
        lp.topMargin = (int) (10 * d);
        pb.setLayoutParams(lp);
        box.addView(pb);

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AlertDialog progressDialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(isEnglish ? "Downloading Update" : "Mengunduh Update")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(isEnglish ? "Cancel" : "Batal", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        cancelled.set(true);
                    }
                })
                .create();
        progressDialog.show();

        final Context appCtx = activity.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                File target = ApkFileProvider.getUpdateApkFile(appCtx);
                File tmp = new File(target.getParentFile(), target.getName() + ".part");
                try {
                    String currentUrl = info.apkUrl;
                    int redirects = 0;
                    while (true) {
                        if (!isHttpsUrl(currentUrl)) {
                            throw new Exception("Non-HTTPS download blocked");
                        }
                        conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(10000);
                        conn.setReadTimeout(20000);
                        conn.setRequestProperty("User-Agent", "CineJoyTV/" + getCurrentVersionName(appCtx));
                        int code = conn.getResponseCode();
                        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            if (loc == null || redirects++ >= 5) {
                                throw new Exception("Invalid redirect");
                            }
                            currentUrl = new URL(new URL(currentUrl), loc).toString();
                            continue;
                        }
                        if (code != 200) {
                            throw new Exception("HTTP " + code);
                        }
                        break;
                    }

                    final int totalBytes = conn.getContentLength();
                    InputStream in = conn.getInputStream();
                    FileOutputStream out = new FileOutputStream(tmp);
                    byte[] buf = new byte[16384];
                    long downloaded = 0L;
                    int r;
                    int lastPct = -1;
                    while ((r = in.read(buf)) != -1) {
                        if (cancelled.get()) {
                            in.close();
                            out.close();
                            tmp.delete();
                            return;
                        }
                        out.write(buf, 0, r);
                        downloaded += r;
                        if (totalBytes > 0) {
                            final int pct = (int) Math.min(100, (downloaded * 100L) / totalBytes);
                            if (pct != lastPct) {
                                lastPct = pct;
                                final long kb = downloaded / 1024L;
                                final long totalKb = totalBytes / 1024L;
                                MAIN.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        pb.setIndeterminate(false);
                                        pb.setProgress(pct);
                                        statusTv.setText(pct + "%  (" + kb + " / " + totalKb + " KB)");
                                    }
                                });
                            }
                        }
                    }
                    in.close();
                    out.flush();
                    out.close();

                    if (downloaded < 100 * 1024 || !hasApkMagic(tmp)) {
                        tmp.delete();
                        throw new Exception(isEnglish ? "Downloaded file is not a valid APK" : "File unduhan bukan APK yang valid");
                    }

                    if (info.sha256 != null && info.sha256.length() == 64) {
                        String actual = computeSha256(tmp);
                        if (!info.sha256.equalsIgnoreCase(actual)) {
                            tmp.delete();
                            throw new Exception(isEnglish ? "SHA-256 verification failed" : "Verifikasi SHA-256 gagal");
                        }
                    }

                    if (target.exists()) target.delete();
                    if (!tmp.renameTo(target)) {
                        throw new Exception("Failed to finalize APK file");
                    }

                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (progressDialog.isShowing()) progressDialog.dismiss();
                            if (!activity.isFinishing() && !activity.isDestroyed()) {
                                launchApkInstaller(activity, isEnglish);
                            }
                        }
                    });
                } catch (final Exception e) {
                    if (tmp.exists()) tmp.delete();
                    Log.w(TAG, "APK download failed: " + e.getMessage());
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (progressDialog.isShowing()) progressDialog.dismiss();
                            if (!activity.isFinishing() && !activity.isDestroyed()) {
                                Toast.makeText(activity,
                                        (isEnglish ? "Download failed: " : "Unduhan gagal: ") + e.getMessage(),
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private static void launchApkInstaller(Activity activity, boolean isEnglish) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(activity,
                    isEnglish
                            ? "Allow 'Install unknown apps' for CineJoy TV, then tap Install again."
                            : "Izinkan 'Install aplikasi tidak dikenal' untuk CineJoy TV, lalu coba update lagi.",
                    Toast.LENGTH_LONG).show();
            try {
                Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(permIntent);
            } catch (Exception ignored) {}
            return;
        }
        try {
            Intent installIntent = new Intent(Intent.ACTION_VIEW);
            installIntent.setDataAndType(ApkFileProvider.getUpdateApkUri(), "application/vnd.android.package-archive");
            installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(installIntent);
        } catch (Exception e) {
            Toast.makeText(activity,
                    (isEnglish ? "Cannot open installer: " : "Gagal membuka installer: ") + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private static boolean hasApkMagic(File f) {
        try {
            FileInputStream fis = new FileInputStream(f);
            byte[] header = new byte[4];
            int n = fis.read(header);
            fis.close();
            return n == 4 && header[0] == 'P' && header[1] == 'K' && header[2] == 0x03 && header[3] == 0x04;
        } catch (Exception e) {
            return false;
        }
    }

    private static String computeSha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        FileInputStream fis = new FileInputStream(f);
        byte[] buf = new byte[16384];
        int r;
        while ((r = fis.read(buf)) != -1) {
            md.update(buf, 0, r);
        }
        fis.close();
        byte[] hash = md.digest();
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static String httpGet(String urlStr) throws Exception {
        String current = urlStr;
        for (int i = 0; i < 4; i++) {
            if (!isHttpsUrl(current)) {
                throw new Exception("Non-HTTPS URL blocked");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/json");
            conn.setRequestProperty("User-Agent", "CineJoyTV-Updater");
            try {
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null) throw new Exception("Empty redirect");
                    current = new URL(new URL(current), loc).toString();
                    continue;
                }
                if (code != 200) {
                    throw new Exception("HTTP " + code);
                }
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                br.close();
                return sb.toString();
            } finally {
                conn.disconnect();
            }
        }
        throw new Exception("Too many redirects");
    }
}
