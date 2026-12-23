package uz.bek.browser;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.InputDevice;
import android.view.MotionEvent;

import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.PanZoomController;
import org.mozilla.geckoview.ScreenLength;

/**
 * Виртуальная мышь для пульта.
 * Стрелки двигают курсор (плавно, с разгоном при удержании), упёрся в край — страница прокручивается.
 * OK — клик мышью в точке курсора.
 */
final class CursorController implements Choreographer.FrameCallback {

    static final int UP = 0;
    static final int DOWN = 1;
    static final int LEFT = 2;
    static final int RIGHT = 3;

    private static final long HIDE_DELAY_MS = 6000;
    private static final long HIDE_DELAY_FULLSCREEN_MS = 2000;
    /** Первые доли секунды курсор едет медленно — чтобы короткое нажатие давало точный шаг. */
    private static final float PRECISE_PHASE_S = 0.3f;
    private static final float EDGE_SCROLL_FACTOR = 1.6f;

    private final GeckoView gecko;
    private final CursorView view;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean[] pressed = new boolean[4];
    private final float minSpeed;   // px/с
    private final float maxSpeed;   // px/с
    /** За сколько секунд после «точной» фазы курсор плавно (smoothstep) разгоняется до максимума. */
    private static final float RAMP_S = 0.85f;
    /** Инерция: скорость догоняет нужную за ~TAU (плавный старт и мягкая остановка без «рывка»). */
    private static final float TAU_S = 0.045f;
    /** Тормозим быстрее, чем разгоняемся: отпустил кнопку — курсор почти сразу встаёт (на макс. скорости ~3 см на ТВ). */
    private static final float TAU_STOP_S = 0.025f;
    /** Ниже этой скорости (px/с) считаем, что курсор остановился. */
    private final float stopSpeed;
    private float vx;
    private float vy;

    private GeckoSession session;
    private float x = -1;
    private float y = -1;
    private boolean running;
    private boolean used;
    private long pressStartNanos;
    private long lastFrameNanos;
    private boolean fullscreen;
    /** Когда последний раз отправляли «наведение» странице: не чаще ~20 раз в секунду. */
    private long lastHoverMs;
    private static final long HOVER_INTERVAL_MS = 50;

    private final Runnable hide = new Runnable() {
        @Override
        public void run() {
            view.animate().alpha(0f).setDuration(350).start();
        }
    };

    CursorController(GeckoView gecko, CursorView view, GeckoSession session) {
        this.gecko = gecko;
        this.view = view;
        this.session = session;
        float d = gecko.getResources().getDisplayMetrics().density;
        minSpeed = 150 * d;
        maxSpeed = 1400 * d;
        stopSpeed = 6 * d;
        gecko.post(this::centerIfNeeded);
    }

    void setSession(GeckoSession s) {
        session = s;
    }

    void setFullscreen(boolean fs) {
        fullscreen = fs;
        onUserActivity();
    }

    private void centerIfNeeded() {
        if (x < 0 || y < 0) {
            x = gecko.getWidth() / 2f;
            y = gecko.getHeight() / 2f;
        }
        view.setPosition(x, y);
        onUserActivity();
    }

    /** Любое нажатие на пульте показывает курсор (плавно, если он был спрятан); без активности он прячется. */
    void onUserActivity() {
        handler.removeCallbacks(hide);
        if (view.getAlpha() < 1f) {
            view.animate().cancel();
            view.animate().alpha(1f).setDuration(120).start();
        }
        handler.postDelayed(hide, fullscreen ? HIDE_DELAY_FULLSCREEN_MS : HIDE_DELAY_MS);
    }

    /** Страница сообщила, что под курсором ссылка/кнопка (курсор «рука»). */
    void setHot(boolean hot) {
        view.setHot(hot);
    }

    /** Размер экрана изменился, а курсор ещё не трогали — держим его в центре. */
    void recenterIfUnused() {
        if (!used) {
            x = -1;
            centerIfNeeded();
        }
    }

    void setPressed(int dir, boolean down) {
        used = true;
        boolean wasMoving = anyPressed();
        pressed[dir] = down;
        onUserActivity();
        if (down && !wasMoving) {
            pressStartNanos = System.nanoTime(); // разгон заново, даже если курсор ещё «доезжает» по инерции
        }
        if (down && !running) {
            running = true;
            lastFrameNanos = 0;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    void releaseAll() {
        for (int i = 0; i < pressed.length; i++) {
            pressed[i] = false;
        }
        vx = 0f;
        vy = 0f;
    }

    private boolean anyPressed() {
        return pressed[UP] || pressed[DOWN] || pressed[LEFT] || pressed[RIGHT];
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        boolean keys = anyPressed();
        float dt = lastFrameNanos == 0
                ? 1f / 60f
                : Math.min(0.05f, (frameTimeNanos - lastFrameNanos) / 1e9f);
        lastFrameNanos = frameTimeNanos;

        // Нужная скорость: направление × разгон по плавной кривой (smoothstep)
        float tx = 0f;
        float ty = 0f;
        if (keys) {
            float dx = (pressed[RIGHT] ? 1f : 0f) - (pressed[LEFT] ? 1f : 0f);
            float dy = (pressed[DOWN] ? 1f : 0f) - (pressed[UP] ? 1f : 0f);
            if (dx != 0f && dy != 0f) {
                dx *= 0.7071f;
                dy *= 0.7071f;
            }
            float held = Math.max(0f, (frameTimeNanos - pressStartNanos) / 1e9f);
            float t = Math.max(0f, Math.min(1f, (held - PRECISE_PHASE_S) / RAMP_S));
            float speed = minSpeed + (maxSpeed - minSpeed) * (t * t * (3f - 2f * t));
            tx = dx * speed;
            ty = dy * speed;
        }

        // Инерция: фактическая скорость плавно догоняет нужную — мягкий старт и остановка
        float k = 1f - (float) Math.exp(-dt / (keys ? TAU_S : TAU_STOP_S));
        vx += (tx - vx) * k;
        vy += (ty - vy) * k;

        if (!keys && Math.abs(vx) < stopSpeed && Math.abs(vy) < stopSpeed) {
            vx = 0f;
            vy = 0f;
            running = false;
            hover(); // финальная позиция — чтобы меню/подсветка на сайте точно совпали с курсором
            return;
        }

        float w = gecko.getWidth();
        float h = gecko.getHeight();
        float nx = x + vx * dt;
        float ny = y + vy * dt;
        float overX = 0f;
        float overY = 0f;
        if (nx < 0f) {
            overX = nx;
            nx = 0f;
        } else if (nx > w - 1f) {
            overX = nx - (w - 1f);
            nx = w - 1f;
        }
        if (ny < 0f) {
            overY = ny;
            ny = 0f;
        } else if (ny > h - 1f) {
            overY = ny - (h - 1f);
            ny = h - 1f;
        }
        x = nx;
        y = ny;
        view.setPosition(x, y);

        if (overX != 0f || overY != 0f) {
            scrollBy(overX * EDGE_SCROLL_FACTOR, overY * EDGE_SCROLL_FACTOR);
        } else if (SystemClock.uptimeMillis() - lastHoverMs >= HOVER_INTERVAL_MS) {
            // Каждое «наведение» будит скрипты сайта (mousemove) — 60 раз в секунду на тяжёлых
            // страницах вроде YouTube заметно тормозит, 20 раз хватает с запасом
            hover();
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void scrollBy(float dx, float dy) {
        if (session == null) {
            return;
        }
        session.getPanZoomController().scrollBy(
                ScreenLength.fromPixels(dx),
                ScreenLength.fromPixels(dy),
                PanZoomController.SCROLL_BEHAVIOR_AUTO);
    }

    /** Прокрутка на экран вверх/вниз (кнопки CH+/CH−, Page Up/Down). */
    void scrollPage(int direction) {
        onUserActivity();
        if (session == null) {
            return;
        }
        session.getPanZoomController().scrollBy(
                ScreenLength.zero(),
                ScreenLength.fromVisualViewportHeight(0.85 * direction),
                PanZoomController.SCROLL_BEHAVIOR_SMOOTH);
    }

    /**
     * Клик в точке курсора — как левой кнопкой мыши (DOWN с BUTTON_PRIMARY, через 30 мс UP).
     * В 0.1.7 здесь было касание пальцем (SOURCE_TOUCHSCREEN): наведение работало, а нажатия на ТВ — нет.
     * Мышь к тому же честнее для ПК-версий сайтов и не ждёт распознавания жестов.
     */
    void click() {
        used = true;
        onUserActivity();
        view.pulse();
        final long downTime = SystemClock.uptimeMillis();
        MotionEvent down = mouse(downTime, downTime, MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 1f);
        gecko.dispatchTouchEvent(down);
        down.recycle();
        handler.postDelayed(() -> {
            MotionEvent up = mouse(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 0, 0f);
            gecko.dispatchTouchEvent(up);
            up.recycle();
        }, 30);
    }

    private MotionEvent mouse(long downTime, long eventTime, int action, int buttonState, float pressure) {
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = pressure;
        coords[0].size = 1f;
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords,
                0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }

    /** Наведение «мышью» — чтобы на сайтах раскрывались меню и подсвечивались кнопки. */
    private void hover() {
        long t = SystemClock.uptimeMillis();
        lastHoverMs = t;
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].x = x;
        coords[0].y = y;
        MotionEvent ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        gecko.dispatchGenericMotionEvent(ev);
        ev.recycle();
    }
}
