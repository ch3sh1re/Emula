package dev.dunno.emula;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** One duration for all phone activations. Editing it never reschedules a live card. */
final class AutoStopDialog {
    static final String NOTICE_SEEN = "auto_stop_notice_seen";

    static EditText secondsInput(Context context) {
        EditText field = new EditText(context);
        field.setSingleLine(true);
        field.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        field.setFilters(new InputFilter[] {
                (source, start, end, dest, from, to) -> {
                    int retained = dest.length() - (to - from);
                    // Reject the whole edit. Truncating a paste could turn 120 into 12.
                    return PhoneAutoStop.acceptsDigits(source, start, end, retained)
                            ? null : dest.subSequence(from, to);
                }
        });
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setSelectAllOnFocus(true);
        CharSequence off = context.getText(R.string.auto_stop_off);
        field.setHint(off);
        field.setOnFocusChangeListener((v, focused) -> field.setHint(focused ? null : off));
        return field;
    }

    static Dialog show(Activity activity) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(R.string.auto_stop_title);
        LinearLayout panel = AppDialogs.panel(activity, R.string.auto_stop_title);
        panel.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        panel.setFocusableInTouchMode(true);
        panel.requestFocus();

        ScrollView scroll = new ScrollView(activity);
        panel.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);

        var settings = PhoneStopAlarm.settings(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(row);
        TextView label = new TextView(activity);
        label.setText(R.string.auto_stop_label);
        label.setTextColor(Color.WHITE);
        label.setTextSize(16);
        row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        EditText field = secondsInput(activity);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(AppDialogs.SECONDARY);
        field.setTypeface(Typeface.MONOSPACE);
        field.setTextSize(20);
        field.setGravity(Gravity.CENTER);
        field.setBackgroundTintList(null);
        field.setBackground(AppDialogs.fieldBackground(activity, android.R.attr.state_focused));
        field.setPadding(AppDialogs.dp(activity, 8), 0, AppDialogs.dp(activity, 8), 0);
        int height = AppDialogs.dp(activity, 48);
        int width = AppDialogs.dp(activity, 96);
        float available = width - field.getPaddingLeft() - field.getPaddingRight() - AppDialogs.dp(activity, 2);
        float widest = Math.max(field.getPaint().measureText(field.getHint().toString()),
                field.getPaint().measureText(Integer.toString(PhoneAutoStop.MAX_SECONDS)));
        if (widest > available) field.setTextSize(TypedValue.COMPLEX_UNIT_PX, field.getTextSize() * available / widest);
        int saved = PhoneStopAlarm.configuredSeconds(activity);
        if (saved > 0) {
            field.setText(String.format(activity.getResources().getConfiguration().getLocales().get(0),
                    "%d", saved));
        }
        row.addView(field, new LinearLayout.LayoutParams(width, height));

        ImageButton clear = new ImageButton(activity);
        clear.setImageResource(R.drawable.ic_close_24);
        clear.setImageTintList(ColorStateList.valueOf(AppDialogs.SECONDARY));
        clear.setContentDescription(activity.getString(R.string.auto_stop_clear));
        clear.setBackgroundResource(android.R.drawable.list_selector_background);
        clear.setOnClickListener(v -> field.setText(""));
        row.addView(clear, new LinearLayout.LayoutParams(height, height));

        TextView hint = new TextView(activity);
        hint.setText(activity.getString(R.string.auto_stop_hint, PhoneAutoStop.MAX_SECONDS));
        hint.setTextColor(AppDialogs.SECONDARY);
        hint.setTextSize(13);
        hint.setPadding(0, AppDialogs.dp(activity, 10), 0, 0);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(hint);

        LinearLayout actions = AppDialogs.actionRow(activity);
        panel.addView(actions);
        Button cancel = AppDialogs.action(activity, R.string.action_cancel);
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);
        Button save = AppDialogs.action(activity, R.string.action_save);
        actions.addView(save);
        clear.setEnabled(saved > 0);
        clear.setAlpha(saved > 0 ? 1f : .35f);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                clear.setEnabled(text.length() > 0);
                clear.setAlpha(clear.isEnabled() ? 1f : .35f);
            }
        });
        save.setOnClickListener(v -> {
            int seconds = PhoneAutoStop.parseSeconds(field.getText().toString());
            if (seconds < 0) return;
            if (seconds > 0 && !settings.getBoolean(NOTICE_SEEN, false)) {
                // Reuse the same surface. Cancel leaves both the duration and notice unchanged.
                field.setOnEditorActionListener(null);
                field.clearFocus();
                activity.getSystemService(InputMethodManager.class)
                        .hideSoftInputFromWindow(field.getWindowToken(), 0);
                body.removeView(row);
                hint.setPadding(0, 0, 0, 0);
                hint.setTextSize(15);
                hint.setText(R.string.auto_stop_notice);
                hint.setTextColor(Color.WHITE);
                scroll.scrollTo(0, 0);
                save.setText(R.string.action_enable);
                save.setOnClickListener(confirm -> {
                    settings.edit().putBoolean(NOTICE_SEEN, true)
                            .putInt(PhoneStopAlarm.SECONDS, seconds).apply();
                    dialog.dismiss();
                });
                AppDialogs.fit(activity, dialog, panel);
            } else {
                settings.edit().putInt(PhoneStopAlarm.SECONDS, seconds).apply();
                dialog.dismiss();
            }
        });
        field.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            save.performClick();
            return true;
        });
        AppDialogs.show(activity, dialog, panel);
        return dialog;
    }
}
