package dev.dunno.emula;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.app.LocaleConfig;
import android.app.LocaleManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.text.LineBreaker;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.LocaleList;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;

import androidx.core.splashscreen.SplashScreen;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Manual cards: tap to toggle emulation, hold to edit, swipe left to delete. */
public final class WatchActivity extends Activity {
    private enum Screen { CARDS, EDITOR, DELETE, SETTINGS, LANGUAGE, SETUP, DIAGNOSTICS, RECEIVE, SEND_REPORT }
    private enum Operation { START, STOP, RESTORE, PREPARE_REPORT, OTHER }
    private static final int RECEIVE_PERMISSION = 0x5744;
    private static final int REPORT_PERMISSION = 0x5745;
    private static final int NOTIFICATION_PERMISSION = 0x5746;
    private static final long CARD_PROGRESS_DELAY_MS = 300;
    private static final String LARGE_CARDS = "large_cards";
    private final Map<String, CardRow> cardRows = new LinkedHashMap<>();
    private LinearLayout listActions;
    private LocalWatchLink receiveLink;
    private String receiveMessage = "";
    private WatchReportLink reportLink;
    private String transferMessage = "";
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final int ACCENT = Color.rgb(141, 185, 255);
    private static final int ERROR = Color.rgb(255, 180, 171);
    private final StringBuilder evidence = new StringBuilder();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final OnBackInvokedCallback backCallback = this::navigateBack;
    private NfcAdapter adapter;
    private WatchSessionStore store;
    private WatchNfcSession session;
    private Screen screen = Screen.CARDS;
    private Screen setupParent = Screen.CARDS;
    private String editingId;
    private String deletingId;
    private String nameDraft = "";
    private String uidDraft = "";
    private String sakDraft = "";
    private String message = "";
    private String lastResult = "";
    private Context reportStrings;
    private String reportText = "";
    private String diagnosticEvidence = "";
    private boolean reportPrepared;
    private String adapterEvidence = "";
    private boolean busy;
    private volatile boolean resumed;
    private boolean coldStart;
    private volatile long startedHere = -1;
    private boolean exitAfterToggle;
    private boolean recovery;
    private final SharedPreferences.OnSharedPreferenceChangeListener sessionChanged = (prefs, key) -> {
        if (WatchSessionStore.REVISION.equals(key) && resumed && !busy && screen == Screen.CARDS) render(!recovery);
    };
    private LinearLayout content;
    private ScrollView scroll;
    private EditText uidInput;
    private EditText sakInput;
    // Null means the editor has not overridden a color received from the phone.
    private Float colorHueDraft;
    private Dialog colorDialog;
    private WatchNfcSession.Pending pending;
    private String busyCardId;
    private Screen renderedScreen;
    private int cardsScrollY;
    private WatchUiError uiError;
    private Operation errorOperation = Operation.OTHER;
    private Dialog errorDialog;
    private Dialog setupDialog;
    private Dialog rawConsentDialog;
    private boolean permissionPromptShown;
    private boolean reopenSetupPrompt;
    private WatchUiError inlineError;
    private String inlineCardId;
    private View inlineStatus;
    private TextView resultStatus;

    private final Runnable permissionRefresh = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (hasPermission()) {
                dismissSetupPrompt();
                if (inlineError == WatchUiError.PERMISSION) inlineError = null;
                if (!busy && (screen == Screen.CARDS || screen == Screen.SETUP)) render();
            } else {
                handler.postDelayed(this, 1000);
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(state);
        reportStrings = ReportLanguage.english(this);
        coldStart = !STARTED.getAndSet(true);
        store = new WatchSessionStore(this);
        session = new WatchNfcSession(store, new WatchHardwareBackend(this, evidence), Build.FINGERPRINT);
        try { adapter = NfcAdapter.getDefaultAdapter(this); }
        catch (Throwable failure) { adapterEvidence = android.util.Log.getStackTraceString(failure); }
        if (state != null) {
            try { screen = Screen.valueOf(state.getString("screen", Screen.CARDS.name())); }
            catch (IllegalArgumentException ignored) { screen = Screen.CARDS; }
            if (screen == Screen.SETUP) {
                try { setupParent = Screen.valueOf(state.getString("setupParent", Screen.CARDS.name())); }
                catch (IllegalArgumentException ignored) { setupParent = Screen.CARDS; }
            }
            startedHere = state.getLong("startedHere", -1);
            editingId = state.getString("editingId");
            deletingId = state.getString("deletingId");
            nameDraft = state.getString("nameDraft", "");
            uidDraft = state.getString("uidDraft", "");
            sakDraft = state.getString("sakDraft", "");
            if (state.containsKey("colorHueDraft")) colorHueDraft = state.getFloat("colorHueDraft");
            message = state.getString("message", "");
            lastResult = state.getString("lastResult", message);
            reportText = state.getString("reportText", "");
            evidence.append(state.getString("operationEvidence", ""));
            diagnosticEvidence = state.getString("diagnosticEvidence", "");
            cardsScrollY = state.getInt("cardsScrollY", 0);
            permissionPromptShown = state.getBoolean("permissionPromptShown");
            reopenSetupPrompt = state.getBoolean("setupPromptOpen");
            inlineCardId = state.getString("inlineCardId");
            try {
                String savedInline = state.getString("inlineError");
                if (savedInline != null) inlineError = WatchUiError.valueOf(savedInline);
                String savedError = state.getString("uiError");
                if (savedError != null) uiError = WatchUiError.valueOf(savedError);
                errorOperation = Operation.valueOf(state.getString("errorOperation", Operation.OTHER.name()));
            } catch (IllegalArgumentException ignored) { uiError = null; }
        }
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        store.preferences.registerOnSharedPreferenceChangeListener(sessionChanged);
        clearResolvedPrerequisite();
        if (coldStart) {
            coldStart = false;
            try {
                if (store.needsStartupRestore()) runTask(() -> {
                    if (!store.needsStartupRestore()) return null;
                    requireNfc();
                    session.restore();
                    return R.string.restored;
                }, null, Operation.RESTORE);
            } catch (Exception failure) {
                message = getString(R.string.error, describe(failure));
                showFailure(failure, true, Operation.RESTORE, null);
                render();
            }
        } else if (!busy && screen != Screen.EDITOR) {
            render();
        }
        if (!busy && !recovery && screen == Screen.CARDS
                && WatchResumeCheck.eligible(Build.MANUFACTURER, Build.FINGERPRINT, pending)) {
            checkResumedCard(store.revision());
        }
        Context app = getApplicationContext();
        WatchNfcRuntime.WORK.execute(() -> WatchNotification.sync(app));
        // Wear OS may resume this Activity before its fullscreen IME commits text.
        // Keep the editor and its InputConnection alive across that transition.
        handler.removeCallbacks(permissionRefresh);
        if (!hasPermission()) handler.postDelayed(permissionRefresh, 1000);
        if (!busy && !hasPermission() && screen == Screen.CARDS && uiError == null
                && (!permissionPromptShown || reopenSetupPrompt)) showSetupPrompt();
    }

    private void checkResumedCard(long revision) {
        WatchNfcRuntime.WORK.execute(() -> {
            if (store.revision() != revision || store.needsStartupRestore()) return;
            WatchNfcSession.Pending current = store.load();
            if (!WatchResumeCheck.eligible(Build.MANUFACTURER, Build.FINGERPRINT, current)) return;
            SavedCard card = findCard(current.cardId);
            WatchResumeCheck check = WatchHardwareBackend.readOnResume(reportStrings, adapter, revision,
                    card, activeAndroidReport(current, card));
            StringBuilder detail = new StringBuilder(check.detail);
            try {
                WatchNfcSession checked = new WatchNfcSession(store,
                        new WatchHardwareBackend(this, detail), Build.FINGERPRINT);
                if (checked.stopIfUnverified(check, store.revision(), Build.MANUFACTURER, this::requireNfc)) {
                    detail.append("\nAutomatic Stop: complete");
                    WatchNfcRuntime.tilePreferences(this).edit().remove("error").apply();
                }
            } catch (Exception failure) {
                detail.append("\nAutomatic Stop failed: ").append(android.util.Log.getStackTraceString(failure));
            } finally {
                WatchNfcRuntime.lastResume = detail.toString();
                if (revision != store.revision()) {
                    WatchNotification.sync(this);
                    WatchCardTileService.refresh(this);
                }
            }
        });
    }

    @Override protected void onPause() {
        resumed = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        store.preferences.unregisterOnSharedPreferenceChangeListener(sessionChanged);
        cancelReceive();
        cancelReport();
        handler.removeCallbacks(permissionRefresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(permissionRefresh);
        if (errorDialog != null) errorDialog.dismiss();
        dismissSetupPrompt();
        if (rawConsentDialog != null) rawConsentDialog.dismiss();
        if (colorDialog != null) colorDialog.dismiss();
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("screen", screen.name());
        state.putLong("startedHere", startedHere);
        state.putString("setupParent", setupParent.name());
        state.putString("editingId", editingId);
        state.putString("deletingId", deletingId);
        state.putString("nameDraft", nameDraft);
        state.putString("uidDraft", uidDraft);
        state.putString("sakDraft", sakDraft);
        if (colorHueDraft != null) state.putFloat("colorHueDraft", colorHueDraft);
        state.putString("message", message);
        state.putString("lastResult", lastResult);
        state.putString("reportText", reportText);
        state.putString("operationEvidence", evidence.toString());
        state.putString("diagnosticEvidence", diagnosticEvidence);
        state.putInt("cardsScrollY", renderedScreen == Screen.CARDS && scroll != null
                ? scroll.getScrollY() : cardsScrollY);
        state.putBoolean("permissionPromptShown", permissionPromptShown);
        state.putBoolean("setupPromptOpen", setupDialog != null && setupDialog.isShowing());
        state.putString("inlineCardId", inlineCardId);
        if (inlineError != null) state.putString("inlineError", inlineError.name());
        if (uiError != null) state.putString("uiError", uiError.name());
        state.putString("errorOperation", errorOperation.name());
        super.onSaveInstanceState(state);
    }

    private void render() {
        render(false);
    }

    private void render(boolean updateCardSelection) {
        if (renderedScreen == Screen.CARDS && scroll != null) cardsScrollY = scroll.getScrollY();
        int scrollY = scroll != null && renderedScreen == screen ? scroll.getScrollY()
                : screen == Screen.CARDS ? cardsScrollY : 0;
        pending = null;
        recovery = false;
        try {
            pending = store.load();
            recovery = pending != null && (!pending.active || !Build.FINGERPRINT.equals(pending.firmware));
        } catch (Exception failure) {
            recovery = true;
            message = getString(R.string.error, describe(failure));
            if (screen != Screen.DIAGNOSTICS && screen != Screen.SEND_REPORT) {
                uiError = WatchUiError.RECOVERY;
                errorOperation = Operation.RESTORE;
            }
        }
        if (updateCardSelection && screen == Screen.CARDS && !recovery) {
            for (CardRow row : cardRows.values()) row.updateSelection();
            return;
        }
        cardRows.clear();
        listActions = null;
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(true);
        boolean round = getResources().getConfiguration().isScreenRound();
        int side = round ? 24 : 16;
        boolean cardList = screen == Screen.CARDS;
        if (cardList) side = Math.max(0, Math.min(side,
                (getResources().getConfiguration().screenWidthDp - 3 * 48) / 2));
        scroll.setPadding(dp(side), dp(round ? 24 : 16), dp(side), dp(round ? (cardList ? 44 : 32) : 24));
        scroll.setClipToPadding(false);
        scroll.setFocusable(true);
        scroll.setOnGenericMotionListener((view, event) -> {
            if (event.getAction() != MotionEvent.ACTION_SCROLL) return false;
            float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (delta == 0) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta == 0) return false;
            scroll.scrollBy(0, Math.round(-delta * dp(36)));
            return true;
        });
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);
        WindowInsetsController insets = getWindow().getInsetsController();
        if (insets != null) {
            insets.hide(WindowInsets.Type.systemBars());
            insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        uidInput = null;
        sakInput = null;
        inlineStatus = null;
        resultStatus = null;
        switch (screen) {
            case EDITOR: renderEditor(); break;
            case DELETE: renderDelete(); break;
            case SETTINGS: renderSettings(); break;
            case LANGUAGE: renderLanguage(); break;
            case SETUP: renderSetup(); break;
            case DIAGNOSTICS: renderDiagnostics(); break;
            case RECEIVE: renderReceive(); break;
            case SEND_REPORT: renderReportTransfer(); break;
            default: renderCards();
        }
        if (!busy && screen != Screen.CARDS && inlineError != null) renderInlineStatus();
        if (busy && busyCardId == null) addText(getString(R.string.busy), 13, ACCENT);
        else if (!busy && uiError == null && inlineError == null && !message.isEmpty() && screen != Screen.DIAGNOSTICS) {
            resultStatus = addText(message, 13, ACCENT);
            resultStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        renderedScreen = screen;
        ScrollView renderedScroll = scroll;
        View statusToReveal = inlineStatus;
        renderedScroll.post(() -> {
            if (scroll != renderedScroll) return;
            renderedScroll.scrollTo(0, scrollY);
            if (statusToReveal != null) statusToReveal.requestRectangleOnScreen(
                    new Rect(0, 0, statusToReveal.getWidth(), statusToReveal.getHeight()), false);
        });
        if (screen != Screen.EDITOR) scroll.requestFocus();
        if (uiError != null && errorDialog == null && !isFinishing() && !isDestroyed()) showErrorDialog();
    }

    private void renderCards() {
        List<SavedCard> cards = CardStore.getCards(this);
        if (inlineError != null && inlineCardId == null) renderInlineStatus();
        if (cards.isEmpty()) addText(getString(R.string.empty), 16, Color.LTGRAY);
        if (recovery) {
            addText(getString(R.string.recovery), 14, ACCENT);
            button(getString(R.string.restore), this::stopEmulation);
        }
        int minimumHeight = dp(getPreferences(MODE_PRIVATE).getBoolean(LARGE_CARDS, false) ? 104 : 64);
        for (SavedCard card : cards) {
            CardRow row = new CardRow(card, minimumHeight);
            content.addView(row.face, buttonLayout());
            cardRows.put(card.id, row);
            if (inlineError != null && card.id.equals(inlineCardId)) renderInlineStatus();
        }
        if (!hasPermission()) button(getString(R.string.setup), () -> navigate(Screen.SETUP));
        listActions = new LinearLayout(this);
        listActions.setGravity(Gravity.CENTER);
        content.addView(listActions, buttonLayout());
        footerAction(R.drawable.ic_add_24, R.string.add_card, () -> openEditor(null));
        footerAction(R.drawable.ic_sync_24, R.string.receive_cards, this::beginReceive);
        footerAction(R.drawable.ic_settings_24, R.string.settings, () -> navigate(Screen.SETTINGS));
    }

    private void footerAction(int icon, int label, Runnable action) {
        ImageButton button = iconButton(icon, getString(label), 0xFF1E2939, action);
        listActions.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private ImageButton iconButton(int icon, String description, int background, Runnable action) {
        ImageButton button = new ImageButton(this);
        button.setContentDescription(description);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(0, 0, 0, 0);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(background);
        button.setBackground(new InsetDrawable(ripple(circle), dp(2)));
        button.setEnabled(!busy);
        button.setOnClickListener(v -> { if (!busy) action.run(); });
        return button;
    }

    private final class CardRow {
        final SavedCard card;
        final Button item;
        final WatchCardSwipe face;
        ProgressBar progress;

        CardRow(SavedCard card, int minimumHeight) {
            this.card = card;
            String uid = Hex.bytes(card.uid);
            SpannableString text = new SpannableString(getString(R.string.card_label, card.name, uid));
            int uidStart = text.length() - uid.length();
            int flags = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE;
            text.setSpan(new StyleSpan(Typeface.BOLD), 0, card.name.length(), flags);
            text.setSpan(new TypefaceSpan("monospace"), uidStart, text.length(), flags);
            text.setSpan(new RelativeSizeSpan(12f / 17f), uidStart, text.length(), flags);
            int secondary = card.colorHue == CardPalette.WHITE_HUE ? 0xB30F172A : 0xD9FFFFFF;
            text.setSpan(new ForegroundColorSpan(secondary), uidStart, text.length(), flags);

            item = makeButton("", this::tapCard);
            item.setText(text);
            item.setTextColor(CardPalette.textColor(card.colorHue));
            item.setTextSize(17);
            item.setLetterSpacing(0);
            item.setGravity(Gravity.CENTER);
            item.setMinHeight(minimumHeight);
            item.setMinimumHeight(minimumHeight);
            item.setPadding(dp(8), dp(7), dp(8), dp(7));
            item.setIncludeFontPadding(false);
            item.setMaxLines(Integer.MAX_VALUE);
            item.setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED);
            item.setBackground(ripple(CardPalette.background(card.colorHue, false, dp(28), 0)));

            face = new WatchCardSwipe(item, () -> confirmDelete(card));
            face.setAlpha(item.getAlpha());
            item.setAlpha(1f);
            item.setOnLongClickListener(view -> {
                if (busy || face.isSliding()) return true;
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                openEditor(card);
                return true;
            });
            item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                            R.id.action_edit_card, getString(R.string.edit_card)));
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                            R.id.action_delete_card, getString(R.string.delete_card)));
                }
                @Override public boolean performAccessibilityAction(View host, int action, Bundle arguments) {
                    if (!busy && action == R.id.action_edit_card) { openEditor(card); return true; }
                    if (!busy && action == R.id.action_delete_card) { confirmDelete(card); return true; }
                    return super.performAccessibilityAction(host, action, arguments);
                }
            });
            updateSelection();
        }

        private void tapCard() {
            if (!face.isSliding()) toggleCard(card);
        }

        void updateSelection() {
            boolean active = pending != null && pending.active && card.id.equals(pending.cardId)
                    && !recovery && !WatchSessionStore.awaitingStartupRestore(pending);
            if (active == item.isSelected() && item.getContentDescription() != null) return;
            item.setSelected(active);
            face.showSelection(active, CardPalette.outlineColor(card.colorHue));
            item.setContentDescription(getString(active ? R.string.card_active_accessibility
                    : R.string.card_accessibility, card.name, Hex.bytes(card.uid)));
        }

        void showProgress(Operation requested) {
            progress = new ProgressBar(WatchActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            progress.setIndeterminate(true);
            progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
            progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            progress.setTranslationZ(item.getZ() + dp(1));
            FrameLayout.LayoutParams bar = new FrameLayout.LayoutParams(dp(42), dp(3),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            bar.bottomMargin = dp(5);
            face.addView(progress, bar);
            item.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            item.setStateDescription(getString(requested == Operation.STOP ? R.string.stopping : R.string.starting));
        }

        void hideProgress() {
            if (progress == null) return;
            face.removeView(progress);
            progress = null;
            item.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
            item.setStateDescription(null);
        }
    }

    private void setCardActionsEnabled(boolean enabled) {
        for (CardRow row : cardRows.values()) row.face.setCardEnabled(enabled);
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child instanceof Button) child.setEnabled(enabled);
        }
        if (listActions != null) {
            for (int i = 0; i < listActions.getChildCount(); i++) listActions.getChildAt(i).setEnabled(enabled);
        }
    }

    private void renderInlineStatus() {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        content.addView(group, new LinearLayout.LayoutParams(-1, -2));
        TextView reason = addText(group, getString(inlineError == WatchUiError.PERMISSION
                ? R.string.error_permission : R.string.error_nfc_off), 13, ERROR);
        reason.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        if (inlineError == WatchUiError.PERMISSION) {
            button(group, getString(R.string.setup), () -> navigate(Screen.SETUP));
        } else button(group, getString(R.string.open_nfc_settings), this::openNfcSettings);
        inlineStatus = group;
    }

    private void clearResolvedPrerequisite() {
        if (inlineError == WatchUiError.PERMISSION && hasPermission()) inlineError = null;
        if (inlineError == WatchUiError.NFC_OFF && adapter != null && adapter.isEnabled()) inlineError = null;
        if (hasPermission()) dismissSetupPrompt();
    }

    private void openEditor(SavedCard card) {
        editingId = card == null ? null : card.id;
        nameDraft = card == null ? getString(R.string.new_card_name,
                CardStore.getCards(this).size() + 1) : card.name;
        uidDraft = card == null ? "" : Hex.bytes(card.uid).replace(" ", "");
        sakDraft = card != null && card.sak != null ? CardSak.hex(card.sak) : "";
        colorHueDraft = null;
        navigate(Screen.EDITOR);
    }

    private void renderEditor() {
        EditText name = input(R.id.card_name_input, nameDraft);
        name.addTextChangedListener(watcher(value -> nameDraft = value));
        content.addView(editorField(R.string.name, name), buttonLayout());
        uidInput = input(R.id.card_uid_input, uidDraft);
        uidInput.addTextChangedListener(watcher(value -> uidDraft = value.replace(" ", "")));
        content.addView(editorField(R.string.uid, uidInput), buttonLayout());

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        sakInput = input(R.id.card_sak_input, sakDraft);
        sakInput.setHint(R.string.sak_auto);
        sakInput.addTextChangedListener(watcher(value -> sakDraft = value));
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1);
        left.setMarginEnd(dp(6));
        row.addView(editorField(R.string.sak, sakInput), left);
        ImageButton color = new ImageButton(this);
        color.setId(R.id.card_color);
        color.setEnabled(!busy);
        color.setOnClickListener(v -> openColors());
        showColor(color, editorColor());
        row.addView(editorField(R.string.color, color), new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(row, buttonLayout());

        Button save = button(getString(R.string.save), this::saveEditor);
        save.setTextColor(Color.BLACK);
        save.setBackgroundTintList(ColorStateList.valueOf(ACCENT));
        button(getString(R.string.cancel), () -> { hideKeyboard(); navigate(Screen.CARDS); });
    }

    private float editorColor() {
        if (colorHueDraft != null) return colorHueDraft;
        SavedCard card = editingId == null ? null : findCard(editingId);
        return card != null ? card.colorHue : CardStore.nextColorHue(this);
    }

    private void showColor(ImageButton button, float hue) {
        GradientDrawable preview = CardPalette.background(hue, false, dp(11), 0);
        preview.setSize(dp(22), dp(22));
        button.setImageDrawable(preview);
        button.setContentDescription(getString(R.string.color) + ", " + WatchCardColors.name(this, hue));
    }

    private void openColors() {
        if (colorDialog != null || busy) return;
        hideKeyboard();
        ImageButton color = findViewById(R.id.card_color);
        float hue = editorColor();
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        dialog.setTitle(getString(R.string.color));
        colorDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (colorDialog == dialog) colorDialog = null; });
        showFullscreen(dialog, WatchCardColors.picker(this, hue, selected -> {
            if (selected != hue) {
                colorHueDraft = selected;
                showColor(color, selected);
            }
            dialog.dismiss();
        }));
    }

    private void saveEditor() {
        if (busy) return;
        byte[] uid = WatchReleasePolicy.parseUid(uidDraft);
        if (uid == null) { uidInput.setError(getString(R.string.uid_error)); return; }
        String sakText = sakDraft.trim();
        Integer parsedSak = null;
        if (!sakText.isEmpty()) {
            parsedSak = CardSak.parse(sakText);
            if (parsedSak == null) { sakInput.setError(getString(R.string.sak_error)); return; }
        }
        Integer sak = parsedSak;
        String id = editingId;
        String name = nameDraft.trim();
        Float colorHue = colorHueDraft;
        hideKeyboard();
        runTask(() -> {
            SavedCard existing = id == null ? null : requireCard(id);
            stopIfActive(id);
            CardStore.save(this, existing, name, uid, sak, colorHue);
            WatchCardTileService.refresh(this);
            return R.string.saved;
        }, () -> { editingId = null; screen = Screen.CARDS; });
    }

    private void confirmDelete(SavedCard card) {
        deletingId = card.id;
        navigate(Screen.DELETE);
    }

    private void renderDelete() {
        SavedCard card = findCard(deletingId);
        if (card == null) { screen = Screen.CARDS; render(); return; }
        addText(getString(R.string.delete_title, card.name), 18, Color.WHITE);
        addText(getString(R.string.delete_note), 13, Color.LTGRAY);
        Button remove = button(getString(R.string.delete_card), () -> {
            String id = card.id;
            runTask(() -> {
                stopIfActive(id);
                CardStore.delete(this, id);
                WatchCardTileService.refresh(this);
                return R.string.deleted;
            }, () -> { deletingId = null; editingId = null; screen = Screen.CARDS; });
        });
        remove.setTextColor(Color.rgb(255, 170, 160));
        button(getString(R.string.cancel), () -> navigate(Screen.CARDS));
    }

    private void toggleCard(SavedCard card) {
        if (busy) return;
        boolean[] consentRequired = {false};
        busyCardId = card.id;
        Operation requested = pending != null && (pending.active || pending.path.isRaw())
                && pending.cardId.equals(card.id)
                ? Operation.STOP : Operation.START;
        runTask(() -> {
            WatchNfcSession.Pending current = store.load();
            if (requested == Operation.STOP) {
                if (current == null || !current.cardId.equals(card.id)) return null;
                requireNfc();
                session.restore();
                return R.string.restored;
            }
            if (current != null && current.active && current.cardId.equals(card.id)) return null;
            if (!UidCodec.isSupportedLength(card.uid.length)) throw new IllegalArgumentException(reportStrings.getString(R.string.uid_error));
            requireNfc();
            WatchNfcSession.Path path = activationPath();
            if (path == null) {
                throw new WatchUiError.Condition(WatchUiError.OEM_UNAVAILABLE,
                        reportStrings.getString(R.string.emulation_unavailable));
            }
            boolean rawConsent = hasRawConsent();
            if (path.requiresRawConsent() && !rawConsent) {
                consentRequired[0] = true;
                return null;
            }
            session.switchCard(card.id, card.uid, card.sak, path, rawConsent);
            startedHere = store.revision();
            return R.string.active;
        }, () -> { if (consentRequired[0]) confirmExperimentalRaw(card); }, requested);
    }

    private WatchNfcSession.Path activationPath() {
        return WatchNfcRuntime.path(this);
    }

    private boolean hasRawConsent() {
        return WatchNfcRuntime.hasRawConsent(this);
    }

    private void confirmExperimentalRaw(SavedCard card) {
        if (rawConsentDialog != null || !resumed || isFinishing() || isDestroyed()) return;
        Dialog dialog = watchDialog(R.string.experimental_nfc, body -> {
            addText(body, getString(R.string.experimental_nfc_note), 14, Color.WHITE);
            button(body, getString(R.string.try_experimental), () -> {
                rawConsentDialog.dismiss();
                runTask(() -> {
                    if (!WatchActivationPolicy.hasConsent(Build.FINGERPRINT, Build.FINGERPRINT)
                            || !getSharedPreferences("watch_experiments", MODE_PRIVATE).edit()
                            .putString("rawFirmware", Build.FINGERPRINT).commit()) {
                        throw new IllegalStateException("Could not save experimental NFC consent");
                    }
                    return null;
                }, () -> toggleCard(card));
            });
            button(body, getString(R.string.cancel), () -> rawConsentDialog.dismiss());
        });
        rawConsentDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (rawConsentDialog == dialog) rawConsentDialog = null; });
    }

    private void stopIfActive(String id) throws Exception {
        WatchNfcSession.Pending current = store.load();
        if (current != null && current.cardId.equals(id)) {
            requireNfc();
            session.restore();
        }
    }

    private void stopEmulation() {
        runTask(() -> { requireNfc(); session.restore(); return R.string.restored; },
                null, Operation.RESTORE);
    }

    private void addNfcProfileButton() {
        String current = NfcProfileOverride.read(this);
        int label;
        String next;
        switch (current) {
            case NfcProfileOverride.MIFARE_ISO_DEP -> {
                label = R.string.nfc_profile_mifare;
                next = NfcProfileOverride.CTS_TYPE_4A;
            }
            case NfcProfileOverride.CTS_TYPE_4A -> {
                label = R.string.nfc_profile_iso_dep;
                next = NfcProfileOverride.DEFAULT;
            }
            default -> {
                label = R.string.nfc_profile_default;
                next = NfcProfileOverride.MIFARE_ISO_DEP;
            }
        }
        Button profile = button(getString(R.string.nfc_profile_button, getString(label)), () -> {
            NfcProfileOverride.write(this, next);
            render();
        });
        profile.setEnabled(!busy && !recovery && pending == null);
    }

    private void renderSettings() {
        addText(getString(R.string.settings), 18, Color.WHITE);
        SharedPreferences display = getPreferences(MODE_PRIVATE);
        boolean large = display.getBoolean(LARGE_CARDS, false);
        String size = getString(large ? R.string.card_size_large : R.string.card_size_compact);
        Button sizeButton = button(size, () -> {
            display.edit().putBoolean(LARGE_CARDS, !large).apply();
            cardsScrollY = 0;
            render();
        });
        SpannableString caption = new SpannableString(size);
        caption.setSpan(new ForegroundColorSpan(ACCENT), size.indexOf('\n') + 1, size.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        sizeButton.setText(caption);
        button(getString(R.string.setup), () -> navigate(Screen.SETUP));
        button(getString(R.string.diagnostics), this::openDiagnostics);
        if (!WatchNfcRuntime.isGalaxyWatch7() || activationPath() != WatchNfcSession.Path.WATCH_NFC_A) {
            addNfcProfileButton();
        }
        button(getString(R.string.language), () -> navigate(Screen.LANGUAGE));
        if (WatchNfcRuntime.canChooseRaw(this)) {
            boolean forced = WatchNfcRuntime.isRawModeForced(this);
            Button raw = button((forced ? "✓ " : "") + getString(R.string.raw_mode), () -> {
                WatchNfcRuntime.setRawModeForced(this, !forced);
                render();
            });
            raw.setSelected(forced);
            raw.setEnabled(!busy && !recovery && pending == null);
        }
        if (!WatchNfcRuntime.isGalaxyWatch7() && hasRawConsent()) {
            button(getString(R.string.disable_experimental), () -> runTask(() -> {
                WatchNfcSession.Pending current = store.load();
                if (current != null && current.path.isRaw()) {
                    requireNfc();
                    session.restore();
                }
                if (!getSharedPreferences("watch_experiments", MODE_PRIVATE).edit()
                        .remove("rawFirmware").remove("force_raw_mode").commit()) {
                    throw new IllegalStateException("Could not save preference");
                }
                return R.string.experimental_disabled;
            }, null));
        }
        addText(getString(R.string.controls), 13, Color.LTGRAY);
        addText(getString(R.string.support_scope), 12, Color.LTGRAY);
        addText(BuildConfig.VERSION_NAME, 11, Color.GRAY);
        button(getString(R.string.back), this::navigateBack);
    }

    private void renderLanguage() {
        addText(getString(R.string.language), 18, Color.WHITE);
        LocaleManager manager = getSystemService(LocaleManager.class);
        LocaleList current = manager.getApplicationLocales();
        LocaleList supported = new LocaleConfig(this).getSupportedLocales();
        languageOption(getString(R.string.system_language), LocaleList.getEmptyLocaleList(), current);
        if (supported != null) {
            for (int i = 0; i < supported.size(); i++) {
                var locale = supported.get(i);
                languageOption(locale.getDisplayName(locale), new LocaleList(locale), current);
            }
        }
        button(getString(R.string.back), this::navigateBack);
    }

    private void languageOption(String label, LocaleList choice, LocaleList current) {
        // Android can qualify an app language with the device region.
        boolean selected = choice.isEmpty() ? current.isEmpty()
                : !current.isEmpty() && LocaleList.matchesLanguageAndScript(choice.get(0), current.get(0));
        Button option = button(selected ? "✓ " + label : label, () -> {
            if (busy) return;
            navigate(Screen.SETTINGS);
            if (!selected) {
                getSystemService(LocaleManager.class).setApplicationLocales(choice);
                WatchCardTileService.refresh(this);
            }
        });
        option.setSelected(selected);
    }

    private void renderSetup() {
        addText(getString(R.string.setup), 18, Color.WHITE);
        if (hasPermission()) {
            addText(getString(R.string.permission_ready), 14, ACCENT);
        } else {
            addText(getString(R.string.reveal_developer_options), 13, Color.LTGRAY);
            button(getString(R.string.open_watch_settings),
                    () -> openSetupSettings(Settings.ACTION_DEVICE_INFO_SETTINGS));
            addText(getString(R.string.enable_debugging), 13, Color.LTGRAY);
            Intent debugging = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            if (debugging.resolveActivity(getPackageManager()) != null) {
                button(getString(R.string.open_debugging),
                        () -> openSetupSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            }
            addText(getString(R.string.setup_note), 13, Color.LTGRAY);
            TextView command = addText(getString(R.string.grant_command, BuildConfig.APPLICATION_ID), 11, Color.WHITE);
            command.setTypeface(Typeface.MONOSPACE);
            command.setTextIsSelectable(true);
        }
        button(getString(R.string.back), this::navigateBack);
    }

    private void showSetupPrompt() {
        if (setupDialog != null || isFinishing() || isDestroyed()) return;
        permissionPromptShown = true;
        reopenSetupPrompt = false;
        Dialog dialog = watchDialog(R.string.setup_once, body -> {
            addText(body, getString(R.string.setup_short), 14, Color.WHITE);
            LinearLayout actions = new LinearLayout(this);
            body.addView(actions, new LinearLayout.LayoutParams(-1, -2));
            Button later = button(actions, getString(R.string.later), this::dismissSetupPrompt);
            Button setup = button(actions, getString(R.string.setup_start), () -> {
                dismissSetupPrompt(); navigate(Screen.SETUP);
            });
            for (Button action : new Button[]{later, setup}) {
                action.setPadding(dp(3), dp(4), dp(3), dp(4));
                action.setMinWidth(0);
                action.setMinimumWidth(0);
                LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) action.getLayoutParams();
                layout.width = 0;
                layout.weight = 1;
                layout.leftMargin = dp(2);
                layout.rightMargin = dp(2);
            }
        });
        setupDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (setupDialog == dialog) setupDialog = null; });
    }

    private void dismissSetupPrompt() {
        if (setupDialog != null) { setupDialog.dismiss(); setupDialog = null; }
        reopenSetupPrompt = false;
    }

    private void renderDiagnostics() {
        addText(getString(R.string.diagnostics), 18, Color.WHITE);
        button(getString(R.string.prepare_report), () -> prepareReport(null));
        button(getString(R.string.send_report), this::beginReportTransfer);
        button(getString(R.string.back), this::navigateBack);
        TextView report = addText(reportText, 11, Color.LTGRAY);
        report.setGravity(Gravity.START);
        report.setTypeface(Typeface.MONOSPACE);
        report.setTextIsSelectable(true);
    }

    private static OemOperationReport activeAndroidReport(WatchNfcSession.Pending current, SavedCard card) {
        OemOperationReport report = OemNfcController.getLastOperationReport();
        if (current == null || !current.active || current.path != WatchNfcSession.Path.OEM
                || !Build.FINGERPRINT.equals(current.firmware) || card == null || !card.id.equals(current.cardId)
                || report == null || !report.isCompletedAndroidCall()
                || report.operation != OemOperationReport.Operation.ACTIVATE || !card.hasSameUid(report.uid)) {
            return null;
        }
        return report;
    }

    private void prepareReport(Runnable success) {
        WatchNfcSession.Pending current = pending;
        runTask(() -> {
            // A report must remain shareable when NFC/permission is missing or the GET fails.
            // Keep this read-only result separate from the last activation/restoration outcome.
            diagnosticEvidence = "Prepared: " + Instant.now() + "\n";
            OemOperationReport active = current == null ? null : activeAndroidReport(current, findCard(current.cardId));
            try {
                requireNfc();
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(this);
                if (active != null) {
                    diagnosticEvidence += "Current Android profile readback: "
                            + active.classifyAndroidReadback(probe.configuration) + "\n";
                }
                diagnosticEvidence += probe.detailedSummary;
            } catch (Exception failure) {
                if (active != null) diagnosticEvidence += "Current Android profile readback: UNAVAILABLE\n";
                diagnosticEvidence += "READ-ONLY PROBE UNAVAILABLE\n"
                        + android.util.Log.getStackTraceString(failure);
            }
            return null;
        }, success, Operation.PREPARE_REPORT);
    }

    private void requireNfc() {
        WatchNfcRuntime.requireNfc(reportStrings, adapter);
    }

    private void openDiagnostics() {
        dismissError();
        screen = Screen.DIAGNOSTICS;
        // Preserve the failed operation report; opening diagnostics never repeats an NFC call.
        if (reportText.isEmpty()) runTask(() -> null, null);
        else render();
    }

    private void showErrorDialog() {
        Dialog dialog = watchDialog(errorTitle(), body -> {
            int reason;
            switch (uiError) {
                case NFC_UNAVAILABLE: reason = R.string.error_no_nfc; break;
                case OEM_UNAVAILABLE: reason = R.string.error_no_oem; break;
                case SAK_REQUIRES_RAW: reason = R.string.card_sak_requires_raw; break;
                case RECOVERY: reason = R.string.error_recovery; break;
                default: reason = R.string.error_generic;
            }
            addText(body, getString(reason), 14, Color.WHITE);
            if (!reportText.isEmpty()) button(body, getString(R.string.send_report), this::beginReportTransfer);
            if (uiError == WatchUiError.RECOVERY) button(body, getString(R.string.restore), () -> {
                dismissError(); stopEmulation();
            });
            button(body, getString(R.string.diagnostics), this::openDiagnostics);
            button(body, getString(R.string.back), this::dismissError);
        });
        errorDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (errorDialog == dialog) { errorDialog = null; uiError = null; message = ""; }
        });
        getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.REJECT);
    }

    private Dialog watchDialog(int titleId, java.util.function.Consumer<LinearLayout> controls) {
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        dialog.setTitle(getString(titleId));
        ScrollView errorScroll = new ScrollView(this);
        errorScroll.setFillViewport(true);
        boolean round = getResources().getConfiguration().isScreenRound();
        errorScroll.setPadding(dp(round ? 28 : 16), dp(round ? 28 : 16),
                dp(round ? 28 : 16), dp(round ? 32 : 20));
        errorScroll.setClipToPadding(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        errorScroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        TextView title = addText(body, getString(titleId), 18,
                titleId == R.string.setup_once || titleId == R.string.experimental_nfc ? ACCENT : ERROR);
        title.setPadding(0, 0, 0, 0);
        title.setIncludeFontPadding(false);
        title.setAccessibilityHeading(true);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        controls.accept(body);
        errorScroll.setOnGenericMotionListener((view, event) -> {
            if (event.getAction() != MotionEvent.ACTION_SCROLL) return false;
            float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (delta == 0) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta == 0) return false;
            errorScroll.scrollBy(0, Math.round(-delta * dp(36)));
            return true;
        });
        showFullscreen(dialog, errorScroll);
        errorScroll.requestFocus();
        return dialog;
    }

    private void showFullscreen(Dialog dialog, View body) {
        dialog.setContentView(body);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            dialog.getWindow().setLayout(-1, -1);
            WindowInsetsController insets = dialog.getWindow().getInsetsController();
            if (insets != null) insets.hide(WindowInsets.Type.systemBars());
        }
    }

    private int errorTitle() {
        if (uiError == WatchUiError.RECOVERY || errorOperation == Operation.RESTORE) return R.string.error_restore;
        if (errorOperation == Operation.START) return R.string.error_start;
        if (errorOperation == Operation.STOP) return R.string.error_stop;
        return R.string.error_action;
    }

    private void dismissError() {
        uiError = null;
        message = "";
        if (errorDialog != null) errorDialog.dismiss();
    }

    private boolean openSettings(String... actions) {
        for (String action : actions) {
            try {
                startActivity(new Intent(action));
                return true;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // Wear builds may expose only the main Settings screen.
            }
        }
        return false;
    }

    private void openSetupSettings(String section) {
        if (!openSettings(section, Settings.ACTION_SETTINGS)) {
            Toast.makeText(this, R.string.open_settings_manually, Toast.LENGTH_LONG).show();
        }
    }

    private void openNfcSettings() {
        boolean opened = openSettings(Settings.ACTION_NFC_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_SETTINGS);
        dismissError();
        if (!opened) navigate(Screen.SETUP);
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    private SavedCard findCard(String id) {
        if (id == null) return null;
        for (SavedCard card : CardStore.getCards(this)) if (card.id.equals(id)) return card;
        return null;
    }

    private SavedCard requireCard(String id) {
        SavedCard card = findCard(id);
        if (card == null) throw new IllegalStateException(reportStrings.getString(R.string.card_missing));
        return card;
    }

    private void navigate(Screen target) {
        if (busy) return;
        if (target == Screen.SETUP && screen != Screen.SETUP) setupParent = screen;
        if (screen == Screen.RECEIVE && target != Screen.RECEIVE) cancelReceive();
        if (screen == Screen.SEND_REPORT && target != Screen.SEND_REPORT) cancelReport();
        screen = target;
        message = "";
        render();
    }

    // Only an explicit Back from this list owns a Stop. Home, the IME and system
    // settings can all pause the Activity while a tile session is still running.
    private void exitCards() {
        long revision = startedHere;
        if (revision < 0 || revision != store.revision()) {
            finish();
            return;
        }
        runTask(() -> session.stopIfCurrent(revision, store.revision(), path -> {
            if (path.isRaw() && !resumed) {
                throw new IllegalStateException(reportStrings.getString(R.string.open_to_stop));
            }
            requireNfc();
        }) ? R.string.restored : null, this::finish, Operation.STOP);
    }

    private void navigateBack() {
        if (busy) {
            if (screen == Screen.CARDS && busyCardId != null) exitAfterToggle = true;
            return;
        }
        hideKeyboard();
        if (screen == Screen.CARDS) exitCards();
        else if (screen == Screen.SETUP) navigate(setupParent);
        else if (screen == Screen.LANGUAGE || screen == Screen.DIAGNOSTICS) navigate(Screen.SETTINGS);
        else navigate(Screen.CARDS);
    }

    private void renderReceive() {
        addText(getString(R.string.receive_cards), 18, Color.WHITE);
        addText(receiveMessage.isEmpty() ? getString(R.string.receive_stopped) : receiveMessage,
                14, Color.LTGRAY);
        addText(getString(R.string.receive_note), 12, Color.LTGRAY);
        if (receiveLink == null) button(getString(R.string.receive_retry), this::beginReceive);
        button(getString(R.string.cancel), () -> navigate(Screen.CARDS));
    }

    private void beginReceive() {
        if (busy || receiveLink != null) return;
        screen = Screen.RECEIVE;
        message = "";
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            receiveMessage = getString(R.string.receive_permission);
            render();
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, RECEIVE_PERMISSION);
            return;
        }
        startReceive();
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void startReceive() {
        try {
            android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
            android.bluetooth.BluetoothAdapter bluetooth = manager == null ? null : manager.getAdapter();
            if (bluetooth == null || !bluetooth.isEnabled()) {
                receiveMessage = getString(R.string.receive_bluetooth);
                render();
                return;
            }
            receiveMessage = getString(R.string.receive_wait);
            receiveLink = LocalWatchLink.receive(bluetooth, getApplicationContext(), new LocalWatchLink.Callback() {
                @Override public void complete(WatchCardPacket.Result result) {
                    WatchCardTileService.refresh(WatchActivity.this);
                    cancelReceive();
                    if (isDestroyed() || isFinishing()) return;
                    screen = Screen.CARDS;
                    message = getString(R.string.receive_done, result.added, result.skipped);
                    render();
                }
                @Override public void failed(boolean timeout) {
                    cancelReceive();
                    if (isDestroyed() || isFinishing()) return;
                    receiveMessage = getString(timeout ? R.string.receive_timeout : R.string.receive_failed);
                    render();
                }
            });
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            render();
        } catch (SecurityException failure) {
            receiveMessage = getString(R.string.receive_permission);
            render();
        }
    }

    private void cancelReceive() {
        if (receiveLink != null) {
            receiveLink.close();
            receiveLink = null;
            receiveMessage = getString(R.string.receive_stopped);
            if (!busy) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void renderReportTransfer() {
        addText(getString(R.string.send_report), 18, Color.WHITE);
        addText(transferMessage.isEmpty() ? getString(R.string.report_stopped) : transferMessage,
                14, Color.LTGRAY);
        addText(getString(R.string.report_privacy), 12, Color.LTGRAY);
        if (reportLink == null) button(getString(R.string.receive_retry), this::beginReportTransfer);
        button(getString(R.string.back), () -> navigate(Screen.DIAGNOSTICS));
    }

    private void beginReportTransfer() {
        if (busy || reportLink != null) return;
        dismissError();
        if (!reportPrepared) {
            prepareReport(this::offerPreparedReport);
            return;
        }
        offerPreparedReport();
    }

    private void offerPreparedReport() {
        // Preparation can finish after Home/ambient mode; never open a transfer in background.
        if (!resumed || isFinishing()) return;
        screen = Screen.SEND_REPORT;
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            transferMessage = getString(R.string.report_permission);
            render();
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REPORT_PERMISSION);
        } else startReportTransfer();
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void startReportTransfer() {
        try {
            android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
            android.bluetooth.BluetoothAdapter bluetooth = manager == null ? null : manager.getAdapter();
            if (bluetooth == null || !bluetooth.isEnabled()) {
                transferMessage = getString(R.string.receive_bluetooth);
                render(); return;
            }
            byte[] report = WatchReportPacket.encode(reportText);
            transferMessage = getString(R.string.report_wait);
            reportLink = WatchReportLink.offer(bluetooth, report, new WatchReportLink.Callback() {
                @Override public void complete(String ignored) {
                    cancelReport();
                    if (isDestroyed() || isFinishing()) return;
                    transferMessage = getString(R.string.report_done);
                    getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                    render();
                }
                @Override public void failed(boolean timeout) {
                    cancelReport();
                    if (isDestroyed() || isFinishing()) return;
                    transferMessage = getString(timeout ? R.string.report_timeout : R.string.report_failed);
                    render();
                }
            });
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (SecurityException failure) {
            transferMessage = getString(R.string.report_permission);
        } catch (java.io.IOException failure) {
            transferMessage = getString(R.string.report_limit);
        }
        render();
    }

    private void cancelReport() {
        if (reportLink == null) return;
        reportLink.close();
        reportLink = null;
        transferMessage = getString(R.string.report_stopped);
        if (!busy) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void offerNotifications() {
        if (!resumed || isFinishing() || adapter == null || pending == null || !pending.active
                || recovery || WatchSessionStore.awaitingStartupRestore(pending)
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                || getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == NOTIFICATION_PERMISSION) {
            Context app = getApplicationContext();
            WatchNfcRuntime.WORK.execute(() -> WatchNotification.sync(app));
        }
        if (requestCode == RECEIVE_PERMISSION && screen == Screen.RECEIVE) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startReceive();
            else { receiveMessage = getString(R.string.receive_permission); render(); }
        }
        if (requestCode == REPORT_PERMISSION && screen == Screen.SEND_REPORT) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startReportTransfer();
            else { transferMessage = getString(R.string.report_permission); render(); }
        }
    }

    /** A null result keeps the previous operation in the report. */
    private interface Job { Integer run() throws Exception; }

    private void runTask(Job job, Runnable success) {
        runTask(job, success, Operation.OTHER);
    }

    private void runTask(Job job, Runnable success, Operation requested) {
        if (busy) return;
        reportPrepared = false;
        if (requested != Operation.PREPARE_REPORT) diagnosticEvidence = "";
        String targetCardId = busyCardId;
        boolean hadRecovery = recovery;
        CardRow toggle = screen == Screen.CARDS
                && (requested == Operation.START || requested == Operation.STOP) ? cardRows.get(targetCardId) : null;
        inlineError = null;
        inlineCardId = null;
        busy = true;
        message = "";
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Runnable showProgress = () -> {
            if (toggle != null && toggle.face.isShown()) toggle.showProgress(requested);
        };
        if (toggle == null) {
            render();
        } else {
            if (inlineStatus != null) {
                content.removeView(inlineStatus);
                inlineStatus = null;
            }
            if (resultStatus != null) {
                content.removeView(resultStatus);
                resultStatus = null;
            }
            setCardActionsEnabled(false);
            handler.postDelayed(showProgress, CARD_PROGRESS_DELAY_MS);
        }
        WatchNfcRuntime.WORK.execute(() -> {
            long previousRevision = store.revision();
            Integer result = null;
            boolean completed = false;
            Throwable operationFailure = null;
            try { result = job.run(); completed = true; }
            catch (Throwable failure) {
                operationFailure = failure;
                evidence.append("\nOPERATION FAILURE\n").append(android.util.Log.getStackTraceString(failure));
            }
            if (store.revision() != previousRevision) {
                if (completed) WatchNfcRuntime.tilePreferences(this).edit().remove("error").apply();
                WatchNotification.sync(this);
                WatchCardTileService.refresh(this);
            }
            String reportResult = resultText(reportStrings, result, operationFailure);
            String report;
            try {
                report = buildReport(reportResult == null ? lastResult : reportResult);
                Files.write(new File(getFilesDir(), "nfc-diagnostics.txt").toPath(), report.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable failure) {
                report = "REPORT FAILURE\n" + android.util.Log.getStackTraceString(failure) + "\n" + evidence;
            }
            String finalResult = resultText(this, result, operationFailure);
            String finalReport = report;
            boolean succeeded = completed;
            Throwable finalFailure = operationFailure;
            runOnUiThread(() -> {
                handler.removeCallbacks(showProgress);
                if (isDestroyed()) return;
                if (toggle != null && cardRows.get(targetCardId) == toggle) {
                    toggle.hideProgress();
                    setCardActionsEnabled(true);
                }
                busy = false;
                busyCardId = null;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (finalResult != null) {
                    lastResult = reportResult;
                    message = succeeded && requested != Operation.OTHER ? "" : finalResult;
                }
                reportText = finalReport;
                reportPrepared = succeeded && requested == Operation.PREPARE_REPORT;
                if (!succeeded) {
                    boolean needsRecovery = finalFailure.getSuppressed().length > 0;
                    try {
                        WatchNfcSession.Pending current = store.load();
                        needsRecovery |= current != null && (!current.active
                                || !Build.FINGERPRINT.equals(current.firmware)
                                || requested == Operation.STOP || requested == Operation.RESTORE);
                    } catch (Exception ignored) { needsRecovery = true; }
                    showFailure(finalFailure, needsRecovery, requested, targetCardId);
                }
                boolean exiting = exitAfterToggle && succeeded;
                exitAfterToggle = false;
                if (exiting) {
                    exitCards();
                    return;
                }
                if (succeeded && success != null) success.run();
                if (isFinishing()) return;
                if (succeeded && screen == Screen.CARDS && finalResult != null) {
                    getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                }
                render(succeeded && toggle != null && cardRows.get(targetCardId) == toggle && !hadRecovery && !busy);
                if (succeeded && requested == Operation.START && finalResult != null) offerNotifications();
                if (!permissionPromptShown && !hasPermission() && screen == Screen.CARDS
                        && uiError == null) showSetupPrompt();
            });
        });
    }

    private void showFailure(Throwable failure, boolean needsRecovery, Operation requested, String cardId) {
        WatchUiError kind = WatchUiError.from(failure, needsRecovery, hasPermission());
        if (kind == WatchUiError.PERMISSION || kind == WatchUiError.NFC_OFF) {
            inlineError = kind;
            inlineCardId = cardId;
            uiError = null;
            message = "";
        } else {
            uiError = kind;
            errorOperation = requested;
        }
    }

    private String buildReport(String result) {
        StringBuilder output = new StringBuilder("EMULA WEAR\n").append(Instant.now()).append('\n')
                .append(BuildConfig.APPLICATION_ID).append(' ').append(BuildConfig.VERSION_NAME)
                .append("\nManufacturer: ").append(Build.MANUFACTURER)
                .append("\nModel: ").append(Build.MODEL)
                .append("\nDevice: ").append(Build.DEVICE)
                .append("\nAndroid: ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT)
                .append("\nFingerprint: ").append(Build.FINGERPRINT)
                .append("\nSecurity patch: ").append(Build.VERSION.SECURITY_PATCH)
                .append("\nActivation scope: Android 15+ watches; no model restriction")
                .append("\nWRITE_SECURE_SETTINGS: ").append(hasPermission())
                .append("\nNFC adapter: ").append(adapter != null).append('\n').append(adapterEvidence)
                .append("\nNFC enabled: ").append(adapter != null && adapter.isEnabled())
                .append("\nForce raw mode: ").append(WatchNfcRuntime.isRawModeForced(this))
                .append("\nExperimental raw consent for current firmware: ")
                .append(WatchNfcRuntime.isGalaxyWatch7() ? "not required for Watch7" : String.valueOf(hasRawConsent()))
                .append("\nRaw NCI API: ").append(LegacyNfcDiagnostics.isRawNciApiAvailable(this))
                .append("\nPolling method (foreground): ").append(LegacyNfcController.pollingMethod(this))
                .append("\nPolling method (background): ").append(LegacyNfcController.pollingMethod(getApplicationContext()))
                .append("\nAvailable activation path: ").append(activationPath())
                .append("\n\n").append(OemNfcController.inspectCapabilities(this).format(true));
        for (String feature : new String[] {"android.hardware.type.watch", "android.hardware.nfc",
                "android.hardware.nfc.hce", "android.hardware.nfc.hcef", "android.hardware.nfc.ese"}) {
            output.append('\n').append(feature).append(": ").append(getPackageManager().hasSystemFeature(feature));
        }
        try {
            WatchNfcSession.Pending current = store.load();
            output.append("\nPending restore: ").append(current != null);
            if (current != null) output.append("\nPath: ").append(current.path)
                    .append("\nConfigured: ").append(current.active)
                    .append("\nSaved firmware: ").append(current.firmware)
                    .append("\nOriginal snapshot: ").append(current.snapshot);
            if (current != null && current.active) output.append("\nExternal reader observation: not recorded");
        } catch (Exception failure) { output.append("\nPending state failure: ").append(failure); }
        String resume = WatchNfcRuntime.lastResume;
        if (!resume.isEmpty()) output.append("\n\nLAST SAMSUNG OEM RESUME\n").append(resume);
        String tileOperation = WatchNfcRuntime.tilePreferences(this).getString("lastOperation", "");
        if (!tileOperation.isEmpty()) output.append("\n\nLAST TILE OR NOTIFICATION OPERATION\n").append(tileOperation);
        return output.append("\n\nRESULT\n").append(result)
                .append("\n\nOPERATIONS\n").append(evidence)
                .append("\n\nREPORT DIAGNOSTIC\n").append(diagnosticEvidence.isEmpty()
                        ? "Not prepared yet" : diagnosticEvidence)
                .append("\n\nADB permission:\n")
                .append(getString(R.string.grant_command, BuildConfig.APPLICATION_ID)).toString();
    }

    // The full surface remains the input target, including the persistent label.
    private View editorField(int labelId, View control) {
        FrameLayout box = new FrameLayout(this);
        TextView label = new TextView(this);
        label.setText(labelId);
        label.setTextSize(11);
        label.setTextColor(0xFFB7C9E1);
        label.setGravity(Gravity.CENTER);
        label.setLabelFor(control.getId());
        label.setPadding(0, dp(5), 0, 0);
        int caption = label.getLineHeight() + dp(5);
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(20));
        fill.setColor(0xFF22262E);
        control.setBackground(ripple(fill));
        control.setPadding(dp(8), caption, dp(8), dp(5));
        control.setMinimumHeight(Math.max(dp(48), caption + dp(29)));
        box.addView(control, new FrameLayout.LayoutParams(-1, -2));
        box.addView(label, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        return box;
    }

    private EditText input(int id, String value) {
        boolean hex = id != R.id.card_name_input;
        EditText field = new EditText(this);
        field.setId(id);
        field.setGravity(Gravity.CENTER);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(Color.LTGRAY);
        field.setTextSize(id == R.id.card_uid_input ? 14 : 16);
        field.setSingleLine(true);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (hex ? InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS : InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | (hex ? EditorInfo.IME_FLAG_FORCE_ASCII : 0));
        if (hex) field.setTypeface(Typeface.MONOSPACE);
        if (id == R.id.card_uid_input) {
            WatchUidInput.attach(field);
            field.setHorizontallyScrolling(false);
            field.setMaxLines(UidCodec.MAX_UID_LENGTH);
            field.setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED);
        } else if (id == R.id.card_sak_input) {
            InputFilter hexOnly = (text, start, end, dest, left, right) ->
                    text.subSequence(start, end).toString().matches("[0-9A-F]*") ? null : dest.subSequence(left, right);
            field.setFilters(new InputFilter[] { new InputFilter.AllCaps(), hexOnly, new InputFilter.LengthFilter(2) });
        } else {
            field.setFilters(new InputFilter[] { new InputFilter.LengthFilter(40) });
        }
        field.setText(value);
        field.setEnabled(!busy);
        return field;
    }

    private interface OnText { void changed(String value); }
    private static TextWatcher watcher(OnText change) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { change.changed(s.toString()); }
            @Override public void afterTextChanged(Editable text) {}
        };
    }

    private TextView addText(String value, int size, int color) {
        return addText(content, value, size, color);
    }

    private TextView addText(LinearLayout parent, String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(6), 0, dp(6));
        parent.addView(text, new LinearLayout.LayoutParams(-1, -2));
        return text;
    }

    private Button button(String label, Runnable action) {
        return button(content, label, action);
    }

    private Button button(LinearLayout parent, String label, Runnable action) {
        Button button = makeButton(label, action);
        parent.addView(button, buttonLayout());
        return button;
    }

    private LinearLayout.LayoutParams buttonLayout() {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(4);
        layout.bottomMargin = dp(4);
        return layout;
    }

    private Button makeButton(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xFF1E2939);
        shape.setCornerRadius(dp(28));
        button.setBackground(ripple(shape));
        button.setEnabled(!busy);
        button.setAlpha(busy ? 0.45f : 1f);
        button.setOnClickListener(view -> { if (!busy) action.run(); });
        return button;
    }

    private static RippleDrawable ripple(GradientDrawable shape) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static String resultText(Context strings, Integer result, Throwable failure) {
        if (failure == null) return result == null ? null : strings.getString(result);
        String text = strings.getString(R.string.error, describe(failure));
        return failure.getSuppressed().length == 0 ? text : text + "\n" + strings.getString(R.string.recovery);
    }

    private static String describe(Throwable failure) {
        return failure.getMessage() == null ? failure.toString() : failure.getMessage();
    }
}
