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
                + "html{background:#110a1f}body{margin:0;min-height:100vh;box-sizing:border-box;display:flex;flex-direction:column;"
                + "align-items:center;justify-content:center;color:rgba(255,255,255,.92);font-family:Roboto,system-ui,sans-serif;"
                + "padding:24px 24px 60px;text-align:center}"
                + ".bg{position:fixed;left:0;right:0;top:0;bottom:-240px;z-index:-1;background:"
                + (phone ? "radial-gradient(74% 26% at 4% 26%,rgba(255,104,186,.22),transparent 100%),"
                + "radial-gradient(80% 27% at 100% 30%,rgba(134,108,255,.30),transparent 100%),#110a1f}"
                : "radial-gradient(46% 52% at 18% 6%,rgba(255,104,186,.22),transparent 100%),"
                + "radial-gradient(52% 58% at 86% 16%,rgba(134,108,255,.28),transparent 100%),#110a1f}")
                + "h1{font-size:28px;font-weight:300;line-height:1.3;margin:0 0 8px;overflow-wrap:anywhere}"
                + "p{font-size:17px;color:rgba(255,255,255,.66);max-width:620px;line-height:1.5;margin:6px 0}"
                + ".u{font-size:13px;color:rgba(255,255,255,.42);word-break:break-all;margin-top:14px}"
                + "a{display:inline-block;margin:22px 0 4px;padding:13px 28px;border-radius:26px;font-size:17px;"
                + "text-decoration:none;background:rgba(255,110,186,.24);color:#fff;border:1px solid rgba(255,255,255,.14);"
                + "transition:background .2s}a:hover{background:rgba(255,110,186,.42)}"
                + "</style></head><body><div class=\"bg\"></div>"
                + "<h1>Не удалось открыть " + TextUtils.htmlEncode(host != null ? host : "страницу") + "</h1>"
                + "<p>" + TextUtils.htmlEncode(reason) + "</p>"
                + (vpnConnecting ? "<p>VPN подключается — страница откроется сама.</p>"
                        : vpnActive ? "<p>Сейчас включён VPN. Проверяю связь; если она пропала, браузер переподключится "
                        + "сам. Выключить VPN: " + menu + " → «VPN».</p>" : "")
                + "<p class=\"u\">" + safeUri + "<br>" + TextUtils.htmlEncode(code) + "</p>"
                + "<div><a href=\"" + safeUri + "\">Попробовать снова</a></div>"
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
