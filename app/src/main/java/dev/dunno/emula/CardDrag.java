package dev.dunno.emula;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Preview moves with translations. The catalog changes only on a completed drop. */
final class CardDrag {
    interface Drop { void move(int from, int to); }

    private static final long FEEDBACK_MS = 170;
    private static final float HELD_SCALE = 0.975f;
    private static final float OTHER_ALPHA = 0.75f;

    private final ScrollView scroll;
    private final List<View> rows;
    private final BooleanSupplier enabled;
    private final Drop drop;
    private final int[] location = new int[2];
    private final Runnable frame = this::scrollFrame;
    private View touched;
    private View dragged;
    private int from, to, pitch;
    private float downY, fingerY;
    private boolean framePending;
    private long lastFrame;

    CardDrag(ScrollView scroll, List<View> rows, BooleanSupplier enabled, Drop drop) {
        this.scroll = scroll;
        this.rows = rows;
        this.enabled = enabled;
        this.drop = drop;
    }

    // Always return false so View handles clicks, long presses and accessibility normally.
    @SuppressLint("ClickableViewAccessibility")
    void bind(View row, int index, String cardId) {
        row.setTag(cardId);
        row.setOnTouchListener(this::touch);
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View view) {
                if (touched != view || !enabled.getAsBoolean() || rows.size() < 2) return false;
                pitch = rows.get(1).getTop() - rows.get(0).getTop();
                if (pitch <= 0) return false;
                dragged = view;
                from = to = index;
                view.setPressed(false);
                scroll.requestDisallowInterceptTouchEvent(true);
                scroll.getLocationOnScreen(location);
                downY = fingerY + scroll.getScrollY();
                lastFrame = scroll.getDrawingTime();
                lift(view);
                view.performHapticFeedback(HapticFeedbackConstants.DRAG_START);
                return true;
            }

            @Override public boolean onLongClickUseDefaultHapticFeedback(View view) {
                return false; // DRAG_START replaces the standard long-press pulse.
            }
        });
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                info.setLongClickable(false);
                if (!enabled.getAsBoolean()) return;
                if (index > 0) addMove(info, R.string.card_move_up);
                if (index + 1 < rows.size()) addMove(info, R.string.card_move_down);
            }

            private void addMove(AccessibilityNodeInfo info, int action) {
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(action,
                        row.getResources().getString(action)));
            }

            @Override public boolean performAccessibilityAction(View view, int action, Bundle args) {
                if (action != R.string.card_move_up && action != R.string.card_move_down) {
                    return super.performAccessibilityAction(view, action, args);
                }
                int target = index + (action == R.string.card_move_up ? -1 : 1);
                if (!enabled.getAsBoolean() || target < 0 || target >= rows.size()
                        || index >= rows.size() || rows.get(index) != view) return false;
                drop.move(index, target);
                return true;
            }
        });
    }

    private boolean touch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touched = view;
                fingerY = event.getRawY();
                break;
            case MotionEvent.ACTION_MOVE:
                fingerY = event.getRawY();
                if (dragged == view) {
                    preview();
                    if (!framePending) scheduleScroll();
                }
                break;
            case MotionEvent.ACTION_UP:
                if (dragged == view) {
                    fingerY = event.getRawY();
                    preview();
                    finish(from != to && enabled.getAsBoolean(), true);
                }
                touched = null;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                finish(false, true);
                break;
        }
        return false;
    }

    private void preview() {
        float offset = fingerY + scroll.getScrollY() - downY;
        offset = Math.max(-from * pitch, Math.min(offset, (rows.size() - 1 - from) * pitch));
        dragged.setTranslationY(offset);
        int target = from + Math.round(offset / pitch);
        if (target == to) return;
        for (int i = Math.min(to, target); i <= Math.max(to, target); i++) {
            if (i == from) continue;
            int shift = i > from && i <= target ? -pitch : i < from && i >= target ? pitch : 0;
            rows.get(i).animate().translationY(shift).setDuration(120).start();
        }
        to = target;
    }

    private void scheduleScroll() {
        framePending = true;
        scroll.postOnAnimation(frame);
    }

    private void scrollFrame() {
        framePending = false;
        if (dragged == null) return;
        float density = scroll.getResources().getDisplayMetrics().density;
        float edge = Math.min(64 * density, scroll.getHeight() / 4f);
        float y = fingerY - location[1];
        float depth = y < edge ? y - edge : Math.max(0, y - scroll.getHeight() + edge);
        long now = scroll.getDrawingTime();
        long elapsed = Math.min(32, Math.max(1, now - lastFrame));
        lastFrame = now;
        if (depth == 0 || edge == 0) return;
        int before = scroll.getScrollY();
        int step = Math.max(1, Math.round(Math.min(1f, Math.abs(depth) / edge) * density * elapsed));
        scroll.scrollBy(0, depth < 0 ? -step : step);
        if (scroll.getScrollY() == before) return;
        preview();
        scheduleScroll();
    }

    private void lift(View held) {
        float density = held.getResources().getDisplayMetrics().density;
        // A move can arrive before the first animation frame. Start above even
        // the active card (9 dp), then grow the shadow as the card lifts.
        held.setTranslationZ(10 * density);
        for (View row : rows) {
            row.animate().cancel();
            row.setTranslationY(0);
            boolean moving = row == held;
            float scale = moving ? HELD_SCALE : 1f;
            row.animate().scaleX(scale).scaleY(scale).translationZ(moving ? 18 * density : 0)
                    .alpha(moving ? 1f : OTHER_ALPHA).setDuration(FEEDBACK_MS).start();
        }
    }

    void cancel() {
        finish(false, false);
    }

    private void finish(boolean commit, boolean animate) {
        touched = null;
        if (dragged == null) return;
        scroll.removeCallbacks(frame);
        framePending = false;
        scroll.requestDisallowInterceptTouchEvent(false);
        dragged = null;
        for (View row : rows) row.animate().cancel();
        if (commit) {
            // Saving rebuilds the list synchronously. Carry each preview over to its
            // replacement by record ID so it settles from its actual position.
            Map<Object, View> previous = new HashMap<>();
            for (View row : rows) previous.put(row.getTag(), row);
            drop.move(from, to);
            for (int i = 0; i < rows.size(); i++) {
                View row = rows.get(i);
                View old = previous.get(row.getTag());
                if (old == null || old == row) continue;
                row.setTranslationY(old.getY() - i * pitch);
                row.setTranslationZ(old.getTranslationZ());
                row.setScaleX(old.getScaleX());
                row.setScaleY(old.getScaleY());
                row.setAlpha(old.getAlpha());
            }
        }
        for (View row : rows) {
            if (animate && row.isAttachedToWindow()) {
                row.animate().translationY(0).translationZ(0).scaleX(1).scaleY(1)
                        .alpha(1).setDuration(FEEDBACK_MS).start();
            } else {
                row.setTranslationY(0);
                row.setTranslationZ(0);
                row.setScaleX(1);
                row.setScaleY(1);
                row.setAlpha(1);
            }
        }
    }
}
