package uz.bek.browser;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Указатель мыши поверх страницы, в стиле логотипа (розовый #FF3EA5 на тёмном).
 * Анимации (0.1.14): «нажатие» (стрелка сжимается и отпружинивает) + расходящееся кольцо в точке клика;
 * над ссылками и кнопками стрелка чуть увеличивается и получает розовое свечение.
 * Сам ничего не нажимает — этим занимается CursorController.
 */
public class CursorView extends View {

    /** Масштаб стрелки: в 0.1.11 было density × 1.4, по просьбе Бека на 30% меньше. */
    private static final float SCALE = 0.98f;
    private static final float HOT_SCALE = 1.12f;

    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripple = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final Path highlight = new Path();
    private final float d;
    private final float shadowDx;
    private final float shadowDy;

    private float cx;
    private float cy;

    /** 0 — обычная стрелка, 1 — над ссылкой (увеличена, со свечением). */
    private float hot;
    /** Множитель «нажатия»: 1 — покой, ~0.8 — вдавлена. */
    private float press = 1f;
    /** Кольцо клика: 0..1 — фаза, <0 — нет кольца. */
    private float rippleT = -1f;
    private float rippleX;
    private float rippleY;

    private ValueAnimator hotAnim;
    private ValueAnimator pressAnim;
    private ValueAnimator rippleAnim;

    public CursorView(Context context) {
        this(context, null);
    }

    public CursorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        d = density * SCALE;
        CornerPathEffect rounded = new CornerPathEffect(1.6f * d);

        // Стрелка с кончиком в точке (0, 0), чуть стройнее классической
        arrow.moveTo(0, 0);
        arrow.lineTo(0, 20 * d);
        arrow.lineTo(4.8f * d, 15.4f * d);
        arrow.lineTo(8.4f * d, 23 * d);
        arrow.lineTo(11.6f * d, 21.6f * d);
        arrow.lineTo(8 * d, 14.2f * d);
        arrow.lineTo(14.2f * d, 14.2f * d);
        arrow.close();

        // Блик вдоль левого края — стрелка выглядит объёмной
        highlight.moveTo(1.8f * d, 4.2f * d);
        highlight.lineTo(1.8f * d, 15.5f * d);

        shadowDx = 1.2f * d;
        shadowDy = 1.8f * d;
        shadow.setColor(0x73000000);
        shadow.setStyle(Paint.Style.FILL);
        shadow.setPathEffect(rounded);

        fill.setStyle(Paint.Style.FILL);
        fill.setPathEffect(rounded);
        fill.setShader(new LinearGradient(0, 0, 0, 23 * d,
                new int[]{0xFFFF8FD0, 0xFFFF3EA5, 0xFFB0177A},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

        stroke.setColor(Color.WHITE);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.3f * d);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setPathEffect(rounded);

        shine.setColor(0x80FFFFFF);
        shine.setStyle(Paint.Style.STROKE);
        shine.setStrokeWidth(1.1f * d);
        shine.setStrokeCap(Paint.Cap.ROUND);

        glow.setStyle(Paint.Style.FILL);
        glow.setColor(0xFFFF3EA5);

        ripple.setStyle(Paint.Style.STROKE);
        ripple.setColor(0xFFFF3EA5);

        setClickable(false);
        setFocusable(false);
        setWillNotDraw(false);
    }

    public void setPosition(float x, float y) {
        cx = x;
        cy = y;
        invalidate();
    }

    /** Курсор над ссылкой/кнопкой (страница показывает «руку») — плавно увеличиваем и подсвечиваем. */
    public void setHot(boolean value) {
        float target = value ? 1f : 0f;
        if (hotAnim != null) {
            hotAnim.cancel();
        }
        if (hot == target) {
            return;
        }
        hotAnim = ValueAnimator.ofFloat(hot, target);
        hotAnim.setDuration(value ? 160 : 220);
        hotAnim.setInterpolator(new DecelerateInterpolator());
        hotAnim.addUpdateListener(a -> {
            hot = (float) a.getAnimatedValue();
            invalidate();
        });
        hotAnim.start();
    }

    /** Отклик на OK: стрелка «вдавливается» и отпружинивает, от кончика расходится кольцо. */
    public void pulse() {
        if (pressAnim != null) {
            pressAnim.cancel();
        }
        pressAnim = ValueAnimator.ofFloat(1f, 0.8f, 1f);
        pressAnim.setDuration(240);
        pressAnim.setInterpolator(new OvershootInterpolator(2.2f));
        pressAnim.addUpdateListener(a -> {
            press = (float) a.getAnimatedValue();
            invalidate();
        });
        pressAnim.start();

        if (rippleAnim != null) {
            rippleAnim.cancel();
        }
        rippleX = cx;
        rippleY = cy;
        rippleAnim = ValueAnimator.ofFloat(0f, 1f);
        rippleAnim.setDuration(420);
        rippleAnim.setInterpolator(new DecelerateInterpolator(1.6f));
        rippleAnim.addUpdateListener(a -> {
            rippleT = (float) a.getAnimatedValue();
            invalidate();
        });
        rippleAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                rippleT = -1f;
                invalidate();
            }
        });
        rippleAnim.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // Кольцо клика остаётся там, где нажали, даже если курсор уже уехал
        if (rippleT >= 0f) {
            float r = (4f + 22f * rippleT) * d;
            ripple.setStrokeWidth((2.2f - 1.4f * rippleT) * d);
            ripple.setAlpha((int) (200 * (1f - rippleT)));
            canvas.drawCircle(rippleX, rippleY, r, ripple);
        }

        float scale = (1f + (HOT_SCALE - 1f) * hot) * press;
        canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(scale, scale);

        if (hot > 0f) {
            glow.setAlpha((int) (70 * hot));
            canvas.drawCircle(4f * d, 9f * d, 13f * d, glow);
        }

        canvas.translate(shadowDx, shadowDy);
        canvas.drawPath(arrow, shadow);
        canvas.translate(-shadowDx, -shadowDy);
        canvas.drawPath(arrow, fill);
        canvas.drawPath(highlight, shine);
        canvas.drawPath(arrow, stroke);
        canvas.restore();
    }
}
