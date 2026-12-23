package dev.dunno.emula;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shows the configured duration for future activations. The card owns the live countdown. */
final class AutoStopButton extends LinearLayout {
    private final ImageView icon;
    private final TextView duration;

    public AutoStopButton(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setFocusable(true);

        icon = new ImageView(context);
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size = AppDialogs.dp(context, 24);
        addView(icon, new LayoutParams(size, size));

        duration = new TextView(context);
        duration.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        duration.setGravity(Gravity.CENTER);
        duration.setIncludeFontPadding(false);
        duration.setTextColor(AppDialogs.ACCENT);
        duration.setTypeface(Typeface.DEFAULT_BOLD);
        duration.setMaxLines(1);
        duration.setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, TypedValue.COMPLEX_UNIT_DIP);
        addView(duration, new LayoutParams(LayoutParams.MATCH_PARENT, AppDialogs.dp(context, 14)));
        refresh();
    }

    @Override public CharSequence getAccessibilityClassName() {
        return Button.class.getName();
    }

    void refresh() {
        Context context = getContext();
        int seconds = PhoneStopAlarm.configuredSeconds(context);
        boolean on = seconds > 0;
        String label = on ? context.getString(R.string.auto_stop_seconds, seconds)
                : context.getString(R.string.auto_stop_off);
        icon.setImageResource(on ? R.drawable.ic_timer_24 : R.drawable.ic_timer_off_24);
        icon.setImageTintList(ColorStateList.valueOf(on ? AppDialogs.ACCENT : Color.WHITE));
        duration.setVisibility(on ? VISIBLE : GONE);
        duration.setText(label);
        setContentDescription(context.getString(R.string.auto_stop_description, label));
    }
}
