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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    }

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
        if (r.size > 0) {
            msg.append("\n\nРазмер: ").append(r.size / (1024 * 1024)).append(" МБ.");
        }
        msg.append(" Скачивается в фоне — можно продолжать пользоваться браузером.");

        new AlertDialog.Builder(activity)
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
            new AlertDialog.Builder(activity)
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
            new AlertDialog.Builder(activity)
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
        showStatus("Обновление: 0%");
        io.execute(() -> {
            try {
                File apk = new File(activity.getCacheDir(), "update-" + r.versionCode + "-" + flavor() + ".apk");
                downloadTo(r, apk);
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

    private void downloadTo(Release r, File apk) throws IOException {
        File dir = apk.getParentFile();
        File part = new File(apk.getPath() + ".part");
        File[] files = dir != null ? dir.listFiles() : null;
        if (files != null) {
            for (File f : files) {
                if (f.getName().startsWith("update-") && !f.equals(apk) && !f.equals(part)) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        if (apk.exists() && (r.size <= 0 || apk.length() == r.size)) {
            return;
        }

        long have = part.exists() ? part.length() : 0;
        HttpURLConnection c = open(r.url);
        if (have > 0) {
            c.setRequestProperty("Range", "bytes=" + have + "-");
        }
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException("сервер ответил " + code);
            }
            boolean append = code == HttpURLConnection.HTTP_PARTIAL && have > 0;
            if (!append) {
                have = 0;
            }
            long total = r.size > 0 ? r.size : have + c.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(c.getInputStream());
                 OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[64 * 1024];
                long done = have;
                int lastPct = -1;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (total > 0) {
                        final int pct = (int) (done * 100 / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            ui.post(() -> showStatus("Обновление: " + pct + "%"));
                        }
                    }
                }
            }
        } finally {
            c.disconnect();
        }
        if (r.size > 0 && part.length() != r.size) {
            throw new IOException("файл скачался не полностью, попробуйте ещё раз — докачается");
        }
        if (!part.renameTo(apk)) {
            throw new IOException("не удалось сохранить файл");
        }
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
            status.setVisibility(View.GONE);
        } else {
            status.setText(text);
            status.setVisibility(View.VISIBLE);
        }
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
