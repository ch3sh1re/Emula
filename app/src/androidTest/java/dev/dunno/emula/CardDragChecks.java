package dev.dunno.emula;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class CardDragChecks {
    static void run(Context base) {
        String file = "order_test_" + UUID.randomUUID();
        SharedPreferences isolated = base.getSharedPreferences(file, Context.MODE_PRIVATE);
        Context context = new ContextWrapper(base) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return isolated;
            }
        };
        try {
            byte[] uid = {1, 2, 3, 4};
            SavedCard a = new SavedCard("a", "One", uid, 20f, 8);
            SavedCard b = new SavedCard("b", "Two", uid, 40f, null, 32);
            SavedCard c = new SavedCard("c", "Three", uid);
            CardStore.replaceAll(context, List.of(a, b, c));
            QuickAccess.selectForTile(context, b);
            ScrollView scroll = new ScrollView(context);
            LinearLayout content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(content);
            List<View> rows = new ArrayList<>();
            int[] taps = {0};
            List<Integer> haptics = new ArrayList<>();
            boolean[] enabled = {true};
            CardDrag drag = new CardDrag(scroll, rows, () -> enabled[0], (from, to) -> {
                List<SavedCard> cards = CardStore.getCards(context);
                CardStore.move(context, cards.get(from).id, cards.get(to).id);
            });
            for (int i = 0; i < 3; i++) {
                View row = new View(context) {
                    @Override public boolean performHapticFeedback(int effect) {
                        haptics.add(effect);
                        return true;
                    }
                };
                row.setOnClickListener(v -> taps[0]++);
                content.addView(row, 200, 100);
                rows.add(row);
                drag.bind(row, i, List.of(a, b, c).get(i).id);
            }
            int size = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY);
            scroll.measure(size, size);
            scroll.layout(0, 0, 300, 300);
            View first = rows.get(0);
            rows.get(1).setElevation(9 * context.getResources().getDisplayMetrics().density);
            send(first, MotionEvent.ACTION_DOWN, 30);
            check(first.performLongClick());
            check(first.getZ() > rows.get(1).getZ());
            check(haptics.equals(List.of(HapticFeedbackConstants.DRAG_START)));
            send(first, MotionEvent.ACTION_MOVE, 235);
            check(first.getTranslationY() == 200);
            send(first, MotionEvent.ACTION_CANCEL, 235);
            check(first.getTranslationY() == 0 && CardStore.getCards(context).get(0).id.equals("a"));
            check(first.getTranslationZ() == 0 && first.getScaleX() == 1 && rows.get(1).getAlpha() == 1);
            enabled[0] = false;
            send(first, MotionEvent.ACTION_DOWN, 30);
            check(!first.performLongClick());
            check(haptics.size() == 1);
            send(first, MotionEvent.ACTION_CANCEL, 30);
            enabled[0] = true;
            send(first, MotionEvent.ACTION_DOWN, 30);
            check(first.performLongClick());
            send(first, MotionEvent.ACTION_UP, 235);
            check(haptics.equals(List.of(HapticFeedbackConstants.DRAG_START, HapticFeedbackConstants.DRAG_START)));
            List<SavedCard> saved = CardStore.getCards(context);
            check(saved.get(0).id.equals("b") && saved.get(1).id.equals("c") && saved.get(2).id.equals("a"));
            check(saved.get(0).archivedSak == 32 && saved.get(2).sak == 8 && saved.get(2).colorHue == 20f);
            check(QuickAccess.tileCardId(context).equals("b") && taps[0] == 0);
            check(rows.get(2).performAccessibilityAction(R.string.card_move_up, null));
            check(CardStore.getCards(context).get(1).id.equals("a"));
        } finally {
            base.deleteSharedPreferences(file);
        }
    }

    private static void send(View view, int action, int y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, 30, y, 0);
        try { view.dispatchTouchEvent(event); }
        finally { event.recycle(); }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected card drag state");
    }
}
