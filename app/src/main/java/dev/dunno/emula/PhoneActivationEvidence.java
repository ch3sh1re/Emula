package dev.dunno.emula;

import java.util.Arrays;
import java.util.Map;

/** Worker evidence from one activation. The main thread records listen requests between jobs. */
final class PhoneActivationEvidence {
    /** A single worker action can stop OEM before its Raw attempt starts. */
    static final class Attempt {
        private final OemOperationReport previousOem = OemNfcController.getLastOperationReport();
        private final RawOperationReport previousRaw = LegacyNfcController.getLastOperationReport();
        private OemOperationReport beforeStop;

        void retainBeforeStop(OemOperationReport activation) {
            beforeStop = activation;
        }

        PhoneActivationEvidence finish(boolean completed) {
            return capture(previousOem, previousRaw,
                    beforeStop != null ? beforeStop : OemNfcController.getLastOperationReport(),
                    LegacyNfcController.getLastOperationReport(), completed);
        }
    }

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

    OemOperationReport retainedOem(OemOperationReport latestOem) {
        return oem == latestOem ? null : oem;
    }

    String formatRetained(OemOperationReport latestOem, RawOperationReport latestRaw, boolean detailed) {
        StringBuilder text = new StringBuilder();
        if (retainedOem(latestOem) != null) {
            text.append("\n\n").append(oem.format(detailed, "MOST RECENT CARD ACTIVATION (OEM)"));
        }
        if (raw != null && raw != latestRaw) {
            text.append("\n\n").append(raw.format(detailed, "MOST RECENT CARD ACTIVATION (RAW)"));
        }
        return text.toString();
    }

    private boolean currentAndroid(boolean active, OemOperationReport latestOem) {
        return active && completed && raw == null && oem != null && oem == latestOem
                && oem.isCompletedAndroidCall() && oem.uid != null;
    }

    OemOperationReport matchedAndroid(boolean active, OemOperationReport latestOem) {
        return currentAndroid(active, latestOem) && "MATCH".equals(oem.androidReadbackStatus) ? oem : null;
    }

    boolean canListen(boolean active, OemOperationReport latestOem, RawOperationReport latestRaw) {
        if (matchedAndroid(active, latestOem) != null) return true;
        return active && completed && oem == null && raw != null && raw == latestRaw
                && raw.candidate == RawOperationReport.Candidate.UID_ONLY
                && "COMPLETE".equals(raw.stage) && "UID_ONLY_VERIFIED".equals(raw.result)
                && raw.uidAfterSet != null && Arrays.equals(raw.uidAfterSet, raw.uidAfterResume);
    }

    void listenStatus(boolean background, String value) {
        if (raw != null) {
            if (background) raw.backgroundListenStatus = value;
            else raw.foregroundListenStatus = value;
        } else {
            if (background) oem.backgroundListenStatus = value;
            else oem.foregroundListenStatus = value;
        }
    }

    String currentOemUidFinding(boolean active, OemOperationReport latestOem,
            Map<Integer, byte[]> configuration) {
        if (!currentAndroid(active, latestOem)) return null;
        byte[] observed = configuration.get(0x33);
        if (observed == null) return "OEM_UID_READBACK_UNAVAILABLE";
        return Arrays.equals(oem.uid, observed) ? "OEM_UID_MATCH_READER_REQUIRED" : "OEM_UID_MISMATCH";
    }
}
