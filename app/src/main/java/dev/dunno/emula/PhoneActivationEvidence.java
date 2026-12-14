package dev.dunno.emula;

import java.util.Arrays;
import java.util.Map;

/** Evidence from one card activation, accessed on the phone NFC worker. */
final class PhoneActivationEvidence {
    private final OemOperationReport oem;
    private final RawOperationReport raw;
    private final boolean completed;

    private PhoneActivationEvidence(OemOperationReport oem, RawOperationReport raw, boolean completed) {
        this.oem = oem;
        this.raw = raw;
        this.completed = completed;
    }

    static PhoneActivationEvidence capture(OemOperationReport previousOem, RawOperationReport previousRaw,
            OemOperationReport oem, RawOperationReport raw, boolean completed) {
        if (oem == previousOem || oem == null || oem.operation != OemOperationReport.Operation.ACTIVATE) {
            oem = null;
        }
        if (raw == previousRaw || raw == null || raw.operation != RawOperationReport.Operation.ACTIVATE) {
            raw = null;
        }
        return oem == null && raw == null ? null : new PhoneActivationEvidence(oem, raw, completed);
    }

    String formatRetained(OemOperationReport latestOem, RawOperationReport latestRaw, boolean detailed) {
        StringBuilder text = new StringBuilder();
        if (oem != null && oem != latestOem) {
            text.append("\n\n").append(oem.format(detailed, "MOST RECENT CARD ACTIVATION (OEM)"));
        }
        if (raw != null && raw != latestRaw) {
            text.append("\n\n").append(raw.format(detailed, "MOST RECENT CARD ACTIVATION (RAW)"));
        }
        return text.toString();
    }

    String currentOemUidFinding(boolean active, OemOperationReport latestOem,
            Map<Integer, byte[]> configuration) {
        if (!active || !completed || raw != null || oem == null || oem != latestOem
                || !oem.isCompletedAndroidCall() || oem.uid == null) {
            return null;
        }
        byte[] observed = configuration.get(0x33);
        if (observed == null) return "OEM_UID_READBACK_UNAVAILABLE";
        return Arrays.equals(oem.uid, observed) ? "OEM_UID_MATCH_READER_REQUIRED" : "OEM_UID_MISMATCH";
    }
}
