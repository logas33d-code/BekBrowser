package uz.bek.browser;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Меню браузера: сверху круглые кнопки частых действий, ниже — строки с текущим значением справа.
 * На телефоне выезжает снизу, на ТВ — сбоку; на ТВ по нему ходят стрелками.
 */
final class MenuPanel {

    private static final int WHITE = 0xEBFFFFFF;
    private static final int DIM = 0x8CFFFFFF;
    private static final int PINK = 0xFFFF9BD3;

    private final Activity a;
    private final boolean tv;
    private final Dialog dialog;
    private final List<View> quick = new ArrayList<>();
    private final List<View> rows = new ArrayList<>();

    MenuPanel(Activity a, boolean tv) {
        this.a = a;
        this.tv = tv;
        dialog = new Dialog(a, R.style.BekPanel);
    }

    private int dp(float v) {
        return Glass.dp(a, v);
    }

    /** Круглая кнопка с подписью. */
    void quick(int icon, String label, Runnable action) {
        LinearLayout item = new LinearLayout(a);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(0, dp(6), 0, dp(6));
        item.setClipToPadding(false); // выбранная кнопка чуть вырастает

        ImageView circle = new ImageView(a);
        circle.setImageResource(icon);
        circle.setImageTintList(ColorStateList.valueOf(WHITE));
        circle.setPadding(dp(14), dp(14), dp(14), dp(14));
        circle.setBackground(background(26, 0x17FFFFFF));
        circle.setDuplicateParentStateEnabled(true); // подсвечивается вместе со всей кнопкой
        item.addView(circle, new LinearLayout.LayoutParams(dp(52), dp(52)));

        TextView text = text(label, 12.5f, 0xB3FFFFFF);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(6), 0, 0);
        item.addView(text);

        wire(item, action);
        item.setOnFocusChangeListener((v, has) ->
                circle.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f).setDuration(140).start());
        quick.add(item);
    }

    boolean hasQuick() {
        return !quick.isEmpty();
    }

    /** Строка: значок, название, справа — текущее состояние (розовым, если включено). */
    void row(int icon, String label, String value, boolean on, Runnable action) {
        LinearLayout item = new LinearLayout(a);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(14), 0, dp(14), 0);
        item.setMinimumHeight(dp(tv ? 46 : 52));
        item.setBackground(background(18, 0));

        ImageView iv = new ImageView(a);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(on ? PINK : 0xC7FFFFFF));
        item.addView(iv, new LinearLayout.LayoutParams(dp(21), dp(21)));

        TextView text = text(label, 16, WHITE);
        text.setPadding(dp(16), 0, dp(12), 0);
        item.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        if (value != null) {
            item.addView(text(value, 14, on ? PINK : DIM));
        }
        wire(item, action);
        rows.add(item);
    }

    private void wire(View item, Runnable action) {
        item.setFocusable(true);
        item.setDefaultFocusHighlightEnabled(false);
        item.setOnClickListener(v -> {
            dialog.dismiss();
            action.run();
        });
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private Drawable background(float radiusDp, int idle) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(radiusDp, 0x4DFF7CC4));
        states.addState(new int[]{}, shape(radiusDp, idle));
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), states, shape(radiusDp, 0xFFFFFFFF));
    }

    private GradientDrawable shape(float radiusDp, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    void show(String title) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(16), dp(12), dp(12));

        TextView head = text(title, 14, DIM);
        head.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        head.setMaxLines(2);
        head.setPadding(dp(14), 0, dp(14), dp(12));
        box.addView(head);

        int perRow = tv ? 3 : 4;
        for (int i = 0; i < quick.size(); i += perRow) {
            LinearLayout line = new LinearLayout(a);
            for (int k = i; k < i + perRow; k++) {
                // Пустые места в последнем ряду сохраняют ширину колонок
                line.addView(k < quick.size() ? quick.get(k) : new View(a),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            }
            box.addView(line);
        }
        if (!quick.isEmpty() && !rows.isEmpty()) {
            View gap = new View(a);
            gap.setBackgroundColor(0x14FFFFFF);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
            lp.setMargins(dp(14), dp(10), dp(14), dp(8));
            box.addView(gap, lp);
        }
        for (View r : rows) {
            box.addView(r);
        }

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(box);
        dialog.setContentView(scroll);
        dialog.setCanceledOnTouchOutside(true);

        Window w = dialog.getWindow();
        if (w != null) {
            Glass.style(w);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.gravity = tv ? Gravity.END | Gravity.CENTER_VERTICAL : Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.x = tv ? dp(20) : 0;
            // На телефоне меню ложится ровно на нижнюю панель (зазор 8dp, как у неё)
            lp.y = tv ? 0 : dp(8);
            lp.width = tv ? dp(340) : Glass.width(a, 560, 8);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
            w.setWindowAnimations(tv ? R.style.BekSideAnim : R.style.BekSheetAnim);
        }
        dialog.show();
        if (tv) {
            (quick.isEmpty() ? rows.get(0) : quick.get(0)).requestFocus();
        }
    }
}
