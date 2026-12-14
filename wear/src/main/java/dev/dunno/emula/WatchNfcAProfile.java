package dev.dunno.emula;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Galaxy Watch7 keeps its NFC-A response parameters and controller-specific control bits. */
final class WatchNfcAProfile {
    private static final int UID = 0x33;
    private static final int CONTROL = 0x85;
    private static final int[] IDS = {0x30, 0x31, 0x32, UID, 0x58, 0x59, 0x5B, 0x5C, CONTROL};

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
        Map<Integer, byte[]> saved = read("SNAPSHOT");
        validate(saved, null);
        report.result = "WATCH_NFC_A_CAPTURED";
        return RawNciCodec.encodeConfiguration(saved);
    }

    static int originalUidLength(String snapshot) {
        Map<Integer, byte[]> saved = RawNciCodec.decodeConfiguration(snapshot);
        validate(saved, null);
        return originalUidLength(saved);
    }

    private static int originalUidLength(Map<Integer, byte[]> saved) {
        // An empty NFCID1 delegates the single-size UID to the controller.
        int length = saved.get(UID).length;
        return length == 0 ? UidCodec.DEFAULT_UID_LENGTH : length;
    }

    private static void validate(Map<Integer, byte[]> saved, byte[] uid) {
        if (saved.size() != IDS.length) throw new IllegalStateException("Incomplete NFC-A snapshot");
        for (int id : IDS) {
            byte[] value = saved.get(id);
            if (value == null || !(id == UID ? value.length == 0 || UidCodec.isSupportedLength(value.length)
                    : id == 0x59 ? value.length <= 15 : value.length == 1)) {
                throw new IllegalStateException("Invalid NFC-A snapshot parameter " + id);
            }
        }
        if (uid != null && uid.length != originalUidLength(saved)) {
            throw new IllegalArgumentException("Watch7 NFC-A requires the original UID length");
        }
    }

    // A null UID restores the persisted baseline, including an empty controller-generated UID.
    void apply(String snapshot, byte[] uid) throws Exception {
        Map<Integer, byte[]> saved = RawNciCodec.decodeConfiguration(snapshot);
        validate(saved, uid);
        boolean activating = uid != null;
        Map<Integer, byte[]> expected = new LinkedHashMap<>(saved);
        if (activating) {
            expected.put(UID, uid);
            expected.put(CONTROL, new byte[] {(byte) (saved.get(CONTROL)[0] & ~1)});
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
                    write(saved, (saved.get(CONTROL)[0] & 1) != 0, "RESTORE_AFTER_FAILED_GET");
                } catch (Exception restoreFailure) {
                    restoreFailure.addSuppressed(readFailure);
                    throw restoreFailure;
                }
                report.result = "WATCH_NFC_A_RESTORE_UNVERIFIED";
                throw new IllegalStateException("Restore accepted. Retry NFC recovery to verify", readFailure);
            }
            if (activating) verify(saved, current);
            boolean controlChanged = !Arrays.equals(current.get(CONTROL), expected.get(CONTROL));
            if (!activating && !controlChanged && Arrays.equals(current.get(UID), saved.get(UID))) {
                verify(saved, current);
                return;
            }
            write(expected, controlChanged, activating ? "SET_WATCH_NFC_A" : "RESTORE_WATCH_NFC_A");
            verify(expected, read("AFTER_SET"));
        });
        settle.run();
        verify(expected, read("AFTER_RESUME"));
        report.result = activating ? "WATCH_NFC_A_CONTROLLER_VERIFIED" : "WATCH_NFC_A_RESTORED";
    }

    private void write(Map<Integer, byte[]> values, boolean includeControl, String stage) throws Exception {
        byte[] payload = includeControl ? RawNciCodec.configPayload(values, CONTROL, UID)
                : RawNciCodec.nfcid1Payload(values.get(UID));
        report.stage = stage;
        io.setConfig(payload, report, report.operation, report.candidate, stage);
    }

    private Map<Integer, byte[]> read(String stage) throws Exception {
        report.stage = stage;
        return io.readConfiguration(IDS.clone(), report, report.operation, report.candidate, stage);
    }

    private static void verify(Map<Integer, byte[]> expected, Map<Integer, byte[]> actual) {
        for (int id : IDS) {
            if (!Arrays.equals(expected.get(id), actual.get(id))) {
                throw new IllegalStateException("NFC-A readback mismatch for 0x" + Integer.toHexString(id));
            }
        }
    }
}
