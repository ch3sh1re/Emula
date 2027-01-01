package dev.dunno.emula;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Galaxy Watch7 keeps its NFC-A response parameters and controller-specific control bits. */
final class WatchNfcAProfile {
    private static final int SAK = 0x32;
    private static final int UID = 0x33;
    private static final int CONTROL = 0x85;
    private static final int[] IDS = {0x30, 0x31, SAK, UID, 0x58, 0x59, 0x5B, 0x5C, CONTROL};
    private static final int[] LEGACY_IDS = {CONTROL, 0x30, 0x31, SAK, UID, 0x58};

    private final LegacyNfcController.ConfigurationIo io;
    private final LegacyNfcController.PollingControl polling;
    private final RawOperationReport report;
    private final LegacyNfcController.CheckedAction settle;

    WatchNfcAProfile(LegacyNfcController.ConfigurationIo io, LegacyNfcController.PollingControl polling,
            RawOperationReport report, LegacyNfcController.CheckedAction settle) {
        this.io = io;
        this.polling = polling;
        this.report = report;
        this.settle = settle;
    }

    String snapshot() throws Exception {
        Map<Integer, byte[]> saved;
        try {
            saved = read("SNAPSHOT");
        } catch (IllegalStateException failure) {
            if (!rejected("GET_CONFIG")) throw failure;
            throw new WatchNfcSession.ProfileFailure("Controller rejected NFC-A snapshot", failure);
        }
        validateSnapshot(saved, IDS, true);
        report.result = "WATCH_NFC_A_CAPTURED";
        return RawNciCodec.encodeConfiguration(saved);
    }

    String fallbackSnapshot(String restored) throws Exception {
        report.stage = "RAW_FALLBACK_SNAPSHOT";
        Map<Integer, byte[]> saved = io.readConfiguration(LEGACY_IDS.clone(), report,
                report.operation, report.candidate, report.stage);
        validateSnapshot(saved, LEGACY_IDS, false);
        if (restored != null && !LegacyNfcController.configurationEquals(
                RawNciCodec.decodeConfiguration(restored), saved)) {
            throw new IllegalStateException("NFC configuration changed after recovery");
        }
        report.result = "RAW_FALLBACK_CAPTURED";
        return RawNciCodec.encodeConfiguration(saved);
    }

    static int[] legacyParameters() { return LEGACY_IDS.clone(); }

    private static void validateSnapshot(Map<Integer, byte[]> saved, int[] ids, boolean initial) {
        int present = 0;
        for (int id : ids) {
            byte[] value = saved.get(id);
            if (value == null) continue;
            present++;
            if (!(id == UID ? value.length == 0 || UidCodec.isSupportedLength(value.length)
                    : id == 0x59 ? value.length <= 15 : value.length == 1)) {
                throw new IllegalStateException("Invalid NFC-A snapshot parameter " + id);
            }
        }
        if (present != saved.size()) throw new IllegalStateException("Unexpected NFC-A snapshot parameter");
        if (present != ids.length) {
            if (initial) throw new WatchNfcSession.ProfileFailure("Incomplete NFC-A snapshot");
            throw new IllegalStateException("Incomplete NFC recovery snapshot");
        }
    }

    // A null UID restores the persisted baseline, including an empty controller-generated UID.
    void apply(String snapshot, byte[] uid) throws Exception {
        apply(snapshot, uid, null);
    }

    void apply(String snapshot, byte[] uid, Integer sak) throws Exception {
        Map<Integer, byte[]> saved = RawNciCodec.decodeConfiguration(snapshot);
        validateSnapshot(saved, IDS, false);
        // The card determines the active length. The saved UID is only the recovery baseline.
        if (uid != null && !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
        }
        boolean activating = uid != null;
        if (sak != null && !CardSak.INSTANCE.isByte(sak)) {
            throw new IllegalArgumentException("SAK must fit in one byte");
        }
        // A missing value (including older records) never authorizes a SAK write.
        boolean ownsSak = sak != null && saved.get(SAK)[0] != sak.byteValue();
        Map<Integer, byte[]> expected = new LinkedHashMap<>(saved);
        if (activating) {
            expected.put(UID, uid);
            expected.put(CONTROL, new byte[] {(byte) (saved.get(CONTROL)[0] & ~1)});
            if (ownsSak) expected.put(SAK, new byte[] {sak.byteValue()});
        }
        if (polling == null) throw new IllegalStateException("Polling control required");
        LegacyNfcController.executeWithPollingPaused(polling, report, () -> {
            Map<Integer, byte[]> current;
            try {
                current = read("BEFORE_SET");
            } catch (Exception readFailure) {
                if (activating || readFailure instanceof InterruptedException
                        || Thread.currentThread().isInterrupted()) throw readFailure;
                // A late GET has no request ID. Restore only what activation could have
                // changed, then retain the snapshot for verification on a fresh attempt.
                try {
                    write(saved, (saved.get(CONTROL)[0] & 1) != 0, ownsSak, "RESTORE_AFTER_FAILED_GET");
                } catch (Exception restoreFailure) {
                    restoreFailure.addSuppressed(readFailure);
                    throw restoreFailure;
                }
                report.result = "WATCH_NFC_A_RESTORE_UNVERIFIED";
                throw new IllegalStateException("Restore accepted. Retry NFC recovery to verify", readFailure);
            }
            if (activating) verify(saved, current, false);
            boolean controlChanged = !Arrays.equals(current.get(CONTROL), expected.get(CONTROL));
            boolean sakChanged = ownsSak && !Arrays.equals(current.get(SAK), expected.get(SAK));
            if (!activating && !controlChanged && !sakChanged && Arrays.equals(current.get(UID), saved.get(UID))) {
                verify(saved, current, false);
                return;
            }
            try {
                write(expected, controlChanged, sakChanged, activating ? "SET_WATCH_NFC_A" : "RESTORE_WATCH_NFC_A");
            } catch (IllegalStateException failure) {
                if (!activating || !rejected("SET_CONFIG")) throw failure;
                throw new WatchNfcSession.ProfileFailure("Controller rejected NFC-A activation", failure);
            }
            verify(expected, read("AFTER_SET"), activating);
        });
        settle.run();
        verify(expected, read("AFTER_RESUME"), activating);
        report.result = activating ? "WATCH_NFC_A_CONTROLLER_VERIFIED" : "WATCH_NFC_A_RESTORED";
    }

    private void write(Map<Integer, byte[]> values, boolean controlChanged, boolean sakChanged,
            String stage) throws Exception {
        byte[] payload;
        if (controlChanged && sakChanged) {
            payload = RawNciCodec.configPayload(values, CONTROL, SAK, UID);
        } else if (controlChanged) {
            payload = RawNciCodec.configPayload(values, CONTROL, UID);
        } else if (sakChanged) {
            payload = RawNciCodec.configPayload(values, SAK, UID);
        } else {
            payload = RawNciCodec.nfcid1Payload(values.get(UID));
        }
        report.stage = stage;
        io.setConfig(payload, report, report.operation, report.candidate, stage);
    }

    private Map<Integer, byte[]> read(String stage) throws Exception {
        report.stage = stage;
        return io.readConfiguration(IDS.clone(), report, report.operation, report.candidate, stage);
    }

    private boolean rejected(String command) {
        if (report.requests.isEmpty()) return false;
        RawOperationReport.RequestRecord last = report.requests.get(report.requests.size() - 1);
        return command.equals(last.command) && Integer.valueOf(0).equals(last.frameworkStatus)
                && last.controllerStatus != null && last.controllerStatus != 0;
    }

    private static void verify(Map<Integer, byte[]> expected, Map<Integer, byte[]> actual,
            boolean afterActivation) {
        validateSnapshot(actual, IDS, false);
        for (int id : IDS) {
            if (!Arrays.equals(expected.get(id), actual.get(id))) {
                String message = "NFC-A readback mismatch for 0x" + Integer.toHexString(id);
                if (afterActivation) throw new WatchNfcSession.ProfileFailure(message);
                throw new IllegalStateException(message);
            }
        }
    }
}
