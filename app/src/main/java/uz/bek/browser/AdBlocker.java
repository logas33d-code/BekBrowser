package uz.bek.browser;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/**
 * uBlock Origin внутри браузера.
 *
 * Ставим подписанный Mozilla XPI (лежит в assets/extensions/ublock.xpi) как обычное расширение — ровно так,
 * как его ставит Firefox для Android. Вариант «встроенного» расширения (ensureBuiltIn) GeckoView отвергал
 * с «Extension is invalid» (сборки 0.1.3–0.1.5).
 *
 * При старте сверяем установленную версию с версией в APK: совпадает — ничего не делаем,
 * отличается или нет — ставим/обновляем из APK.
 */
final class AdBlocker {

    interface Callback {
        void onReady(String version, boolean freshInstall);

        void onError(String details);
    }

    static final String UBO_ID = "uBlock0@raymondhill.net";
    private static final String TAG = "BekBrowser";
    private static final String ASSET_XPI = "extensions/ublock.xpi";
    private static final String ASSET_VERSION = "extensions/ublock.version";

    private AdBlocker() {
    }

    /**
     * @param reinstall удалить и поставить uBO заново (одноразово, см. MainActivity.UBO_SETUP_VERSION):
     *                  при первом запуске uBO сам включает региональные списки по языку браузера (ru → RU AdList),
     *                  а у уже стоявшего uBO этот выбор был сделан без русского языка.
     */
    static void install(final Context context, final GeckoRuntime runtime, final boolean reinstall,
                        final Callback cb) {
        final WebExtensionController controller = runtime.getWebExtensionController();
        controller.setPromptDelegate(new AutoApproveUbo());

        final String bundled = readAsset(context, ASSET_VERSION);
        if (bundled == null) {
            cb.onError("В APK нет uBlock Origin (assets/" + ASSET_XPI + "). Сборка без блокировщика?");
            return;
        }

        final boolean[] fresh = {false};
        controller.list().<WebExtension>then(list -> {
            WebExtension existing = find(list);
            if (existing != null && reinstall) {
                fresh[0] = true;
                Log.i(TAG, "Reinstalling uBlock Origin for a fresh first run");
                return controller.uninstall(existing)
                        .<WebExtension>then(v -> installFromApk(context, controller, bundled));
            }
            if (existing != null && existing.metaData != null && bundled.equals(existing.metaData.version)) {
                if (!existing.metaData.enabled) {
                    return controller.enable(existing, WebExtensionController.EnableSource.USER);
                }
                return GeckoResult.fromValue(existing);
            }
            fresh[0] = true;
            return installFromApk(context, controller, bundled);
        }).accept(ext -> {
            String v = ext != null && ext.metaData != null && ext.metaData.version != null
                    ? ext.metaData.version : bundled;
            Log.i(TAG, "uBlock Origin ready: " + v);
            cb.onReady(v, fresh[0]);
        }, e -> {
            Log.e(TAG, "uBlock Origin failed", e);
            cb.onError(describe(e) + recentLog());
        });
    }

    private static GeckoResult<WebExtension> installFromApk(Context context, WebExtensionController controller,
                                                            String bundled) {
        File xpi = new File(context.getFilesDir(), "ublock.xpi");
        try {
            copyAsset(context, ASSET_XPI, xpi);
        } catch (IOException e) {
            return GeckoResult.fromException(e);
        }
        Log.i(TAG, "Installing uBlock Origin " + bundled + " from " + xpi);
        return controller.install(Uri.fromFile(xpi).toString(),
                WebExtensionController.INSTALLATION_METHOD_FROM_FILE);
    }

    /** Адрес страницы настроек uBO (вкладка «Списки фильтров») или null, если uBO ещё не готов. */
    static GeckoResult<String> settingsUrl(GeckoRuntime runtime) {
        return runtime.getWebExtensionController().list().<String>then(list -> {
            WebExtension ext = find(list);
            String url = ext != null && ext.metaData != null ? ext.metaData.optionsPageUrl : null;
            return GeckoResult.fromValue(url != null ? url + "#3p-filters.html" : null);
        });
    }

    private static WebExtension find(List<WebExtension> list) {
        if (list == null) {
            return null;
        }
        for (WebExtension ext : list) {
            if (UBO_ID.equals(ext.id)) {
                return ext;
            }
        }
        return null;
    }

    /** Разрешения спрашивает только наш uBO — их одобряем сами, остальным отказываем. */
    private static final class AutoApproveUbo implements WebExtensionController.PromptDelegate {
        @Override
        public GeckoResult<WebExtension.PermissionPromptResponse> onInstallPromptRequest(
                WebExtension extension, String[] permissions, String[] origins, String[] dataCollectionPermissions) {
            boolean ours = UBO_ID.equals(extension.id);
            return GeckoResult.fromValue(new WebExtension.PermissionPromptResponse(ours, false, false));
        }

        @Override
        public GeckoResult<AllowOrDeny> onUpdatePrompt(
                WebExtension extension, String[] newPermissions, String[] newOrigins,
                String[] newDataCollectionPermissions) {
            return GeckoResult.fromValue(UBO_ID.equals(extension.id) ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
        }
    }

    // ------------------------------------------------------------ helpers

    private static String readAsset(Context context, String path) {
        try (InputStream in = context.getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void copyAsset(Context context, String path, File dest) throws IOException {
        try (InputStream in = context.getAssets().open(path);
             OutputStream out = new FileOutputStream(dest, false)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable t = e;
        for (int depth = 0; t != null && depth < 5; depth++, t = t.getCause()) {
            if (depth > 0) {
                sb.append("\nПричина: ");
            }
            sb.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
        }
        return sb.toString();
    }

    /** Последние строки логов Gecko про расширения — по фото диалога можно понять причину. */
    private static String recentLog() {
        ArrayDeque<String> keep = new ArrayDeque<>();
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "600", "-v", "brief"});
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(),
                    StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String l = line.toLowerCase(Locale.ROOT);
                    if (l.contains("extension") || l.contains("manifest") || l.contains("addon")
                            || l.contains("xpi") || l.contains("signature") || l.contains("ublock")) {
                        keep.addLast(line.length() > 220 ? line.substring(0, 220) + "…" : line);
                        if (keep.size() > 12) {
                            keep.removeFirst();
                        }
                    }
                }
            }
            p.destroy();
        } catch (IOException e) {
            return "";
        }
        if (keep.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n\nЛог:\n");
        for (String s : keep) {
            sb.append(s).append('\n');
        }
        return sb.toString();
    }
}
