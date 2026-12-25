package uz.bek.browser;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.TargetApi;
import android.graphics.Rect;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.view.animation.PathInterpolator;

import androidx.core.graphics.Insets;
import androidx.core.view.WindowInsetsCompat;

import org.mozilla.geckoview.GeckoView;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Следит за экранной клавиатурой и отдаёт её движение покадрово, чтобы панель и страница ехали вместе с ней,
 * а не догоняли своей анимацией.
 *
 * Движку о клавиатуре сообщаем сами и только когда нужно (passToEngine). Он слушает её и без нас и каждый раз заново
 * верстает страницу под новую высоту — даже если пишут в адресной строке браузера; это и был главный источник рывков.
 */
final class KeyboardMotion {

    interface Host {
        /** Системные полосы и вырез камеры, px. */
        void onBars(int left, int top, int right, int bottom);

        /** Клавиатура поехала к новой высоте (0 — закрывается). Самое время для работы под её прикрытием. */
        void onKeyboardTarget(int height);

        /** Очередной кадр. Здесь можно только двигать готовое. */
        void onKeyboardFrame(int height);

        /** Клавиатура доехала. Тяжёлую работу (размер страницы) — сюда. */
        void onKeyboardSettled(int height);
    }

    /** Имя слушателя в GeckoView: он должен идти раньше собственного (порядок в HashMap: «bek» — 9, свой — 15). */
    private static final String KEY = "bek";
    private static final long OWN_MS = 220;

    private final View root;
    private final Host host;
    private final BooleanSupplier tv;

    private int target;
    private int now;
    private boolean systemRuns;
    private boolean engineKnows;
    /** Клавиатура видна, а высоту не сообщает (бывает на ТВ): считаем половину экрана. */
    private boolean guessed;
    private int guessHeight;
    private boolean assumed;
    private boolean seen;
    private ValueAnimator own;

    KeyboardMotion(View root, GeckoView gecko, BooleanSupplier tv, Host host) {
        this.root = root;
        this.host = host;
        this.tv = tv;
        if (Build.VERSION.SDK_INT >= 30) {
            gecko.addWindowInsetsListener(KEY, (v, insets) -> onInsets(insets));
            watchSystemAnimation();
        } else {
            root.getViewTreeObserver().addOnGlobalLayoutListener(this::measureLegacy);
        }
    }

    int target() {
        return target;
    }

    /** Хоть раз за запуск клавиатура сообщила о себе. */
    boolean seen() {
        return seen;
    }

    boolean assumed() {
        return assumed;
    }

    /** Старый ТВ, где клавиатура о себе не сообщает: пишут в поиске — считаем, что она открыта. */
    void assume(boolean on) {
        if (assumed != on) {
            assumed = on;
            setTarget(on ? root.getHeight() / 2 : 0);
        }
    }

    /** Сообщать ли движку о клавиатуре: страница тогда сама показывает поле, в которое пишут. */
    void passToEngine(boolean pass) {
        if (engineKnows != pass) {
            engineKnows = pass;
            root.requestApplyInsets();
        }
    }

    @TargetApi(30)
    private WindowInsetsCompat onInsets(WindowInsetsCompat compat) {
        WindowInsets insets = compat.toWindowInsets();
        if (insets == null) {
            return compat;
        }
        android.graphics.Insets bars =
                insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        host.onBars(bars.left, bars.top, bars.right, bars.bottom);

        boolean shown = insets.isVisible(WindowInsets.Type.ime());
        int height = shown ? insets.getInsets(WindowInsets.Type.ime()).bottom : 0;
        if (shown) {
            guessed = tv.getAsBoolean() && height < Glass.dp(root.getContext(), 60);
            if (guessed) {
                height = root.getHeight() / 2;
                guessHeight = height;
            }
        }
        setTarget(height);

        if (engineKnows || !shown) {
            return compat;
        }
        return new WindowInsetsCompat.Builder(compat)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .setVisible(WindowInsetsCompat.Type.ime(), false)
                .build();
    }

    @TargetApi(30)
    private void watchSystemAnimation() {
        root.setWindowInsetsAnimationCallback(
                new WindowInsetsAnimation.Callback(WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
                    private boolean isIme(WindowInsetsAnimation a) {
                        return (a.getTypeMask() & WindowInsets.Type.ime()) != 0;
                    }

                    @Override
                    public void onPrepare(WindowInsetsAnimation a) {
                        if (isIme(a)) {
                            systemRuns = true;
                            cancelOwn();
                        }
                    }

                    @Override
                    public WindowInsets onProgress(WindowInsets insets, List<WindowInsetsAnimation> running) {
                        for (WindowInsetsAnimation a : running) {
                            if (isIme(a)) {
                                float f = a.getInterpolatedFraction();
                                frame(guessed
                                        ? Math.round(guessHeight * (target > 0 ? f : 1f - f))
                                        : insets.getInsets(WindowInsets.Type.ime()).bottom);
                            }
                        }
                        return insets;
                    }

                    @Override
                    public void onEnd(WindowInsetsAnimation a) {
                        if (isIme(a)) {
                            systemRuns = false;
                            frame(target);
                            host.onKeyboardSettled(target);
                        }
                    }
                });
    }

    /** До Android 11 клавиатуру в полноэкранном окне видно только по «видимой части» экрана. */
    private void measureLegacy() {
        if (assumed) {
            return;
        }
        Rect visible = new Rect();
        root.getWindowVisibleDisplayFrame(visible);
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        int hidden = at[1] + root.getHeight() - visible.bottom;
        setTarget(hidden > root.getHeight() * 0.15f ? hidden : 0);
    }

    private void setTarget(int height) {
        if (height == target) {
            return;
        }
        target = height;
        seen |= height > 0 && !assumed;
        host.onKeyboardTarget(height);
        if (!systemRuns) {
            runOwn();
        }
    }

    /** Система движение не показывает (старый Android, анимации клавиатуры нет) — двигаем сами. */
    private void runOwn() {
        cancelOwn();
        ValueAnimator a = ValueAnimator.ofInt(now, target);
        a.setDuration(OWN_MS);
        a.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        a.addUpdateListener(v -> frame((int) v.getAnimatedValue()));
        a.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!cancelled) {
                    host.onKeyboardSettled(target);
                }
            }
        });
        own = a;
        a.start();
    }

    private void cancelOwn() {
        if (own != null) {
            own.cancel();
            own = null;
        }
    }

    private void frame(int height) {
        now = height;
        host.onKeyboardFrame(height);
    }
}
