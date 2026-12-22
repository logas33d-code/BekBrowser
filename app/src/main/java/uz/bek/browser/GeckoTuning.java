package uz.bek.browser;

import android.app.ActivityManager;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Настройки движка Gecko (about:config) для ТВ-приставок.
 *
 * GeckoView читает их из YAML-файла, путь к которому передаём в GeckoRuntimeSettings.configFilePath —
 * так это работает и в релизной (не debuggable) сборке. Файл переписываем при каждом запуске.
 */
final class GeckoTuning {

    private static final String TAG = "BekBrowser";
    private static final long LOW_RAM_BYTES = 3L * 1024 * 1024 * 1024;

    private GeckoTuning() {
    }

    static boolean isLowRam(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem > 0 && mi.totalMem < LOW_RAM_BYTES;
    }

    /**
     * Пишет конфиг и возвращает путь к нему (или "" — тогда GeckoView ничего не читает).
     * @param socksPort порт локального SOCKS5 от VPN (sing-box) или 0 — без прокси
     */
    static String writeConfig(Context context, int socksPort) {
        boolean lowRam = isLowRam(context);
        StringBuilder y = new StringBuilder("prefs:\n");

        // Дисковый кэш побольше (~500 МБ вместо «умного» маленького): повторные заходы на сайты быстрее
        y.append("  browser.cache.disk.smart_size.enabled: false\n");
        y.append("  browser.cache.disk.capacity: 512000\n");

        // Просим сайты не крутить тяжёлые анимации (prefers-reduced-motion) — на слабых приставках заметно легче
        y.append("  ui.prefersReducedMotion: 1\n");

        // На приставках с 2 ГБ не держим в памяти много прошлых страниц для мгновенного «Назад»
        y.append("  browser.sessionhistory.max_total_viewers: ").append(lowRam ? 1 : 4).append('\n');

        // Больше параллельных соединений к одному сайту — быстрее грузятся страницы с кучей картинок
        y.append("  network.http.max-persistent-connections-per-server: 8\n");

        if (socksPort > 0) {
            // VPN: весь трафик браузера через локальный SOCKS5 ядра sing-box, имена сайтов резолвит VPN
            y.append("  network.proxy.type: 1\n");
            y.append("  network.proxy.socks: \"127.0.0.1\"\n");
            y.append("  network.proxy.socks_port: ").append(socksPort).append('\n');
            y.append("  network.proxy.socks_version: 5\n");
            y.append("  network.proxy.socks_remote_dns: true\n");
            y.append("  network.proxy.no_proxies_on: \"localhost, 127.0.0.1\"\n");
            y.append("  network.proxy.failover_direct: false\n");
        } else {
            y.append("  network.proxy.type: 0\n");
        }

        File f = new File(context.getFilesDir(), "geckoview-config.yaml");
        try (OutputStream out = new FileOutputStream(f, false)) {
            out.write(y.toString().getBytes(StandardCharsets.UTF_8));
            Log.i(TAG, "Gecko config (lowRam=" + lowRam + "):\n" + y);
            return f.getAbsolutePath();
        } catch (IOException e) {
            Log.w(TAG, "Cannot write Gecko config", e);
            return "";
        }
    }
}
