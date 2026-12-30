package dev.dunno.emula;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;

/** The original phone palette, shared by both card lists. Hues are stored in degrees. */
final class CardPalette {
    static final int ACTIVE_OUTLINE = 0xFFDAF0FF;
    static final float WHITE_HUE = -2f;
    private static final int ON_WHITE = 0xFF0F172A;
    private static final int WHITE_CARD_OUTLINE = 0xFF2062D4;

    static float defaultHue(int index) {
        return (268f + index * 137.50776f) % 360f;
    }

    static boolean valid(float hue) {
        return hue == WHITE_HUE || (hue >= 0f && hue < 360f);
    }

    static int textColor(float hue) {
        return hue == WHITE_HUE ? ON_WHITE : Color.WHITE;
    }

    static int outlineColor(float hue) {
        return hue == WHITE_HUE ? WHITE_CARD_OUTLINE : ACTIVE_OUTLINE;
    }

    static GradientDrawable background(float hue, boolean active, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, gradientColors(hue, active));
        shape.setCornerRadius(radius);
        if (active) shape.setStroke(stroke, outlineColor(hue));
        return shape;
    }

    static int[] gradientColors(float hue, boolean active) {
        if (hue == WHITE_HUE) {
            return active ? new int[]{0xFFFFFFFF, 0xFFE2E8F0} : new int[]{0xFFF8FAFC, 0xFFCBD5E1};
        }
        int start = forWhiteText(hue, .72f, .76f);
        int end = forWhiteText((hue + 18f) % 360f, .82f, .54f);
        if (!active) {
            start = blendWithSurface(start, .24f);
            end = blendWithSurface(end, .28f);
        }
        return new int[]{start, end};
    }

    private static int forWhiteText(float hue, float saturation, float value) {
        float[] hsv = {hue, saturation, value};
        int color;
        do {
            color = Color.HSVToColor(hsv);
            hsv[2] -= .025f;
        } while (Color.luminance(color) > .18f && hsv[2] >= .34f);
        return color;
    }

    private static int blendWithSurface(int color, float amount) {
        float remaining = 1f - amount;
        return Color.rgb(Math.round(Color.red(color) * remaining + 48 * amount),
                Math.round(Color.green(color) * remaining + 52 * amount),
                Math.round(Color.blue(color) * remaining + 60 * amount));
    }

    private CardPalette() {}
}
