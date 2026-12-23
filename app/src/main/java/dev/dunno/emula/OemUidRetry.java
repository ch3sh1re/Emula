package dev.dunno.emula;

import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Map;

/** An offer belongs to one successful Android activation, never to a vendor or Raw session. */
final class OemUidRetry {
    private static final String CONSENT = "oem_uid_retry_fingerprint";

    static boolean hasConsent(SharedPreferences settings, String firmware) {
        return identifiable(firmware) && firmware.equals(settings.getString(CONSENT, null));
    }

    private static boolean identifiable(String firmware) {
        return firmware != null && !firmware.isBlank() && !"unknown".equalsIgnoreCase(firmware);
    }

    static void forgetConsent(SharedPreferences settings) {
        settings.edit().remove(CONSENT).apply();
    }

    interface Trial {
        boolean recheckAndActivate() throws Exception;
    }

    /** Return this offer only when the UI still needs to ask. A stale recheck grants nothing. */
    OemUidRetry retryOrRequestConsent(SharedPreferences settings, String firmware,
            boolean confirmed, Trial trial) throws Exception {
        if (!confirmed && !hasConsent(settings, firmware)) return this;
        if (trial.recheckAndActivate() && confirmed && identifiable(firmware)) {
            settings.edit().putString(CONSENT, firmware).apply();
        }
        return null;
    }

    final OemOperationReport activation;
    final String cardId;
    private final byte[] requested;
    private final byte[] observed;
    private final long firstReadNanos = System.nanoTime();

    private OemUidRetry(SavedCard card, OemOperationReport report, byte[] uid) {
        activation = report;
        cardId = card.id;
        requested = card.uid.clone();
        observed = uid.clone();
    }

    static boolean eligible(SavedCard card, String activeId, OemOperationReport report) {
        return card != null && card.sak == null && card.id.equals(activeId)
                && report != null && report.operation == OemOperationReport.Operation.ACTIVATE
                && report.isCompletedAndroidCall() && Arrays.equals(card.uid, report.uid);
    }

    static OemUidRetry offer(SavedCard card, String activeId, OemOperationReport report) {
        if (!eligible(card, activeId, report)) return null;
        byte[] uid = completeUid(report.androidReadback);
        return uid == null || Arrays.equals(uid, card.uid) ? null : new OemUidRetry(card, report, uid);
    }

    boolean isCurrent(SavedCard card, String activeId, OemOperationReport current) {
        return activation == current && eligible(card, activeId, current) && cardId.equals(card.id)
                && Arrays.equals(requested, card.uid);
    }

    boolean stillApplies(SavedCard card, String activeId, OemOperationReport current,
            LegacyNfcDiagnostics.ProbeResult second) {
        return isCurrent(card, activeId, current) && Arrays.equals(observed, completeUid(second))
                && LegacyNfcController.uidSnapshotEquals(activation.androidReadback.configuration, second.configuration);
    }

    // Keep this separate from the initial profile comparison and from external reader evidence.
    void recordRecheck(LegacyNfcDiagnostics.ProbeResult second, boolean keepAndroid) {
        byte[] uid = completeUid(second);
        String outcome = uid == null ? "UNAVAILABLE"
                : Arrays.equals(uid, requested) ? "UID_MATCH"
                : Arrays.equals(uid, observed) ? "UNCHANGED_MISMATCH" : "CHANGED_MISMATCH";
        long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstReadNanos);
        activation.androidUidRecheck = outcome + " (" + (keepAndroid ? "KEEP_ANDROID" : "BEFORE_RAW_RETRY")
                + ", " + elapsed + " ms after first read)";
    }

    static byte[] completeUid(LegacyNfcDiagnostics.ProbeResult probe) {
        if (probe == null || probe.report == null || !"OK".equals(probe.report.result)) return null;
        return LegacyNfcController.validatedSnapshotUid(probe.configuration);
    }

    static boolean validBaseline(Map<Integer, byte[]> values, byte[] target) {
        byte[] uid = LegacyNfcController.validatedSnapshotUid(values);
        return uid != null && !Arrays.equals(uid, target);
    }
}
