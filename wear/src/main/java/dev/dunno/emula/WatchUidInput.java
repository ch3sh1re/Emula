package dev.dunno.emula;

import android.text.Editable;
import android.text.InputFilter;
import android.text.Selection;
import android.text.Spanned;
import android.text.TextWatcher;
import android.widget.EditText;

/** Give the line breaker a space between bytes without counting separators as UID digits. */
final class WatchUidInput implements TextWatcher, InputFilter {
    private boolean formatting;
    private int backspace = -1;

    static void attach(EditText field) {
        WatchUidInput input = new WatchUidInput();
        field.setFilters(new InputFilter[] {new AllCaps(), input});
        field.addTextChangedListener(input);
    }

    @Override public CharSequence filter(CharSequence source, int start, int end,
            Spanned dest, int left, int right) {
        if (formatting || start == end) return null;
        String digits = source.subSequence(start, end).toString().replace(" ", "");
        int kept = 0;
        for (int i = 0; i < dest.length(); i++) {
            if ((i < left || i >= right) && dest.charAt(i) != ' ') kept++;
        }
        if (kept + digits.length() > 2 * UidCodec.MAX_UID_LENGTH || !digits.matches("[0-9A-F]+")) {
            return dest.subSequence(left, right);
        }
        return digits.length() == end - start ? null : digits;
    }

    @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {
        if (formatting) return;
        // Backspace immediately after a separator should delete the previous digit in one tap.
        backspace = count == 1 && after == 0 && start > 0 && value.charAt(start) == ' '
                && Selection.getSelectionStart(value) == start + 1 ? start - 1 : -1;
    }

    @Override public void onTextChanged(CharSequence value, int start, int before, int count) {}

    @Override public void afterTextChanged(Editable text) {
        if (formatting) return;
        formatting = true;
        try {
            if (backspace >= 0) text.delete(backspace, backspace + 1);
            // Edit only separators so the IME keeps its cursor and composing spans.
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == ' ') {
                    if (i % 3 != 2 || i == text.length() - 1) {
                        text.delete(i, i + 1);
                        i--;
                    }
                } else if (i % 3 == 2) {
                    text.insert(i, " ");
                }
            }
        } finally {
            formatting = false;
        }
    }
}
