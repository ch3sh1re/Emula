package dev.dunno.emula;

import android.content.Context;
import android.nfc.NfcAdapter;
import android.os.SystemClock;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Arrays;

/** Executes the chosen watch path and restores the configuration saved for that session. */
final class WatchHardwareBackend implements WatchNfcSession.Backend {
    private final Context context;
    private final StringBuilder evidence;

    WatchHardwareBackend(Context context, StringBuilder evidence) {
        this.context = context;
        this.evidence = evidence;
    }

    static WatchResumeCheck readOnResume(Context context, NfcAdapter adapter, long revision,
            SavedCard card, OemOperationReport activation) {
        RawOperationReport report = new RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
        report.stage = "WATCH_RESUME";
        WatchResumeCheck.Status status = WatchResumeCheck.Status.UNVERIFIED;
        try {
            WatchNfcRuntime.requireNfc(context, adapter);
            if (card == null) throw new IllegalStateException("Active card unavailable");
            // One GET only. Do not pause polling or fall back to per-field retries.
            try (LegacyNfcController.RawNciSession io = LegacyNfcController.RawNciSession.open(adapter)) {
                Map<Integer, byte[]> now = io.readConfiguration(WatchResumeCheck.parameters(), report,
                        report.operation, null, report.stage);
                status = WatchResumeCheck.compare(card.uid, activation == null || activation.androidReadback == null
                        ? null : activation.androidReadback.configuration, now);
            }
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            report.primaryFailure = failure.toString();
        }
        report.result = status.name();
        return new WatchResumeCheck(revision, status, java.time.Instant.now() + "\n"
                + report.format(true, "WATCH RESUME READBACK"));
    }

    @Override
    public String snapshot(WatchNfcSession.Path path) throws Exception {
        if (!path.isRaw() || WatchNfcRuntime.path(context) != path) {
            throw new IllegalStateException("Raw NFC profile unavailable");
        }
        if (path == WatchNfcSession.Path.WATCH_NFC_A) {
            return watchProfile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG, WatchNfcAProfile::snapshot);
        }
        LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
        evidence.append("\nBEFORE RAW WRITE\n").append(probe.detailedSummary).append('\n');
        if (!LegacyNfcController.isCompleteExperimentalSnapshot(probe.configuration)) {
            throw new IllegalStateException("Original NFC configuration is incomplete; raw write cancelled");
        }
        Map<Integer, byte[]> modified = new LinkedHashMap<>();
        for (int id : WatchNfcAProfile.legacyParameters()) modified.put(id, probe.configuration.get(id));
        return RawNciCodec.encodeConfiguration(modified);
    }

    @Override public long elapsedRealtime() { return SystemClock.elapsedRealtime(); }

    @Override
    public String fallbackSnapshot(WatchNfcSession.ProfileFailure reason, String restored) throws Exception {
        evidence.append("\nWATCH NFC-A → RAW fallback: ").append(reason.getMessage()).append('\n');
        WatchNfcRuntime.requireNfc(context, NfcAdapter.getDefaultAdapter(context));
        if (WatchNfcRuntime.path(context) != WatchNfcSession.Path.WATCH_NFC_A) {
            throw new IllegalStateException("Watch7 raw fallback unavailable");
        }
        return watchProfile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG,
                profile -> profile.fallbackSnapshot(restored));
    }

    @Override
    public void activate(WatchNfcSession.Path path, byte[] uid, Integer sak, String snapshot) throws Exception {
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
        }
        if (path == WatchNfcSession.Path.WATCH_NFC_A) {
            watchProfile(RawOperationReport.Operation.ACTIVATE, profile -> {
                profile.apply(snapshot, uid, sak);
                return null;
            });
            return;
        }
        if (path == WatchNfcSession.Path.RAW) {
            try {
                LegacyNfcController.setCardEnabled(context, uid, true,
                        RawOperationReport.Operation.ACTIVATE, true,
                        RawNciCodec.decodeConfiguration(snapshot),
                        false, sak);
            } finally {
                evidence.append("\nEXPERIMENTAL RAW ACTIVATION\n")
                        .append(LegacyNfcController.lastOperationDetailed());
            }
            return;
        }
        if (sak != null) {
            throw new IllegalStateException("Custom SAK requires Raw mode or Watch NFC-A profile");
        }
        try {
            OemNfcController.setCardEnabled(context, uid, true);
            // The AOSP service can return OK without propagating individual SET statuses.
            // Read back when the firmware exposes raw GET; never infer reader activation.
            OemOperationReport report = OemNfcController.getLastOperationReport();
            boolean androidProfile = report != null && report.isCompletedAndroidCall();
            if (androidProfile) report.androidReadbackStatus = "UNAVAILABLE";
            LegacyNfcDiagnostics.ProbeResult readback = null;
            if (LegacyNfcDiagnostics.isRawNciApiAvailable(context)) {
                try {
                    readback = LegacyNfcDiagnostics.runReadOnlyProbe(context);
                    if (androidProfile) report.recordAndroidReadback(readback);
                    else evidence.append("\nOEM READBACK\n").append(readback.detailedSummary);
                } catch (Exception readFailure) {
                    if (readFailure instanceof InterruptedException) Thread.currentThread().interrupt();
                    evidence.append("\nOEM readback unavailable: ").append(readFailure);
                }
            }
            if (readback != null && readback.configuration.containsKey(0x33)
                    && !Arrays.equals(uid, readback.configuration.get(0x33))) {
                throw new IllegalStateException("OEM API reported success, but UID readback did not match");
            }
        } finally {
            evidence.append("\nOEM ACTIVATION\n").append(OemNfcController.lastOperationDetailed());
        }
    }

    @Override
    public void restore(WatchNfcSession.Pending pending) throws Exception {
        RawOperationReport.Operation operation = pending.active ? RawOperationReport.Operation.DEACTIVATE
                : RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE;
        if (pending.path == WatchNfcSession.Path.WATCH_NFC_A) {
            watchProfile(operation, profile -> {
                profile.apply(pending.snapshot, null, pending.watchSak);
                return null;
            });
            return;
        }
        if (pending.path == WatchNfcSession.Path.OEM) {
            try {
                OemNfcController.restoreDefaults(context);
            } finally {
                evidence.append("\nOEM RESTORE\n").append(OemNfcController.lastOperationDetailed());
            }
            return;
        }
        try {
            Map<Integer, byte[]> original = RawNciCodec.decodeConfiguration(pending.snapshot);
            if (!LegacyNfcController.isCompleteExperimentalSnapshot(original)) {
                throw new IllegalStateException("Saved NFC snapshot is incomplete; restore blocked");
            }
            boolean alreadyRestored = false;
            try {
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
                evidence.append("\nBEFORE RESTORE\n").append(probe.detailedSummary);
                alreadyRestored = LegacyNfcController.configurationEquals(original, probe.configuration);
                if (alreadyRestored) LegacyNfcController.recordAlreadyRestored(operation, probe);
            } catch (Exception readFailure) {
                evidence.append("\nRestore pre-read failed: ").append(readFailure);
            }
            if (!alreadyRestored) LegacyNfcController.setCardEnabled(context, new byte[4], false,
                    operation, true, original);
        } finally {
            evidence.append("\nRAW RESTORE\n").append(LegacyNfcController.lastOperationDetailed());
        }
    }

    private interface ProfileAction {
        String run(WatchNfcAProfile profile) throws Exception;
    }

    private String watchProfile(RawOperationReport.Operation operation, ProfileAction action)
            throws Exception {
        RawOperationReport report = new RawOperationReport(operation);
        report.candidate = RawOperationReport.Candidate.WATCH_NFC_A;
        try {
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
            if (adapter == null || !adapter.isEnabled()) throw new IllegalStateException("NFC unavailable");
            LegacyNfcController.PollingControl polling =
                    LegacyNfcController.PollingControl.resolve(context, adapter, true);
            if (polling == null) throw new IllegalStateException("Polling control unavailable");
            report.pollingMethod = polling.method;
            try (LegacyNfcController.RawNciSession io = LegacyNfcController.RawNciSession.open(adapter)) {
                return action.run(new WatchNfcAProfile(io, polling, report, () -> Thread.sleep(500)));
            }
        } catch (Exception failure) {
            report.primaryFailure = failure.toString();
            if (report.result == null) report.result = "WATCH_NFC_A_FAILED";
            if (operation == RawOperationReport.Operation.ACTIVATE
                    && report.requests.stream().noneMatch(r -> "SET_CONFIG".equals(r.command))) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new WatchNfcSession.BeforeWriteFailure(failure);
            }
            throw failure;
        } finally {
            LegacyNfcController.recordOperation(report);
            evidence.append("\nWATCH NFC-A\n").append(report.formatDetailed());
        }
    }
}
