package dev.dunno.emula;

import android.content.Context;
import android.nfc.NfcAdapter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Arrays;

/** OEM first, with explicit experimental raw activation and exact snapshot restoration. */
final class WatchHardwareBackend implements WatchNfcSession.Backend {
    private static final int[] MODIFIED_PARAMETERS = {0x85, 0x30, 0x31, 0x32, 0x33, 0x58};
    private final Context context;
    private final StringBuilder evidence;

    WatchHardwareBackend(Context context, StringBuilder evidence) {
        this.context = context;
        this.evidence = evidence;
    }

    @Override
    public boolean hasOem() {
        return OemNfcController.inspectCapabilities(context).androidOemExtension;
    }

    @Override
    public String snapshot(WatchNfcSession.Path path, byte[] uid) throws Exception {
        if (WatchActivationPolicy.select(android.os.Build.VERSION.SDK_INT,
                context.getPackageManager().hasSystemFeature("android.hardware.type.watch"),
                false, LegacyNfcDiagnostics.isRawNciApiAvailable(context),
                !"UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context))) == null) {
            throw new IllegalStateException("Experimental NFC requires an Android 15+ watch with raw NFC and polling control");
        }
        if (path == WatchNfcSession.Path.WATCH_NFC_A) {
            if (WatchNfcRuntime.path(context, uid.length) != path) {
                throw new IllegalStateException("Galaxy Watch7 profile unavailable");
            }
            return watchProfile(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG, uid, null);
        }
        LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
        evidence.append("\nBEFORE RAW WRITE\n").append(probe.detailedSummary).append('\n');
        if (!LegacyNfcController.isCompleteExperimentalSnapshot(probe.configuration)) {
            throw new IllegalStateException("Original NFC configuration is incomplete; raw write cancelled");
        }
        Map<Integer, byte[]> modified = new LinkedHashMap<>();
        for (int id : MODIFIED_PARAMETERS) modified.put(id, probe.configuration.get(id));
        return RawNciCodec.encodeConfiguration(modified);
    }

    @Override
    public void activate(WatchNfcSession.Path path, byte[] uid, String snapshot) throws Exception {
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
        }
        if (path == WatchNfcSession.Path.WATCH_NFC_A) {
            watchProfile(RawOperationReport.Operation.ACTIVATE, uid, snapshot);
            return;
        }
        if (path == WatchNfcSession.Path.RAW) {
            try {
                LegacyNfcController.setCardEnabled(context, uid, true,
                        RawOperationReport.Operation.ACTIVATE, true,
                        RawNciCodec.decodeConfiguration(snapshot));
            } finally {
                evidence.append("\nEXPERIMENTAL RAW ACTIVATION\n")
                        .append(LegacyNfcController.lastOperationDetailed());
            }
            return;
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
        if (pending.path == WatchNfcSession.Path.WATCH_NFC_A) {
            watchProfile(pending.active ? RawOperationReport.Operation.DEACTIVATE
                    : RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE, null, pending.snapshot);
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
                if (alreadyRestored) LegacyNfcController.recordAlreadyRestored(
                        RawOperationReport.Operation.DEACTIVATE, probe);
            } catch (Exception readFailure) {
                evidence.append("\nRestore pre-read failed: ").append(readFailure);
            }
            if (!alreadyRestored) LegacyNfcController.setCardEnabled(context, new byte[4], false,
                    RawOperationReport.Operation.DEACTIVATE, true, original);
        } finally {
            evidence.append("\nRAW RESTORE\n").append(LegacyNfcController.lastOperationDetailed());
        }
    }

    private String watchProfile(RawOperationReport.Operation operation, byte[] uid, String snapshot)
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
                WatchNfcAProfile profile = new WatchNfcAProfile(io, polling, report, () -> Thread.sleep(500));
                if (snapshot == null) return profile.snapshot(uid);
                profile.apply(snapshot, uid);
                return null;
            }
        } catch (Exception failure) {
            report.primaryFailure = failure.toString();
            report.result = "WATCH_NFC_A_FAILED";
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
