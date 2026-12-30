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

    enum LayoutMode { NORMAL, COMPACT_STACKED, SIDE_BY_SIDE_STACKED, SIDE_BY_SIDE_INLINE }

    record WindowLayout(LayoutMode mode, int width, int height) {}

    record RowViews(LinearLayout container, TextView name, TextView uid, RadioButton mark) {}

    record Content(LinearLayout panel, View title, LinearLayout body, LinearLayout controls,
            LinearLayout searchRow, LinearLayout search, ScrollView scroll, LinearLayout list,
            TextView empty, LinearLayout footer, Button cancel, List<RowViews> rows, Runnable filter) {}

    static WindowLayout computeLayout(int boundsWidth, int boundsHeight,
            int safeLeft, int safeTop, int safeRight, int safeBottom,
            int originalWidth, int originalHeight,
            boolean keyboardVisible, int keyboardBottom, float density) {
        if (!keyboardVisible || keyboardBottom <= safeBottom) {
            return new WindowLayout(LayoutMode.NORMAL, originalWidth, originalHeight);
        }
        int safeWidth = Math.max(1, boundsWidth - safeLeft - safeRight);
        int rawAvailable = Math.max(1, boundsHeight - safeTop - keyboardBottom);
        boolean compact = rawAvailable < Math.round(280 * density);
        int verticalMargin = Math.round((compact ? 4 : 8) * density);
        int available = Math.max(1, rawAvailable - verticalMargin);
        int height = Math.min(originalHeight, available);
        if (!compact) {
            return new WindowLayout(LayoutMode.NORMAL, originalWidth, height);
        }
        if (safeWidth >= Math.round(500 * density)) {
            int width = Math.max(originalWidth,
                    Math.min(Math.max(1, safeWidth - Math.round(24 * density)), Math.round(760 * density)));
            LayoutMode mode = height >= Math.round(112 * density)
                    ? LayoutMode.SIDE_BY_SIDE_STACKED
                    : LayoutMode.SIDE_BY_SIDE_INLINE;
            return new WindowLayout(mode, width, height);
        }
        return new WindowLayout(LayoutMode.COMPACT_STACKED, originalWidth, height);
    }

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

    static Content build(Activity activity, List<SavedCard> cards, String selectedId,
            String query, Consumer<String> queryChanged,
            Consumer<SavedCard> selected, Runnable cancelled) {
        LinearLayout panel = AppDialogs.panel(activity, R.string.quick_choose_card);
        View title = panel.getChildAt(0);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(LinearLayout.VERTICAL);
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        LinearLayout list = choiceList(activity, scroll);

        EditText input = newSearchInput(activity, query);
        List<RowViews> rows = new ArrayList<>();
        TextView empty = searchEmptyMessage(activity);
        Runnable filter = () -> {
            CardSearch search = new CardSearch(input.getText().toString());
            int visible = 0;
            for (int i = 0; i < cards.size(); i++) {
                boolean matches = search.matches(cards.get(i));
                rows.get(i).container().setVisibility(matches ? View.VISIBLE : View.GONE);
                if (matches) visible++;
            }
            empty.setVisibility(visible == 0 ? View.VISIBLE : View.GONE);
        };
        LinearLayout search = searchField(activity, input, value -> {
            queryChanged.accept(value);
            filter.run();
            scroll.scrollTo(0, 0);
        });
        searchRow.addView(search, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        controls.addView(searchRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams controlsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        controlsParams.bottomMargin = AppDialogs.dp(activity, 12);
        body.addView(controls, controlsParams);

        for (SavedCard card : cards) {
            boolean checked = card.id.equals(selectedId);
            String uidLabel = activity.getString(R.string.card_uid, Hex.bytes(card.uid));
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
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

            RowViews rowViews = new RowViews(row, name, uid, mark);
            sizeRow(activity, rowViews, false);
            list.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rows.add(rowViews);
        }
        list.addView(empty);
        body.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        panel.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button cancel = addChoiceCancel(activity, panel, cancelled);
        LinearLayout footer = (LinearLayout) cancel.getParent();
        panel.setFocusableInTouchMode(true);
        panel.requestFocus();
        return new Content(panel, title, body, controls, searchRow, search, scroll, list, empty,
                footer, cancel, rows, filter);
    }

    private static void sizeRow(Activity activity, RowViews row, boolean compact) {
        int vertical = AppDialogs.dp(activity, compact ? 6 : 14);
        row.container().setPadding(AppDialogs.dp(activity, compact ? 14 : 16), vertical,
                AppDialogs.dp(activity, compact ? 10 : 12), vertical);
        row.container().setMinimumHeight(AppDialogs.dp(activity, compact ? 52 : 82));
        row.name().setTextSize(compact ? 16f : 18f);
        row.name().setMaxLines(compact ? 1 : 2);
        row.uid().setPadding(0, AppDialogs.dp(activity, compact ? 2 : 6), 0, 0);
        LinearLayout.LayoutParams markParams = (LinearLayout.LayoutParams) row.mark().getLayoutParams();
        int markHeight = AppDialogs.dp(activity, compact ? 36 : 48);
        if (markParams.height != markHeight) {
            markParams.height = markHeight;
            row.mark().setLayoutParams(markParams);
        }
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

    private static LinearLayout choiceList(Activity activity, ScrollView scroll) {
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

    static void applyMode(Activity activity, Content content, LayoutMode mode) {
        boolean compact = mode != LayoutMode.NORMAL;
        boolean sideBySide = mode == LayoutMode.SIDE_BY_SIDE_STACKED
                || mode == LayoutMode.SIDE_BY_SIDE_INLINE;
        boolean inlineCancel = mode == LayoutMode.COMPACT_STACKED
                || mode == LayoutMode.SIDE_BY_SIDE_INLINE;

        content.title().setVisibility(compact ? View.GONE : View.VISIBLE);
        if (sideBySide) {
            content.panel().setPadding(AppDialogs.dp(activity, 14), AppDialogs.dp(activity, 6),
                    AppDialogs.dp(activity, 14), AppDialogs.dp(activity, 6));
        } else if (mode == LayoutMode.COMPACT_STACKED) {
            content.panel().setPadding(AppDialogs.dp(activity, 16), AppDialogs.dp(activity, 6),
                    AppDialogs.dp(activity, 16), AppDialogs.dp(activity, 6));
        } else {
            content.panel().setPadding(AppDialogs.dp(activity, 24), AppDialogs.dp(activity, 22),
                    AppDialogs.dp(activity, 24), AppDialogs.dp(activity, 12));
        }

        content.body().setOrientation(sideBySide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        content.controls().setGravity(mode == LayoutMode.SIDE_BY_SIDE_INLINE
                ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        LinearLayout.LayoutParams controlsParams = sideBySide
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT,
                        mode == LayoutMode.SIDE_BY_SIDE_INLINE ? 0.48f : 0.42f)
                : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        controlsParams.setMarginEnd(sideBySide ? AppDialogs.dp(activity, 12) : 0);
        controlsParams.bottomMargin = sideBySide ? 0 : AppDialogs.dp(activity, compact ? 6 : 12);
        content.controls().setLayoutParams(controlsParams);

        LinearLayout.LayoutParams scrollParams = sideBySide
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT,
                        mode == LayoutMode.SIDE_BY_SIDE_INLINE ? 0.52f : 0.58f)
                : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        content.scroll().setLayoutParams(scrollParams);

        // Move only the unfocused Cancel button so the focused search EditText never detaches.
        Button cancel = content.cancel();
        ViewGroup target = inlineCancel ? content.searchRow()
                : sideBySide ? content.controls() : content.footer();
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, AppDialogs.dp(activity, 48));
        if (mode == LayoutMode.SIDE_BY_SIDE_STACKED) {
            cancelParams.gravity = Gravity.END;
            cancelParams.topMargin = AppDialogs.dp(activity, 4);
        } else if (inlineCancel) {
            cancelParams.setMarginStart(AppDialogs.dp(activity, 4));
        }
        if (cancel.getParent() != target) {
            if (cancel.getParent() instanceof ViewGroup oldParent) oldParent.removeView(cancel);
            target.addView(cancel, cancelParams);
        } else {
            cancel.setLayoutParams(cancelParams);
        }
        content.footer().setVisibility(compact ? View.GONE : View.VISIBLE);

        GradientDrawable gap = new GradientDrawable();
        gap.setColor(Color.TRANSPARENT);
        gap.setSize(1, AppDialogs.dp(activity, compact ? 8 : 10));
        content.list().setDividerDrawable(gap);

        int emptyVertical = AppDialogs.dp(activity, compact ? 12 : 32);
        content.empty().setPadding(AppDialogs.dp(activity, 16), emptyVertical,
                AppDialogs.dp(activity, 16), emptyVertical);
        for (RowViews row : content.rows()) sizeRow(activity, row, compact);
    }

    private static boolean isImeVisible(WindowInsets insets) {
        return insets != null && insets.isVisible(WindowInsets.Type.ime());
    }

    private static int imeBottom(WindowInsets insets) {
        return insets == null ? 0 : insets.getInsets(WindowInsets.Type.ime()).bottom;
    }

    private static void fitSearchWindowToKeyboard(Activity activity, Window window, Content content) {
        WindowManager.LayoutParams fit = window.getAttributes();
        fit.setFitInsetsTypes(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout()
                | WindowInsets.Type.ime());
        window.setAttributes(fit);

        int originalWidth = window.getAttributes().width;
        int originalHeight = window.getAttributes().height;
        LayoutMode[] currentMode = {LayoutMode.NORMAL};
        LinearLayout panel = content.panel();
        View decor = window.getDecorView();

        // Resize the floating window around the IME while keeping it centered.
        Consumer<WindowInsets> update = latestInsets -> {
            if (activity.isFinishing() || activity.isDestroyed() || !panel.isAttachedToWindow()) return;
            WindowMetrics metrics = activity.getWindowManager().getCurrentWindowMetrics();
            WindowInsets metricInsets = metrics.getWindowInsets();
            WindowInsets windowInsets = decor.getRootWindowInsets();
            WindowInsets activityInsets = activity.getWindow().getDecorView().getRootWindowInsets();
            boolean keyboard = isImeVisible(latestInsets)
                    || isImeVisible(metricInsets)
                    || isImeVisible(windowInsets)
                    || isImeVisible(activityInsets);
            int keyboardBottom = Math.max(
                    Math.max(imeBottom(latestInsets), imeBottom(metricInsets)),
                    Math.max(imeBottom(windowInsets), imeBottom(activityInsets)));
            Insets safe = metricInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            WindowLayout layout = computeLayout(
                    metrics.getBounds().width(), metrics.getBounds().height(),
                    safe.left, safe.top, safe.right, safe.bottom,
                    originalWidth, originalHeight,
                    keyboard, keyboardBottom,
                    activity.getResources().getDisplayMetrics().density);
            if (layout.mode() != currentMode[0]) {
                currentMode[0] = layout.mode();
                applyMode(activity, content, layout.mode());
            }
            WindowManager.LayoutParams params = window.getAttributes();
            if (params.width != layout.width() || params.height != layout.height()
                    || params.gravity != Gravity.CENTER || params.y != 0) {
                params.width = layout.width();
                params.height = layout.height();
                params.gravity = Gravity.CENTER;
                params.y = 0;
                window.setAttributes(params);
            }
        };

        ViewTreeObserver.OnGlobalLayoutListener layoutListener = () -> update.accept(null);
        View.OnApplyWindowInsetsListener insetsListener = (view, insets) -> {
            WindowInsets applied = view.onApplyWindowInsets(insets);
            update.accept(insets);
            return applied;
        };
        // The dialog owns its dismiss callback, and a reused tile window can replace just the panel.
        View.OnAttachStateChangeListener binding = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                decor.setOnApplyWindowInsetsListener(insetsListener);
                view.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
                decor.requestApplyInsets();
            }

            @Override public void onViewDetachedFromWindow(View view) {
                decor.setOnApplyWindowInsetsListener(null);
                ViewTreeObserver observer = view.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnGlobalLayoutListener(layoutListener);
            }
        };
        panel.addOnAttachStateChangeListener(binding);
        if (panel.isAttachedToWindow()) binding.onViewAttachedToWindow(panel);
    }
}
