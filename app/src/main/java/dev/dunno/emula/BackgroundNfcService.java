package dev.dunno.emula;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** User-started NFC interaction. Kept foreground only while work/activation/recovery remains. */
public final class BackgroundNfcService extends Service {
    private static final String CHANNEL = "nfc_control";
    private static final String ERRORS = "nfc_errors";
    private static final int ONGOING = 201;
    private static final int FAILURE = 202;
    private static final int RECOVERY = 203;
    private String recoveryDetail;
    private boolean recoveryPosted;
    private PhoneNfcRuntime runtime;
    private boolean ready;
    private boolean promoted;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Separate handler so coalescing notification updates cannot cancel keyguard checks.
    private final Handler updates = new Handler(Looper.getMainLooper());
    private final Runnable working = () -> {
        if (ready && runtime.isBusy()) {
            notifyIfAllowed(ONGOING, statusNotification(NfcNotificationState.SWITCHING, null));
        }
    };
    private final Runnable reconcile = this::syncLockCard;
    // USER_PRESENT can be delayed or absent after biometric unlock. While the
    // screen is on and the pass is active, check keyguard only (no NFC reads).
    private final Runnable watchUnlock = new Runnable() {
        @Override public void run() {
            if (!ready || runtime.session.lockCard() == null || !runtime.activeOrRecovery()
                    || !getSystemService(PowerManager.class).isInteractive()) return;
            syncLockCard();
            if (locked()) main.postDelayed(this, 350);
        }
    };
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (runtime.session.lockCard() == null) return;
            // Screen broadcasts can precede the keyguard transition.
            main.removeCallbacks(reconcile);
            syncLockCard();
            main.postDelayed(reconcile, 300);
            main.postDelayed(reconcile, 1500);
            main.removeCallbacks(watchUnlock);
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) main.postDelayed(watchUnlock, 350);
        }
    };

    private boolean locked() {
        return getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    void syncLockCard() {
        if (!ready || runtime.isBusy() || runtime.readerBusy() || runtime.session.lockCard() == null) return;
        if (locked() == runtime.activeOrRecovery()) return;
        runtime.submit(true, state -> {
            // Sample again on the NFC worker so stale broadcasts never toggle a card.
            boolean keyguard = locked();
            AppLog.info("Auto NFC keyguard=" + keyguard + " activeOrRecovery=" + runtime.activeOrRecovery());
            state.syncLockCard(keyguard);
            return null;
        }, (ignored, failure) -> {
            if (failure != null) showFailure(failure, runtime.session.lockCard() == null);
            else getSystemService(NotificationManager.class).cancel(FAILURE);
        });
    }

    static Intent wakeIntent(Context context) {
        return QuickAccess.authorize(context, new Intent(context, BackgroundNfcService.class)
                .setAction(QuickAccess.action(context, "NFC_WAKE")));
    }

    static Intent command(Context context, String cardId, boolean stop) {
        Intent intent = cardId == null ? QuickAccess.tileIntent(context, false)
                : QuickAccess.cardIntent(context, cardId);
        intent.setClass(context, BackgroundNfcService.class);
        if (stop) intent.setAction(QuickAccess.action(context, "STOP_CARD")).setData(null);
        return intent;
    }

    private boolean watchingScreen;

    private void watchScreen(boolean enabled) {
        if (watchingScreen == enabled) return;
        if (enabled) {
            IntentFilter events = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            events.addAction(Intent.ACTION_SCREEN_ON);
            events.addAction(Intent.ACTION_USER_PRESENT);
            registerReceiver(screen, events, RECEIVER_NOT_EXPORTED);
        } else unregisterReceiver(screen);
        watchingScreen = enabled;
    }

    @Override public void onCreate() {
        super.onCreate();
        runtime = PhoneNfcRuntime.get(this);
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                getString(R.string.background_channel), NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(ERRORS,
                getString(R.string.nfc_error_channel), NotificationManager.IMPORTANCE_HIGH));
        promote();
    }

    private boolean promote() {
        try {
            startForeground(ONGOING, statusNotification(NfcNotificationState.SWITCHING, null),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            promoted = true;
            return true;
        } catch (RuntimeException failure) {
            runtime.serviceFailed(failure);
            QuickActionFeedback.show(this, PhoneNfcRuntime.message(this, failure), true);
            stopSelf();
            return false;
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A new user command may arrive between idle stopSelf() and onDestroy().
        if (!promoted && !promote()) return START_NOT_STICKY;
        if (intent == null || !QuickAccess.trusted(this, intent)) {
            if (!runtime.activeOrRecovery() && !runtime.isBusy() && runtime.session.lockCard() == null) stopSelf();
            return START_NOT_STICKY;
        }
        ready = false;
        QuickActionFeedback.cancelToast();
        runtime.serviceReady(this);
        String action = intent.getAction();
        if (QuickAccess.action(this, "RETRY_RESTORE").equals(action)) {
            if (!runtime.isBusy()) {
                runtime.submit(true, PhoneNfcSession::retryRestore, this::finishedIfChanged);
            }
        } else if (QuickAccess.action(this, "STOP_AUTO").equals(action)) {
            String id = intent.getIdentifier();
            runtime.submit(true, state -> state.stopAuto(id), this::finishedIfChanged);
        } else if (QuickAccess.action(this, "STOP_CARD").equals(action)) {
            String token = intent.getIdentifier();
            runtime.submit(true, state -> {
                if (token != null) return state.stopTimed(token);
                if (state.lockCard() != null) return false;
                state.change(null, false);
                return true;
            }, this::finishedIfChanged);
        } else if (QuickAccess.action(this, "TOGGLE_CARD").equals(action)) {
            String id = QuickAccess.cardId(this, intent);
            if (id == null) finished(null, new PhoneNfcSession.Failure(PhoneNfcSession.Reason.MISSING));
            else runtime.toggle(id, this::finished);
        } else if (QuickAccess.action(this, "TOGGLE_LAST_CARD").equals(action)) {
            runtime.toggle(null, this::finished);
        }
        ready = true;
        runtime.refresh();
        return START_NOT_STICKY;
    }

    void reportFailure(Throwable failure) { showFailure(failure, false); }

    private void showFailure(Throwable failure, boolean autoStopped) {
        String message = PhoneNfcRuntime.message(this, failure);
        QuickActionFeedback.show(this, message, true);
        if (runtime.session.backend.activeId() == null && runtime.session.backend.recoveryPending()) {
            recoveryDetail = message;
            recoveryPosted = false;
        } else {
            int title = autoStopped ? R.string.nfc_auto_error : R.string.nfc_status_error;
            notifyIfAllowed(FAILURE, errorNotification(title, message, false));
        }
    }

    private void finishedIfChanged(Boolean changed, Throwable failure) {
        if (failure != null || Boolean.TRUE.equals(changed)) finished(null, failure);
    }

    private void finished(Void ignored, Throwable failure) {
        if (failure != null) {
            showFailure(failure, false);
        } else {
            getSystemService(NotificationManager.class).cancel(FAILURE);
            // A burst is still serialized; report the final state instead of queuing
            // obsolete success messages for each intermediate operation.
            if (runtime.isBusy()) return;
            SavedCard active = QuickCardPolicy.find(CardStore.getCards(this), CardSession.getActiveCardId());
            QuickActionFeedback.show(this, active == null ? getString(R.string.standard_nfc_restored)
                    : getString(R.string.card_active, active.name), false);
        }
    }

    void renderState() {
        if (!ready) return;
        updates.removeCallbacksAndMessages(null);
        // Keep the last Stop action for short operations and bursts.
        if (runtime.isBusy()) {
            updates.postDelayed(working, 300);
            return;
        }
        SavedCard automatic = runtime.session.lockCard();
        watchScreen(automatic != null);
        main.removeCallbacks(watchUnlock);
        if (automatic != null && runtime.activeOrRecovery()
                && getSystemService(PowerManager.class).isInteractive()) {
            main.postDelayed(watchUnlock, 350);
        }
        if (automatic != null && locked() != runtime.activeOrRecovery()) {
            main.post(reconcile);
        }
        String activeId = runtime.session.backend.activeId();
        NfcNotificationState state = NfcNotificationState.resolve(false, automatic != null,
                activeId != null, runtime.session.backend.recoveryPending());
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (state == NfcNotificationState.RECOVERY) {
            if (!recoveryPosted) {
                manager.cancel(FAILURE);
                String warning = getString(R.string.background_recovery);
                String detail = recoveryDetail == null ? warning
                        : getString(R.string.nfc_recovery_detail, warning, recoveryDetail);
                recoveryPosted = notifyIfAllowed(RECOVERY, errorNotification(R.string.nfc_status_recovery, detail, true));
            }
        } else {
            manager.cancel(RECOVERY);
            recoveryPosted = false;
            recoveryDetail = null;
        }
        if (state == NfcNotificationState.IDLE) {
            ready = false;
            promoted = false;
            runtime.serviceGone(this);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        SavedCard card = activeId == null ? automatic : QuickCardPolicy.find(CardStore.getCards(this), activeId);
        Notification current = statusNotification(state, card);
        notifyIfAllowed(ONGOING, current);
        String autoId = runtime.session.autoSessionId();
        String retryId = runtime.session.backend.pendingUidRetryId();
        if (autoId != null || retryId != null) {
            updates.postDelayed(() -> verifySessionAction(autoId, retryId, current, true), 1500);
        }
    }

    private void verifySessionAction(String autoId, String retryId, Notification expected, boolean retry) {
        if (!ready || runtime.isBusy() || !java.util.Objects.equals(autoId, runtime.session.autoSessionId())
                || !java.util.Objects.equals(retryId, runtime.session.backend.pendingUidRetryId())
                || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        for (var entry : getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (entry.getId() != ONGOING) continue;
            Notification posted = entry.getNotification();
            Notification.Action[] actions = posted.actions;
            if (actions != null && actions.length == 1
                    && expected.actions[0].actionIntent.equals(actions[0].actionIntent)
                    && android.text.TextUtils.equals(expected.extras.getCharSequence(Notification.EXTRA_TITLE),
                            posted.extras.getCharSequence(Notification.EXTRA_TITLE))) return;
            // Only refresh a stale foreground notification. Never recreate a dismissed one.
            notifyIfAllowed(ONGOING, expected);
            if (retry) updates.postDelayed(() -> verifySessionAction(autoId, retryId, expected, false), 3000);
            return;
        }
    }

    private boolean notifyIfAllowed(int id, Notification notification) {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager.class).notify(id, notification);
            return true;
        }
        return false;
    }

    private Notification.Builder base(String channel, int title, String message) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return new Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_card_24).setContentTitle(getString(title))
                .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
                .setContentIntent(QuickAccess.pending(this, open, 201))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true);
    }

    private Notification statusNotification(NfcNotificationState state, SavedCard card) {
        String name = card == null ? getString(R.string.nfc_pass_unknown) : card.name;
        int title = switch (state) {
            case AUTO_PASS -> R.string.nfc_status_active;
            case MANUAL_PASS -> R.string.nfc_status_pass;
            case AUTO_STANDARD -> R.string.nfc_status_standard;
            case RECOVERY -> R.string.nfc_status_recovery;
            default -> R.string.nfc_status_working;
        };
        String message = switch (state) {
            case AUTO_PASS, MANUAL_PASS -> name;
            case AUTO_STANDARD -> getString(R.string.nfc_auto_waiting, name);
            case RECOVERY -> getString(R.string.background_recovery);
            default -> getString(R.string.background_working);
        };
        PhoneAutoStop.Alarm alarm = state == NfcNotificationState.MANUAL_PASS
                ? runtime.session.autoStop.pending() : null;
        if (alarm != null && runtime.session.autoStop.due(alarm.id())) {
            message = getString(R.string.auto_stop_open);
        }
        Notification.Builder builder = base(CHANNEL, title, message)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE);
        if (state == NfcNotificationState.RECOVERY) {
            builder.addAction(retryAction());
        } else if (state != NfcNotificationState.SWITCHING) {
            if (alarm != null) {
                long remaining = alarm.atElapsed() - android.os.SystemClock.elapsedRealtime();
                if (remaining > 0) builder.setWhen(System.currentTimeMillis() + remaining)
                        .setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true);
            }
            String retryId = runtime.session.backend.pendingUidRetryId();
            PendingIntent stop;
            if (state == NfcNotificationState.AUTO_PASS || state == NfcNotificationState.AUTO_STANDARD) {
                Intent stopAuto = QuickAccess.authorize(this, new Intent(this, BackgroundNfcService.class)
                        .setAction(QuickAccess.action(this, "STOP_AUTO"))
                        .setIdentifier(runtime.session.autoSessionId()));
                stop = PendingIntent.getForegroundService(this, 202, stopAuto,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            } else if (alarm != null && (runtime.session.autoStop.due(alarm.id()) || retryId != null
                    || runtime.session.backend.stopNeedsScreen())) {
                stop = QuickAccess.pending(this, TimedCardActivity.restore(this, alarm.id()), 205);
            } else if (retryId != null) {
                stop = uidRetryStop(retryId);
            } else {
                stop = PendingIntent.getForegroundService(this, 202, command(this, null, true)
                        .setIdentifier(alarm == null ? null : alarm.id()),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
            int label = state == NfcNotificationState.MANUAL_PASS ? R.string.background_stop : R.string.nfc_auto_stop;
            builder.addAction(new Notification.Action.Builder(null, getString(label), stop).build());
        }
        return builder.build();
    }

    private PendingIntent uidRetryStop(String retryId) {
        Intent stop = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .setAction(QuickAccess.action(this, "STOP_UID_RETRY")).setIdentifier(retryId);
        return QuickAccess.pending(this, QuickAccess.authorize(this, stop), 203);
    }

    private Notification.Action retryAction() {
        String retryId = runtime.session.backend.pendingUidRetryId();
        if (retryId != null) {
            return new Notification.Action.Builder(null, getString(R.string.nfc_retry), uidRetryStop(retryId)).build();
        }
        if (runtime.session.backend.stopNeedsScreen()) {
            Intent open = QuickAccess.authorize(this, new Intent(this, MainActivity.class)
                    .setAction(QuickAccess.action(this, "RETRY_RESTORE"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            return new Notification.Action.Builder(null, getString(R.string.nfc_retry),
                    QuickAccess.pending(this, open, 201)).build();
        }
        Intent retry = QuickAccess.authorize(this, new Intent(this, BackgroundNfcService.class)
                .setAction(QuickAccess.action(this, "RETRY_RESTORE")));
        PendingIntent pending = PendingIntent.getForegroundService(this, RECOVERY, retry,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(null, getString(R.string.nfc_retry), pending).build();
    }

    private Notification errorNotification(int title, String message, boolean retry) {
        Intent diagnostics = QuickAccess.authorize(this, new Intent(this, MainActivity.class)
                .setAction(QuickAccess.action(this, "NFC_DIAGNOSTICS"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        PendingIntent open = QuickAccess.pending(this, diagnostics, 204);
        Notification.Builder builder = base(ERRORS, title, message)
                .setCategory(Notification.CATEGORY_ERROR).setContentIntent(open)
                .setOngoing(retry).setAutoCancel(!retry);
        if (retry) builder.addAction(retryAction());
        return builder.addAction(new Notification.Action.Builder(null,
                getString(R.string.nfc_diagnostics_action), open).build()).build();
    }

    @Override public void onDestroy() {
        ready = false;
        updates.removeCallbacksAndMessages(null);
        main.removeCallbacks(reconcile);
        main.removeCallbacks(watchUnlock);
        watchScreen(false);
        runtime.serviceGone(this);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
