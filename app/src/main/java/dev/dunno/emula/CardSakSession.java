package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/** Journaled manual SAK and lock profiles on the Android service, serialized on the NFC queue. */
final class CardSakSession {
    interface Port {
        LegacyNfcDiagnostics.ProbeResult read(boolean singleResponse) throws Exception;
        void configure(boolean enable, byte[] uid, OemNfcController.EmulationProfile profile,
                byte[] history, OemOperationReport report) throws Exception;
        default void activateRoutes(OemOperationReport report) throws Exception {}
        default void restoreRoutes(OemOperationReport report) throws Exception {}
    }

    private final SharedPreferences journal;
    private final String firmware;
    private final Supplier<OemNfcController.EmulationProfile> selected;
    private final Port port;

    CardSakSession(Context context) {
        this(context.getSharedPreferences("card_sak_session", Context.MODE_PRIVATE), Build.FINGERPRINT,
                () -> OemNfcController.applyProfileOverride(
                        OemNfcController.resolveProfile(Build.MANUFACTURER, false),
                        NfcProfileOverride.read(context)), new Port() {
                    public LegacyNfcDiagnostics.ProbeResult read(boolean singleResponse) throws Exception {
                        return LegacyNfcDiagnostics.runReadOnlyProbe(context, singleResponse
                                ? LegacyNfcDiagnostics.ProbeMode.SNAPSHOT : LegacyNfcDiagnostics.ProbeMode.DIAGNOSTIC);
                    }
                    public void configure(boolean enable, byte[] uid, OemNfcController.EmulationProfile profile,
                            byte[] history, OemOperationReport report) throws Exception {
                        OemNfcController.applyAndroidProfile(context, uid, enable, profile, history, report);
                    }
                    public void activateRoutes(OemOperationReport report) throws Exception {
                        SamsungHostRouting.activate(context, NfcAdapter.getDefaultAdapter(context), report);
                    }
                    public void restoreRoutes(OemOperationReport report) throws Exception {
                        SamsungHostRouting.restore(context, NfcAdapter.getDefaultAdapter(context), report, () -> null);
                    }
                });
    }

    CardSakSession(SharedPreferences journal, String firmware,
            Supplier<OemNfcController.EmulationProfile> selected, Port port) {
        this.journal = journal;
        this.firmware = firmware;
        this.selected = selected;
        this.port = port;
    }

    boolean pending() { return journal.contains("original"); }
    boolean onLock() { return journal.getBoolean("on_lock", false); }

    void change(SavedCard card, OemOperationReport.Operation operation) throws Exception {
        change(card, operation, null);
    }

    void activateOnLock(SavedCard card, OemNfcController.EmulationProfile profile) throws Exception {
        if (card == null || card.sak != null || profile == null) throw new IllegalArgumentException();
        change(card, OemOperationReport.Operation.ACTIVATE, profile);
    }

    private void change(SavedCard card, OemOperationReport.Operation operation,
            OemNfcController.EmulationProfile lockProfile) throws Exception {
        OemOperationReport report = new OemOperationReport(operation);
        report.path = OemOperationReport.Path.ANDROID_OEM_EXTENSION;
        OemNfcController.recordOperation(report);
        try {
            if (card == null) restore(report, false);
            else activate(card, report, lockProfile);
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

    private Map<Integer, byte[]> read(String stage, OemOperationReport report, boolean after, boolean auto) throws Exception {
        report.stage = stage;
        LegacyNfcDiagnostics.ProbeResult probe = port.read(auto);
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
        Map<Integer, byte[]> copy = new TreeMap<>();
        fields.forEach((id, value) -> copy.put(id, value.clone()));
        return copy;
    }

    private static IllegalStateException invalidSnapshot() {
        return new IllegalStateException("Incomplete NFC-A recovery snapshot.");
    }

    private static boolean sameProfile(Map<Integer, byte[]> expected, Map<Integer, byte[]> actual) {
        return expected.entrySet().stream().allMatch(entry -> Arrays.equals(entry.getValue(), actual.get(entry.getKey())));
    }

    private static boolean onlySakDiffers(Map<Integer, byte[]> requested, Map<Integer, byte[]> actual) {
        if (Arrays.equals(requested.get(0x32), actual.get(0x32))) return false;
        return requested.entrySet().stream().allMatch(entry -> entry.getKey() == 0x32
                || Arrays.equals(entry.getValue(), actual.get(entry.getKey())));
    }

    private static void commit(SharedPreferences.Editor editor) {
        if (!editor.commit()) throw new IllegalStateException("Could not save NFC recovery state.");
    }

    private void activate(SavedCard card, OemOperationReport report,
            OemNfcController.EmulationProfile lockProfile) throws Exception {
        if (pending()) throw new IllegalStateException("Restore the previous NFC profile first.");
        boolean onLock = lockProfile != null;
        if (!onLock && card.sak == null) throw new IllegalArgumentException("A manual SAK is required.");
        OemNfcController.EmulationProfile profile = lockProfile;
        if (!onLock) {
            // The card's SAK replaces only that field of the profile selected for all cards.
            OemNfcController.EmulationProfile base = selected.get();
            profile = new OemNfcController.EmulationProfile(base.name + " / manual SAK",
                    base.bitFrameSdd, base.platformConfig, card.sak.byteValue(), base.rats);
        }
        report.sak = new byte[] {profile.selInfo};
        report.uid = card.uid.clone();
        Map<Integer, byte[]> original = read("READ_ORIGINAL", report, false, onLock);
        byte[] idle = original.get(0x33);
        if (onLock) {
            if (firmware == null || firmware.isBlank() || "unknown".equalsIgnoreCase(firmware.strip())) {
                throw new IllegalStateException("Cannot save Auto recovery without a firmware identity.");
            }
            if (!LockCardProfile.androidIdle(original, "google".equalsIgnoreCase(Build.MANUFACTURER))
                    || Arrays.equals(idle, card.uid)) {
                throw new IllegalStateException("Unrecognized idle NFC profile or UID already present. Auto stopped.");
            }
            if (!sameProfile(original, read("CONFIRM_LOCK_BASELINE", report, false, true))) {
                throw new IllegalStateException("NFC settings changed before Auto activation.");
            }
        } else {
            if (idle.length == 0) {
                throw new IllegalStateException("Cannot restore an empty NFC identifier with manual SAK. Use Auto.");
            }
            if (original.get(0x85)[0] != 1 || !Arrays.equals(idle, new byte[]{8, 0, 0, 0})) {
                throw new IllegalStateException("Stop the active NFC-A profile before using a manual SAK.");
            }
        }
        Map<Integer, byte[]> requested = new TreeMap<>(original);
        requested.put(0x30, new byte[]{profile.bitFrameSdd});
        requested.put(0x31, new byte[]{profile.platformConfig});
        requested.put(0x32, report.sak);
        requested.put(0x33, report.uid);
        requested.put(0x58, new byte[]{profile.rats});
        requested.put(0x85, new byte[]{0});
        commit(journal.edit().remove("observed_sak").putString("firmware", firmware)
                .putBoolean("on_lock", onLock)
                .putString("original", RawNciCodec.encodeConfiguration(original))
                .putString("requested", RawNciCodec.encodeConfiguration(requested)).putBoolean("disabled", false));
        try {
            port.configure(true, card.uid, profile, onLock ? null : original.get(0x59), report);
            if (onLock) port.activateRoutes(report);
            Map<Integer, byte[]> actual = read(
                    onLock ? "VERIFY_LOCK_CARD_ACTIVATION" : "CHECK_MANUAL_SAK", report, true, onLock);
            if (!sameProfile(requested, actual)) {
                report.androidReadbackStatus = "MISMATCH";
                int observed = actual.get(0x32)[0] & 255;
                // Only the immediate readback can establish that this activation changed SAK.
                // A later restore must see that same byte and the other six requested fields.
                if (onlySakDiffers(requested, actual) && !Arrays.equals(idle, card.uid)) {
                    commit(journal.edit().putInt("observed_sak", observed));
                }
                if (onLock) throw new IllegalStateException("Automatic NFC-A profile or UID was not confirmed.");
                if (observed != card.sak) throw new IllegalStateException("Requested SAK 0x"
                        + CardSak.hex(card.sak) + ", controller returned 0x" + CardSak.hex(observed) + ".");
                throw new IllegalStateException("SAK matched, but another NFC-A parameter differed from the request.");
            }
        } catch (Exception failure) {
            report.rollbackAttempted = true;
            OemOperationReport rollback = new OemOperationReport(OemOperationReport.Operation.DEACTIVATE);
            try {
                restore(rollback, true);
                report.rollbackSucceeded = true;
            } catch (Exception restoreFailure) {
                report.rollbackSucceeded = false;
                report.rollbackFailure = restoreFailure.toString();
                failure.addSuppressed(restoreFailure);
            }
            throw failure;
        }
    }

    private void confirmOriginal(Map<Integer, byte[]> original, OemOperationReport report) throws Exception {
        if (onLock() && !sameProfile(original, read("CONFIRM_LOCK_RESTORE", report, true, true))) {
            throw new IllegalStateException("Automatic NFC restore not confirmed twice. Recovery retained.");
        }
        commit(journal.edit().clear());
    }

    private void restore(OemOperationReport report, boolean immediateRollback) throws Exception {
        if (!pending()) return;
        report.stage = "CHECK_SAVED_PROFILE";
        if (firmware == null || !firmware.equals(journal.getString("firmware", null))) {
            throw new IllegalStateException("Saved SAK recovery belongs to another firmware.");
        }
        Map<Integer, byte[]> original = validated(RawNciCodec.decodeConfiguration(journal.getString("original", null)));
        Map<Integer, byte[]> requested = validated(RawNciCodec.decodeConfiguration(journal.getString("requested", null)));
        boolean auto = onLock();
        Map<Integer, byte[]> current = read("READ_BEFORE_RESTORE", report, false, auto);
        if (sameProfile(original, current)) {
            if (auto) port.restoreRoutes(report);
            confirmOriginal(original, report);
            return;
        }
        // Only a rollback in the same activation may handle a partially applied profile.
        // On unlock or restart the complete profile must still belong to this session.
        if (auto && (!immediateRollback || journal.getBoolean("disabled", false))
                && !sameProfile(requested, current)) {
            throw new IllegalStateException("Auto profile changed. Recovery retained.");
        }
        if (!auto && original.get(0x33).length == 0 && journal.getBoolean("disabled", false)) {
            throw new IllegalStateException("The original empty NFC identifier has not returned. "
                    + "Restart NFC and reopen Emula to verify recovery.");
        }
        boolean normalized = journal.getInt("observed_sak", -1) == (current.get(0x32)[0] & 255)
                && onlySakDiffers(requested, current);
        // A partially applied profile must contain only values from this session.
        for (int id : original.keySet()) {
            if (id == 0x32 && normalized) continue;
            if (!Arrays.equals(current.get(id), original.get(id)) && !Arrays.equals(current.get(id), requested.get(id))) {
                throw new IllegalStateException("Another NFC profile is active. Recovery retained.");
            }
        }
        // Disable needs a valid UID argument even when Android clears NFCID1 to zero length.
        byte[] uid = original.get(0x33);
        OemNfcController.EmulationProfile profile = new OemNfcController.EmulationProfile(
                auto ? "restore Auto" : "restore manual SAK",
                original.get(0x30)[0], original.get(0x31)[0], original.get(0x32)[0], original.get(0x58)[0]);
        // Persist the attempt first. The service may change the controller and then throw.
        if (auto) commit(journal.edit().putBoolean("disabled", true));
        port.configure(false, uid.length == 0 ? new byte[4] : uid, profile, original.get(0x59), report);
        if (auto) port.restoreRoutes(report);
        else commit(journal.edit().putBoolean("disabled", true));
        if (!sameProfile(original, read("VERIFY_RESTORE", report, true, auto))) {
            throw new IllegalStateException("The original NFC profile has not returned. Recovery retained.");
        }
        confirmOriginal(original, report);
    }
}
