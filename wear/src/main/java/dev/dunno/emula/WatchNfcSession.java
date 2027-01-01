package dev.dunno.emula;

import java.util.function.Consumer;

/** Durable transaction boundary; no Android dependency, so failure ordering is unit tested. */
final class WatchNfcSession {
    enum Path {
        OEM, RAW, WATCH_NFC_A;

        boolean isRaw() { return this != OEM; }

        // Only a direct experimental Raw start asks for approval. WATCH_NFC_A is
        // restricted to catalogued Watch7 models, including its single Raw retry.
        boolean requiresRawConsent() { return this == RAW; }
    }

    static final class Pending {
        final Path path;
        final String firmware;
        final String snapshot;
        final String cardId;
        final boolean active;
        final String timerId;
        final long stopAtElapsed;
        // Only the Watch7 profile needs to distinguish an explicit SAK from Auto at Stop.
        final Integer watchSak;

        Pending(Path path, String firmware, String snapshot, String cardId, boolean active) {
            this(path, firmware, snapshot, cardId, active, "", 0);
        }

        Pending(Path path, String firmware, String snapshot, String cardId, boolean active,
                String timerId, long stopAtElapsed) {
            this(path, firmware, snapshot, cardId, active, timerId, stopAtElapsed, null);
        }

        Pending(Path path, String firmware, String snapshot, String cardId, boolean active,
                String timerId, long stopAtElapsed, Integer watchSak) {
            this.path = path;
            this.firmware = firmware;
            this.snapshot = snapshot;
            this.cardId = cardId;
            this.active = active;
            this.timerId = timerId;
            this.stopAtElapsed = stopAtElapsed;
            this.watchSak = path == Path.WATCH_NFC_A ? watchSak : null;
        }

        boolean isDue(String alarmId, long nowElapsed) {
            return !timerId.isEmpty() && timerId.equals(alarmId) && nowElapsed >= stopAtElapsed;
        }
    }

    interface Store {
        Pending load() throws Exception;
        void save(Pending pending) throws Exception;
        void clear() throws Exception;
    }

    static final class BeforeWriteFailure extends Exception {
        BeforeWriteFailure(Exception cause) { super(cause); }
    }

    /** A definite incompatibility with the Watch7 profile, never a transport or storage error. */
    static final class ProfileFailure extends IllegalStateException {
        ProfileFailure(String reason) { super(reason); }
        ProfileFailure(String reason, Exception cause) { super(reason, cause); }
    }

    interface Backend {
        String snapshot(Path path) throws Exception;
        String fallbackSnapshot(ProfileFailure reason, String restored) throws Exception;
        long elapsedRealtime();
        void activate(Path path, byte[] uid, Integer sak, String snapshot) throws Exception;
        void restore(Pending pending) throws Exception;
    }

    private final Store store;
    private final Backend backend;
    private final String firmware;

    WatchNfcSession(Store store, Backend backend, String firmware) {
        this.store = store;
        this.backend = backend;
        this.firmware = firmware;
    }

    void activate(String cardId, byte[] uid, Path path, boolean rawConsent) throws Exception {
        activate(cardId, uid, null, path, rawConsent, "", 0);
    }

    void activate(String cardId, byte[] uid, Path path, boolean rawConsent,
            String timerId, long stopAtElapsed) throws Exception {
        activate(cardId, uid, null, path, rawConsent, timerId, stopAtElapsed);
    }

    void activate(String cardId, byte[] uid, Integer sak, Path path, boolean rawConsent) throws Exception {
        activate(cardId, uid, sak, path, rawConsent, "", 0);
    }

    private void validate(byte[] uid, Integer sak, Path path, boolean rawConsent) {
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
        }
        if (sak != null && !CardSak.INSTANCE.isByte(sak)) {
            throw new IllegalArgumentException("SAK must fit in one byte");
        }
        if (sak != null && path == Path.OEM) {
            throw new WatchUiError.Condition(WatchUiError.SAK_REQUIRES_RAW,
                    "This NFC mode cannot apply a custom SAK");
        }
        if (path.requiresRawConsent() && !rawConsent) {
            throw new IllegalStateException("Allow raw on the current firmware first");
        }
        if (path == Path.WATCH_NFC_A && !WatchActivationPolicy.knownFirmware(firmware)) {
            throw new IllegalStateException("Cannot save recovery state for unknown firmware");
        }
    }

    void switchCard(String cardId, byte[] uid, Integer sak, Path path, boolean rawConsent) throws Exception {
        validate(uid, sak, path, rawConsent);
        restore();
        activateValidated(cardId, uid, sak, path, "", 0);
    }

    void activate(String cardId, byte[] uid, Integer sak, Path path, boolean rawConsent,
            String timerId, long stopAtElapsed) throws Exception {
        validate(uid, sak, path, rawConsent);
        activateValidated(cardId, uid, sak, path, timerId, stopAtElapsed);
    }

    private void activateValidated(String cardId, byte[] uid, Integer sak, Path path,
            String timerId, long stopAtElapsed) throws Exception {
        if (store.load() != null) throw new IllegalStateException("Restore NFC first");
        String snapshot = null;
        try {
            snapshot = path.isRaw() ? backend.snapshot(path) : "";
            activateOnce(new Pending(path, firmware, snapshot, cardId, false, timerId, stopAtElapsed, sak),
                    uid, sak, false);
        } catch (ProfileFailure failure) {
            // Either the initial GET failed or activateOnce verified rollback and cleared recovery.
            if (path != Path.WATCH_NFC_A || failure.getSuppressed().length != 0
                    || store.load() != null || !canRetry(timerId, stopAtElapsed)) throw failure;
            String legacy = backend.fallbackSnapshot(failure, snapshot);
            if (!canRetry(timerId, stopAtElapsed)) throw failure;
            activateOnce(new Pending(Path.RAW, firmware, legacy, cardId, false, timerId, stopAtElapsed),
                    uid, sak, true);
        }
    }

    private boolean canRetry(String timerId, long stopAtElapsed) {
        return !Thread.currentThread().isInterrupted()
                && (timerId.isEmpty() || backend.elapsedRealtime() < stopAtElapsed);
    }

    private void activateOnce(Pending pending, byte[] uid, Integer sak, boolean fallback) throws Exception {
        if (pending.path.isRaw() && (pending.snapshot == null || pending.snapshot.isEmpty())) {
            throw new IllegalStateException("Could not save the original NFC configuration");
        }
        store.save(pending); // Must reach durable storage before the first configuration write.
        try {
            if (fallback && !canRetry(pending.timerId, pending.stopAtElapsed)) {
                throw new BeforeWriteFailure(new IllegalStateException("Raw retry cancelled before activation"));
            }
            backend.activate(pending.path, uid.clone(), sak, pending.snapshot);
            store.save(new Pending(pending.path, firmware, pending.snapshot, pending.cardId, true,
                    pending.timerId, pending.stopAtElapsed, pending.watchSak));
        } catch (Throwable failure) {
            boolean interrupted = Thread.interrupted();
            try {
                if (!(failure instanceof BeforeWriteFailure)) backend.restore(pending);
                store.clear();
            } catch (Throwable rollbackFailure) {
                failure.addSuppressed(rollbackFailure); // Keep the pending snapshot for retry.
            } finally {
                if (interrupted || failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
            throw failure instanceof Exception ? (Exception) failure
                    : new IllegalStateException(failure);
        }
    }

    boolean stopIfUnverified(WatchResumeCheck check, long revision, String manufacturer,
            Runnable requireNfc) throws Exception {
        if (check.revision != revision || check.status == WatchResumeCheck.Status.MATCH) return false;
        Pending pending = store.load();
        if (!WatchResumeCheck.eligible(manufacturer, firmware, pending)) return false;
        try {
            requireNfc.run();
            restore();
            return true;
        } catch (Exception failure) {
            // Stop is still owed. Never discard the recovery record or claim the card is active.
            try {
                store.save(new Pending(pending.path, firmware, pending.snapshot, pending.cardId, false));
            } catch (Exception saveFailure) {
                failure.addSuppressed(saveFailure);
            }
            throw failure;
        }
    }

    // Called on the shared queue, so no tile or card change can race this check.
    boolean stopIfCurrent(long expected, long revision, Consumer<Path> requireNfc) throws Exception {
        if (expected < 0 || expected != revision) return false;
        Pending current = store.load();
        if (current == null || !current.active) return false;
        requireNfc.accept(current.path);
        restore(current);
        return true;
    }

    void restore() throws Exception {
        Pending pending = store.load();
        if (pending != null) restore(pending);
    }

    private void restore(Pending pending) throws Exception {
        if (!firmware.equals(pending.firmware)) {
            throw new IllegalStateException("Firmware changed; previous NFC snapshot retained, writes blocked");
        }
        backend.restore(pending);
        store.clear(); // A failed restore must remain retryable, including after process death.
    }
}
