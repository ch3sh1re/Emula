package dev.dunno.emula;

import java.util.List;

/** Worker-owned phone session. Resolve IDs and toggle decisions only inside the shared queue. */
final class PhoneNfcSession {
    enum Reason { NO_NFC, DISABLED, PERMISSION, UNSUPPORTED, RAW_SERVICE_UNSUPPORTED, SAK_UNAVAILABLE, CONSENT, POCO_TRIAL_CONSENT, FOREGROUND_REQUIRED, MISSING, CHOOSE, BUSY, LOCKED, FAILED }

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
        default void checkLockCard(SavedCard card) throws Exception {
            throw new Failure(Reason.UNSUPPORTED);
        }
        default void activateLockCard(SavedCard card) throws Exception {
            throw new Failure(Reason.UNSUPPORTED);
        }
        Reason preflight(SavedCard card);
        boolean recoveryPending();
        default boolean flagOnlyBootCheckPending() { return false; }
        default void checkFlagOnlyBootRecord() throws Exception {
            throw new UnsupportedOperationException("No foreground boot recovery on this backend");
        }
    }

    final Backend backend;
    private boolean initialized;
    // User opt-in lasts only for this process. Recovery snapshots remain durable.
    private volatile SavedCard lockCard;

    SavedCard lockCard() { return lockCard; }

    void armLockCard(String id) throws Exception {
        SavedCard card = selected(id);
        if (card.sak != null) throw new Failure(Reason.SAK_UNAVAILABLE);
        backend.checkLockCard(card);
        lockCard = null;
        initialize();
        if (!initialized) throw new Failure(Reason.DISABLED);
        if (backend.activeId() != null) deactivate();
        if (backend.recoveryPending()) throw new Failure(Reason.BUSY);
        lockCard = card;
    }

    void syncLockCard(boolean locked) throws Exception {
        SavedCard expected = lockCard;
        if (expected == null) return;
        try {
            String active = backend.activeId();
            if (active != null && !expected.id.equals(active)) throw new Failure(Reason.BUSY);
            if (!locked) {
                if (active != null || backend.recoveryPending()) {
                    if (active == null) initialize();
                    else deactivate();
                    if (backend.recoveryPending()) throw new Failure(Reason.BUSY);
                }
            } else if (active == null) {
                if (backend.recoveryPending()) throw new Failure(Reason.BUSY);
                SavedCard card = selected(expected.id);
                if (!card.hasSameUid(expected.uid) || card.sak != null) throw new Failure(Reason.MISSING);
                backend.activateLockCard(card);
            }
        } catch (Exception failure) {
            lockCard = null;
            throw failure;
        }
    }

    PhoneNfcSession(Backend backend) { this.backend = backend; }

    private void deactivate() throws Exception {
        try {
            backend.change(null, false);
        } catch (Exception failure) {
            // An unverified restore has a durable snapshot but no trustworthy active UID.
            if (backend.recoveryPending()) backend.forgetActive();
            throw failure;
        }
    }

    boolean retryRestore() throws Exception {
        // A notification can outlive its session. Never stop a subsequently selected card.
        if (lockCard != null || backend.activeId() != null || !backend.recoveryPending()) return false;
        initialize();
        if (!initialized || backend.recoveryPending()) throw new Failure(Reason.BUSY);
        return true;
    }

    void initialize() throws Exception {
        if (!needsInitialization()) return;
        initialized = false;
        initialized = backend.initialize();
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
        lockCard = null;
        initialized = false;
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
        lockCard = null;
        initialize();
        SavedCard card = selected(id);
        backend.remember(card);
        if (QuickCardPolicy.deactivate(card, backend.activeId())) deactivate();
        else backend.change(card, false);
    }

    void change(String id, boolean confirmed) throws Exception {
        SavedCard card = id == null ? null : selected(id);
        boolean wasArmed = lockCard != null;
        lockCard = null;
        if (wasArmed && id == null && backend.activeId() == null && !backend.recoveryPending()) return;
        boolean restoring = needsInitialization();
        initialize();
        if (id == null && restoring && initialized
                && backend.activeId() == null && !backend.recoveryPending()) return;
        if (card != null) {
            card = selected(id);
            backend.remember(card);
        }
        if (card == null) deactivate();
        else backend.change(card, confirmed);
    }

    void beforeDelete(String id) throws Exception {
        if (lockCard != null && id.equals(lockCard.id)) lockCard = null;
        if (id.equals(backend.activeId())) backend.change(null, false);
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
        lockCard = null;
        if (backend.activeId() != null) backend.change(null, false);
    }
}
