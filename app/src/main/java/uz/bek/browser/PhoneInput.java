package uz.bek.browser;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * «Ввод с телефона»: маленький веб-сервер в домашней сети. На ТВ показываем QR-код со ссылкой
 * http://&lt;ip приставки&gt;:&lt;порт&gt;/?k=&lt;токен&gt;; телефон открывает страницу с полем ввода и отправляет текст
 * в адресную строку браузера или в выбранное поле на сайте.
 *
 * Безопасность: сервер работает только пока браузер на экране (MainActivity.onStop его гасит),
 * запросы без случайного токена из QR-кода отклоняются, тело запроса ограничено 64 КБ.
 */
final class PhoneInput {

    /** Вызывается в UI-потоке; возвращает текст ответа для телефона. Ошибку помечать «!» в начале. */
    interface Callback {
        String onText(String text, String mode);
    }

    private static final String TAG = "BekBrowser";
    private static final int PREFERRED_PORT = 8765;
    private static final int MAX_BODY = 64 * 1024;

    private final Context context;
    private final Callback callback;
    private final String token = randomToken();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ExecutorService pool;
    private ServerSocket server;

    PhoneInput(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
    }

    /** Запускает сервер (если ещё не запущен) и возвращает ссылку для QR-кода, либо null — нет сети. */
    synchronized String start() throws IOException {
        String ip = lanAddress();
        if (ip == null) {
            return null;
        }
        if (server == null || server.isClosed()) {
            server = new ServerSocket();
            server.setReuseAddress(true);
            try {
                server.bind(new InetSocketAddress(PREFERRED_PORT));
            } catch (IOException busy) {
                server.close();
                server = new ServerSocket(0);
            }
            pool = Executors.newFixedThreadPool(3);
            final ServerSocket s = server;
            Thread t = new Thread(() -> acceptLoop(s), "PhoneInput");
            t.setDaemon(true);
            t.start();
            Log.i(TAG, "Phone input server on port " + server.getLocalPort());
        }
        return "http://" + ip + ":" + server.getLocalPort() + "/?k=" + token;
    }

    synchronized void stop() {
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
                // уже закрыт
            }
            server = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void acceptLoop(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                final Socket sock = s.accept();
                ExecutorService p = pool;
                if (p == null) {
                    sock.close();
                    continue;
                }
                p.execute(() -> handle(sock));
            } catch (IOException e) {
                if (!s.isClosed()) {
                    Log.w(TAG, "accept failed", e);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "accept loop", e);
            }
        }
    }

    // ------------------------------------------------------------ HTTP

    private void handle(Socket socket) {
        try (Socket sock = socket) {
            sock.setSoTimeout(8000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                respond(out, 400, "text/plain", "bad request");
                return;
            }
            String method = parts[0];
            String target = parts[1];

            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(colon + 1).trim());
                    } catch (NumberFormatException ignored) {
                        contentLength = 0;
                    }
                }
            }
            if (contentLength < 0 || contentLength > MAX_BODY) {
                respond(out, 413, "text/plain", "too large");
                return;
            }
            byte[] body = new byte[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = in.read(body, read, contentLength - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }

            String path = target;
            Map<String, String> query = new HashMap<>();
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = parseForm(target.substring(q + 1));
            }

            if ("/favicon.ico".equals(path)) {
                respond(out, 404, "text/plain", "");
                return;
            }
            if (!token.equals(query.get("k"))) {
                respond(out, 403, "text/plain; charset=utf-8",
                        "Ссылка устарела. Откройте на ТВ меню → «Ввод с телефона» и отсканируйте код заново.");
                return;
            }

            if ("GET".equals(method) && "/".equals(path)) {
                String html = readAsset("phone/index.html").replace("__TOKEN__", token);
                respond(out, 200, "text/html; charset=utf-8", html);
            } else if ("POST".equals(method) && "/send".equals(path)) {
                Map<String, String> form = parseForm(new String(body, 0, read, StandardCharsets.UTF_8));
                String text = form.get("text");
                String mode = form.get("mode");
                String msg = text == null || text.trim().isEmpty()
                        ? "!Пустой текст"
                        : deliver(text, mode != null ? mode : "go");
                boolean ok = !msg.startsWith("!");
                if (!ok) {
                    msg = msg.substring(1);
                }
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":" + ok + ",\"msg\":\"" + jsonEscape(msg) + "\"}");
            } else {
                respond(out, 404, "text/plain", "not found");
            }
        } catch (IOException e) {
            Log.w(TAG, "phone request failed", e);
        }
    }

    /** Передаёт текст браузеру в UI-потоке и ждёт ответ (до 4 с). */
    private String deliver(String text, String mode) {
        final String[] result = {"!ТВ не ответил вовремя — попробуйте ещё раз"};
        final CountDownLatch done = new CountDownLatch(1);
        ui.post(() -> {
            try {
                result[0] = callback.onText(text, mode);
            } catch (RuntimeException e) {
                Log.e(TAG, "phone input callback", e);
                result[0] = "!Ошибка на ТВ: " + e.getMessage();
            } finally {
                done.countDown();
            }
        });
        try {
            done.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return result[0];
    }

    private static void respond(OutputStream out, int code, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String status;
        switch (code) {
            case 200: status = "OK"; break;
            case 400: status = "Bad Request"; break;
            case 403: status = "Forbidden"; break;
            case 413: status = "Payload Too Large"; break;
            default: status = "Not Found"; break;
        }
        String head = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                buf.write(c);
            }
            if (buf.size() > 8192) {
                throw new IOException("line too long");
            }
        }
        if (c < 0 && buf.size() == 0) {
            return null;
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseForm(String s) {
        Map<String, String> map = new HashMap<>();
        for (String pair : s.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                map.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
                // кривой параметр — пропускаем
            }
        }
        return map;
    }

    private static String jsonEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private String readAsset(String path) throws IOException {
        try (InputStream in = context.getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------ helpers

    private static String randomToken() {
        final String alphabet = "abcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /** IPv4 приставки в домашней сети (Wi-Fi или кабель). */
    static String lanAddress() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) {
                    continue;
                }
                String name = ni.getName() != null ? ni.getName() : "";
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) {
                        continue;
                    }
                    boolean preferred = name.startsWith("wlan") || name.startsWith("eth");
                    if (a.isSiteLocalAddress() && preferred) {
                        return a.getHostAddress();
                    }
                    if (fallback == null && (a.isSiteLocalAddress() || preferred)) {
                        fallback = a.getHostAddress();
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "lanAddress", e);
        }
        return fallback;
    }

    /** QR-код: тёмные модули на белом (так телефоны читают надёжнее всего), без размытия при увеличении. */
    static Bitmap qrBitmap(String text, int sizePx) throws WriterException {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 2);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints);
        int w = m.getWidth();
        int h = m.getHeight();
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                px[y * w + x] = m.get(x, y) ? 0xFF160B22 : 0xFFFFFFFF;
            }
        }
        Bitmap small = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        int scale = Math.max(1, sizePx / w);
        return Bitmap.createScaledBitmap(small, w * scale, h * scale, false);
    }
}
