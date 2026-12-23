package dev.dunno.emula;

import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Map;
import java.util.function.IntSupplier;

/** Read-only retirement of a guarded Xiaomi 13T journal displaced by the idle profile. */
final class AristotleUidRecovery implements LegacyNfcController.UidStartupCheck {
    private static final String BOOT = "aristotle_idle_boot";
    private static final String RECORD = "aristotle_idle_record";
    private static final String ARCHIVE = "aristotle_archived_uid_record";
    private static final byte[] IDLE_UID = {8, 0, 0, 0};

    private final SharedPreferences legacy;
    private final String firmware;
    private final UidRetrySession retry;
    private final Map<Integer, byte[]> original;
    private final IntSupplier bootCount;
    private boolean archived;

    AristotleUidRecovery(SharedPreferences legacy, String firmware, UidRetrySession retry,
            Map<Integer, byte[]> original, IntSupplier bootCount) {
        this.legacy = legacy;
        this.firmware = firmware;
        this.retry = retry;
        this.original = original;
        this.bootCount = bootCount;
    }

    boolean archived() { return archived; }

    static void clearCheckpoint(SharedPreferences.Editor edit) {
        edit.remove(BOOT).remove(RECORD);
    }

    static String status(SharedPreferences legacy, String firmware) {
        String archive = legacy.getString(ARCHIVE, "");
        return "\nXiaomi 13T UID restart checkpoint: " + (legacy.contains(BOOT) ? "saved" : "none")
                + "\nXiaomi 13T old UID record archived on this firmware: "
                + (archive.startsWith(firmware + "\n") ? "yes" : "no");
    }

    // Both observed reads had this shape. TB1 varied across launches, never within a pair.
    // These values are comparison evidence only and must never become a restore payload.
    private static boolean idle(Map<Integer, byte[]> values) {
        return Arrays.equals(LegacyNfcController.validatedSnapshotUid(values), IDLE_UID)
                && values.get(0x30)[0] == 4 && values.get(0x31)[0] == 0 && values.get(0x32)[0] == 0x20
                && (values.get(0x58)[0] == 0x40 || values.get(0x58)[0] == 0x41)
                && values.get(0x59).length == 0 && values.get(0x85)[0] == 1;
    }

    private boolean sameRecord() {
        if (firmware == null || firmware.isBlank() || "unknown".equalsIgnoreCase(firmware)
                || !firmware.equals(legacy.getString("catalog_snapshot_firmware", null))
                || !retry.id.equals(UidRetrySession.pendingId(legacy))
                || legacy.getBoolean("manual_sak", false)) return false;
        UidRetrySession saved = UidRetrySession.load(legacy);
        return saved != null && Arrays.equals(saved.target, retry.target)
                && RawNciCodec.encodeConfiguration(original).equals(legacy.getString("original_configuration", null));
    }

    @Override public boolean archiveIfIdle(Map<Integer, byte[]> first, LegacyNfcController.ProfileReader confirm,
            RawOperationReport report) throws Exception {
        if (report.operation != RawOperationReport.Operation.STARTUP_PENDING_RESTORE
                || report.candidate != RawOperationReport.Candidate.UID_ONLY
                || !OemUidRetry.validBaseline(original, retry.target)
                || Arrays.equals(original.get(0x33), IDLE_UID) || Arrays.equals(retry.target, IDLE_UID)
                || !idle(first) || original.get(0x30)[0] == 4 || original.get(0x31)[0] == 0
                || original.get(0x32)[0] != 0x20 || original.get(0x59).length != 0
                || original.get(0x85)[0] != 1 || !sameRecord()) return false;

        int boot;
        try { boot = bootCount.getAsInt(); }
        catch (SecurityException unavailable) { boot = -1; }
        String snapshot = legacy.getString("original_configuration", null);
        String record = firmware + "\n" + retry.id + "\n" + Hex.bytes(retry.target) + "\n" + snapshot;
        int firstBoot = legacy.getInt(BOOT, -1);
        if (boot < 0 || boot < firstBoot || (legacy.contains(BOOT) && firstBoot < 0)
                || (legacy.contains(RECORD) && !record.equals(legacy.getString(RECORD, null)))
                || legacy.contains(RECORD) != legacy.contains(BOOT)) {
            report.result = "RESTART_UNVERIFIED";
            throw new IllegalStateException("Could not verify the restart for this UID record. Recovery remains pending.");
        }
        if (boot != firstBoot) {
            report.stage = "CONFIRM_IDLE_PROFILE";
            report.result = "IDLE_PROFILE_UNVERIFIED";
            Map<Integer, byte[]> second = confirm.read();
            if (!idle(second) || !LegacyNfcController.uidSnapshotEquals(first, second) || !sameRecord()) {
                throw new IllegalStateException("The NFC checks or the saved UID record changed. Recovery remains pending.");
            }
        }
        if (firstBoot < 0) {
            SharedPreferences.Editor edit = legacy.edit().putString(RECORD, record).putInt(BOOT, boot);
            if (!edit.commit()) {
                SharedPreferences.Editor undo = legacy.edit();
                clearCheckpoint(undo);
                undo.apply();
                throw new IllegalStateException("Could not save the UID restart checkpoint.");
            }
        }
        if (firstBoot < 0 || firstBoot == boot) {
            report.result = "RESTART_REQUIRED";
            report.notes.add("Idle profile observed. Waiting for a later boot with the same UID record. No SET sent.");
            throw new IllegalStateException("Restart the phone once, then open Emula with NFC on, away from readers.");
        }

        // Keep a private copy and retire the live journal in the same commit.
        String previousArchive = legacy.getString(ARCHIVE, null);
        SharedPreferences.Editor edit = legacy.edit().putString(ARCHIVE, record)
                .putBoolean("pending_restore", false).putBoolean("pending_unverified", false)
                .remove("uid_only_session").remove("original_configuration").remove("catalog_snapshot_firmware");
        UidRetrySession.store(edit, null);
        if (!edit.commit()) {
            // A failed commit may already have changed the in-memory preferences.
            SharedPreferences.Editor undo = legacy.edit()
                    .putBoolean("pending_restore", true).putBoolean("pending_unverified", true)
                    .putBoolean("uid_only_session", true).putString("original_configuration", snapshot)
                    .putString("catalog_snapshot_firmware", firmware);
            if (previousArchive == null) undo.remove(ARCHIVE);
            else undo.putString(ARCHIVE, previousArchive);
            UidRetrySession.store(undo, retry);
            undo.putString(RECORD, record).putInt(BOOT, firstBoot).apply();
            throw new IllegalStateException("Could not archive the previous UID record.");
        }
        archived = true;
        report.result = "STALE_UID_RECORD_ARCHIVED_AFTER_RESTART";
        report.notes.add("Two stable idle reads before and after restart. Old record archived without a SET. "
                + "Original configuration and external reader behavior remain unverified.");
        return true;
    }
}
