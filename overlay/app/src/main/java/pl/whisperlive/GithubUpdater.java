package pl.whisperlive;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Button;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.net.URL;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.function.BooleanSupplier;

final class GithubUpdater {
    private static final String API = "https://api.github.com/repos/malcerz/Whisper_live/releases/latest";
    private static final String ASSETS = "https://github.com/malcerz/Whisper_live/releases/download/";
    private static final int INSTALL_PERMISSION = 2090;
    private static final long MAX_APK = 300L * 1024 * 1024;
    private final Activity activity;
    private final Button button;
    private final BooleanSupplier busy;
    private boolean running;
    private Release pending;

    GithubUpdater(Activity activity, Button button, BooleanSupplier busy) {
        this.activity = activity;
        this.button = button;
        this.busy = busy;
    }

    private PackageInfo installed() throws PackageManager.NameNotFoundException {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
    }

    String installedVersion() {
        try { return installed().versionName; } catch (Exception e) { return ""; }
    }

    private boolean alive() { return !activity.isFinishing() && !activity.isDestroyed(); }
    private void toast(String message) { if (alive()) Toast.makeText(activity, message, Toast.LENGTH_LONG).show(); }
    private void state(boolean active, String label) {
        running = active;
        button.setEnabled(!active);
        button.setText(label);
    }

    void check(boolean manual) {
        if (running) return;
        if (busy.getAsBoolean()) {
            if (manual) toast("Zakończ transkrypcję przed aktualizacją.");
            return;
        }
        state(true, "Sprawdzanie aktualizacji…");
        new Thread(() -> {
            try {
                Release release = latest();
                boolean newer = release != null && compareVersions(release.tag, installedVersion()) > 0;
                activity.runOnUiThread(() -> {
                    if (!alive()) return;
                    state(false, "Sprawdź aktualizację");
                    if (newer && !busy.getAsBoolean()) {
                        new AlertDialog.Builder(activity)
                                .setTitle("Dostępna aktualizacja " + release.tag)
                                .setMessage("Zainstalowana: " + installedVersion() + "\nPobrać podpisany APK z GitHub Releases?")
                                .setNegativeButton("Później", null)
                                .setPositiveButton("Pobierz", (dialog, which) -> requestDownload(release))
                                .show();
                    } else if (manual) {
                        toast(newer ? "Zakończ transkrypcję i sprawdź ponownie." : "Masz aktualną wersję.");
                    }
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (!alive()) return;
                    state(false, "Sprawdź aktualizację");
                    if (manual) toast("Nie można sprawdzić aktualizacji: " + e.getMessage());
                });
            }
        }, "github-release-check").start();
    }

    private void requestDownload(Release release) {
        if (running || !alive()) return;
        if (busy.getAsBoolean()) { toast("Najpierw zakończ transkrypcję."); return; }
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pending = release;
            try {
                activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())), INSTALL_PERMISSION);
            } catch (Exception e) {
                pending = null;
                toast("Zezwól na instalowanie aplikacji z tego źródła w ustawieniach Androida.");
            }
            return;
        }
        download(release);
    }

    boolean onActivityResult(int requestCode) {
        if (requestCode != INSTALL_PERMISSION) return false;
        Release release = pending;
        pending = null;
        if (release != null && activity.getPackageManager().canRequestPackageInstalls()) requestDownload(release);
        else toast("Nie udzielono zgody na instalację aktualizacji.");
        return true;
    }

    private void download(Release release) {
        state(true, "Pobieranie aktualizacji…");
        new Thread(() -> {
            File dir = new File(activity.getCacheDir(), "updates");
            File tmp = new File(dir, "download.tmp");
            File apk = new File(dir, "WhisperLive-update.apk");
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Nie można utworzyć katalogu");
                if (release.size <= 0 || release.size > MAX_APK) throw new IOException("Nieprawidłowy rozmiar APK");
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                HttpURLConnection c = connect(release.url, "application/octet-stream");
                long total = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buffer = new byte[128 * 1024];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        total += n;
                        if (total > release.size || total > MAX_APK) throw new IOException("Przekroczony rozmiar APK");
                        out.write(buffer, 0, n);
                        digest.update(buffer, 0, n);
                    }
                } finally { c.disconnect(); }
                if (total != release.size) throw new IOException("Niepełny APK");
                if (!release.digest.isEmpty()) {
                    StringBuilder hex = new StringBuilder("sha256:");
                    for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
                    if (!hex.toString().equalsIgnoreCase(release.digest)) throw new IOException("Niezgodna suma SHA-256");
                }
                // PackageManager reads the signing certificate from the APK. Android verifies the signature again at installation.
                PackageInfo local = installed();
                PackageInfo next = activity.getPackageManager().getPackageArchiveInfo(tmp.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (next == null || !local.packageName.equals(next.packageName)
                        || next.getLongVersionCode() <= local.getLongVersionCode()
                        || compareVersions(next.versionName, release.tag) != 0
                        || local.signingInfo == null || next.signingInfo == null
                        || !sameSigners(local.signingInfo.getApkContentsSigners(), next.signingInfo.getApkContentsSigners())) {
                    throw new IOException("Niezgodny pakiet, wersja lub podpis APK");
                }
                if (apk.exists() && !apk.delete()) throw new IOException("Nie można usunąć poprzedniego APK");
                if (!tmp.renameTo(apk)) throw new IOException("Nie można zapisać APK");
                activity.runOnUiThread(() -> {
                    if (!alive()) return;
                    state(false, "Sprawdź aktualizację");
                    if (busy.getAsBoolean()) {
                        toast("Zakończ transkrypcję przed instalacją; sprawdź aktualizację ponownie.");
                        return;
                    }
                    try {
                        Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updates", apk);
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(uri, "application/vnd.android.package-archive");
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        activity.startActivity(i);
                    } catch (Exception e) { toast("Nie można uruchomić instalatora: " + e.getMessage()); }
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (!alive()) return;
                    state(false, "Sprawdź aktualizację");
                    toast("Błąd pobierania aktualizacji: " + e.getMessage());
                });
            } finally { tmp.delete(); }
        }, "github-apk-download").start();
    }

    private static boolean sameSigners(Signature[] a, Signature[] b) {
        return a != null && b != null && a.length > 0 && a.length == b.length
                && new HashSet<>(Arrays.asList(a)).equals(new HashSet<>(Arrays.asList(b)));
    }

    private static HttpURLConnection connect(String address, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept", accept);
        c.setRequestProperty("User-Agent", "WhisperLive-Android");
        int status = c.getResponseCode();
        if (status != 200) { c.disconnect(); throw new IOException("HTTP " + status); }
        return c;
    }

    private static Release latest() throws Exception {
        HttpURLConnection c = connect(API, "application/vnd.github+json");
        JSONObject json;
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > 2 * 1024 * 1024) throw new IOException("Zbyt duża odpowiedź GitHub");
                out.write(buf, 0, n);
            }
            json = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } finally { c.disconnect(); }
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null;
        String tag = json.getString("tag_name");
        if (!tag.matches("v?[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IOException("Nieobsługiwany numer wersji");
        JSONArray assets = json.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            String name = a.getString("name");
            String url = a.getString("browser_download_url");
            if ((name.equals("WhisperLive-arm64-release.apk") || name.equals("WhisperLive-" + tag + "-arm64-release.apk"))
                    && url.equals(ASSETS + tag + "/" + name)) {
                return new Release(tag, url, a.optLong("size"), a.isNull("digest") ? "" : a.optString("digest", ""));
            }
        }
        throw new IOException("Brak podpisanego APK arm64 w wydaniu");
    }

    static int compareVersions(String a, String b) {
        String[] x = a.replaceFirst("^v", "").split("\\.");
        String[] y = b.replaceFirst("^v", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int v = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (v != 0) return v;
        }
        return 0;
    }

    private static final class Release {
        final String tag, url, digest;
        final long size;
        Release(String tag, String url, long size, String digest) {
            this.tag = tag; this.url = url; this.size = size; this.digest = digest;
        }
    }
}
