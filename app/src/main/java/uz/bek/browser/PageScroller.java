package uz.bek.browser;

import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;

import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;

/**
 * Прокрутка с пульта. До 0.1.22 листалась только сама страница (PanZoomController.scrollBy), и окна поверх неё,
 * внутренние блоки и фреймы с пульта прокрутить было нельзя. Теперь что листать решает маленький встроенный скрипт
 * на странице (assets/page/scroll.js): отсюда ему уходят точка курсора и шаг в долях экрана.
 * Где скрипта нет (служебные страницы, настройки uBO) или он попал во фрейм — крутим «колесо мыши» в нужной точке.
 */
final class PageScroller implements WebExtension.MessageDelegate, WebExtension.PortDelegate {

    private static final String TAG = "BekBrowser";
    private static final String FOLDER = "resource://android/assets/page/";
    private static final String ID = "page@bekbrowser.uz";
    private static final String APP = "bek";
    /** Сколько после ответа «это фрейм» крутить колесо, не переспрашивая страницу. */
    private static final long WHEEL_HOLD_MS = 400;

    /** Расширение одно на весь процесс, как и движок. */
    private static GeckoResult<WebExtension> sExtension;

    private final GeckoView gecko;
    private GeckoSession session;
    private WebExtension.Port port;
    private long wheelUntil;
    private float wheelX;
    private float wheelY;

    PageScroller(GeckoView gecko, GeckoRuntime runtime) {
        this.gecko = gecko;
        if (sExtension == null) {
            sExtension = runtime.getWebExtensionController().ensureBuiltIn(FOLDER, ID);
        }
    }

    void setSession(GeckoSession s) {
        session = s;
        port = null;
        sExtension.accept(ext -> {
            if (ext != null && session == s) {
                s.getWebExtensionController().setMessageDelegate(ext, this, APP);
            }
        }, e -> Log.e(TAG, "Page script is not installed", e));
    }

    @Override
    public void onConnect(WebExtension.Port p) {
        if (p.sender.isTopLevel()) {
            port = p;
            p.setDelegate(this);
        }
    }

    @Override
    public void onDisconnect(WebExtension.Port p) {
        if (port == p) {
            port = null;
        }
    }

    @Override
    public void onPortMessage(Object message, WebExtension.Port p) {
        if (p != port || !(message instanceof JSONObject) || !((JSONObject) message).optBoolean("wheel")) {
            return;
        }
        JSONObject m = (JSONObject) message;
        wheelX = clamp((float) m.optDouble("x", 0.5));
        wheelY = clamp((float) m.optDouble("y", 0.5));
        wheelUntil = SystemClock.uptimeMillis() + WHEEL_HOLD_MS;
    }

    /**
     * @param x   курсор, px
     * @param y   курсор, px
     * @param dx  на сколько листать, px (вправо и вниз — плюс)
     * @param key true — кнопка «страница вверх/вниз»: плавно и сначала то, что под самим курсором
     */
    void scroll(float x, float y, float dx, float dy, boolean key) {
        float w = gecko.getWidth();
        float h = gecko.getHeight();
        if (session == null || w <= 0 || h <= 0) {
            return;
        }
        if (SystemClock.uptimeMillis() < wheelUntil) {
            wheel(wheelX * w, wheelY * h, dx, dy);
            return;
        }
        if (port == null) {
            // Чуть ближе к середине: у самого края часто пусто
            wheel(w / 2 + (x - w / 2) * 0.8f, h / 2 + (y - h / 2) * 0.8f, dx, dy);
            return;
        }
        try {
            port.postMessage(new JSONObject()
                    .put("x", x / w).put("y", y / h)
                    .put("dx", dx / w).put("dy", dy / h)
                    .put("key", key));
        } catch (JSONException e) {
            Log.w(TAG, "scroll message", e);
        }
    }

    private void wheel(float x, float y, float dx, float dy) {
        float step = session.getPanZoomController().getScrollFactor();
        long t = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].x = x;
        coords[0].y = y;
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, -dy / step);
        coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, dx / step);
        MotionEvent ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_SCROLL, 1, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        gecko.dispatchGenericMotionEvent(ev);
        ev.recycle();
    }

    private static float clamp(float v) {
        return Math.max(0.01f, Math.min(0.99f, v));
    }
}
