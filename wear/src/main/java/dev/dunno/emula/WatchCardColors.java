package dev.dunno.emula;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;

import java.util.function.Consumer;

/** Leave the current color in the center, including custom hues received from a phone. */
final class WatchCardColors {
    // Same order as R.array.card_colors.
    private static final float[] HUES = {0, 30, 120, 210, 240, 280, CardPalette.WHITE_HUE};

    private WatchCardColors() {}

    static String name(Context context, float hue) {
        for (int i = 0; i < HUES.length; i++) {
            if (hue == HUES[i]) return context.getResources().getStringArray(R.array.card_colors)[i];
        }
        return context.getString(R.string.current_color);
    }

    static View picker(Context context, float current, Consumer<Float> choose) {
        FrameLayout ring = new FrameLayout(context);
        Configuration config = context.getResources().getConfiguration();
        float density = context.getResources().getDisplayMetrics().density;
        int diameter = Math.min(config.screenWidthDp, config.screenHeightDp);
        float radius = Math.min(80, diameter / 2f - 27) * density;
        int count = HUES.length;
        for (float hue : HUES) if (hue == current) count--;
        int position = 0;
        for (int i = -1; i < HUES.length; i++) {
            boolean center = i == -1;
            float hue = center ? current : HUES[i];
            if (!center && hue == current) continue;
            Button swatch = new Button(context);
            swatch.setContentDescription(name(context, hue));
            swatch.setSelected(center);
            swatch.setPadding(0, 0, 0, 0);
            if (center) {
                swatch.setText("✓");
                swatch.setTextColor(CardPalette.textColor(hue));
                swatch.setTextSize(20);
            } else {
                double angle = 2 * Math.PI * position++ / count;
                swatch.setTranslationX(Math.round(Math.sin(angle) * radius));
                swatch.setTranslationY(Math.round(-Math.cos(angle) * radius));
            }
            int size = Math.round(48 * density);
            var fill = CardPalette.background(hue, center, size / 2, Math.round(2 * density));
            swatch.setBackground(new InsetDrawable(new RippleDrawable(
                    ColorStateList.valueOf(0x33FFFFFF), fill, null), Math.round((center ? 1 : 5) * density)));
            swatch.setOnClickListener(v -> choose.accept(hue));
            ring.addView(swatch, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        }
        return ring;
    }
}
