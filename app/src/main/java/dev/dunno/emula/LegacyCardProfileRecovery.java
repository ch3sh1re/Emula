package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/** Restore sessions left by the per-card profile editor in earlier phone builds. */
final class LegacyCardProfileRecovery {
    interface Port {
        LegacyNfcDiagnostics.ProbeResult read() throws Exception;
        void disable(byte[] uid, OemNfcController.EmulationProfile profile,
                byte[] history, OemOperationReport report) throws Exception;
    }

    private final SharedPreferences journal;
    private final String firmware;
    private final Port port;

    LegacyCardProfileRecovery(Context context) {
        this(context.getSharedPreferences("card_sak_session", Context.MODE_PRIVATE), Build.FINGERPRINT,
                new Port() {
                    public LegacyNfcDiagnostics.ProbeResult read() throws Exception {
                        return LegacyNfcDiagnostics.runReadOnlyProbe(context);
                    }
                    public void disable(byte[] uid, OemNfcController.EmulationProfile profile,
                            byte[] history, OemOperationReport report) throws Exception {
                        OemNfcController.restoreAndroidProfile(context, uid, profile, history, report);
                    }
                });
    }

    LegacyCardProfileRecovery(SharedPreferences journal, String firmware, Port port) {
        this.journal = journal;
        this.firmware = firmware;
        this.port = port;
    }

    boolean pending() { return journal.contains("original"); }

    void restore(OemOperationReport.Operation operation) throws Exception {
        if (!pending()) return;
        OemOperationReport report = new OemOperationReport(operation);
        report.path = OemOperationReport.Path.ANDROID_OEM_EXTENSION;
        OemNfcController.recordOperation(report);
        try {
            restoreSnapshot(report);
            report.stage = "COMPLETE";
            report.result = "SUCCESS";
        } catch (Exception failure) {
            report.failure = failure.toString();
            report.result = null;
            report.notes.add("Failed stage: " + report.stage);
            report.stage = "FAILED";
            throw failure;
        }
    }

    private Map<Integer, byte[]> read(String stage, OemOperationReport report, boolean after) throws Exception {
        report.stage = stage;
        LegacyNfcDiagnostics.ProbeResult probe = port.read();
        if (after) report.recordAndroidReadback(probe);
        if (!"OK".equals(probe.report.result)) throw new IllegalStateException("Could not read the NFC configuration.");
        return validated(probe.configuration);
    }

    private static Map<Integer, byte[]> validated(Map<Integer, byte[]> fields) {
        for (int id : new int[]{0x30, 0x31, 0x32, 0x58, 0x85}) {
            if (fields.get(id) == null || fields.get(id).length != 1) throw invalidSnapshot();
        }
        byte[] uid = fields.get(0x33);
        if (fields.size() != 7 || uid == null || (uid.length != 0 && !UidCodec.isSupportedLength(uid.length))
                || fields.get(0x59) == null || fields.get(0x59).length > 15) throw invalidSnapshot();
        return new TreeMap<>(fields);
    }

    private static IllegalStateException invalidSnapshot() {
        return new IllegalStateException("Incomplete NFC-A recovery snapshot.");
    }

    private static boolean sameProfile(Map<Integer, byte[]> expected, Map<Integer, byte[]> actual) {
        return expected.entrySet().stream().allMatch(entry -> Arrays.equals(entry.getValue(), actual.get(entry.getKey())));
    }

    private static void commit(SharedPreferences.Editor editor) {
        if (!editor.commit()) throw new IllegalStateException("Could not save NFC recovery state.");
    }

    private void restoreSnapshot(OemOperationReport report) throws Exception {
        report.stage = "CHECK_SAVED_PROFILE";
        if (!firmware.equals(journal.getString("firmware", null))) {
            throw new IllegalStateException("Saved SAK recovery belongs to another firmware.");
        }
        Map<Integer, byte[]> original = validated(RawNciCodec.decodeConfiguration(journal.getString("original", null)));
        Map<Integer, byte[]> requested = validated(RawNciCodec.decodeConfiguration(journal.getString("requested", null)));
        Map<Integer, byte[]> current = read("READ_BEFORE_RESTORE", report, false);
        boolean matches = sameProfile(original, current);
        // A partially applied profile must contain only values from this session.
        for (int id : original.keySet()) {
            if (!Arrays.equals(current.get(id), original.get(id)) && !Arrays.equals(current.get(id), requested.get(id))) {
                throw new IllegalStateException("Another NFC profile is active. Recovery retained.");
            }
        }
        if (!journal.getBoolean("disabled", false) || !matches) {
            byte[] uid = original.get(0x33);
            OemNfcController.EmulationProfile profile = new OemNfcController.EmulationProfile("restore manual SAK",
                    original.get(0x30)[0], original.get(0x31)[0], original.get(0x32)[0], original.get(0x58)[0]);
            port.disable(uid.length == 0 ? new byte[4] : uid, profile, original.get(0x59), report);
            commit(journal.edit().putBoolean("disabled", true));
            if (!sameProfile(original, read("VERIFY_RESTORE", report, true))) {
                throw new IllegalStateException("The original NFC profile has not returned. SAK recovery retained.");
            }
        }
        commit(journal.edit().clear());
    }
}
