package uz.bek.browser;

import android.net.Uri;
import android.text.TextUtils;
import android.util.Base64;

import org.mozilla.geckoview.WebRequestError;

import java.nio.charset.StandardCharsets;

/**
 * Страница ошибки загрузки. Без неё GeckoView при сбое ничего не показывает: старая страница остаётся
 * на экране и выглядит «зависшей» (так было с «Тестом блокировщика» в 0.1.7–0.1.8).
 */
final class ErrorPage {

    /** Включён ли VPN в этом запуске — тогда подсказываем, что виноват может быть он. */
    static volatile boolean vpnActive;
    /** VPN ещё подключается: страница откроется сама, когда он поднимется. */
    static volatile boolean vpnConnecting;
    /** Телефон (меню — кнопка ⋮) или ТВ (меню — долгое OK). */
    static volatile boolean phone;

    private ErrorPage() {
    }

    static String dataUri(String uri, WebRequestError error) {
        String host = uri != null ? Uri.parse(uri).getHost() : null;
        String reason = reason(error);
        String code = error != null
                ? "категория " + error.category + ", код 0x" + Integer.toHexString(error.code)
                : "";
        String safeUri = TextUtils.htmlEncode(uri != null ? uri : "");
        String menu = phone ? "меню ⋮" : "долгое OK";
        String html = "<!DOCTYPE html><html lang=\"ru\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>Не удалось открыть</title><style>"
                + "body{margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;"
                + "justify-content:center;background:#0d0716;color:#f4eef6;font-family:system-ui,sans-serif;"
                + "padding:0 6vw;text-align:center}"
                + "h1{font-size:34px;margin:0 0 12px}p{font-size:20px;color:#c9b5d6;max-width:820px;line-height:1.5}"
                + ".u{font-size:16px;color:#8a7398;word-break:break-all}"
                + "a{display:inline-block;margin:24px 10px 0;padding:14px 28px;border-radius:14px;font-size:20px;"
                + "text-decoration:none;background:#1f1030;color:#f4eef6;border:2px solid #3d2452}"
                + "a:hover{border-color:#ff3ea5}a.p{background:#ff3ea5;color:#160b22;border-color:#ff3ea5}"
                + "</style></head><body>"
                + "<h1>Не удалось открыть " + TextUtils.htmlEncode(host != null ? host : "страницу") + "</h1>"
                + "<p>" + TextUtils.htmlEncode(reason) + "</p>"
                + (vpnConnecting ? "<p>VPN подключается — страница откроется сама.</p>"
                        : vpnActive ? "<p>Сейчас включён VPN. Проверяю связь; если она пропала, браузер переподключится "
                        + "сам. Выключить VPN: " + menu + " → «VPN».</p>" : "")
                + "<p class=\"u\">" + safeUri + "<br>" + TextUtils.htmlEncode(code) + "</p>"
                + "<div><a class=\"p\" href=\"" + safeUri + "\">Попробовать снова</a></div>"
                + (phone ? "" : "<p class=\"u\">Домой — долгое OK → «Домой»</p>")
                + "</body></html>";
        return "data:text/html;charset=utf-8;base64,"
                + Base64.encodeToString(html.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String reason(WebRequestError e) {
        if (e == null) {
            return "Неизвестная ошибка.";
        }
        switch (e.code) {
            case WebRequestError.ERROR_UNKNOWN_HOST:
                return "Сайт не найден: адрес не определяется (DNS). Возможно, опечатка или сайт заблокирован провайдером.";
            case WebRequestError.ERROR_NET_TIMEOUT:
                return "Сайт слишком долго не отвечает. Возможно, он недоступен из вашей сети.";
            case WebRequestError.ERROR_CONNECTION_REFUSED:
                return "Сайт отказал в соединении.";
            case WebRequestError.ERROR_NET_RESET:
                return "Соединение оборвалось. Возможно, сайт блокируется провайдером.";
            case WebRequestError.ERROR_OFFLINE:
                return "Нет подключения к интернету.";
            case WebRequestError.ERROR_SECURITY_SSL:
            case WebRequestError.ERROR_SECURITY_BAD_CERT:
                return "Ошибка защищённого соединения (сертификат). Проверьте дату и время на устройстве.";
            default:
                return "Страница не загрузилась.";
        }
    }
}
