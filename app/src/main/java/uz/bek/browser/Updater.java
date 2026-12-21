package uz.bek.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Обновление из GitHub Releases.
 *
 * CI кладёт в каждый релиз version.json (versionCode = номер сборки, ссылки и размеры APK под arm64/arm32).
 * При запуске браузер читает releases/latest/download/version.json; если там сборка новее — предлагает обновиться,
 * качает APK в фоне (с докачкой при обрыве) и ставит его через PackageInstaller. Android один раз попросит
 * разрешить BekBrowser устанавливать приложения, а каждое обновление подтверждается системным окном.
 */
final class Updater {

    static final String ACTION_INSTALL_STATUS = "uz.bek.browser.INSTALL_STATUS";

    private static final String TAG = "BekBrowser";
    private static final String VERSION_URL =
            "https://github.com/logas33d-code/BekBrowser/releases/latest/download/version.json";

    private static final class Release {
        int versionCode;
        String versionName;
        String notes;
        String url;
        long size;
        /** sha256 полного APK (hex) — проверяем и полный файл, и собранный из дельты. */
        String sha256;
        /** Дельта от установленной у нас версии, если CI её сделал (обычно сотни КБ вместо ~95 МБ). */
        String deltaUrl;
        long deltaSize = -1;
    }

    /** Сколько параллельных соединений при скачивании целого APK. */
    private static final int PARTS = 4;

    private final Activity activity;
    private final TextView status;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean busy;
    private boolean declinedThisSession;
    /** Ждём, пока пользователь разрешит установку в настройках, чтобы продолжить. */
    private Release waitingForPermission;

    Updater(Activity activity, TextView status) {
        this.activity = activity;
        this.status = status;
    }

    // ------------------------------------------------------------ проверка

    void check(final boolean manual) {
        if (busy) {
            if (manual) {
                toast("Обновление уже скачивается");
            }
            return;
        }
        if (manual) {
            toast("Проверяю обновления…");
        }
        io.execute(() -> {
            try {
                Release r = fetchRelease();
                ui.post(() -> onChecked(r, manual));
            } catch (Exception e) {
                Log.w(TAG, "Update check failed", e);
                if (manual) {
                    ui.post(() -> toast("Не удалось проверить обновления: " + e.getMessage()));
                }
            }
        });
    }

    private Release fetchRelease() throws IOException, JSONException {
        JSONObject o = new JSONObject(httpGetString(VERSION_URL));
        Release r = new Release();
        r.versionCode = o.getInt("versionCode");
        r.versionName = o.optString("versionName", String.valueOf(r.versionCode));
        r.notes = o.optString("notes", "");
        JSONObject apk = o.getJSONObject("apks").getJSONObject(flavor());
        r.url = apk.getString("url");
        r.size = apk.optLong("size", -1);
        r.sha256 = apk.optString("sha256", "");
        JSONObject deltas = apk.optJSONObject("deltas");
        JSONObject delta = deltas != null
                ? deltas.optJSONObject(String.valueOf(currentVersionCode(activity))) : null;
        if (delta != null) {
            r.deltaUrl = delta.optString("url", null);
            r.deltaSize = delta.optLong("size", -1);
        }
        return r;
    }

    private void onChecked(Release r, boolean manual) {
        if (activity.isFinishing()) {
            return;
        }
        if (r.versionCode <= currentVersionCode(activity)) {
            if (manual) {
                toast("У вас последняя версия (" + currentVersionName(activity) + ")");
            }
            return;
        }
        if (!manual && declinedThisSession) {
            return;
        }
        StringBuilder msg = new StringBuilder()
                .append("Доступна версия ").append(r.versionName)
                .append(" (у вас ").append(currentVersionName(activity)).append(").");
        if (!r.notes.isEmpty()) {
            msg.append("\n\nЧто нового: ").append(r.notes);
        }
        if (r.deltaUrl != null && r.deltaSize > 0) {
            msg.append("\n\nСкачать нужно всего ").append(formatSize(r.deltaSize))
                    .append(" (только изменения).");
        } else if (r.size > 0) {
            msg.append("\n\nРазмер: ").append(formatSize(r.size)).append(".");
        }
        msg.append(" Скачивается в фоне — можно продолжать пользоваться браузером.");

        new AlertDialog.Builder(activity, R.style.BekDialog)
                .setTitle("Обновление BekBrowser")
                .setMessage(msg.toString())
                .setPositiveButton("Обновить", (d, w) -> startUpdate(r))
                .setNegativeButton("Позже", (d, w) -> declinedThisSession = true)
                .show();
    }

    // ------------------------------------------------------------ разрешение на установку

    private void startUpdate(Release r) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            waitingForPermission = r;
            new AlertDialog.Builder(activity, R.style.BekDialog)
                    .setTitle("Нужно разрешение")
                    .setMessage("Разрешите BekBrowser устанавливать приложения — это нужно только для его "
                            + "собственных обновлений. В открывшихся настройках включите переключатель "
                            + "и вернитесь кнопкой «Назад».")
                    .setPositiveButton("Открыть настройки", (d, w) -> openInstallSettings())
                    .setNegativeButton("Отмена", (d, w) -> waitingForPermission = null)
                    .show();
            return;
        }
        download(r);
    }

    private void openInstallSettings() {
        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName()));
        try {
            activity.startActivity(i);
        } catch (ActivityNotFoundException e) {
            waitingForPermission = null;
            new AlertDialog.Builder(activity, R.style.BekDialog)
                    .setTitle("Откройте настройки вручную")
                    .setMessage("Настройки → Приложения → Специальный доступ → Установка неизвестных "
                            + "приложений → BekBrowser → Разрешить. Потом снова выберите «Проверить "
                            + "обновления» в меню браузера.")
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        }
    }

    /** Вызывать из onResume: если пользователь вернулся из настроек с разрешением — продолжаем. */
    void onResume() {
        Release r = waitingForPermission;
        if (r != null && activity.getPackageManager().canRequestPackageInstalls()) {
            waitingForPermission = null;
            download(r);
        }
    }

    // ------------------------------------------------------------ скачивание

    private void download(final Release r) {
        if (busy) {
            return;
        }
        busy = true;
        lastShownPct = -1;
        showStatus("Обновление: 0%");
        io.execute(() -> {
            try {
                File apk = new File(activity.getCacheDir(), "update-" + r.versionCode + "-" + flavor() + ".apk");
                cleanupOldFiles(apk.getName().replace(".apk", ""));
                boolean ready = apk.exists() && sha256Matches(apk, r.sha256);
                if (!ready && r.deltaUrl != null) {
                    ready = tryDelta(r, apk);
                }
                if (!ready) {
                    downloadParallel(r, apk);
                    if (!sha256Matches(apk, r.sha256)) {
                        //noinspection ResultOfMethodCallIgnored
                        apk.delete();
                        throw new IOException("файл повреждён при скачивании, попробуйте ещё раз");
                    }
                }
                ui.post(() -> showStatus("Обновление: установка…"));
                installSession(apk);
            } catch (Exception e) {
                Log.e(TAG, "Update failed", e);
                ui.post(() -> {
                    busy = false;
                    showStatus(null);
                    toast("Не удалось обновиться: " + e.getMessage());
                });
            }
        });
    }

    /** Удаляет файлы от прошлых обновлений, кроме относящихся к текущему (prefix = update-N-flavor). */
    private void cleanupOldFiles(String keepPrefix) {
        File[] files = activity.getCacheDir().listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("update-") && !n.startsWith(keepPrefix)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    /** Дельта: качаем только изменения и собираем новый APK из установленного. Любая ошибка — вернёмся к полному. */
    private boolean tryDelta(Release r, File apk) {
        File delta = new File(apk.getPath().replace(".apk", ".delta"));
        try {
            downloadSingle(r.deltaUrl, r.deltaSize, delta, "Обновление (изменения)");
            ui.post(() -> showStatus("Обновление: сборка…"));
            File base = new File(activity.getApplicationInfo().sourceDir);
            DeltaPatch.apply(base, delta, apk);
            if (sha256Matches(apk, r.sha256)) {
                Log.i(TAG, "Delta update applied: " + r.deltaSize + " bytes instead of " + r.size);
                return true;
            }
            Log.w(TAG, "Delta result checksum mismatch");
        } catch (Exception e) {
            Log.w(TAG, "Delta update failed, falling back to full APK", e);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            delta.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        apk.delete();
        return false;
    }

    /** Одно соединение с докачкой (для маленьких файлов — дельт). */
    private void downloadSingle(String url, long size, File dest, String label) throws IOException {
        File part = new File(dest.getPath() + ".part");
        long have = part.exists() ? part.length() : 0;
        if (size > 0 && have > size) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            have = 0;
        }
        if (size <= 0 || have < size) {
            final long[] progress = {have};
            fetchRange(url, part, have, size > 0 ? size - 1 : -1, progress, () -> {
                if (size > 0) {
                    reportProgress(label, progress[0], size);
                }
            });
        }
        if (size > 0 && part.length() != size) {
            throw new IOException("файл скачался не полностью");
        }
        if (!part.renameTo(dest)) {
            throw new IOException("не удалось сохранить файл");
        }
    }

    /**
     * Целый APK в {@link #PARTS} параллельных соединений: при медленном канале до GitHub это заметно быстрее,
     * чем одно соединение. Каждая часть докачивается со своего места, если загрузку прервать.
     */
    private void downloadParallel(final Release r, File apk) throws Exception {
        if (r.size <= 0) {
            downloadSingle(r.url, -1, apk, "Обновление");
            return;
        }
        final long partSize = (r.size + PARTS - 1) / PARTS;
        final File[] parts = new File[PARTS];
        final long[] progress = new long[PARTS];
        ExecutorService pool = Executors.newFixedThreadPool(PARTS);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < PARTS; i++) {
            final int idx = i;
            final long from = idx * partSize;
            final long to = Math.min(r.size, from + partSize) - 1;
            parts[idx] = new File(apk.getPath() + ".p" + idx);
            long have = parts[idx].exists() ? parts[idx].length() : 0;
            if (have > to - from + 1) {
                //noinspection ResultOfMethodCallIgnored
                parts[idx].delete();
                have = 0;
            }
            progress[idx] = have;
            final long start = from + have;
            if (start > to) {
                continue;
            }
            final long[] mine = {have};
            futures.add(pool.submit(() -> {
                fetchRange(r.url, parts[idx], start - from == 0 ? 0 : start - from, to - from, mine, () -> {
                    progress[idx] = mine[0];
                    long sum = 0;
                    for (long p : progress) {
                        sum += p;
                    }
                    reportProgress("Обновление", sum, r.size);
                }, from);
                return null;
            }));
        }
        pool.shutdown();
        try {
            for (Future<?> f : futures) {
                f.get();
            }
        } catch (ExecutionException e) {
            pool.shutdownNow();
            Throwable cause = e.getCause();
            throw cause instanceof Exception ? (Exception) cause : new IOException(cause);
        }
        try (OutputStream out = new FileOutputStream(apk, false)) {
            byte[] buf = new byte[256 * 1024];
            for (File part : parts) {
                try (InputStream in = new FileInputStream(part)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
            }
        }
        for (File part : parts) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
        if (apk.length() != r.size) {
            throw new IOException("файл скачался не полностью, попробуйте ещё раз — докачается");
        }
    }

    private void fetchRange(String url, File part, long have, long lastByte, long[] progress,
                            Runnable onProgress) throws IOException {
        fetchRange(url, part, have, lastByte, progress, onProgress, 0);
    }

    /**
     * Дописывает в part байты [base + have, base + lastByte] (lastByte &lt; 0 — до конца файла).
     * progress[0] — сколько байт уже лежит в part.
     */
    private void fetchRange(String url, File part, long have, long lastByte, long[] progress,
                            Runnable onProgress, long base) throws IOException {
        HttpURLConnection c = open(url);
        boolean ranged = have > 0 || base > 0 || lastByte >= 0;
        if (ranged) {
            c.setRequestProperty("Range", "bytes=" + (base + have) + "-" + (lastByte >= 0 ? (base + lastByte) : ""));
        }
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException("сервер ответил " + code);
            }
            boolean append = code == HttpURLConnection.HTTP_PARTIAL && have > 0;
            if (code == HttpURLConnection.HTTP_OK && (base > 0 || have > 0)) {
                throw new IOException("сервер не поддерживает докачку");
            }
            if (!append) {
                have = 0;
            }
            progress[0] = have;
            try (InputStream in = new BufferedInputStream(c.getInputStream());
                 OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[64 * 1024];
                long lastReport = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    progress[0] += n;
                    long now = System.currentTimeMillis();
                    if (now - lastReport > 500) {
                        lastReport = now;
                        onProgress.run();
                    }
                }
            }
            onProgress.run();
        } finally {
            c.disconnect();
        }
    }

    private int lastShownPct = -1;

    private void reportProgress(String label, long done, long total) {
        final int pct = (int) Math.min(100, done * 100 / Math.max(1, total));
        synchronized (this) {
            if (pct == lastShownPct) {
                return;
            }
            lastShownPct = pct;
        }
        final String text = label + ": " + pct + "% из " + formatSize(total);
        ui.post(() -> showStatus(text));
    }

    private static boolean sha256Matches(File f, String expectedHex) throws IOException {
        if (expectedHex == null || expectedHex.isEmpty()) {
            return f.exists();
        }
        return expectedHex.equalsIgnoreCase(DeltaPatch.sha256Hex(f));
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024 * 1024) {
            return Math.max(1, bytes / 1024) + " КБ";
        }
        return String.format(java.util.Locale.ROOT, "%.1f МБ", bytes / 1048576.0);
    }

    // ------------------------------------------------------------ установка

    private void installSession(File apk) throws IOException {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(activity.getPackageName());
        int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("bekbrowser.apk", 0, apk.length())) {
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }
            Intent intent = new Intent(activity, MainActivity.class)
                    .setAction(ACTION_INSTALL_STATUS)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pending = PendingIntent.getActivity(activity, sessionId, intent, flags);
            session.commit(pending.getIntentSender());
        }
    }

    /** Результат от PackageInstaller приходит в MainActivity.onNewIntent. */
    @SuppressWarnings("deprecation")
    void onInstallStatus(Intent intent) {
        int st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                try {
                    activity.startActivity(confirm);
                    return;
                } catch (ActivityNotFoundException e) {
                    Log.e(TAG, "No installer UI", e);
                }
            }
        }
        busy = false;
        showStatus(null);
        if (st == PackageInstaller.STATUS_SUCCESS) {
            toast("BekBrowser обновлён");
        } else if (st != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            toast("Обновление не установилось" + (msg != null ? ": " + msg : ""));
        }
    }

    // ------------------------------------------------------------ helpers

    /** Какой APK качать: тот же, что сейчас установлен (64- или 32-битный процесс). */
    private static String flavor() {
        return android.os.Process.is64Bit() ? "arm64" : "arm32";
    }

    @SuppressWarnings("deprecation")
    static long currentVersionCode(Context c) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    static String currentVersionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "BekBrowser-Updater");
        return c;
    }

    private static String httpGetString(String url) throws IOException {
        HttpURLConnection c = open(url);
        try {
            int code = c.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                throw new IOException("на GitHub пока нет version.json");
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("сервер ответил " + code);
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    private void showStatus(String text) {
        if (text == null) {
            MainActivity.fadeOut(status, 250);
        } else {
            status.setText(text);
            MainActivity.fadeIn(status, 200, 12f);
        }
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
