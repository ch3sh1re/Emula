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

    boolean stillApplies(SavedCard card, String activeId, OemOperationReport current,
            LegacyNfcDiagnostics.ProbeResult second) {
        return activation == current && eligible(card, activeId, current) && cardId.equals(card.id)
                && Arrays.equals(requested, card.uid) && Arrays.equals(observed, completeUid(second))
                && LegacyNfcController.uidSnapshotEquals(activation.androidReadback.configuration, second.configuration);
    }

    static byte[] completeUid(LegacyNfcDiagnostics.ProbeResult probe) {
        if (probe == null || probe.report == null || !"OK".equals(probe.report.result)) return null;
        return validatedUid(probe.configuration);
    }

    static boolean validBaseline(Map<Integer, byte[]> values, byte[] target) {
        byte[] uid = validatedUid(values);
        return uid != null && !Arrays.equals(uid, target);
    }

    private static byte[] validatedUid(Map<Integer, byte[]> values) {
        if (!LegacyNfcController.isCompleteExperimentalSnapshot(values) || values.get(0x59) == null) return null;
        // Historic bytes (0x59) may be empty. The other non-UID fields are single octets.
        if (values.size() != 7 || values.get(0x59).length > 15) return null;
        for (int id : new int[] {0x30, 0x31, 0x32, 0x58, 0x85}) {
            if (values.get(id).length != 1) return null;
        }
        byte[] uid = values.get(0x33);
        return uid != null && UidCodec.isSupportedLength(uid.length) ? uid : null;
    }
}
