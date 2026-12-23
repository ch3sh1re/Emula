package dev.dunno.emula;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Window;
import android.widget.Button;
import android.widget.Chronometer;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

/** User-launched foreground for timed quick actions whose NFC path needs a focused Activity. */
public final class TimedCardActivity extends Activity {
    private static final String CARD = "card";
    private static final String OWNER = "timer";
    private PhoneNfcRuntime runtime;
    private String token;
    private boolean started;
    private boolean stopRequested;
    private boolean stopping;
    private boolean failed;
    private TextView status;
    private Chronometer clock;
    private Button stop;
    private final Runnable changed = this::render;

    static boolean useWindow(Context context, PhoneNfcSession.Reason reason) {
        return reason == PhoneNfcSession.Reason.FOREGROUND_REQUIRED
                && PhoneStopAlarm.configuredSeconds(context) > 0;
    }

    static Intent launch(Context context, String cardId) {
        return new Intent(context, TimedCardActivity.class).putExtra(CARD, cardId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
    }

    static Intent restore(Context context, String token) {
        return launch(context, null).setIdentifier(token);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        runtime = PhoneNfcRuntime.get(this);
        if (saved != null) {
            // Recreation or process death must never replay a toggle.
            started = true;
            token = saved.getString(OWNER);
            if (token == null) { finish(); return; }
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setFinishOnTouchOutside(false);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        LinearLayout panel = AppDialogs.panel(this, R.string.app_name);
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(17);
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setText(R.string.background_working);
        panel.addView(status);
        clock = new Chronometer(this);
        clock.setTextSize(32);
        clock.setTextColor(Color.WHITE);
        clock.setGravity(Gravity.CENTER);
        clock.setCountDown(true);
        clock.setOnChronometerTickListener(view -> {
            if (SystemClock.elapsedRealtime() >= view.getBase()) view.stop();
        });
        clock.setVisibility(android.view.View.GONE);
        panel.addView(clock);
        LinearLayout actions = AppDialogs.actionRow(this);
        stop = AppDialogs.action(this, R.string.background_stop);
        stop.setEnabled(false);
        stop.setOnClickListener(v -> stopNow());
        actions.addView(stop);
        panel.addView(actions);
        setContentView(panel);
        getWindow().setLayout(Math.min(AppDialogs.dp(this, 340),
                getWindowManager().getCurrentWindowMetrics().getBounds().width() - AppDialogs.dp(this, 40)),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::stopNow);
        runtime.addListener(changed);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (isFinishing()) return;
        if (!focused) {
            runtime.pollingUi.focus(this, false);
            return;
        }
        runtime.pollingUi.attach(this);
        runtime.pollingUi.resume(this);
        runtime.pollingUi.focus(this, true);
        if (started) {
            render();
            if (!failed && token != null && runtime.session.autoStop.due(token)) runtime.autoStop(token, null);
            else runtime.updateListen();
            return;
        }
        started = true;
        token = getIntent().getIdentifier();
        if (token != null) {
            stopNow();
            return;
        }
        String id = getIntent().getStringExtra(CARD);
        PhoneNfcSession.Reason problem = runtime.quickProblem(id);
        if (problem != null) {
            // Permission and consent remain in the normal authenticated UI.
            if (problem == PhoneNfcSession.Reason.BUSY || problem == PhoneNfcSession.Reason.LOCKED) {
                QuickActionFeedback.show(this, PhoneNfcRuntime.message(this,
                        new PhoneNfcSession.Failure(problem)), true);
            } else {
                startActivity(id == null ? QuickAccess.tileIntent(this, false) : QuickAccess.cardIntent(this, id));
            }
            finish();
            return;
        }
        runtime.toggle(id, (ignored, failure) -> {
            if (failure != null) {
                QuickActionFeedback.show(this, PhoneNfcRuntime.message(this, failure), true);
                finish();
                return;
            }
            PhoneAutoStop.Alarm alarm = runtime.session.autoStop.pending();
            if (alarm == null) { finish(); return; }
            token = alarm.id();
            if (stopRequested) stopNow();
            else render();
        });
    }

    private void render() {
        if (stopping || failed || token == null || isFinishing() || isDestroyed()) return;
        PhoneAutoStop.Alarm alarm = runtime.session.autoStop.pending();
        if (alarm == null || !token.equals(alarm.id())) {
            // The worker retires the alarm before starting the restore. Keep focus until it returns.
            if (!runtime.isBusy()) finish();
            return;
        }
        SavedCard card = QuickCardPolicy.find(runtime.session.backend.cards(), runtime.session.backend.activeId());
        boolean due = alarm.atElapsed() <= SystemClock.elapsedRealtime();
        stop.setEnabled(!runtime.isBusy() && !due);
        if (due || card == null) {
            status.setText(R.string.progress_restore_standard_nfc);
            clock.stop();
            clock.setVisibility(android.view.View.GONE);
        } else {
            status.setText(getString(R.string.card_active, card.name));
            clock.setBase(alarm.atElapsed());
            clock.setVisibility(android.view.View.VISIBLE);
            clock.start();
        }
    }

    private void stopNow() {
        if (failed) { finish(); return; }
        if (stopping) return;
        if (token == null) { stopRequested = true; return; }
        String requested = token;
        stopping = true;
        stop.setEnabled(false);
        clock.stop();
        clock.setVisibility(android.view.View.GONE);
        status.setText(R.string.progress_restore_standard_nfc);
        runtime.submit(true, session -> session.stopTimed(requested), (stopped, failure) -> {
            stopping = false;
            if (failure == null) finish();
            else if (!showStopFailure(requested, failure)) {
                QuickActionFeedback.show(this, PhoneNfcRuntime.message(this, failure), true);
                finish();
            }
        });
    }

    boolean showStopFailure(String requested, Throwable failure) {
        if (!requested.equals(token) || isFinishing() || isDestroyed() || !hasWindowFocus()) return false;
        failed = true;
        clock.stop();
        clock.setVisibility(android.view.View.GONE);
        status.setMaxLines(6);
        status.setTextColor(AppDialogs.ERROR);
        status.setText(PhoneNfcRuntime.message(this, failure));
        stop.setText(R.string.action_close);
        stop.setEnabled(true);
        return true;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(OWNER, token);
    }

    @Override protected void onPause() {
        runtime.pauseUi(this);
        runtime.pollingUi.detach(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        runtime.removeListener(changed);
        if (clock != null) clock.stop();
        super.onDestroy();
    }
}
