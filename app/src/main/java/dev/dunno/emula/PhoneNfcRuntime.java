package dev.dunno.emula;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** One process-wide queue for NFC, diagnostics, and card mutations; never owned by a screen. */
final class PhoneNfcRuntime {
    interface Work<T> { T run(PhoneNfcSession session) throws Exception; }
    interface Completion<T> { void complete(T value, Throwable failure); }

    private static PhoneNfcRuntime instance;
    final Context context;
    final PhoneNfcSession session;
    final PocoTmsController pocoTms;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Job<?>> queue = new ArrayDeque<>();
    private final Set<Runnable> listeners = new LinkedHashSet<>();
    private BackgroundNfcService service;
    private boolean startingService;
    private boolean running;
    private boolean readerBusy;
    private Object uiOwner;
    private BooleanSupplier uiBlocked;
    final NfcUiContext<android.app.Activity> pollingUi = new NfcUiContext<>();
    private final OnePlusListen<android.app.Activity> listen;

    static synchronized PhoneNfcRuntime get(Context context) {
        if (instance == null) instance = new PhoneNfcRuntime(context);
        return instance;
    }

    PhoneNfcRuntime(Context context, PhoneNfcSession.Backend backend) {
        this.context = context.getApplicationContext();
        listen = null;
        pocoTms = null;
        session = new PhoneNfcSession(backend, new PhoneStopAlarm.Scheduler(this.context));
    }

    private PhoneNfcRuntime(Context context) {
        this.context = context.getApplicationContext();
        listen = OnePlusListen.forPhone(this.context);
        pocoTms = PocoTmsClient.targets()
                ? new PocoTmsController(this.context, PocoTmsClient::connect) : null;
        session = new PhoneNfcSession(new PhoneNfcBackend(this.context, pollingUi, pocoTms),
                new PhoneStopAlarm.Scheduler(this.context));
    }

    static synchronized PhoneNfcRuntime installForTest(Context context, PhoneNfcSession.Backend backend) {
        PhoneNfcRuntime previous = instance;
        if (previous != null && (previous.isBusy() || previous.activeOrRecovery())) {
            throw new IllegalStateException("A phone NFC session is running");
        }
        instance = new PhoneNfcRuntime(context, backend);
        return previous;
    }

    static synchronized void restoreAfterTest(PhoneNfcRuntime previous) {
        if (instance != null) instance.worker.shutdown();
        instance = previous;
    }

    boolean isBusy() { return running || !queue.isEmpty(); }
    static synchronized void adapterOn() {
        PhoneNfcRuntime runtime = instance;
        if (runtime != null && runtime.pollingUi.isResumed() && runtime.session.needsForegroundBootCheck()) {
            runtime.checkForegroundBootRecord(null);
        }
    }
    static synchronized void adapterOff(boolean ownedRestart) {
        if (instance == null) return;
        PhoneNfcRuntime runtime = instance;
        if (runtime.listen != null) runtime.listen.adapterOff();
        runtime.enqueue(new Job<>(false, false, true, state -> {
            // The NXP setter itself toggles NFC. Evaluate only after its queued transaction.
            android.nfc.NfcAdapter adapter = android.nfc.NfcAdapter.getDefaultAdapter(runtime.context);
            state.adapterOff(ownedRestart, adapter != null && adapter.isEnabled());
            return null;
        }, null));
    }
    boolean activeOrRecovery() { return session.backend.activeId() != null || session.backend.recoveryPending(); }
    void addListener(Runnable listener) { listeners.add(listener); }
    void removeListener(Runnable listener) { listeners.remove(listener); }
    boolean readerBusy() { return readerBusy; }
    void setReaderBusy(boolean busy) {
        if (readerBusy == busy) return;
        readerBusy = busy;
        if (busy && listen != null) listen.release();
        if (!busy && listen != null) main.post(this::updateListen);
        if (!busy && service != null) service.syncLockCard();
    }
    void attachUi(Object owner, BooleanSupplier blocked) {
        if (listen != null) listen.releaseActivity();
        uiOwner = owner;
        uiBlocked = blocked;
        if (owner instanceof android.app.Activity) pollingUi.attach((android.app.Activity) owner);
    }
    void detachUi(Object owner) {
        if (uiOwner == owner && listen != null) listen.releaseActivity();
        if (uiOwner == owner) { uiOwner = null; uiBlocked = null; readerBusy = false; }
        if (owner instanceof android.app.Activity) pollingUi.detach((android.app.Activity) owner);
        updateListen();
    }
    void resumeUi(android.app.Activity owner) {
        // A timed quick window may have temporarily owned the foreground.
        if (uiOwner == owner && pollingUi.attached() != owner) pollingUi.attach(owner);
        pollingUi.resume(owner);
        if (service != null) service.syncLockCard();
        updateListen();
    }
    void pauseUi(android.app.Activity owner) {
        if (pollingUi.attached() != owner) return;
        pollingUi.pause(owner);
        if (listen != null) {
            listen.releaseActivity();
            // Let the framework finish clearing the Activity's discovery state first.
            main.post(this::updateListen);
        }
    }
    void focusUi(android.app.Activity owner, boolean focused) {
        if (focused && uiOwner == owner && pollingUi.attached() != owner) resumeUi(owner);
        pollingUi.focus(owner, focused);
        if (focused) {
            PhoneAutoStop.Alarm alarm = session.autoStop.pending();
            if (alarm != null && session.autoStop.due(alarm.id())) autoStop(alarm.id(), null);
            else updateListen();
        }
    }

    void updateListen() {
        if (listen == null || readerBusy || isBusy()) return;
        if (session.backend instanceof PhoneNfcBackend phone) {
            listen.update(pollingUi, phone.listenActivation());
        }
    }

    String pollingCapabilities(boolean rawApi) {
        android.app.Activity activity = pollingUi.attached();
        String recovery = "";
        android.content.SharedPreferences legacy = context.getSharedPreferences("legacy_nfc", Context.MODE_PRIVATE);
        boolean uidOnly = PhoneNfcBackend.useOnePlusUidSnapshot(legacy);
        OnePlusLegacyRecovery profile = OnePlusLegacyRecovery.forDevice(android.os.Build.MODEL, android.os.Build.FINGERPRINT);
        if (profile != null) {
            int firstBoot = legacy.getInt(profile.checkpointKey, -1);
            int boot;
            try {
                boot = android.provider.Settings.Global.getInt(context.getContentResolver(),
                        android.provider.Settings.Global.BOOT_COUNT, -1);
            } catch (SecurityException unavailable) { boot = -1; }
            recovery = "\n" + profile.displayName + " flag-only recovery eligible: " + session.needsForegroundBootCheck()
                    + "\n" + profile.displayName + " recovery checkpoint: " + OnePlusLegacyRecovery.bootState(firstBoot, boot)
                    + "\n" + profile.displayName + " old recovery record archived after reboot: "
                    + (profile.fingerprint.equals(legacy.getString(profile.archiveKey, null))
                    ? "yes" : "no");
        }
        if (rawApi && uidOnly && OnePlusLegacyRecovery.isNord5Stock(android.os.Build.FINGERPRINT)) {
            recovery += "\nOnePlus Nord 5 Raw activation candidate: UID_ONLY";
        }
        if (rawApi && NfcFirmwareProfiles.foregroundUidTrial()) {
            uidOnly = !legacy.getBoolean("pending_restore", false)
                    || legacy.getBoolean("uid_only_session", false);
            String model = "vivo".equalsIgnoreCase(android.os.Build.MANUFACTURER)
                    ? "vivo X300 Pro" : "OPPO Find X6 Pro";
            recovery += "\n" + model + " Raw activation candidate: UID_ONLY (experimental)";
        }
        String uidMethod = "DISCOVERY_TECHNOLOGY";
        if (rawApi && NfcFirmwareProfiles.aristotleUidTrial()) {
            uidOnly = !legacy.getBoolean("pending_restore", false)
                    || legacy.getBoolean("uid_only_session", false);
            if (activity != null) uidMethod = LegacyNfcController.pollingMethod(activity);
            recovery += "\nXiaomi 13T Raw activation candidate: UID_ONLY (experimental)";
            recovery += AristotleUidRecovery.status(legacy, android.os.Build.FINGERPRINT);
        }
        if (rawApi && uidOnly && activity != null && NfcFirmwareProfiles.vivoX300ProTrial()) {
            LegacyNfcController.PollingControl control = PhoneNfcBackend.uidPolling(context, legacy)
                    .resolve(android.nfc.NfcAdapter.getDefaultAdapter(context), activity, null);
            uidMethod = control == null ? "UNAVAILABLE" : control.method;
        }
        return "Polling method (foreground): " + (!rawApi || activity == null ? "UNAVAILABLE"
                : uidOnly ? uidMethod : LegacyNfcController.pollingMethod(activity))
                + "\nPolling method (background): " + (!rawApi || uidOnly ? "UNAVAILABLE"
                : LegacyNfcController.pollingMethod(context)) + recovery
                + "\nAuto on lock candidate: " + PhoneNfcBackend.lockRoute(context);
    }

    PhoneNfcSession.Reason quickProblem(String id) {
        if (readerBusy || (uiBlocked != null && uiBlocked.getAsBoolean())) return PhoneNfcSession.Reason.BUSY;
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isKeyguardLocked()) return PhoneNfcSession.Reason.LOCKED;
        try {
            SavedCard card = session.selected(id);
            return session.backend.preflight(card.id.equals(session.backend.activeId()) ? null : card);
        } catch (PhoneNfcSession.Failure failure) {
            return failure.reason;
        }
    }

    <T> void submit(boolean hardware, Work<T> work, Completion<T> completion) {
        enqueue(new Job<>(hardware, false, work, completion));
    }

    void autoStop(String token, Runnable finished) {
        if (!session.autoStop.due(token)) {
            if (finished != null) finished.run();
            return;
        }
        // A live activation already owns its service. A cold backup receiver keeps
        // this job alive with goAsync, without starting a background FGS.
        enqueue(new Job<>(true, false, true, state -> state.stopIfDue(token), (stopped, failure) -> {
            try {
                if (failure != null) {
                    if (!(pollingUi.attached() instanceof TimedCardActivity window
                            && window.showStopFailure(token, failure))) {
                        if (service != null) service.reportFailure(failure);
                        else QuickActionFeedback.show(context, message(context, failure), true);
                    }
                } else if (Boolean.TRUE.equals(stopped)) {
                    QuickActionFeedback.cancelToast();
                }
            } finally {
                if (finished != null) finished.run();
            }
        }));
    }

    void checkForegroundBootRecord(Completion<Void> completion) {
        // This job can only read the controller and reconcile Emula's own old flag.
        // It does not need to wake the background service to perform that check.
        enqueue(new Job<>(true, false, true, state -> {
            if (pollingUi.isResumed()) state.checkForegroundBootRecord();
            return null;
        }, completion));
    }

    void toggle(String id, Completion<Void> completion) {
        enqueue(new Job<>(true, true, state -> {
            KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
            if (keyguard != null && keyguard.isKeyguardLocked()) {
                throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.LOCKED);
            }
            state.toggle(id);
            return null;
        }, completion));
    }

    private void enqueue(Job<?> job) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> enqueue(job));
            return;
        }
        queue.add(job);
        pump();
    }

    void serviceReady(BackgroundNfcService service) {
        this.service = service;
        startingService = false;
        pump();
    }

    void serviceGone(BackgroundNfcService service) {
        if (this.service == service) this.service = null;
    }

    void serviceFailed(Throwable failure) {
        startingService = false;
        while (!queue.isEmpty()) queue.remove().finish(null, failure);
        notifyState();
    }

    boolean serviceRunning() { return service != null; }

    void refresh() { notifyState(); }

    private void pump() {
        if (running) return;
        Job<?> job = queue.peek();
        if (job == null) {
            updateListen();
            notifyState();
            return;
        }
        if ((job.hardware && readerBusy) || (job.quick && uiBlocked != null && uiBlocked.getAsBoolean())) {
            queue.remove();
            job.finish(null, new PhoneNfcSession.Failure(PhoneNfcSession.Reason.BUSY));
            pump();
            return;
        }
        if (!job.passive && (job.hardware || activeOrRecovery()) && service == null) {
            if (!startingService) {
                startingService = true;
                try {
                    context.startForegroundService(BackgroundNfcService.wakeIntent(context));
                } catch (RuntimeException failure) {
                    startingService = false;
                    queue.remove();
                    job.finish(null, failure);
                    pump();
                }
            }
            notifyState();
            return;
        }
        queue.remove();
        // Raw polling and the listen trial share the single discovery request.
        if (job.hardware && listen != null) listen.release();
        running = true;
        notifyState();
        worker.execute(() -> {
            long started = android.os.SystemClock.elapsedRealtime();
            Object value = null;
            Throwable failure = null;
            try {
                boolean wasActive = session.autoStop.pending() != null && session.backend.activeId() != null;
                try { value = job.work.run(session); }
                finally {
                    // A foreground UID retry may stop the original activation internally.
                    if (wasActive && session.backend.activeId() == null) session.autoStop.cancel();
                }
            } catch (Throwable error) { failure = error; }
            Object result = value;
            Throwable error = failure;
            long completed = android.os.SystemClock.elapsedRealtime();
            main.post(() -> {
                AppLog.info("NFC job quick=" + job.quick + " wait_ms=" + (started - job.queuedAt)
                        + " work_ms=" + (completed - started) + " delivery_ms="
                        + (android.os.SystemClock.elapsedRealtime() - completed)
                        + " success=" + (error == null));
                // Storage commits have completed on the worker even if their Activity is gone.
                // Run completion before the next job, so reader mode can acquire its UI lease.
                running = false;
                try { job.finish(result, error); }
                finally { pump(); }
            });
        });
    }

    private void notifyState() {
        QuickAccess.refresh(context);
        for (Runnable listener : new LinkedHashSet<>(listeners)) listener.run();
        if (service != null) service.renderState();
    }

    private static final class Job<T> {
        final boolean hardware;
        final boolean quick;
        final boolean passive;
        final Work<T> work;
        final Completion<T> completion;
        final long queuedAt = android.os.SystemClock.elapsedRealtime();
        Job(boolean hardware, boolean quick, Work<T> work, Completion<T> completion) {
            this(hardware, quick, false, work, completion);
        }
        Job(boolean hardware, boolean quick, boolean passive, Work<T> work, Completion<T> completion) {
            this.hardware = hardware; this.quick = quick; this.passive = passive;
            this.work = work; this.completion = completion;
        }
        @SuppressWarnings("unchecked")
        void finish(Object value, Throwable failure) { if (completion != null) completion.complete((T) value, failure); }
    }

    static String message(Context context, Throwable error) {
        String guidance = OnePlusRecoveryGuidance.failureHint(context, error);
        if (guidance != null) return guidance;
        if (error instanceof PhoneNfcSession.Failure) {
            PhoneNfcSession.Failure failure = (PhoneNfcSession.Failure) error;
            int resource;
            switch (failure.reason) {
                case NO_NFC: case UNSUPPORTED: resource = R.string.no_compatible_nfc_interface; break;
                case SAK_UNAVAILABLE: resource = R.string.card_sak_requires_raw; break;
                case RAW_SERVICE_UNSUPPORTED: resource = R.string.raw_commands_unsupported; break;
                case UID_REJECTED: resource = R.string.raw_uid_rejected; break;
                case UID_RESTART_REQUIRED: resource = R.string.uid_restart_required; break;
                case DISABLED: resource = R.string.enable_nfc_first; break;
                case PERMISSION: resource = R.string.permission_required; break;
                case CONSENT: case POCO_TRIAL_CONSENT: resource = R.string.background_approve_in_app; break;
                case FOREGROUND_REQUIRED: resource = R.string.raw_foreground_required; break;
                case MISSING: resource = R.string.quick_card_removed; break;
                case CHOOSE: resource = R.string.quick_choose_card; break;
                case BUSY: resource = R.string.background_busy; break;
                case LOCKED: resource = R.string.background_unlock; break;
                default:
                    return context.getString(failure.raw ? R.string.raw_nfc_error : R.string.nfc_error,
                            failure.getMessage() == null ? failure.toString() : failure.getMessage());
            }
            return context.getString(resource);
        }
        return context.getString(R.string.nfc_error,
                error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
    }
}
