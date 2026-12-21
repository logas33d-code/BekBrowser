package uz.bek.browser;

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

/**
 * Указатель мыши поверх страницы, в стиле логотипа (розовый #FF3EA5 на тёмном).
 * Сам ничего не нажимает — этим занимается CursorController.
 */
public class CursorView extends View {

    /** Масштаб стрелки: в 0.1.11 было density × 1.4, по просьбе Бека на 30% меньше. */
    private static final float SCALE = 0.98f;

    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final Path highlight = new Path();
    private final float shadowDx;
    private final float shadowDy;
    private float cx;
    private float cy;

    public CursorView(Context context) {
        this(context, null);
    }

    public CursorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        float d = density * SCALE;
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

        setClickable(false);
        setFocusable(false);
        setWillNotDraw(false);
    }

    public void setPosition(float x, float y) {
        cx = x;
        cy = y;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.save();
        canvas.translate(cx + shadowDx, cy + shadowDy);
        canvas.drawPath(arrow, shadow);
        canvas.translate(-shadowDx, -shadowDy);
        canvas.drawPath(arrow, fill);
        canvas.drawPath(highlight, shine);
        canvas.drawPath(arrow, stroke);
        canvas.restore();
    }
}
