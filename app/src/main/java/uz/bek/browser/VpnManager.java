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
import java.io.DataInputStream;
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
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * VPN только для браузера: бесплатный Cloudflare WARP через ядро sing-box.
 *
 * sing-box лежит в APK как lib/&lt;abi&gt;/libsingbox.so (это исполняемый файл; из nativeLibraryDir Android
 * разрешает его запускать). Браузер запускает его отдельным процессом с конфигом из assets/vpn/warp-template.json:
 * локальный SOCKS5 на 127.0.0.1:&lt;случайный порт&gt; → WireGuard до Cloudflare WARP. Gecko получает этот прокси
 * через prefs и меняет его на ходу (GeckoTuning.applyProxy), без перезапуска браузера.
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
    /** Последний сработавший адрес: «ip:порт:r|n». */
    private static final String PREF_GOOD = "warp_endpoint";
    private static final int PROBE_MS = 3500;
    /** Через 443 дольше: TCP, TLS и вход в туннель. */
    private static final int PROBE_443_MS = 10000;

    /** Запасной путь — WARP через порт 443 (MASQUE), программа usque. Аккаунт отдельный. */
    private static final String PREF_MASQUE = "masque_account";
    private static final String MASQUE_API = "https://api.cloudflareclient.com/v0a4471/reg";
    private static final String MASQUE_H2_IP = "162.159.198.2";

    private final Context context;
    private final SharedPreferences prefs;
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private final Object connectLock = new Object();
    private final AtomicInteger generation = new AtomicInteger();
    private volatile Process process;
    /** usque — только когда работаем через порт 443. */
    private volatile Process masque;
    private volatile String masqueError = "";
    private volatile int probeMs = PROBE_MS;
    private volatile int port;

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

    private File masqueBinary() {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libusque.so");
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

        JSONObject root = api("POST", WARP_API, body, null);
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

    /** Запрос к API Cloudflare WARP. Блокирующий вызов. */
    private static JSONObject api(String method, String url, JSONObject body, String token)
            throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestMethod(method);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        c.setRequestProperty("User-Agent", "okhttp/3.12.1");
        c.setRequestProperty("CF-Client-Version", WARP_CLIENT_VERSION);
        if (token != null) {
            c.setRequestProperty("Authorization", "Bearer " + token);
        }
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
        return root.optJSONObject("result") != null ? root.getJSONObject("result") : root;
    }

    /**
     * Отдельный аккаунт WARP для порта 443 (протокол MASQUE). Делает то же, что `usque register`: регистрирует
     * устройство и меняет его ключ на ECDSA P-256. Сам usque тут не зовём: на Android ему мешал бы DNS.
     * Результат — готовый config.json для usque.
     */
    private void registerMasque() throws IOException, JSONException {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        JSONObject body = new JSONObject();
        // Ключ WireGuard здесь не нужен: следующим запросом его заменит ключ MASQUE
        body.put("key", Base64.encodeToString(random, Base64.NO_WRAP));
        body.put("install_id", "");
        body.put("fcm_token", "");
        body.put("tos", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(new Date()));
        body.put("type", "Android");
        body.put("model", "BekBrowser");
        body.put("locale", "en_US");
        JSONObject reg = api("POST", MASQUE_API, body, null);
        String id = reg.getString("id");
        String token = reg.getString("token");

        byte[] publicDer;
        byte[] privateDer;
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair pair = g.generateKeyPair();
            publicDer = pair.getPublic().getEncoded();
            privateDer = sec1((ECPrivateKey) pair.getPrivate(), publicDer);
        } catch (GeneralSecurityException e) {
            throw new IOException("не удалось создать ключ", e);
        }

        JSONObject update = new JSONObject();
        update.put("key", Base64.encodeToString(publicDer, Base64.NO_WRAP));
        update.put("key_type", "secp256r1");
        update.put("tunnel_type", "masque");
        update.put("name", "BekBrowser");
        JSONObject config = api("PATCH", MASQUE_API + "/" + id, update, token).getJSONObject("config");
        JSONObject peer = config.getJSONArray("peers").getJSONObject(0);
        JSONObject addresses = config.getJSONObject("interface").getJSONObject("addresses");
        String v4 = peer.getJSONObject("endpoint").getString("v4");

        JSONObject account = new JSONObject();
        account.put("private_key", Base64.encodeToString(privateDer, Base64.NO_WRAP));
        account.put("endpoint_v4", v4.contains(":") ? v4.substring(0, v4.indexOf(':')) : v4);
        account.put("endpoint_v6", "2606:4700:103::2");
        account.put("endpoint_h2_v4", MASQUE_H2_IP);
        account.put("endpoint_h2_v6", "");
        account.put("endpoint_pub_key", peer.getString("public_key"));
        account.put("id", id);
        account.put("access_token", token);
        account.put("ipv4", addresses.getString("v4"));
        account.put("ipv6", addresses.getString("v6"));
        prefs.edit().putString(PREF_MASQUE, account.toString()).commit();
        Log.i(TAG, "MASQUE account registered");
    }

    /** Закрытый ключ P-256 в формате SEC1 (RFC 5915), который читает usque; Java отдаёт только PKCS#8. */
    private static byte[] sec1(ECPrivateKey key, byte[] publicDer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] d = key.getS().toByteArray(); // бывает с лишним нулём впереди или короче 32 байт
        byte[] d32 = new byte[32];
        int n = Math.min(d.length, 32);
        System.arraycopy(d, d.length - n, d32, 32 - n, n);
        byte[] head = {0x30, 0x77, 0x02, 0x01, 0x01, 0x04, 0x20};
        byte[] curve = {(byte) 0xa0, 0x0a, 0x06, 0x08, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x03, 0x01, 0x07,
                (byte) 0xa1, 0x44, 0x03, 0x42, 0x00};
        out.write(head, 0, head.length);
        out.write(d32, 0, 32);
        out.write(curve, 0, curve.length);
        out.write(publicDer, publicDer.length - 65, 65); // точка 04 || X || Y — хвост SubjectPublicKeyInfo
        return out.toByteArray();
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

    /** Ход подключения: какой адрес Cloudflare пробуем сейчас. Вызывается не из UI-потока. */
    interface Progress {
        void onTry(int number, int total);
    }

    /** Подключение отменили (VPN выключили, пока он подключался). */
    static final class CancelledException extends IOException {
        CancelledException() {
            super("подключение отменено");
        }
    }

    /**
     * Поднимает туннель и проверяет, что через него действительно открываются сайты. Часть адресов и портов
     * WARP не отвечает или режется провайдером, поэтому перебираем их; сработавший запоминаем и в следующий
     * раз начинаем с него. Блокирующий вызов (до ~минуты, обычно 1–3 с) — не из UI-потока.
     * Возвращает порт SOCKS5-прокси для Gecko.
     */
    int connect(Progress progress) throws IOException {
        final int gen = generation.get();
        synchronized (connectLock) {
            checkCancelled(gen);
            if (!isAvailable()) {
                throw new IOException("в этой сборке нет ядра VPN");
            }
            JSONObject account;
            try {
                if (!hasAccount()) {
                    register();
                    checkCancelled(gen);
                }
                account = new JSONObject(prefs.getString(PREF_ACCOUNT, "{}"));
            } catch (JSONException e) {
                throw new IOException("Cloudflare прислал непонятный ответ", e);
            }
            List<String> list = candidates(account);
            for (int i = 0; i < list.size(); i++) {
                checkCancelled(gen);
                progress.onTry(i + 1, list.size());
                String candidate = list.get(i);
                int p;
                try {
                    p = launch(account, candidate, gen);
                } catch (MasqueException e) {
                    // Запасной путь не поднялся — это не повод бросать остальные адреса
                    Log.w(TAG, "MASQUE failed", e);
                    masqueError = String.valueOf(e.getMessage());
                    continue;
                }
                if (tunnelWorks(p, probeMs)) {
                    checkCancelled(gen);
                    prefs.edit().putString(PREF_GOOD, candidate).apply();
                    Log.i(TAG, "WARP works via " + candidate + ", socks port " + p);
                    return p;
                }
                Log.w(TAG, "WARP does not answer via " + candidate);
            }
            checkCancelled(gen);
            killProcess();
            if (!directInternet()) {
                throw new IOException("Похоже, сейчас нет интернета. Проверьте сеть и попробуйте ещё раз.");
            }
            // Вдруг дело в самом аккаунте: следующая попытка зарегистрирует новый
            prefs.edit().remove(PREF_ACCOUNT).remove(PREF_MASQUE).remove(PREF_GOOD).apply();
            throw new IOException("Интернет есть, но Cloudflare WARP не ответил ни по одному из " + list.size()
                    + " путей, даже через порт 443. Скорее всего, эта сеть блокирует WARP — попробуйте другую "
                    + "(Wi-Fi вместо мобильной или наоборот)."
                    + (masqueError.isEmpty() ? "" : "\n\nПорт 443: " + masqueError));
        }
    }

    /** Жив ли туннель прямо сейчас. Блокирующий вызов. */
    boolean isHealthy() {
        Process p = process;
        Process m = masque;
        return p != null && p.isAlive() && (m == null || m.isAlive())
                && (tunnelWorks(port, probeMs) || tunnelWorks(port, probeMs));
    }

    /** Останавливает ядро и отменяет подключение, если оно идёт. Не блокирует. */
    void stop() {
        generation.incrementAndGet();
        killProcess();
    }

    private void checkCancelled(int gen) throws CancelledException {
        if (gen != generation.get()) {
            killProcess();
            throw new CancelledException();
        }
    }

    private synchronized void killProcess() {
        if (process != null) {
            process.destroy();
            process = null;
        }
        if (masque != null) {
            masque.destroy();
            masque = null;
        }
    }

    /**
     * Варианты WireGuard: «адрес:порт:r» (r — с меткой клиента reserved, n — без неё).
     * Варианты порта 443: «h2:порт:имя» — TCP, «h3:порт:имя» — UDP; имя — SNI, пусто = обычное.
     */
    private List<String> candidates(JSONObject account) {
        String own = account.optString("peer_ip", DEFAULT_PEER_IP);
        LinkedHashSet<String> set = new LinkedHashSet<>();
        String good = prefs.getString(PREF_GOOD, null);
        if (good != null) {
            set.add(good);
        }
        set.addAll(Arrays.asList(
                "162.159.192.1:2408:r",
                "188.114.97.3:854:r",
                own + ":2408:n",
                "h2:443:",
                "h2:443:www.cloudflare.com",
                "h3:443:",
                "188.114.99.2:8886:r",
                "162.159.192.7:880:r",
                "188.114.96.1:1701:r",
                own + ":500:n",
                "188.114.98.9:2408:n",
                own + ":4500:r",
                "188.114.97.3:1701:n"));
        return new ArrayList<>(set);
    }

    /** Запускает sing-box на один адрес WARP и ждёт, пока откроется локальный порт. */
    private int launch(JSONObject a, String candidate, int gen) throws IOException {
        String[] c = candidate.split(":", -1);
        final boolean via443 = c[0].startsWith("h");
        probeMs = via443 ? PROBE_443_MS : PROBE_MS;
        synchronized (this) {
            checkCancelled(gen);
            killProcess();
        }
        int masquePort = via443 ? launchMasque(c, gen) : 0;
        int newPort = freePort();
        String config;
        try {
            config = via443
                    ? readAsset("vpn/warp-443-template.json")
                    .replace("__SOCKS_PORT__", String.valueOf(newPort))
                    .replace("__MASQUE_PORT__", String.valueOf(masquePort))
                    : readAsset("vpn/warp-template.json")
                    .replace("__SOCKS_PORT__", String.valueOf(newPort))
                    .replace("__ADDR_V4__", a.getString("addr_v4"))
                    .replace("__ADDR_V6__", a.getString("addr_v6"))
                    .replace("__PRIVATE_KEY__", a.getString("private_key"))
                    .replace("__PEER_IP__", c[0])
                    .replace("__PEER_PORT__", c[1])
                    .replace("__PEER_PUBLIC_KEY__", a.getString("peer_public_key"))
                    .replace("__RESERVED__", "n".equals(c[2]) ? "[0,0,0]" : a.getJSONArray("reserved").toString());
        } catch (JSONException e) {
            prefs.edit().remove(PREF_ACCOUNT).apply();
            throw new IOException("повреждён сохранённый аккаунт WARP, попробуйте ещё раз", e);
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
        final Process p;
        synchronized (this) {
            checkCancelled(gen);
            p = pb.start();
            process = p;
            port = newPort;
        }
        Thread reader = new Thread(() -> pumpLog(p, false), "sing-box-log");
        reader.setDaemon(true);
        reader.start();

        long deadline = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < deadline) {
            checkCancelled(gen);
            if (!p.isAlive()) {
                SystemClock.sleep(100); // дать дочитать лог
                throw new IOException("Ядро VPN завершилось:\n" + lastLog());
            }
            if (portOpen(newPort)) {
                return newPort;
            }
            SystemClock.sleep(50);
        }
        killProcess();
        throw new IOException("Ядро VPN не запустилось за 5 секунд:\n" + lastLog());
    }

    /** Не поднялся именно запасной путь через порт 443. */
    private static final class MasqueException extends IOException {
        MasqueException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Запускает usque: локальный SOCKS5 → WARP через порт 443. Возвращает его порт. */
    private int launchMasque(String[] c, int gen) throws IOException {
        try {
            if (!masqueBinary().exists()) {
                throw new IOException("в этой сборке нет модуля usque");
            }
            if (prefs.getString(PREF_MASQUE, null) == null) {
                registerMasque();
            }
            checkCancelled(gen);
            File dir = new File(context.getFilesDir(), "vpn");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File cfg = new File(dir, "usque.json");
            try (OutputStream out = new FileOutputStream(cfg, false)) {
                out.write(prefs.getString(PREF_MASQUE, "{}").getBytes(StandardCharsets.UTF_8));
            }
            int p = freePort();
            List<String> cmd = new ArrayList<>(Arrays.asList(masqueBinary().getPath(), "socks", "-c", cfg.getPath(),
                    "-b", "127.0.0.1", "-p", String.valueOf(p), "-P", c[1], "-d", "1.1.1.1", "-d", "1.0.0.1",
                    // Подключаться сразу: иначе первый запрос только «будит» туннель и теряется (+5 с)
                    "--always-reconnect", "-r", "3s"));
            if ("h2".equals(c[0])) {
                cmd.add("--http2");
            }
            if (!c[2].isEmpty()) {
                cmd.add("-s");
                cmd.add(c[2]);
            }
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(dir);
            pb.redirectErrorStream(true);
            pb.environment().put("HOME", dir.getPath());
            pb.environment().put("TMPDIR", context.getCacheDir().getPath());
            final Process m;
            synchronized (this) {
                checkCancelled(gen);
                m = pb.start();
                masque = m;
            }
            Thread reader = new Thread(() -> pumpLog(m, true), "usque-log");
            reader.setDaemon(true);
            reader.start();
            long deadline = SystemClock.uptimeMillis() + 5000;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled(gen);
                if (!m.isAlive()) {
                    SystemClock.sleep(100); // дать дочитать лог
                    throw new IOException("usque завершился: " + masqueError);
                }
                if (portOpen(p)) {
                    return p;
                }
                SystemClock.sleep(50);
            }
            throw new IOException("usque не запустился за 5 секунд");
        } catch (CancelledException e) {
            throw e;
        } catch (IOException | JSONException e) {
            throw new MasqueException(e.getMessage(), e);
        }
    }

    /**
     * Настоящая проверка: через SOCKS5 просим у Cloudflare страницу trace и ищем в ней «warp=on»
     * (или plus). Имя сайта передаём как есть, чтобы заодно проверить DNS внутри туннеля.
     */
    private static boolean tunnelWorks(int socksPort, int timeoutMs) {
        final Socket s = new Socket();
        // soTimeout действует на каждое чтение отдельно, поэтому общий срок держит этот поток
        Thread killer = new Thread(() -> {
            SystemClock.sleep(timeoutMs);
            try {
                s.close();
            } catch (IOException ignored) {
                // уже закрыт
            }
        }, "vpn-probe-timeout");
        killer.setDaemon(true);
        killer.start();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", socksPort), 1000);
            OutputStream out = s.getOutputStream();
            DataInputStream in = new DataInputStream(s.getInputStream());
            out.write(new byte[]{5, 1, 0});
            if (in.readByte() != 5 || in.readByte() != 0) {
                return false;
            }
            byte[] host = "www.cloudflare.com".getBytes(StandardCharsets.US_ASCII);
            ByteArrayOutputStream req = new ByteArrayOutputStream();
            req.write(new byte[]{5, 1, 0, 3, (byte) host.length});
            req.write(host);
            req.write(new byte[]{0, 80});
            out.write(req.toByteArray());
            in.readByte();
            if (in.readByte() != 0) {
                return false;
            }
            in.readByte();
            int type = in.readByte();
            in.readFully(new byte[(type == 4 ? 16 : type == 3 ? in.readUnsignedByte() : 4) + 2]);
            out.write(("GET /cdn-cgi/trace HTTP/1.1\r\nHost: www.cloudflare.com\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            String body = readAll(in);
            return body.contains("warp=on") || body.contains("warp=plus");
        } catch (IOException e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // не важно
            }
        }
    }

    /** Есть ли интернет без VPN — чтобы не винить WARP, когда сети просто нет. */
    private static boolean directInternet() {
        for (String ip : new String[]{"1.1.1.1", "8.8.8.8"}) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(ip, 443), 3000);
                return true;
            } catch (IOException ignored) {
                // пробуем следующий
            }
        }
        return false;
    }

    private void pumpLog(Process p, boolean usque) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                Log.i(TAG, (usque ? "usque: " : "sing-box: ") + line);
                if (usque) {
                    if (line.contains("ailed") || line.contains("rror") || line.contains("panic")
                            || line.contains("SIG")) {
                        masqueError = snippet(line);
                    }
                    continue;
                }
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
