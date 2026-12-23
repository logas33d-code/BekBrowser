package uz.bek.browser;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ScrollView;

/**
 * Внешний вид окон браузера — полупрозрачное стекло: скруглённая панель с тонкой светлой кромкой,
 * под которой размыта страница. Размытие делает система (Android 12+); где его нет или мало памяти,
 * панель просто плотнее, чтобы текст читался.
 */
final class Glass {

    private static final int TINT = 0x001D1430;
    private static final int EDGE = 0x24FFFFFF;

    private Glass() {
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static boolean canBlur(Context c) {
        if (Build.VERSION.SDK_INT < 31 || GeckoTuning.isLowRam(c)) {
            return false;
        }
        WindowManager wm = c.getSystemService(WindowManager.class);
        return wm != null && wm.isCrossWindowBlurEnabled();
    }

    static void style(Window w) {
        Context c = w.getContext();
        boolean blur = canBlur(c);
        GradientDrawable g = new GradientDrawable();
        g.setColor(TINT | (blur ? 0xA3000000 : 0xF0000000));
        g.setStroke(Math.max(1, dp(c, 1)), EDGE);
        g.setCornerRadius(dp(c, 28));
        w.setBackgroundDrawable(g);
        if (blur) {
            w.setBackgroundBlurRadius(dp(c, 28));
        }
        w.setDimAmount(blur ? 0.22f : 0.35f);
    }

    /** Ширина окна: на узком экране — почти во всю ширину, на широком — не больше maxDp. */
    static int width(Context c, int maxDp, int marginDp) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        return Math.min(m.widthPixels - 2 * dp(c, marginDp), dp(c, maxDp));
    }

    /** Системная вёрстка красит части окна (заголовок, кнопки) своим фоном — убираем, остаётся одно стекло. */
    private static void clearPanels(Window w) {
        for (String name : new String[]{"parentPanel", "topPanel", "contentPanel", "customPanel", "buttonPanel"}) {
            View v = w.getDecorView().findViewById(Resources.getSystem().getIdentifier(name, "id", "android"));
            if (v != null) {
                v.setBackground(null);
                v.setDefaultFocusHighlightEnabled(false);
                if (v instanceof ScrollView) {
                    v.setFocusable(false); // иначе на ТВ выделяется вся полоса с кнопками, а не кнопка
                }
            }
        }
    }

    /** Обычный AlertDialog, но стеклянный. */
    static final class Builder extends AlertDialog.Builder {

        Builder(Context context) {
            super(context, R.style.BekDialog);
        }

        @Override
        public AlertDialog create() {
            AlertDialog d = super.create();
            d.create(); // окно должно уже существовать, иначе размеры сбросятся при показе
            Window w = d.getWindow();
            if (w != null) {
                style(w);
                clearPanels(w);
                w.setLayout(width(w.getContext(), 460, 20), WindowManager.LayoutParams.WRAP_CONTENT);
            }
            return d;
        }
    }
}
