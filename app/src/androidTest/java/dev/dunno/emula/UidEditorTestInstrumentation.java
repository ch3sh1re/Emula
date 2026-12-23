package dev.dunno.emula;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.Parcel;
import android.text.InputFilter;
import android.text.InputType;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Android input/storage/surface checks and a service lifecycle using a fake NFC controller. */
public final class UidEditorTestInstrumentation extends Instrumentation {
    private int failures;
    private int current;
    private boolean xiaomiOnly;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        xiaomiOnly = arguments != null && Boolean.parseBoolean(arguments.getString("xiaomiOnly", "false"));
        start();
    }

    @Override
    public void onStart() {
        runTest("localizedUiAndEnglishReports", this::localizedUiAndEnglishReports);
        runTest("timerDurationInput", this::timerDurationInput);
        runTest("timerBadgeDuringRestore", this::timerBadgeDuringRestore);
        runTest("dragCardsAndKeepTileSelection", () -> CardDragChecks.run(getTargetContext()));
        runTest("heldDeleteKeepsOneConnection", this::heldDeleteKeepsOneConnection);
        runTest("typingAndTapsUseActiveByte", this::typingAndTapsUseActiveByte);
        runTest("typingAfterDeletionUsesClearedByte", this::typingAfterDeletionUsesClearedByte);
        runTest("acceleratedDeleteAndLengthChanges", this::acceleratedDeleteAndLengthChanges);
        runTest("hardwareDeleteRepeats", this::hardwareDeleteRepeats);
        runTest("cursorRendersWithinScrolledByte", this::cursorRendersWithinScrolledByte);
        runTest("oldFourByteCardsSurviveNewSaves", this::oldFourByteCardsSurviveNewSaves);
        runTest("restoreProfileFromPreviousVersion", () -> CardSakSessionChecks.run(getTargetContext()), false);
        runTest("csvStorageIsAtomicAndPreservesExistingCards",
                () -> CardTransferChecks.storage(getTargetContext()));
        runTest("watchTransferAppendsWithoutChangingActiveCard", () -> {
            try { CardTransferChecks.watchAppend(getTargetContext()); }
            catch (Exception failure) { throw new AssertionError(failure); }
        }, false);
        runTest("csvExportProviderIsReadableAndReadOnly", () -> {
            try {
                CardTransferChecks.provider(getTargetContext());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        runTest("csvShareAndOpenIntentsResolve",
                () -> CardTransferChecks.intentFilters(getTargetContext()));
        runTest("diagnosticEmailPreservesCompleteReport", this::diagnosticEmailPreservesCompleteReport);
        runTest("csvCancellationClosesAndroidPipeAndReleasesWorker", () -> {
            try {
                CardTransferChecks.cancelPipeRead();
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        runTest("quickActionsAuthenticateIntentsAndRenderCurrentWidget", () ->
                QuickAccessChecks.intentsAndWidget(getTargetContext()));
        runTest("quickAccessComponentsResolve", () -> {
            try {
                QuickAccessChecks.components(getTargetContext());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        runTest("backgroundControlLifecycleWithoutNfcWrites", () -> {
            try { BackgroundNfcChecks.lifecycle(this); }
            catch (Exception failure) { throw new AssertionError(failure); }
        }, false);
        runTest("tileRefreshesWithoutAnotherStartListeningCallback", () -> {
            try { TileListeningChecks.refreshWhileListening(this); }
            catch (Exception failure) { throw new AssertionError(failure); }
        }, false);
        runTest("xiaomiNxpConfigInitializesOnAndroid", XiaomiNxpConfigChecks::initialize);
        runTest("xiaomiNxpConfigParsesAndPreservesFirmwareOnAndroid", XiaomiNxpConfigChecks::parseAndConfigure);
        runTest("xiaomiRecoveryPersistsAndReadsLegacyMarkers",
                () -> XiaomiNxpConfigChecks.recoveryStorage(getTargetContext()));
        runTest("xiaomiTanzaniteSnapshotAndRecoveryOnAndroid",
                () -> XiaomiNxpConfigChecks.tanzaniteSnapshot(getTargetContext()));
        runTest("pocoTmsRecoverySurvivesProcessRestart",
                () -> PocoTmsStorageChecks.recover(getTargetContext()), false);
        runTest("onePlusRawRecoveryArchiveAndFailedCommits",
                () -> OnePlusRawRecoveryChecks.storage(getTargetContext()));
        runTest("oppoNxpRfRecoveryAndFailedCommits",
                () -> OppoNxpRawChecks.storage(getTargetContext()));
        Bundle result = new Bundle();
        result.putString("stream", "\nUID editor, CSV, quick access, background control and Xiaomi parser: "
                + (current - failures) + "/" + current + " passed without NFC hardware calls.\n");
        finish(failures == 0 ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private void timerBadgeDuringRestore() {
        var context = getTargetContext();
        long now = android.os.SystemClock.elapsedRealtime();
        String zero = android.text.format.DateUtils.formatElapsedTime(0);
        var timer = (android.widget.Chronometer) MainActivity.activeBadge(context,
                new PhoneAutoStop.Alarm("test", now + 60_000));
        timer.setBase(now);
        timer.getOnChronometerTickListener().onChronometerTick(timer);
        check(zero.contentEquals(timer.getText()), "Hold at zero on the last tick");
        var expired = MainActivity.activeBadge(context, new PhoneAutoStop.Alarm("test", now));
        check(zero.contentEquals(expired.getText()), "Hold at zero if redrawn during restore");
        check(context.getString(R.string.card_state_in_use).contentEquals(
                MainActivity.activeBadge(context, null).getText()), "Untimed active card keeps its label");
    }

    private void timerDurationInput() {
        var field = AutoStopDialog.secondsInput(getTargetContext());
        CharSequence off = getTargetContext().getText(R.string.auto_stop_off);
        check(off.equals(field.getHint()), "Show Off before editing an empty timer");
        check(field.requestFocus() && field.getHint() == null, "Hide Off while editing");
        var digits = field.getText();
        digits.append("120");
        check(digits.length() == 0, "A long paste into an empty field must not be truncated");
        digits.append("99");
        digits.append("9");
        digits.insert(1, "7");
        check("99".contentEquals(digits), "Block a third digit at any position");
        for (String invalid : List.of("120", "-1", "1.5", "1a")) {
            digits.replace(0, digits.length(), invalid);
            check("99".contentEquals(digits), "Reject a bad paste without losing the selected digits: " + invalid);
        }
        digits.replace(1, 2, "12");
        check("99".contentEquals(digits), "A replacement must fit alongside the remaining digits");
        digits.replace(0, 1, "3");
        check("39".contentEquals(digits), "Allow replacing a selected digit in a full field");
        digits.delete(1, 2);
        check("3".contentEquals(digits), "Allow deleting a digit from a full field");
        field.clearFocus();
        check(off.equals(field.getHint()), "Restore the placeholder on focus loss");
        check(field.requestFocus() && "3".contentEquals(field.getText())
                && field.getSelectionStart() == 0 && field.getSelectionEnd() == 1,
                "Focusing an existing duration selects it for replacement");
    }

    private void localizedUiAndEnglishReports() {
        String[][] cases = {
                {"en-GB", "Language", "4 bytes", "7 bytes"},
                {"ru-GB", "Язык", "4 байта", "7 байт"},
                {"uk-UA", "Мова", "4 байти", "7 байтів"},
                {"fr-CA", "Langue", "4 octets", "7 octets"},
                {"de-DE", "Sprache", "4 Byte", "7 Byte"},
                {"zh-TW", "語言", "4 位元組", "7 位元組"}
        };
        for (String[] row : cases) {
            Configuration override = new Configuration();
            override.setLocales(LocaleList.forLanguageTags(row[0]));
            Context ui = getTargetContext().createConfigurationContext(override);
            check(row[1].equals(ui.getString(R.string.menu_language)), "Language label for " + row[0]);
            check(row[2].equals(ui.getResources().getQuantityString(R.plurals.editor_uid_bytes, 4, 4))
                    && row[3].equals(ui.getResources().getQuantityString(R.plurals.editor_uid_bytes, 7, 7)),
                    "UID length labels for " + row[0]);
            String hint = ui.getString(R.string.editor_read_card_hint);
            int firstLength = hint.indexOf('4');
            check(firstLength > 0 && hint.substring(0, firstLength).trim().matches(".*[:：]"),
                    "UID length list punctuation for " + row[0]);
            TextPaint paint = new TextPaint();
            paint.setTextLocale(override.getLocales().get(0));
            paint.setTextSize(13);
            for (int width : new int[]{200, 236, 280, 320}) {
                StaticLayout layout = StaticLayout.Builder.obtain(hint, 0, hint.length(), paint, width).build();
                check(layout.getLineForOffset(firstLength) == layout.getLineForOffset(hint.length() - 1),
                        "UID length list wraps for " + row[0] + " at width " + width);
            }
            check("Check failed: test".equals(ReportLanguage.english(ui).getString(
                    R.string.diagnostics_failed, "test")), "English diagnostic for " + row[0]);
        }
    }

    private void diagnosticEmailPreservesCompleteReport() {
        Context context = getTargetContext();
        String report = "RAW_CONFIG_REJECTED — reported parameters=[133, 48]\n"
                + "0x30 LA_BIT_FRAME_SDD = 04\n".repeat(350)
                + "Notes: A&B + 100% %2F\nROLLBACK\nORIGINAL_CONFIG_ALREADY_PRESENT";
        Intent draft = DiagnosticsEmail.draft(context, report);
        Parcel parcel = Parcel.obtain();
        try {
            draft.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            Intent received = Intent.CREATOR.createFromParcel(parcel);
            if (Intent.ACTION_CHOOSER.equals(received.getAction())) {
                checkEmailTarget(context, received.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class), report);
                Intent[] others = received.getParcelableArrayExtra(Intent.EXTRA_ALTERNATE_INTENTS, Intent.class);
                check(others != null && others.length > 0, "Missing alternative email targets");
                for (Intent target : others) checkEmailTarget(context, target, report);
            } else {
                checkEmailTarget(context, received, report);
            }
        } finally {
            parcel.recycle();
        }
    }

    private void checkEmailTarget(Context context, Intent target, String report) {
        String address = context.getString(R.string.diagnostics_email_address);
        check(target != null, "Missing email draft");
        if (Intent.ACTION_SEND.equals(target.getAction())) {
            check("text/plain".equals(target.getType()) && target.getPackage() != null,
                    "Shared text must target an email app");
            check(Arrays.equals(new String[]{address}, target.getStringArrayExtra(Intent.EXTRA_EMAIL)),
                    "Missing email recipient");
            Intent mail = new Intent(Intent.ACTION_SENDTO, android.net.Uri.fromParts("mailto", address, null))
                    .setPackage(target.getPackage());
            check(mail.resolveActivity(context.getPackageManager()) != null
                    && target.resolveActivity(context.getPackageManager()) != null, "Unresolvable email draft");
        } else {
            check(Intent.ACTION_SENDTO.equals(target.getAction()) && "mailto".equals(target.getScheme())
                    && address.equals(target.getData().getSchemeSpecificPart()), "Unexpected email URI");
        }
        check(context.getString(R.string.diagnostics_email_subject, Build.MANUFACTURER,
                Build.MODEL).equals(target.getStringExtra(Intent.EXTRA_SUBJECT)), "Draft subject changed");
        check(context.getString(R.string.diagnostics_email_body, report)
                .equals(target.getStringExtra(Intent.EXTRA_TEXT)), "Incomplete email body");
    }

    private void runTest(String name, Runnable test) {
        runTest(name, test, true);
    }

    private void runTest(String name, Runnable test, boolean onMain) {
        if (xiaomiOnly && !name.startsWith("xiaomi")) return;
        Bundle status = new Bundle();
        status.putString("id", "InstrumentationTestRunner");
        status.putString("class", getClass().getName());
        status.putString("test", name);
        status.putInt("numtests", xiaomiOnly ? 4 : 29);
        status.putInt("current", ++current);
        sendStatus(1, status);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable execute = () -> {
            try {
                test.run();
            } catch (Throwable error) {
                failure.set(error);
            }
        };
        if (onMain) runOnMainSync(execute); else execute.run();
        if (failure.get() == null) {
            status.putString("stream", "\n" + name + ": passed\n");
            sendStatus(0, status);
        } else {
            failures++;
            status.putString("stack", android.util.Log.getStackTraceString(failure.get()));
            status.putString("stream", "\n" + name + ": " + failure.get() + "\n");
            sendStatus(-2, status);
        }
    }

    private static final class Editor {
        final UidByteGrid grid;
        final UidByteEditText[] bytes = new UidByteEditText[10];
        final InputConnection connection;

        Editor(Context context, int length, boolean filled) {
            grid = new UidByteGrid(context);
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = new UidByteEditText(context);
                bytes[i].setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                bytes[i].setFilters(new InputFilter[] {
                        new InputFilter.AllCaps(), new InputFilter.LengthFilter(2)});
                if (filled) bytes[i].setText("AB");
            }
            grid.setEditors(bytes);
            grid.setUidLength(length);
            grid.selectByte(filled ? length - 1 : 0, false);
            check(grid.hasFocus(), "Grid must own focus");
            connection = grid.onCreateInputConnection(new EditorInfo());
            check(connection != null, "Connection must exist");
        }
    }

    private Editor editor(int length, boolean filled) {
        Context context = new ContextThemeWrapper(getTargetContext(), android.R.style.Theme_Material);
        return new Editor(context, length, filled);
    }

    private void heldDeleteKeepsOneConnection() {
        for (int length : new int[] {4, 7, 10}) {
            Editor editor = editor(length, true);
            for (int i = 0; i < length * 2 + 5; i++) {
                check(editor.connection.deleteSurroundingText(1, 0), "Delete must be accepted");
                check(editor.grid.hasFocus(), "IME view must retain focus");
                check(editor.bytes[editor.grid.getActiveByte()].isActivated(), "Active outline must follow deletion");
            }
            for (int i = 0; i < 10; i++) {
                check(editor.bytes[i].getText().toString().equals(i < length ? "" : "AB"),
                        "Visible bytes clear; hidden draft survives");
            }
            check(editor.grid.getActiveByte() == 0, "Deletion stops at byte zero");
            check(editor.connection.commitText("c", 1), "Same connection can type after deletion");
            check(editor.bytes[0].getText().toString().equals("C"), "Typing resumes in byte zero");
        }
    }

    private void typingAndTapsUseActiveByte() {
        Editor editor = editor(4, false);
        editor.connection.commitText("a", 1);
        editor.connection.commitText("b", 1);
        check(editor.bytes[0].getText().toString().equals("AB"), "First byte must fill");
        check(editor.grid.getActiveByte() == 1, "Typing advances to next byte");
        editor.connection.commitText("cd", 1);
        check(editor.grid.getActiveByte() == 2, "Same connection advances again");
        editor.grid.selectByte(0, true);
        editor.connection.finishComposingText();
        check(editor.grid.getActiveByte() == 0, "Finishing absent composition must preserve tapped byte");
        check(editor.bytes[0].getSelectionStart() == 0 && editor.bytes[0].getSelectionEnd() == 2,
                "Tapping a complete byte selects both characters");
        editor.connection.commitText("ef", 1);
        check(editor.bytes[0].getText().toString().equals("EF"), "Input replaces selected byte");
        check(editor.bytes[1].getText().toString().equals("CD"), "Next byte survives replacement");
        int[] action = {-1};
        editor.bytes[1].setOnEditorActionListener((view, actionId, event) -> {
            action[0] = actionId;
            return true;
        });
        editor.connection.performEditorAction(EditorInfo.IME_ACTION_NEXT);
        check(action[0] == EditorInfo.IME_ACTION_NEXT, "IME Next reaches the active byte listener");
    }

    private void typingAfterDeletionUsesClearedByte() {
        Editor editor = editor(4, true);
        editor.connection.deleteSurroundingText(1, 0);
        editor.connection.deleteSurroundingText(1, 0);
        check(editor.grid.getActiveByte() == 2, "Clearing last byte highlights its predecessor");
        editor.connection.commitText("c", 1);
        check(editor.bytes[3].getText().toString().equals("C"), "First new character must not be lost");
        check(editor.bytes[2].getText().toString().equals("AB"), "Preceding byte survives resumed typing");
    }

    private void acceleratedDeleteAndLengthChanges() {
        Editor editor = editor(10, true);
        editor.grid.setUidLength(4);
        check(editor.grid.getActiveByte() == 3, "Length change clamps active byte");
        // Surrounding-text deletion excludes a selection; hardware Backspace and
        // commitText("") clear selections instead. Collapse it for accelerated repeat.
        editor.connection.deleteSurroundingTextInCodePoints(5, 0);
        check(editor.bytes[3].getText().toString().equals("AB"), "Surrounding deletion preserves selected byte");
        editor.grid.selectByte(3, false);
        editor.connection.deleteSurroundingTextInCodePoints(5, 0);
        check(editor.bytes[1].getText().toString().equals("A"), "Accelerated deletion crosses boundaries");
        check(editor.grid.getActiveByte() == 1, "Active byte follows accelerated delete");
        check(editor.bytes[4].getText().toString().equals("AB"), "Hidden draft survives");
        editor.grid.setUidLength(10);
        editor.grid.selectByte(9, false);
        editor.connection.deleteSurroundingText(1, 0);
        check(editor.bytes[9].getText().toString().equals("A"), "Same connection edits newly visible byte");
    }

    private void hardwareDeleteRepeats() {
        Editor editor = editor(4, true);
        editor.grid.selectByte(3, true);
        for (int i = 0; i < 12; i++) {
            check(editor.grid.onKeyDown(KeyEvent.KEYCODE_DEL,
                    new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, i)),
                    "Repeated hardware delete must be accepted");
        }
        for (int i = 0; i < 4; i++) check(editor.bytes[i].length() == 0, "Hardware repeats clear UID");
        check(editor.grid.hasFocus(), "Hardware repeats retain grid focus");
    }

    private void cursorRendersWithinScrolledByte() {
        Context context = new ContextThemeWrapper(getTargetContext(), android.R.style.Theme_Material);
        // Only fake the window-focus flag; measure/layout/scroll and drawing are real Android.
        UidByteEditText field = new UidByteEditText(context) {
            @Override public boolean hasWindowFocus() { return true; }
        };
        field.setSingleLine(true);
        field.setGravity(Gravity.CENTER);
        field.setTextSize(20);
        field.setTextColor(Color.WHITE);
        field.setPadding(0, 0, 0, 0);
        field.setBackgroundColor(Color.TRANSPARENT);
        field.setFocusable(false);
        FrameLayout parent = new FrameLayout(context);
        parent.addView(field, new FrameLayout.LayoutParams(160, 96));
        for (String text : new String[] {"", "A", "AB"}) {
            field.setText(text);
            field.setSelection(text.length());
            parent.measure(View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(96, View.MeasureSpec.EXACTLY));
            parent.layout(0, 0, 160, 96);
            field.bringPointIntoView(text.length());
            Bitmap idle = Bitmap.createBitmap(160, 96, Bitmap.Config.ARGB_8888);
            Bitmap active = Bitmap.createBitmap(160, 96, Bitmap.Config.ARGB_8888);
            try {
                field.setEditing(false);
                parent.draw(new Canvas(idle));
                field.setEditing(true);
                parent.draw(new Canvas(active));
                int changedPixels = 0;
                for (int y = 0; y < 96; y++) {
                    for (int x = 0; x < 160; x++) {
                        if (idle.getPixel(x, y) != active.getPixel(x, y)) changedPixels++;
                    }
                }
                check(changedPixels >= 10, "Cursor must draw inside byte '" + text
                        + "' (scroll=" + field.getScrollX() + ")");
            } finally {
                idle.recycle();
                active.recycle();
            }
        }
    }

    private void oldFourByteCardsSurviveNewSaves() {
        String testFile = "uid_editor_legacy_test_" + UUID.randomUUID();
        SharedPreferences isolated = getTargetContext().getSharedPreferences(testFile, Context.MODE_PRIVATE);
        Context context = new ContextWrapper(getTargetContext()) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                check(name.equals("office_cards"), "Storage must keep its original preference file");
                return isolated;
            }
        };
        String oldJson = "[{\"id\":\"legacy-1\",\"name\":\"Office\",\"sak\":8,\"uid\":\"AQIDBA==\"},"
                + "{\"id\":\"legacy-2\",\"name\":\"Parking\",\"uid\":\"AAEC/w==\"}]";
        try {
            check(isolated.edit().putString("cards", oldJson).commit(), "Old fixture must persist");
            List<SavedCard> old = CardStore.getCards(context);
            check(old.size() == 2, "Both old four-byte cards must load");
            check(old.get(0).id.equals("legacy-1") && old.get(0).name.equals("Office"),
                    "Old ID and name must survive");
            check(Arrays.equals(old.get(0).uid, new byte[] {1, 2, 3, 4}), "Old UID must decode exactly");
            check(Arrays.equals(old.get(1).uid, new byte[] {0, 1, 2, (byte) 255}),
                    "Zero/high UID bytes must survive");
            SavedCard added = CardStore.save(context, null, "Seven", new byte[] {1, 2, 3, 4, 5, 6, 7});
            CardStore.save(context, old.get(0), "Renamed", old.get(0).uid);
            List<SavedCard> reloaded = CardStore.getCards(context);
            check(reloaded.size() == 3, "New long card must coexist with old cards");
            check(reloaded.get(2).sak == null && Arrays.equals(added.uid, reloaded.get(2).uid),
                    "New cards use the device profile and preserve their UID");
            SavedCard migrated = reloaded.get(0);
            check(old.get(0).sak == null && migrated.sak == null && reloaded.get(1).sak == null
                    && Integer.valueOf(8).equals(migrated.archivedSak), "Build 73 metadata stays inactive");
            check(!CardCsv.encode(reloaded).contains(",sak"), "Archived values must not become manual on export");
            CardStore.save(context, migrated, migrated.name, migrated.uid, 8);
            SavedCard manual = CardStore.getCards(context).get(0);
            check(Integer.valueOf(8).equals(manual.sak) && manual.archivedSak == null,
                    "Explicit 08 replaces the old 08");
            CardStore.save(context, manual, manual.name, manual.uid, null);
            SavedCard automatic = CardStore.getCards(context).get(0);
            check(automatic.sak == null && automatic.archivedSak == null,
                    "Clearing 08 restores Auto with no fallback");
            check(reloaded.get(0).id.equals("legacy-1") && reloaded.get(0).name.equals("Renamed"),
                    "Editing an old card must retain its ID");
            check(Arrays.equals(reloaded.get(0).uid, old.get(0).uid)
                    && Arrays.equals(reloaded.get(1).uid, old.get(1).uid),
                    "Re-saving the catalog must preserve old UIDs");
            CardStore.delete(context, added.id);
            check(CardStore.getCards(context).size() == 2, "Deleting a new card must retain old cards");
        } finally {
            getTargetContext().deleteSharedPreferences(testFile);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
