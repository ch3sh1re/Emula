package dev.dunno.emula;

/** Durable transaction boundary; no Android dependency, so failure ordering is unit tested. */
final class WatchNfcSession {
    enum Path {
        OEM, RAW, WATCH_NFC_A;

        boolean isRaw() { return this != OEM; }
    }

    static final class Pending {
        final Path path;
        final String firmware;
        final String snapshot;
        final String cardId;
        final boolean active;
        final String timerId;
        final long stopAtElapsed;

        Pending(Path path, String firmware, String snapshot, String cardId, boolean active) {
            this(path, firmware, snapshot, cardId, active, "", 0);
        }

        Pending(Path path, String firmware, String snapshot, String cardId, boolean active,
                String timerId, long stopAtElapsed) {
            this.path = path;
            this.firmware = firmware;
            this.snapshot = snapshot;
            this.cardId = cardId;
            this.active = active;
            this.timerId = timerId;
            this.stopAtElapsed = stopAtElapsed;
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

    interface Backend {
        String snapshot(Path path) throws Exception;
        Path standardPath(int originalLength, int cardLength);
        void activate(Path path, byte[] uid, String snapshot) throws Exception;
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
        activate(cardId, uid, path, rawConsent, "", 0);
    }

    void activate(String cardId, byte[] uid, Path path, boolean rawConsent,
            String timerId, long stopAtElapsed) throws Exception {
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
        }
        if (store.load() != null) throw new IllegalStateException("Restore NFC first");
        if (path.isRaw() && !rawConsent) {
            throw new IllegalStateException("Allow raw on the current firmware first");
        }
        String snapshot = path.isRaw() ? backend.snapshot(path) : "";
        if (path == Path.WATCH_NFC_A) {
            int originalLength = WatchNfcAProfile.originalUidLength(snapshot);
            if (originalLength != uid.length) {
                // Changing the cascade size would invalidate the preserved NFC-A profile.
                // Resolve the normal path before creating a recovery record or writing.
                path = backend.standardPath(originalLength, uid.length);
                if (path != Path.OEM && path != Path.RAW) {
                    throw new IllegalStateException("Standard NFC mode unavailable for this UID length");
                }
                snapshot = path.isRaw() ? backend.snapshot(path) : "";
            }
        }
        if (path.isRaw() && (snapshot == null || snapshot.isEmpty())) {
            throw new IllegalStateException("Could not save the original NFC configuration");
        }
        Pending pending = new Pending(path, firmware, snapshot, cardId, false, timerId, stopAtElapsed);
        store.save(pending); // Must reach durable storage before the first configuration write.
        try {
            backend.activate(path, uid.clone(), snapshot);
            store.save(new Pending(path, firmware, snapshot, cardId, true, timerId, stopAtElapsed));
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

    void restore() throws Exception {
        Pending pending = store.load();
        if (pending == null) return; // Fresh installations never reset NFC on startup.
        if (!firmware.equals(pending.firmware)) {
            throw new IllegalStateException("Firmware changed; previous NFC snapshot retained, writes blocked");
        }
        backend.restore(pending);
        store.clear(); // A failed restore must remain retryable, including after process death.
    }
}
