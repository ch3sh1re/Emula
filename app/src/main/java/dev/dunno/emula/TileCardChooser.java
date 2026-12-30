package dev.dunno.emula;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Searchable card chooser dialog shared by MainActivity and the QS tile overlay. */
final class TileCardChooser {
    private TileCardChooser() {}

    private record Content(LinearLayout panel, LinearLayout search, Button cancel,
            List<View> rows, Runnable filter) {}

    static Dialog show(Activity activity, List<SavedCard> cards, String selectedId,
            String query, Consumer<String> queryChanged,
            Consumer<SavedCard> selected, Runnable cancelled) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        Content content = build(activity, cards, selectedId, query, queryChanged,
                card -> { dialog.dismiss(); selected.accept(card); },
                () -> { cancelled.run(); dialog.dismiss(); });
        dialog.setOnCancelListener(d -> cancelled.run());
        Window window = dialog.getWindow();
        if (window != null) window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        AppDialogs.show(activity, dialog, content.panel());
        if (window != null) fitSearchWindowToKeyboard(activity, window, content);
        content.filter().run();
        return dialog;
    }

    static void attach(Activity activity, List<SavedCard> cards, String selectedId,
            String query, Consumer<String> queryChanged,
            Consumer<SavedCard> selected, Runnable cancelled) {
        Content content = build(activity, cards, selectedId, query, queryChanged, selected, cancelled);
        activity.setContentView(content.panel());
        Window window = activity.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            AppDialogs.fitWindow(activity, window, content.panel());
            fitSearchWindowToKeyboard(activity, window, content);
        }
        content.filter().run();
    }

    private static Content build(Activity activity, List<SavedCard> cards, String selectedId,
            String query, Consumer<String> queryChanged,
            Consumer<SavedCard> selected, Runnable cancelled) {
        LinearLayout panel = AppDialogs.panel(activity, R.string.quick_choose_card);
        LinearLayout list = choiceDialogList(activity, panel);
        EditText input = newSearchInput(activity, query);
        List<View> rows = new ArrayList<>();
        TextView empty = searchEmptyMessage(activity);
        Runnable filter = () -> {
            CardSearch search = new CardSearch(input.getText().toString());
            int visible = 0;
            for (int i = 0; i < cards.size(); i++) {
                boolean matches = search.matches(cards.get(i));
                rows.get(i).setVisibility(matches ? View.VISIBLE : View.GONE);
                if (matches) visible++;
            }
            empty.setVisibility(visible == 0 ? View.VISIBLE : View.GONE);
        };
        LinearLayout search = searchField(activity, input, value -> {
            queryChanged.accept(value);
            filter.run();
            ((ScrollView) list.getParent()).scrollTo(0, 0);
        });
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.bottomMargin = AppDialogs.dp(activity, 12);
        panel.addView(search, panel.indexOfChild((View) list.getParent()), searchParams);
        for (SavedCard card : cards) {
            boolean checked = card.id.equals(selectedId);
            String uidLabel = activity.getString(R.string.card_uid, Hex.bytes(card.uid));
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            sizeRow(activity, row, false);
            row.setBackground(CardPalette.background(card.colorHue, checked,
                    AppDialogs.dp(activity, 22), AppDialogs.dp(activity, 3)));
            row.setForeground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                    null, AppDialogs.rounded(activity, Color.WHITE, 22)));
            row.setClickable(true);
            row.setFocusable(true);
            row.setSelected(checked);
            row.setContentDescription(card.name + ", " + uidLabel);
            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(RadioButton.class.getName());
                    info.setCheckable(true);
                    info.setChecked(checked);
                }
            });
            row.setOnClickListener(v -> selected.accept(card));

            LinearLayout text = new LinearLayout(activity);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            TextView name = new TextView(activity);
            name.setText(card.name);
            name.setTextColor(Color.WHITE);
            name.setTextSize(18);
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(name);
            TextView uid = new TextView(activity);
            uid.setText(uidLabel);
            uid.setTextColor(Color.argb(205, 255, 255, 255));
            uid.setTextSize(13);
            uid.setTypeface(Typeface.MONOSPACE);
            uid.setPadding(0, AppDialogs.dp(activity, 6), 0, 0);
            text.addView(uid);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            RadioButton mark = new RadioButton(activity);
            mark.setChecked(checked);
            mark.setButtonTintList(ColorStateList.valueOf(Color.WHITE));
            mark.setClickable(false);
            mark.setFocusable(false);
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(
                    AppDialogs.dp(activity, 40), AppDialogs.dp(activity, 48));
            markParams.setMarginStart(AppDialogs.dp(activity, 8));
            row.addView(mark, markParams);
            list.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rows.add(row);
        }
        list.addView(empty);
        Button cancel = addChoiceCancel(activity, panel, cancelled);
        panel.setFocusableInTouchMode(true);
        panel.requestFocus();
        return new Content(panel, search, cancel, rows, filter);
    }

    private static void sizeRow(Activity activity, View row, boolean compact) {
        int vertical = AppDialogs.dp(activity, compact ? 4 : 14);
        row.setPadding(AppDialogs.dp(activity, 16), vertical, AppDialogs.dp(activity, 12), vertical);
        row.setMinimumHeight(AppDialogs.dp(activity, compact ? 56 : 82));
    }

    static EditText newSearchInput(Activity activity, String query) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(AppDialogs.SECONDARY);
        input.setTextSize(16);
        input.setHint(R.string.search_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setPadding(AppDialogs.dp(activity, 12), AppDialogs.dp(activity, 10),
                0, AppDialogs.dp(activity, 10));
        input.setMinHeight(AppDialogs.dp(activity, 48));
        input.setText(query);
        input.setSelection(input.length());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return false;
            activity.getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(input.getWindowToken(), 0);
            return true;
        });
        return input;
    }

    static LinearLayout searchField(Activity activity, EditText input, Consumer<String> changed) {
        LinearLayout field = new LinearLayout(activity);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(AppDialogs.rounded(activity, AppDialogs.FIELD, 14));
        field.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageButton clear = new ImageButton(activity);
        clear.setImageResource(R.drawable.ic_close_24);
        clear.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        clear.setScaleType(ImageView.ScaleType.CENTER);
        clear.setPadding(AppDialogs.dp(activity, 12), AppDialogs.dp(activity, 12),
                AppDialogs.dp(activity, 12), AppDialogs.dp(activity, 12));
        clear.setContentDescription(activity.getString(R.string.search_clear));
        clear.setClickable(true);
        clear.setFocusable(true);
        TypedValue selectableBackground = new TypedValue();
        if (activity.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, selectableBackground, true)) {
            clear.setBackgroundResource(selectableBackground.resourceId);
        }
        clear.setVisibility(input.length() == 0 ? View.INVISIBLE : View.VISIBLE);
        clear.setOnClickListener(v -> input.setText(""));
        field.addView(clear, new LinearLayout.LayoutParams(
                AppDialogs.dp(activity, 48), AppDialogs.dp(activity, 48)));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.INVISIBLE : View.VISIBLE);
                changed.accept(text.toString());
            }
        });
        return field;
    }

    static TextView searchEmptyMessage(Activity activity) {
        TextView empty = new TextView(activity);
        empty.setText(R.string.search_no_results);
        empty.setTextColor(AppDialogs.SECONDARY);
        empty.setTextSize(16);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(AppDialogs.dp(activity, 16), AppDialogs.dp(activity, 32),
                AppDialogs.dp(activity, 16), AppDialogs.dp(activity, 32));
        empty.setVisibility(View.GONE);
        return empty;
    }

    private static LinearLayout choiceDialogList(Activity activity, LinearLayout panel) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        // Keep the gap between visible results even if filtering hides the first card.
        GradientDrawable gap = new GradientDrawable();
        gap.setColor(Color.TRANSPARENT);
        gap.setSize(1, AppDialogs.dp(activity, 10));
        list.setDividerDrawable(gap);
        list.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return list;
    }

    private static Button addChoiceCancel(Activity activity, LinearLayout panel, Runnable cancelled) {
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setPadding(0, AppDialogs.dp(activity, 8), 0, 0);
        Button cancel = AppDialogs.action(activity, R.string.action_cancel);
        cancel.setOnClickListener(v -> cancelled.run());
        actions.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, AppDialogs.dp(activity, 48)));
        panel.addView(actions);
        return cancel;
    }

    private static void fitSearchWindowToKeyboard(Activity activity, Window window, Content content) {
        LinearLayout panel = content.panel();
        LinearLayout search = content.search();
        Button cancel = content.cancel();
        int originalHeight = window.getAttributes().height;
        View title = panel.getChildAt(0);
        LinearLayout footer = (LinearLayout) cancel.getParent();
        boolean[] wasCompact = {false};
        View decor = window.getDecorView();
        // A fixed-height floating window can extend behind the IME despite ADJUST_RESIZE.
        ViewTreeObserver.OnGlobalLayoutListener listener = () -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            WindowMetrics metrics = activity.getWindowManager().getCurrentWindowMetrics();
            WindowInsets insets = metrics.getWindowInsets();
            WindowInsets windowInsets = decor.getRootWindowInsets();
            WindowInsets activityInsets = activity.getWindow().getDecorView().getRootWindowInsets();
            boolean keyboard = insets.isVisible(WindowInsets.Type.ime())
                    || (windowInsets != null && windowInsets.isVisible(WindowInsets.Type.ime()))
                    || (activityInsets != null && activityInsets.isVisible(WindowInsets.Type.ime()));
            Insets safe = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int keyboardBottom = Math.max(
                    windowInsets == null ? 0 : windowInsets.getInsets(WindowInsets.Type.ime()).bottom,
                    Math.max(insets.getInsets(WindowInsets.Type.ime()).bottom,
                            activityInsets == null ? 0 : activityInsets.getInsets(WindowInsets.Type.ime()).bottom));
            int available = metrics.getBounds().height() - safe.top - Math.max(safe.bottom, keyboardBottom)
                    - AppDialogs.dp(activity, 8);
            int height = keyboard ? Math.min(originalHeight, Math.max(1, available)) : originalHeight;
            boolean compact = keyboard && available < AppDialogs.dp(activity, 300);
            if (compact != wasCompact[0]) {
                wasCompact[0] = compact;
                title.setVisibility(compact ? View.GONE : View.VISIBLE);
                panel.setPadding(AppDialogs.dp(activity, compact ? 16 : 24),
                        AppDialogs.dp(activity, compact ? 4 : 22),
                        AppDialogs.dp(activity, compact ? 16 : 24),
                        AppDialogs.dp(activity, compact ? 4 : 12));
                ((ViewGroup) cancel.getParent()).removeView(cancel);
                (compact ? search : footer).addView(cancel, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, AppDialogs.dp(activity, 48)));
                footer.setVisibility(compact ? View.GONE : View.VISIBLE);
                LinearLayout.LayoutParams searchParams = (LinearLayout.LayoutParams) search.getLayoutParams();
                searchParams.bottomMargin = AppDialogs.dp(activity, compact ? 4 : 12);
                search.setLayoutParams(searchParams);
                for (View row : content.rows()) sizeRow(activity, row, compact);
            }
            WindowManager.LayoutParams params = window.getAttributes();
            int gravity = keyboard ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER;
            int y = keyboard ? AppDialogs.dp(activity, 4) : 0;
            if (params.height != height || params.gravity != gravity || params.y != y) {
                params.height = height;
                params.gravity = gravity;
                params.y = y;
                window.setAttributes(params);
            }
        };
        // The dialog owns its dismiss callback, and a reused tile window can replace just the panel.
        View.OnAttachStateChangeListener binding = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                view.getViewTreeObserver().addOnGlobalLayoutListener(listener);
            }

            @Override public void onViewDetachedFromWindow(View view) {
                ViewTreeObserver observer = view.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnGlobalLayoutListener(listener);
            }
        };
        panel.addOnAttachStateChangeListener(binding);
        if (panel.isAttachedToWindow()) binding.onViewAttachedToWindow(panel);
    }
}
