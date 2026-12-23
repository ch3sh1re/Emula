package dev.dunno.emula;

import java.util.Arrays;
import java.util.Map;

/** Redmi Note 13 Pro 5G. Keep routing evidence separate from permission to write. */
final class GarnetNfc {
    private GarnetNfc() {}

    static boolean preferRaw(boolean transitPending, boolean rawSession, boolean rawKnown,
            boolean rawAvailable, boolean rawStub) {
        if (transitPending) return false;
        // A timeout on an unknown service must never switch writers. Older reviewed
        // services have no command forwarding or callback registration at all.
        return rawSession || rawKnown || (rawAvailable && !rawStub);
    }

    // The reported inactive RF state is only a comparison, never a payload or a file snapshot.
    private static boolean inactive(LegacyNfcDiagnostics.ProbeResult probe) {
        if (OemUidRetry.completeUid(probe) == null) return false;
        Map<Integer, byte[]> values = probe.configuration;
        return values.get(0x30)[0] == 4 && values.get(0x31)[0] == 0 && values.get(0x32)[0] == 0x20
                && Arrays.equals(values.get(0x33), new byte[] {8, 0, 0, 0})
                && values.get(0x58)[0] == 0x41 && values.get(0x59).length == 0
                && values.get(0x85)[0] == 1;
    }

    private static boolean checkInactive(XiaomiNfcController.ConfigApi api, OemOperationReport report) {
        try {
            // A busy controller on another implementation can also report 255.
            if (!api.garnetRestartBlocked() || !api.nfcReady()) return false;
            LegacyNfcDiagnostics.ProbeResult probe = api.garnetProbe();
            if (probe != null) report.notes.add(report.stage + "\n" + probe.detailedSummary);
            return inactive(probe);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            report.notes.add("Garnet read failed: " + failure);
            return false;
        }
    }

    static void checkRejectedReset(XiaomiNfcController.ConfigApi api, XiaomiNfcController.Store store,
            XiaomiNfcController.Recovery pending, OemOperationReport report, Exception rejection) {
        int boot = api.garnetBoot();
        if (boot < 0) return;
        report.stage = "GARNET_CHECK_REJECTED_RESET";
        if (!checkInactive(api, report)) {
            report.result = "GARNET_INACTIVE_STATE_UNVERIFIED";
            return;
        }
        store.save(new XiaomiNfcController.Recovery(pending.fingerprint, null, false, boot));
        report.result = "GARNET_RESTART_REQUIRED";
        throw new IllegalStateException("NXP rejected reset (255). Restart the phone once, "
                + "then open Emula with NFC on, away from cards and readers.", rejection);
    }

    static void checkRestart(XiaomiNfcController.ConfigApi api, XiaomiNfcController.Store store,
            XiaomiNfcController.Recovery pending, OemOperationReport report) {
        report.snapshotState = "FACTORY_RESET_PENDING";
        report.stage = "GARNET_CHECK_AFTER_RESTART";
        int boot = api.garnetBoot();
        report.notes.add("Previous startup removal returned 255. Checkpoint boot " + pending.rejectedBoot
                + ", current boot " + boot + ". No setter invoked.");
        if (boot < pending.rejectedBoot) {
            report.result = "GARNET_BOOT_UNVERIFIED";
            throw new IllegalStateException("Could not verify the restart. Recovery remains pending.");
        }
        if (boot == pending.rejectedBoot) {
            report.result = "GARNET_RESTART_REQUIRED";
            throw new IllegalStateException("Restart the phone once, then open Emula with NFC on, "
                    + "away from cards and readers.");
        }
        if (!checkInactive(api, report)) {
            report.result = "GARNET_INACTIVE_STATE_UNVERIFIED";
            throw new IllegalStateException("Could not verify inactive NFC after restart. Recovery remains pending.");
        }
        store.archive(pending);
        report.snapshotState = "ARCHIVED_AFTER_RESTART";
        report.result = "GARNET_INACTIVE_READBACK_MATCHED";
        report.notes.add("All seven fields matched before and after restart. Transit file removal unverified.");
        report.stage = "COMPLETE";
    }
}
