package uz.bek.browser;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.regex.Pattern;

/** Превращает то, что ввёл пользователь, в адрес: ссылку открываем, остальное ищем. */
final class UrlUtils {

    static final String SEARCH_URL = "https://www.google.com/search?q=";

    private static final Pattern HAS_SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
    private static final Pattern LOOKS_LIKE_HOST =
            Pattern.compile("^([^\\s/]+\\.[^\\s/.]{2,}|localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$");

    private UrlUtils() {
    }

    static String toUrl(String input) {
        if (input == null) {
            return null;
        }
        String s = input.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (HAS_SCHEME.matcher(s).matches() || s.startsWith("about:")) {
            return s;
        }
        if (!s.contains(" ") && LOOKS_LIKE_HOST.matcher(s).matches()) {
            return "https://" + s;
        }
        try {
            // encode(String, Charset) есть только с Android 13, поэтому вариант со строкой
            return SEARCH_URL + URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return SEARCH_URL + s.replace(' ', '+');
        }
    }
}
