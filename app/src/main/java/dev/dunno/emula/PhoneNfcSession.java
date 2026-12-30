package dev.dunno.emula;

import java.util.List;
import java.util.UUID;

/** Worker-owned phone session. Resolve IDs and toggle decisions only inside the shared queue. */
final class PhoneNfcSession {
    enum Reason { NO_NFC, DISABLED, PERMISSION, UNSUPPORTED, RAW_SERVICE_UNSUPPORTED, SAK_UNAVAILABLE, CONSENT, POCO_TRIAL_CONSENT, FOREGROUND_REQUIRED, MISSING, CHOOSE, BUSY, LOCKED, UID_REJECTED, UID_RESTART_REQUIRED, FAILED }

    static final class Failure extends Exception {
        final Reason reason;
        final boolean raw;
        Failure(Reason reason) { this(reason, false, null); }
        Failure(Reason reason, boolean raw, Throwable cause) {
            super(cause == null ? reason.name() : cause.getMessage(), cause);
            this.reason = reason;
            this.raw = raw;
        }
    }

    interface Backend {
        List<SavedCard> cards();
        String activeId();
        String lastCardId();
        void remember(SavedCard card);
        void forgetActive();
        boolean initialize() throws Exception;
        void change(SavedCard card, boolean confirmed) throws Exception;
        default boolean restoreBeforeManualSwitch() { return false; }
        default void checkLockCard(SavedCard card) throws Exception {
            throw new Failure(Reason.UNSUPPORTED);
        }
        default void activateLockCard(SavedCard card) throws Exception {
            throw new Failure(Reason.UNSUPPORTED);
        }
        Reason preflight(SavedCard card);
        boolean recoveryPending();
        default boolean stopNeedsScreen() { return false; }
        default boolean canStopNow() { return preflight(null) != Reason.FOREGROUND_REQUIRED; }
        default String pendingUidRetryId() { return null; }
        default boolean flagOnlyBootCheckPending() { return false; }
        default void checkFlagOnlyBootRecord() throws Exception {
            throw new UnsupportedOperationException("No foreground boot recovery on this backend");
        }
    }

    final Backend backend;
    final PhoneAutoStop autoStop;
    private boolean initialized;
    // User opt-in lasts only for this process. Recovery snapshots remain durable.
    private record AutoSession(SavedCard card, String id) {}
    private volatile AutoSession automatic;

    SavedCard lockCard() {
        AutoSession current = automatic;
        return current == null ? null : current.card();
    }

    String autoSessionId() {
        AutoSession current = automatic;
        return current == null ? null : current.id();
    }

    boolean stopAuto(String id) throws Exception {
        // Check on the worker. The same card may have been armed again since notification delivery.
        if (id == null || !id.equals(autoSessionId())) return false;
        change(null, false);
        return true;
    }

    void armLockCard(String id) throws Exception {
        SavedCard card = selected(id);
        if (card.sak != null) throw new Failure(Reason.SAK_UNAVAILABLE);
        backend.checkLockCard(card);
        automatic = null;
        initialize();
        if (!initialized) throw new Failure(Reason.DISABLED);
        if (backend.activeId() != null) deactivateLockCard();
        if (backend.recoveryPending()) throw new Failure(Reason.BUSY);
        automatic = new AutoSession(card, UUID.randomUUID().toString());
    }

    void syncLockCard(boolean locked) throws Exception {
        SavedCard expected = lockCard();
        if (expected == null) return;
        try {
            String active = backend.activeId();
            if (active != null && !expected.id.equals(active)) throw new Failure(Reason.BUSY);
            if (!locked) {
                if (active != null || backend.recoveryPending()) {
                    if (active == null) initialize();
                    else deactivateLockCard();
                    if (backend.recoveryPending()) throw new Failure(Reason.BUSY);
                }
            } else if (active == null) {
                if (backend.recoveryPending()) throw new Failure(Reason.BUSY);
                SavedCard card = selected(expected.id);
                if (!card.hasSameUid(expected.uid) || card.sak != null) throw new Failure(Reason.MISSING);
                backend.activateLockCard(card);
            }
        } catch (Exception failure) {
            automatic = null;
            throw failure;
        }
    }

    PhoneNfcSession(Backend backend) { this(backend, null); }

    PhoneNfcSession(Backend backend, PhoneAutoStop.Scheduler scheduler) {
        this.backend = backend;
        autoStop = new PhoneAutoStop(scheduler);
    }

    private void deactivateLockCard() throws Exception {
        try {
            applyChange(null, false);
        } catch (Exception failure) {
            // An unverified restore has a durable snapshot but no trustworthy active UID.
            if (backend.recoveryPending()) backend.forgetActive();
            if (backend.activeId() == null) autoStop.cancel();
            throw failure;
        }
    }

    boolean retryRestore() throws Exception {
        // A notification can outlive its session. Never stop a subsequently selected card.
        if (automatic != null || backend.activeId() != null || !backend.recoveryPending()) return false;
        if (!backend.canStopNow()) throw new Failure(Reason.FOREGROUND_REQUIRED);
        initialize();
        if (!initialized || backend.recoveryPending()) throw new Failure(Reason.BUSY);
        return true;
    }

    void initialize() throws Exception {
        if (!needsInitialization()) return;
        initialized = false;
        initialized = backend.initialize();
        if (initialized) autoStop.cancel();
    }

    private boolean needsInitialization() {
        return !initialized || (backend.activeId() == null && backend.recoveryPending());
    }

    boolean needsForegroundBootCheck() {
        return backend.activeId() == null && backend.flagOnlyBootCheckPending();
    }

    void checkForegroundBootRecord() throws Exception {
        // Recheck on the serialized worker: a card or a recovery may have run since enqueue.
        if (needsForegroundBootCheck()) backend.checkFlagOnlyBootRecord();
    }

    void adapterOff() {
        automatic = null;
        initialized = false;
        autoStop.cancel();
        backend.forgetActive(); // Recovery snapshots remain intact until an explicit operation.
    }

    void adapterOff(boolean ownedRestart, boolean nfcEnabled) {
        if (ownedRestart && nfcEnabled) return;
        adapterOff();
    }

    SavedCard selected(String id) throws Failure {
        List<SavedCard> cards = backend.cards();
        SavedCard card = id == null ? QuickCardPolicy.tileCard(cards, backend.activeId(), backend.lastCardId())
                : QuickCardPolicy.find(cards, id);
        if (card == null) throw new Failure(id == null ? Reason.CHOOSE : Reason.MISSING);
        return card;
    }

    void toggle(String id) throws Exception {
        selected(id); // A stale launcher item must not trigger even startup controller writes.
        initialize();
        SavedCard card = selected(id);
        backend.remember(card);
        boolean stop = QuickCardPolicy.deactivate(card, backend.activeId());
        if (stop && automatic != null) {
            automatic = null;
            deactivateLockCard();
        } else manualChange(stop ? null : card, false);
    }

    void change(String id, boolean confirmed) throws Exception {
        SavedCard card = id == null ? null : selected(id);
        boolean wasArmed = automatic != null;
        if (id == null) automatic = null;
        if (wasArmed && id == null && backend.activeId() == null && !backend.recoveryPending()) return;
        boolean restoring = needsInitialization();
        initialize();
        if (id == null && restoring && initialized
                && backend.activeId() == null && !backend.recoveryPending()) return;
        if (card != null) {
            card = selected(id);
            backend.remember(card);
        }
        if (wasArmed && card == null) deactivateLockCard();
        else manualChange(card, confirmed);
    }

    private void manualChange(SavedCard card, boolean confirmed) throws Exception {
        try {
            if (automatic != null && card != null && backend.restoreBeforeManualSwitch()) {
                // A vendor-only Auto snapshot must not select the next manual card's route.
                deactivateLockCard();
                if (backend.recoveryPending() || backend.activeId() != null) throw new Failure(Reason.BUSY);
                automatic = null;
            }
            applyChange(card, confirmed);
        } catch (Exception failure) {
            // Unlock still owns the old pass if the switch failed before replacing it.
            if (automatic != null && !automatic.card().id.equals(backend.activeId())) automatic = null;
            throw failure;
        }
        automatic = null;
    }

    private void applyChange(SavedCard card, boolean confirmed) throws Exception {
        try {
            backend.change(card, confirmed);
        } finally {
            // A failed switch can either leave the old card active or clear it.
            if (backend.activeId() == null) autoStop.cancel();
        }
        if (card != null && card.id.equals(backend.activeId())) autoStop.activated();
    }

    boolean stopTimed(String token) throws Exception {
        PhoneAutoStop.Alarm alarm = autoStop.pending();
        if (alarm == null || !alarm.id().equals(token)) return false;
        change(null, false);
        return true;
    }

    boolean stopIfDue(String token) throws Exception {
        // Check again on the worker. A newer activation may even have the same card ID.
        if (!autoStop.due(token)) return false;
        if (!backend.canStopNow()) return false;
        // Keep the expired deadline visible while the worker restores NFC. Consume it
        // even on failure so a second alarm cannot repeat the failed restore.
        try {
            change(null, false);
            return true;
        } finally {
            autoStop.cancel();
        }
    }

    boolean stopUidRetry(String id) throws Exception {
        // Check on the worker, after any startup recovery and queued card changes.
        if (id == null || !id.equals(backend.pendingUidRetryId())) return false;
        change(null, false);
        return true;
    }

    void beforeDelete(String id) throws Exception {
        if (id.equals(backend.activeId()) || (automatic != null && id.equals(automatic.card().id))) beforeReplace();
    }

    void beforeSave(String id, byte[] uid) throws Exception {
        beforeSave(id, uid, null, false);
    }

    void beforeSave(String id, byte[] uid, Integer sak, boolean editSak) throws Exception {
        if (id == null) return;
        SavedCard current = selected(id);
        if (!current.hasSameUid(uid) || (editSak && !java.util.Objects.equals(current.sak, sak))) {
            beforeDelete(id);
        }
    }

    void beforeReplace() throws Exception {
        if (automatic != null) change(null, false);
        else if (backend.activeId() != null) applyChange(null, false);
    }
}
