package dev.dunno.emula;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import java.util.List;

/** System UI may launch the resolved component without retaining the query action. */
public final class CardTilePreferencesActivity extends Activity {
    private static final String SEARCH = "quick.search";
    private String search = "";
    private boolean shown;
    private boolean resumed;
    private boolean unlocking;
    private Runnable detachKeyboard;
    private ValueAnimator fadeIn;

    static Intent chooseIntent(Context context, boolean activate) {
        Intent intent = new Intent(context, CardTilePreferencesActivity.class)
                .setAction(QuickAccess.action(context, activate ? "CHOOSE_AND_TOGGLE_TILE_CARD" : "CHOOSE_TILE_CARD"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        return QuickAccess.authorize(context, intent);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setFinishOnTouchOutside(true);
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0, Color.TRANSPARENT);
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0, Color.TRANSPARENT);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::closeOverlay);
        if (state != null) search = state.getString(SEARCH, "");
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (keyguard == null || !keyguard.isKeyguardLocked()) showChooser(state == null);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        search = "";
        shown = false;
        cancelFadeIn();
        detachKeyboard();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (shown || isFinishing() || isDestroyed()) return;
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        boolean locked = keyguard != null && keyguard.isKeyguardLocked();
        if (locked) {
            if (unlocking) return;
            unlocking = true;
            keyguard.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override public void onDismissSucceeded() {
                    unlocking = false;
                    if (resumed) showChooser(true);
                }

                @Override public void onDismissCancelled() {
                    unlocking = false;
                    closeOverlay();
                }

                @Override public void onDismissError() {
                    unlocking = false;
                    closeOverlay();
                }
            });
            return;
        }
        unlocking = false;
        showChooser(true);
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
        if (!isChangingConfigurations() && !unlocking && !isFinishing()) closeOverlay();
        super.onStop();
    }

    private void showChooser(boolean animate) {
        if (shown || isFinishing() || isDestroyed()) return;
        List<SavedCard> cards = CardStore.getCards(this);
        if (cards.isEmpty()) {
            Toast.makeText(this, R.string.quick_add_card_first, Toast.LENGTH_SHORT).show();
            closeOverlay();
            return;
        }
        SavedCard current = QuickCardPolicy.tileCard(cards,
                CardSession.getActiveCardId(), QuickAccess.tileCardId(this));
        detachKeyboard();
        detachKeyboard = TileCardChooser.attach(this, cards, current == null ? null : current.id,
                search, value -> search = value, this::saveSelection, this::closeOverlay);
        shown = true;
        if (animate) playFadeIn();
    }

    private void saveSelection(SavedCard chosen) {
        if (isFinishing() || isDestroyed()) return;
        SavedCard selected = QuickCardPolicy.find(CardStore.getCards(this), chosen.id);
        if (selected == null) {
            Toast.makeText(this, R.string.quick_card_removed, Toast.LENGTH_SHORT).show();
            closeOverlay();
            return;
        }
        QuickAccess.selectForTile(this, selected);
        CardTileService.refreshListening();
        if (shouldActivate()) {
            activateSelected(selected);
        } else {
            Toast.makeText(this, R.string.quick_tile_card_saved, Toast.LENGTH_SHORT).show();
        }
        closeOverlay();
    }

    private boolean shouldActivate() {
        Intent intent = getIntent();
        return intent != null
                && QuickAccess.action(this, "CHOOSE_AND_TOGGLE_TILE_CARD").equals(intent.getAction())
                && QuickAccess.trusted(this, intent);
    }

    private void activateSelected(SavedCard selected) {
        PhoneNfcRuntime runtime = PhoneNfcRuntime.get(this);
        PhoneNfcSession.Reason reason = runtime.quickProblem(selected.id);
        if (reason == PhoneNfcSession.Reason.BUSY) {
            Toast.makeText(this, R.string.background_busy, Toast.LENGTH_SHORT).show();
        } else if (TimedCardActivity.useWindow(this, reason)) {
            startActivity(TimedCardActivity.launch(this, selected.id));
        } else if (reason != null) {
            startActivity(QuickAccess.cardIntent(this, selected.id));
        } else {
            try {
                startForegroundService(BackgroundNfcService.command(this, selected.id, false));
            } catch (RuntimeException failure) {
                startActivity(QuickAccess.cardIntent(this, selected.id));
            }
        }
    }

    private void playFadeIn() {
        cancelFadeIn();
        View content = findViewById(android.R.id.content);
        Window window = getWindow();
        if (content == null || window == null) return;
        WindowManager.LayoutParams initial = window.getAttributes();
        float targetDim = initial.dimAmount;
        content.setAlpha(0f);
        initial.dimAmount = 0f;
        window.setAttributes(initial);
        fadeIn = ValueAnimator.ofFloat(0f, 1f);
        fadeIn.setStartDelay(60L);
        fadeIn.setDuration(160L);
        fadeIn.setInterpolator(new DecelerateInterpolator());
        fadeIn.addUpdateListener(animator -> {
            if (isFinishing() || isDestroyed()) return;
            float fraction = (float) animator.getAnimatedValue();
            content.setAlpha(fraction);
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = targetDim * fraction;
            window.setAttributes(params);
        });
        fadeIn.start();
    }

    private void cancelFadeIn() {
        if (fadeIn != null) {
            fadeIn.cancel();
            fadeIn = null;
        }
    }

    private void detachKeyboard() {
        if (detachKeyboard != null) {
            detachKeyboard.run();
            detachKeyboard = null;
        }
    }

    private void closeOverlay() {
        cancelFadeIn();
        detachKeyboard();
        finishAndRemoveTask();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(SEARCH, search);
    }

    @Override protected void onDestroy() {
        cancelFadeIn();
        detachKeyboard();
        super.onDestroy();
    }
}
