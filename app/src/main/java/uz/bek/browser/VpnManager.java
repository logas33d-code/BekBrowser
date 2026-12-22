package uz.bek.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * VPN только для браузера: бесплатный Cloudflare WARP через ядро sing-box.
 *
 * sing-box лежит в APK как lib/&lt;abi&gt;/libsingbox.so (это исполняемый файл; из nativeLibraryDir Android
 * разрешает его запускать). Браузер запускает его отдельным процессом с конфигом из assets/vpn/warp-template.json:
 * локальный SOCKS5 на 127.0.0.1:&lt;случайный порт&gt; → WireGuard до Cloudflare WARP. Gecko получает этот прокси
 * через prefs при старте (GeckoTuning), поэтому включение/выключение VPN перезапускает браузер.
 * Сайты .uz и локальная сеть идут напрямую.
 *
 * Аккаунт WARP регистрируется один раз на устройство (как это делают wgcf и подобные утилиты) и хранится в prefs.
 */
final class VpnManager {

    private static final String TAG = "BekBrowser";
    private static final String PREF_ENABLED = "vpn_enabled";
    private static final String PREF_ACCOUNT = "warp_account";

    private static final String WARP_API = "https://api.cloudflareclient.com/v0a2483/reg";
    private static final String WARP_CLIENT_VERSION = "a-6.81-2410012252.0";
    private static final String DEFAULT_PEER_IP = "162.159.192.1";
    private static final String DEFAULT_PEER_KEY = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=";
    private static final int PEER_PORT = 2408;

    private final Context context;
    private final SharedPreferences prefs;
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private Process process;
    private int port;

    VpnManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("bekbrowser", Context.MODE_PRIVATE);
    }

    boolean isEnabled() {
        return prefs.getBoolean(PREF_ENABLED, false);
    }

    void setEnabled(boolean enabled) {
        prefs.edit().putBoolean(PREF_ENABLED, enabled).commit();
    }

    boolean hasAccount() {
        return prefs.getString(PREF_ACCOUNT, null) != null;
    }

    /** Есть ли ядро sing-box в этой сборке. */
    boolean isAvailable() {
        File bin = binary();
        return bin.exists() && bin.length() > 0;
    }

    private File binary() {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libsingbox.so");
    }

    // ------------------------------------------------------------ регистрация WARP

    /** Регистрирует бесплатный аккаунт WARP. Блокирующий вызов — не из UI-потока. */
    void register() throws IOException, JSONException {
        String[] keys = generateKeypair();
        String privateKey = keys[0];
        String publicKey = keys[1];

        JSONObject body = new JSONObject();
        body.put("key", publicKey);
        body.put("install_id", "");
        body.put("fcm_token", "");
        body.put("tos", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(new Date()));
        body.put("type", "Android");
        body.put("model", "BekBrowser");
        body.put("locale", "en_US");

        HttpURLConnection c = (HttpURLConnection) new URL(WARP_API).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        c.setRequestProperty("User-Agent", "okhttp/3.12.1");
        c.setRequestProperty("CF-Client-Version", WARP_CLIENT_VERSION);
        String response;
        try {
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            response = in != null ? readAll(in) : "";
            if (code != 200) {
                throw new IOException("Cloudflare ответил " + code + ": " + snippet(response));
            }
        } finally {
            c.disconnect();
        }

        JSONObject root = new JSONObject(response);
        if (root.optJSONObject("result") != null) {
            root = root.getJSONObject("result");
        }
        JSONObject config = root.getJSONObject("config");
        JSONObject peer = config.getJSONArray("peers").getJSONObject(0);
        JSONObject addresses = config.getJSONObject("interface").getJSONObject("addresses");

        String peerIp = DEFAULT_PEER_IP;
        JSONObject endpoint = peer.optJSONObject("endpoint");
        if (endpoint != null) {
            String v4 = endpoint.optString("v4", "");
            int colon = v4.indexOf(':');
            if (colon > 0) {
                v4 = v4.substring(0, colon);
            }
            if (v4.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
                peerIp = v4;
            }
        }

        JSONArray reserved = new JSONArray();
        String clientId = config.optString("client_id", "");
        if (!clientId.isEmpty()) {
            try {
                byte[] b = Base64.decode(clientId, Base64.DEFAULT);
                for (int i = 0; i < 3 && i < b.length; i++) {
                    reserved.put(b[i] & 0xFF);
                }
            } catch (IllegalArgumentException ignored) {
                // без reserved WARP тоже работает
            }
        }
        while (reserved.length() < 3) {
            reserved.put(0);
        }

        JSONObject account = new JSONObject();
        account.put("private_key", privateKey);
        account.put("peer_public_key", peer.optString("public_key", DEFAULT_PEER_KEY));
        account.put("peer_ip", peerIp);
        account.put("addr_v4", addresses.getString("v4"));
        account.put("addr_v6", addresses.optString("v6", "fd01:5ca1:ab1e::2"));
        account.put("reserved", reserved);
        account.put("id", root.optString("id", ""));
        prefs.edit().putString(PREF_ACCOUNT, account.toString()).commit();
        Log.i(TAG, "WARP account registered: " + account.optString("id"));
    }

    /** Ключи WireGuard генерирует само ядро: `sing-box generate wg-keypair`. */
    private String[] generateKeypair() throws IOException {
        Process p = new ProcessBuilder(binary().getPath(), "generate", "wg-keypair")
                .redirectErrorStream(true).start();
        String out = readAll(p.getInputStream());
        try {
            p.waitFor(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String priv = null;
        String pub = null;
        for (String line : out.split("\n")) {
            String l = line.trim();
            if (l.startsWith("PrivateKey:")) {
                priv = l.substring("PrivateKey:".length()).trim();
            } else if (l.startsWith("PublicKey:")) {
                pub = l.substring("PublicKey:".length()).trim();
            }
        }
        if (priv == null || pub == null) {
            throw new IOException("ядро VPN не выдало ключи: " + snippet(out));
        }
        return new String[]{priv, pub};
    }

    // ------------------------------------------------------------ процесс sing-box

    /**
     * Запускает sing-box (если ещё не запущен) и ждёт, пока откроется локальный порт — до ~3 с.
     * Возвращает порт SOCKS5-прокси для Gecko.
     */
    synchronized int start() throws IOException {
        if (process != null && process.isAlive() && port > 0) {
            return port;
        }
        String accountJson = prefs.getString(PREF_ACCOUNT, null);
        if (accountJson == null) {
            throw new IOException("нет аккаунта WARP");
        }
        if (!isAvailable()) {
            throw new IOException("в этой сборке нет ядра VPN");
        }
        if (port <= 0) {
            port = freePort();
        }

        String config;
        try {
            JSONObject a = new JSONObject(accountJson);
            config = readAsset("vpn/warp-template.json")
                    .replace("__SOCKS_PORT__", String.valueOf(port))
                    .replace("__ADDR_V4__", a.getString("addr_v4"))
                    .replace("__ADDR_V6__", a.getString("addr_v6"))
                    .replace("__PRIVATE_KEY__", a.getString("private_key"))
                    .replace("__PEER_IP__", a.getString("peer_ip"))
                    .replace("__PEER_PORT__", String.valueOf(PEER_PORT))
                    .replace("__PEER_PUBLIC_KEY__", a.getString("peer_public_key"))
                    .replace("__RESERVED__", a.getJSONArray("reserved").toString());
        } catch (JSONException e) {
            throw new IOException("повреждён сохранённый аккаунт WARP", e);
        }

        File dir = new File(context.getFilesDir(), "vpn");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File cfg = new File(dir, "config.json");
        try (OutputStream out = new FileOutputStream(cfg, false)) {
            out.write(config.getBytes(StandardCharsets.UTF_8));
        }

        ProcessBuilder pb = new ProcessBuilder(binary().getPath(), "run", "-c", cfg.getPath(), "-D", dir.getPath());
        pb.redirectErrorStream(true);
        pb.environment().put("HOME", dir.getPath());
        pb.environment().put("TMPDIR", context.getCacheDir().getPath());
        synchronized (log) {
            log.clear();
        }
        final Process p = pb.start();
        process = p;
        Thread reader = new Thread(() -> pumpLog(p), "sing-box-log");
        reader.setDaemon(true);
        reader.start();

        long deadline = SystemClock.uptimeMillis() + 3000;
        while (SystemClock.uptimeMillis() < deadline) {
            if (!p.isAlive()) {
                process = null;
                throw new IOException("ядро VPN завершилось:\n" + lastLog());
            }
            if (portOpen(port)) {
                Log.i(TAG, "sing-box is up on 127.0.0.1:" + port);
                return port;
            }
            SystemClock.sleep(100);
        }
        stop();
        throw new IOException("ядро VPN не запустилось за 3 секунды:\n" + lastLog());
    }

    synchronized void stop() {
        if (process != null) {
            process.destroy();
            process = null;
        }
    }

    private void pumpLog(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                Log.i(TAG, "sing-box: " + line);
                synchronized (log) {
                    log.addLast(line.length() > 200 ? line.substring(0, 200) + "…" : line);
                    while (log.size() > 12) {
                        log.removeFirst();
                    }
                }
            }
        } catch (IOException ignored) {
            // процесс завершился
        }
    }

    String lastLog() {
        synchronized (log) {
            if (log.isEmpty()) {
                return "(лог пуст)";
            }
            StringBuilder sb = new StringBuilder();
            for (String s : log) {
                sb.append(s).append('\n');
            }
            return sb.toString().trim();
        }
    }

    // ------------------------------------------------------------ helpers

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return s.getLocalPort();
        }
    }

    private static boolean portOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 200);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private String readAsset(String path) throws IOException {
        try (InputStream in = context.getAssets().open(path)) {
            return readAll(in);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String snippet(String s) {
        s = s.replace('\n', ' ').trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
