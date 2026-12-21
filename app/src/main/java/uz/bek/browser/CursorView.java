package uz.bek.browser;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/** Рисует указатель мыши поверх страницы. Сам ничего не нажимает — этим занимается CursorController. */
public class CursorView extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private float cx;
    private float cy;

    public CursorView(Context context) {
        this(context, null);
    }

    public CursorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = getResources().getDisplayMetrics().density * 1.4f;

        fill.setColor(Color.WHITE);
        fill.setStyle(Paint.Style.FILL);

        stroke.setColor(Color.BLACK);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.2f * d);
        stroke.setStrokeJoin(Paint.Join.ROUND);

        // Классическая стрелка, кончик в точке (0, 0)
        arrow.moveTo(0, 0);
        arrow.lineTo(0, 19 * d);
        arrow.lineTo(4.5f * d, 14.5f * d);
        arrow.lineTo(8 * d, 22 * d);
        arrow.lineTo(11 * d, 20.8f * d);
        arrow.lineTo(7.6f * d, 13.6f * d);
        arrow.lineTo(13.5f * d, 13.6f * d);
        arrow.close();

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
        canvas.translate(cx, cy);
        canvas.drawPath(arrow, fill);
        canvas.drawPath(arrow, stroke);
        canvas.restore();
    }
}
