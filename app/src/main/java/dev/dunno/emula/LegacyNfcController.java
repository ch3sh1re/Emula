package dev.dunno.emula;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Experimental raw NCI fallback. The supported OEM API remains the primary path. */
@SuppressLint("PrivateApi")
final class LegacyNfcController {
    private static final int MESSAGE_TYPE_COMMAND = 1;
    private static final int CORE_GID = 0;
    private static final int CORE_SET_CONFIG_OID = 2;
    private static final int CORE_GET_CONFIG_OID = 3;
    private static final int TRANSPORT_OK = 0;
    private static final long RESPONSE_TIMEOUT_SECONDS = 4;
    private static final long ROUTING_SETTLE_MILLIS = 500;
    private static final long ACTIVITY_RESUME_TIMEOUT_MILLIS = 2_000;
    private static final int[] EXPERIMENTAL_SNAPSHOT_PARAMETERS = {
            0x85, 0x30, 0x31, 0x32, 0x33, 0x58
    };

    private static volatile RawOperationReport lastOperationReport;
    private static volatile RawOperationReport.Candidate activeCandidate;
    private static volatile byte[] uidOnlyBaseline;

    private LegacyNfcController() {}

    static boolean isExperimentalAvailable(Context context) {
        return RawNfcDeviceCatalog.isSupported(Build.MANUFACTURER, Build.MODEL)
                && LegacyNfcDiagnostics.isRawNciApiAvailable(context);
    }

    static String pollingMethod(Context context) {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        if (adapter == null) return "UNAVAILABLE";
        PollingControl control = PollingControl.resolve(context, adapter, true);
        return control == null ? "UNAVAILABLE" : control.method;
    }

    enum UidPolling {
        DEFAULT, ADAPTER, VIVO_OEM;

        static UidPolling forVivo(Context context) {
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
            if (PollingControl.adapterPause(adapter, null) != null) return ADAPTER;
            return PollingControl.vivoOem(adapter, null, null) != null ? VIVO_OEM : DEFAULT;
        }

        PollingControl resolve(NfcAdapter adapter, Activity activity, RawOperationReport report) {
            return switch (this) {
                case ADAPTER -> PollingControl.adapterPause(adapter, activity);
                case VIVO_OEM -> PollingControl.vivoOem(adapter, activity, report);
                case DEFAULT -> new DiscoveryTechnologyPollingControl(adapter, activity);
            };
        }
    }

    static boolean isCompleteExperimentalSnapshot(Map<Integer, byte[]> configuration) {
        if (configuration == null) return false;
        for (int id : EXPERIMENTAL_SNAPSHOT_PARAMETERS) {
            if (configuration.get(id) == null) return false;
        }
        return true;
    }

    static RawOperationReport getLastOperationReport() {
        return lastOperationReport;
    }

    static void recordOperation(RawOperationReport report) {
        lastOperationReport = report;
    }

    /** A scoped backend rejected preparation before entering any raw writer. */
    static void recordPreparationFailure(RawOperationReport report, Exception failure) {
        report.result = "PREPARATION_FAILED";
        report.primaryFailure = describeFailure(failure);
        report.notes.add("Raw preparation stopped before the writer; no raw SET was sent.");
        lastOperationReport = report;
    }

    static void recordAlreadyRestored(RawOperationReport.Operation operation,
            LegacyNfcDiagnostics.ProbeResult probe) {
        recordAlreadyRestored(operation, probe, RawOperationReport.Candidate.LEGACY_PROFILE);
    }

    static void recordAlreadyRestored(RawOperationReport.Operation operation,
            LegacyNfcDiagnostics.ProbeResult probe, RawOperationReport.Candidate candidate) {
        RawOperationReport report = new RawOperationReport(operation);
        report.candidate = candidate;
        report.stage = "COMPLETE";
        report.result = "ORIGINAL_CONFIG_ALREADY_PRESENT";
        report.notes.add("Read-only GET_CONFIG matches every saved parameter; no SET was sent.");
        report.notes.add(probe.detailedSummary);
        activeCandidate = null;
        uidOnlyBaseline = null;
        lastOperationReport = report;
    }

    static String lastOperationForDisplay() {
        RawOperationReport report = lastOperationReport;
        return report == null ? "LAST NFC OPERATION\n\nNone yet" : report.formatForDisplay();
    }

    static String lastOperationDetailed() {
        RawOperationReport report = lastOperationReport;
        return report == null ? "LAST NFC OPERATION\n\nNone yet" : report.formatDetailed();
    }

    static String lastFailureSummary(Throwable fallback) {
        RawOperationReport report = lastOperationReport;
        if (report != null && report.primaryFailure != null) {
            return report.shortFailureSummary();
        }
        return describeFailure(fallback);
    }

    static void attachRollback(RawOperationReport primary, RawOperationReport rollback,
            Throwable rollbackFailure) {
        if (primary == null) return;
        primary.rollback = rollback;
        if (rollbackFailure != null) {
            primary.rollbackFailure = describeFailure(rollbackFailure);
        } else if (rollback != null && rollback.primaryFailure != null) {
            primary.rollbackFailure = rollback.primaryFailure;
        }
        lastOperationReport = primary;
    }

    static ActivationResult setCardEnabled(Context context, byte[] uid, boolean enable)
            throws Exception {
        return setCardEnabled(context, uid, enable,
                enable ? RawOperationReport.Operation.ACTIVATE
                        : RawOperationReport.Operation.DEACTIVATE);
    }

    static ActivationResult setCardEnabled(Context context, byte[] uid, boolean enable,
            RawOperationReport.Operation operation) throws Exception {
        return setCardEnabled(context, uid, enable, operation, false, null);
    }

    static ActivationResult setCardEnabled(Context context, byte[] uid, boolean enable,
            RawOperationReport.Operation operation, boolean allowUnverified,
            Map<Integer, byte[]> originalConfiguration) throws Exception {
        return setCardEnabled(context, uid, enable, operation, allowUnverified,
                originalConfiguration, false);
    }

    /** Explicit OnePlus recovery trial: UID-only, persisted baseline, no legacy fallback. */
    static ActivationResult setUidSnapshotEnabled(Context context, byte[] uid, boolean enable,
            RawOperationReport.Operation operation, Map<Integer, byte[]> original) throws Exception {
        return setCardEnabled(context, uid, enable, operation, false, original, true);
    }

    static ActivationResult setCardEnabled(Context context, byte[] uid, boolean enable,
            RawOperationReport.Operation operation, boolean allowUnverified,
            Map<Integer, byte[]> originalConfiguration, boolean uidSnapshot) throws Exception {
        return setCardEnabled(context, uid, enable, operation, allowUnverified, originalConfiguration,
                uidSnapshot, null);
    }

    static ActivationResult setCardEnabled(Context context, byte[] uid, boolean enable,
            RawOperationReport.Operation operation, boolean allowUnverified,
            Map<Integer, byte[]> originalConfiguration, boolean uidSnapshot, Integer sak) throws Exception {
        return setCardEnabled(context, uid, enable, operation, allowUnverified, originalConfiguration,
                uidSnapshot, sak, null, UidPolling.DEFAULT, null);
    }

    static ActivationResult setCardEnabled(Context context, byte[] uid, boolean enable,
            RawOperationReport.Operation operation, boolean allowUnverified,
            Map<Integer, byte[]> originalConfiguration, boolean uidSnapshot, Integer sak,
            byte[] retryTarget, UidPolling uidPolling, UidStartupCheck startupCheck) throws Exception {
        RawOperationReport report = new RawOperationReport(operation);
        lastOperationReport = report;
        try {
            if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
                throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
            }
            if (retryTarget != null && (!allowUnverified || !uidSnapshot
                    || !UidCodec.isSupportedLength(retryTarget.length)
                    || (enable && !Arrays.equals(uid, retryTarget)))) {
                throw new IllegalStateException("Invalid UID retry transaction");
            }
            if (sak != null && (!enable || uidSnapshot || !isCompleteExperimentalSnapshot(originalConfiguration)
                    || RawNfcDeviceCatalog.prefersUidOnly(Build.MANUFACTURER, Build.MODEL))) {
                throw new IllegalStateException("Custom SAK requires a full Raw profile and a recovery snapshot");
            }
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
            if (adapter == null) throw new IllegalStateException("NFC is unavailable");
            if (!adapter.isEnabled()) throw new IllegalStateException("NFC is disabled");

            boolean catalogued = RawNfcDeviceCatalog.isSupported(
                    Build.MANUFACTURER, Build.MODEL);
            if (!catalogued && !allowUnverified) {
                throw new IllegalStateException("Raw NCI device is not supported");
            }
            if (allowUnverified && !isCompleteExperimentalSnapshot(originalConfiguration)) {
                throw new IllegalStateException(
                        "Original NFC configuration snapshot is incomplete");
            }
            boolean onePlusUid = uidSnapshot && OnePlusLegacyRecovery.supportsUidSnapshot(
                    Build.VERSION.SDK_INT, Build.FINGERPRINT);
            boolean experimentalUidTrial = allowUnverified && uidSnapshot;
            boolean catalogUidTrial = experimentalUidTrial || RawNfcDeviceCatalog.supportsUidSnapshotTrial(
                    Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL);
            if (uidSnapshot) report.candidate = RawOperationReport.Candidate.UID_ONLY;
            if (uidSnapshot && ((!onePlusUid && !catalogUidTrial
                    && !RawNfcDeviceCatalog.prefersUidOnly(Build.MANUFACTURER, Build.MODEL))
                    || !isCompleteExperimentalSnapshot(originalConfiguration)
                    || originalConfiguration.get(0x59) == null || !(context instanceof Activity))) {
                throw new IllegalStateException("UID snapshot trial requires a supported device, "
                        + "a foreground Activity and a full baseline");
            }
            if (onePlusUid) {
                report.stage = "CHECK_ONEPLUS_HCE_MODE";
                OnePlusVendorNfcController.requireIdleAccessCard(context);
            }
            if (allowUnverified) {
                report.notes.add("Unverified device opt-in for "
                        + Build.MANUFACTURER + " " + Build.MODEL);
            }

            PollingControl pollingControl;
            if (uidPolling != UidPolling.DEFAULT) {
                if (!experimentalUidTrial || !NfcFirmwareProfiles.vivoX300ProTrial()
                        || (uidPolling == UidPolling.VIVO_OEM && retryTarget == null)) {
                    throw new IllegalStateException("Invalid polling method or missing saved UID for vivo trial");
                }
                pollingControl = uidPolling.resolve(adapter, (Activity) context, report);
                if (pollingControl == null) report.notes.add("Saved polling method unavailable: " + uidPolling);
            } else if (uidSnapshot && (!experimentalUidTrial || NfcFirmwareProfiles.foregroundUidTrial())) {
                pollingControl = new DiscoveryTechnologyPollingControl(adapter, (Activity) context);
            } else {
                pollingControl = PollingControl.resolve(context, adapter, allowUnverified);
            }
            report.pollingMethod = pollingControl == null ? "UNAVAILABLE" : pollingControl.method;
            if (experimentalUidTrial && pollingControl == null) throw new IllegalStateException("Polling control unavailable");
            if (pollingControl == null && RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
                    Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL)) {
                throw new IllegalStateException(
                        "The app must be in the foreground to pause NFC discovery");
            }

            try (RawNciSession session = RawNciSession.open(adapter)) {
                ActivationResult result;
                if (uidSnapshot) {
                    report.candidate = RawOperationReport.Candidate.UID_ONLY;
                    report.notes.add("Firmware-scoped raw recovery trial; only LA_NFCID1 may be written.");
                    ConfigurationIo io = retryTarget == null ? session
                            : new UidRetryGuard(session, originalConfiguration, retryTarget, enable,
                                    pollingControl::beforeUidWrite, NfcFirmwareProfiles.aristotleUidTrial(), startupCheck);
                    if (enable) {
                        uidOnlyBaseline = copy(originalConfiguration.get(0x33));
                        result = activateUidOnly(context, io, pollingControl, uid, report,
                                !onePlusUid && !catalogUidTrial);
                    } else {
                        restoreUidSnapshot(io, pollingControl, report, originalConfiguration,
                                () -> Thread.sleep(ROUTING_SETTLE_MILLIS), onePlusUid || catalogUidTrial);
                        activeCandidate = null;
                        uidOnlyBaseline = null;
                        result = new ActivationResult(false,
                                context.getString(R.string.legacy_standard_nfc_restored));
                    }
                } else if (!enable) {
                    result = SamsungHostRouting.restore(context, adapter, report, () -> restoreConfiguration(
                            context, session, pollingControl, operation, report,
                            allowUnverified, originalConfiguration));
                } else {
                    RawNfcDeviceCatalog.Profile catalog = applyProfileOverride(
                            allowUnverified
                                    ? RawNfcDeviceCatalog.profileForExperimental(Build.MANUFACTURER, Build.MODEL)
                                    : RawNfcDeviceCatalog.profileFor(Build.MANUFACTURER, Build.MODEL),
                            NfcProfileOverride.read(context));
                    EmulationProfile profile = resolveProfile(catalog, Build.FINGERPRINT, originalConfiguration);
                    if (sak != null) {
                        profile = profile.withSak(sak);
                        report.notes.add("Requested LA_SEL_INFO (SAK): " + CardSak.hex(sak));
                    }
                    if (RawNfcDeviceCatalog.prefersUidOnly(Build.MANUFACTURER, Build.MODEL)) {
                        result = activateUidOnlyThenLegacy(
                                context, session, pollingControl, uid, profile, report);
                    } else {
                        result = activateLegacy(context, session, pollingControl, uid, profile, report);
                    }
                }
                report.stage = "COMPLETE";
                return result;
            }
        } catch (Throwable failure) {
            if (report.primaryFailure == null) {
                report.primaryFailure = describeFailure(failure);
            }
            report.stage = "FAILED";
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException(report.shortFailureSummary(), failure);
        }
    }

    private static ActivationResult activateUidOnlyThenLegacy(Context context,
            RawNciSession session, PollingControl pollingControl, byte[] uid,
            EmulationProfile profile, RawOperationReport report) throws Exception {
        report.candidate = RawOperationReport.Candidate.UID_ONLY;
        try {
            return activateUidOnly(context, session, pollingControl, uid, report, true);
        } catch (Throwable uidOnlyFailure) {
            if (uidOnlyFailure instanceof InterruptedException) Thread.currentThread().interrupt();
            if (report.result == null) report.result = classifyUidOnlyFailure(report);
            report.notes.add("UID_ONLY failed: " + describeFailure(uidOnlyFailure));
            if (Boolean.FALSE.equals(report.pauseSucceeded)
                    || Boolean.FALSE.equals(report.resumeSucceeded)) {
                throw asException(uidOnlyFailure);
            }
            if (Boolean.TRUE.equals(report.resumeSucceeded)) {
                Thread.sleep(ROUTING_SETTLE_MILLIS);
            }

            // This is the existing OnePlus behavior, retained as a final compatibility fallback.
            report.candidate = RawOperationReport.Candidate.LEGACY_PROFILE;
            try {
                return activateLegacy(context, session, pollingControl, uid, profile, report);
            } catch (Throwable legacyFailure) {
                if (legacyFailure instanceof InterruptedException) Thread.currentThread().interrupt();
                legacyFailure.addSuppressed(uidOnlyFailure);
                throw asException(legacyFailure);
            }
        }
    }

    private static ActivationResult activateUidOnly(Context context, ConfigurationIo session,
            PollingControl pollingControl, byte[] uid, RawOperationReport report,
            boolean allowLiveReapply) throws Exception {
        applyUidOnly(session, pollingControl, uid, report, allowLiveReapply);
        return new ActivationResult(true, context.getString(R.string.legacy_uid_verified));
    }

    static void applyUidOnly(ConfigurationIo session, PollingControl pollingControl, byte[] uid,
            RawOperationReport report, boolean allowLiveReapply) throws Exception {
        report.stage = "UID_BEFORE";
        byte[] currentUid = session.readNfcid1(
                report, report.operation,
                RawOperationReport.Candidate.UID_ONLY, "UID_BEFORE");
        report.uidBefore = copy(currentUid);
        if (uidOnlyBaseline == null) uidOnlyBaseline = copy(currentUid);

        boolean paused = executeWithPollingPaused(pollingControl, report, () -> {
            report.stage = "SET_CONFIG";
            session.setConfig(RawNciCodec.uidOnlyPayload(uid), report,
                    report.operation,
                    RawOperationReport.Candidate.UID_ONLY, "SET_WHILE_PAUSED");
            activeCandidate = RawOperationReport.Candidate.UID_ONLY;
            report.stage = "UID_AFTER_SET";
            report.uidAfterSet = session.readNfcid1(
                    report, report.operation,
                    RawOperationReport.Candidate.UID_ONLY, "UID_AFTER_SET");
        });
        if (paused) Thread.sleep(ROUTING_SETTLE_MILLIS);

        report.stage = "UID_AFTER_RESUME";
        report.uidAfterResume = session.readNfcid1(
                report, report.operation,
                RawOperationReport.Candidate.UID_ONLY, "UID_AFTER_RESUME");
        if (!Arrays.equals(uid, report.uidAfterSet)) {
            report.result = "UID_READBACK_MISMATCH";
            throw new IllegalStateException("UID readback after SET did not match the target");
        }

        if (!Arrays.equals(uid, report.uidAfterResume)) {
            report.result = "UID_OVERWRITTEN_AFTER_RESUME";
            if (!allowLiveReapply) throw new IllegalStateException("The UID changed when NFC discovery resumed");
            report.stage = "POST_RESUME_REAPPLY";
            session.setConfig(RawNciCodec.uidOnlyPayload(uid), report,
                    RawOperationReport.Operation.POST_RESUME_REAPPLY,
                    RawOperationReport.Candidate.UID_ONLY, "POST_RESUME_REAPPLY");
            Thread.sleep(120);
            report.uidAfterReapply = session.readNfcid1(
                    report, RawOperationReport.Operation.POST_RESUME_REAPPLY,
                    RawOperationReport.Candidate.UID_ONLY, "UID_AFTER_REAPPLY");
            if (!Arrays.equals(uid, report.uidAfterReapply)) {
                throw new IllegalStateException(
                        "UID was overwritten after resume and reapply did not retain it");
            }
            report.result = "UID_ONLY_VERIFIED_AFTER_REAPPLY";
        } else {
            report.result = "UID_ONLY_VERIFIED";
        }
        activeCandidate = RawOperationReport.Candidate.UID_ONLY;
    }

    private static ActivationResult activateLegacy(Context context, RawNciSession session,
            PollingControl pollingControl, byte[] uid, EmulationProfile profile,
            RawOperationReport report) throws Exception {
        report.candidate = RawOperationReport.Candidate.LEGACY_PROFILE;
        SamsungHostRouting.activate(context, session.adapter, report);
        boolean paused = executeWithPollingPaused(pollingControl, report, () -> {
            report.stage = "SET_CONFIG";
            session.setConfig(profile.enabledConfig(uid), report,
                    report.operation,
                    RawOperationReport.Candidate.LEGACY_PROFILE, "SET_WHILE_PAUSED");
            activeCandidate = RawOperationReport.Candidate.LEGACY_PROFILE;
        });
        if (paused) Thread.sleep(ROUTING_SETTLE_MILLIS);
        SamsungHostRouting.verifyAfterResume(context, session.adapter, report);

        report.stage = "VERIFY_AFTER_RESUME";
        Verification verification = session.verifyEnabled(uid, profile, report,
                report.operation,
                RawOperationReport.Candidate.LEGACY_PROFILE, "VERIFY_AFTER_RESUME");
        if (!verification.exactProfile) {
            // Preserve the existing single live re-apply, but keep its failure in diagnostics.
            try {
                report.stage = "POST_RESUME_REAPPLY";
                session.setConfig(profile.enabledConfig(uid), report,
                        RawOperationReport.Operation.POST_RESUME_REAPPLY,
                        RawOperationReport.Candidate.LEGACY_PROFILE,
                        "POST_RESUME_REAPPLY");
                Thread.sleep(120);
                verification = session.verifyEnabled(uid, profile, report,
                        RawOperationReport.Operation.POST_RESUME_REAPPLY,
                        RawOperationReport.Candidate.LEGACY_PROFILE,
                        "VERIFY_AFTER_REAPPLY");
            } catch (Throwable liveSetFailure) {
                if (liveSetFailure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                report.notes.add("Legacy post-resume reapply failed: "
                        + describeFailure(liveSetFailure));
                AppLog.warning("Legacy live profile re-apply was rejected", liveSetFailure);
            }
        }

        if (!verification.uidMatches) {
            report.result = "UID_READBACK_MISMATCH";
            throw new IllegalStateException(
                    "The controller accepted the command but did not retain the UID");
        }
        if (profile.customSak && !verification.sakMatches) {
            report.result = "SAK_READBACK_MISMATCH";
            throw new IllegalStateException("The controller did not retain the requested SAK");
        }
        activeCandidate = RawOperationReport.Candidate.LEGACY_PROFILE;
        if (verification.exactProfile) {
            report.result = "LEGACY_PROFILE_VERIFIED";
            return new ActivationResult(true,
                    context.getString(R.string.legacy_exact_profile_verified));
        }
        report.result = "LEGACY_UID_VERIFIED";
        return new ActivationResult(true, context.getString(R.string.legacy_uid_verified));
    }

    private static ActivationResult restoreConfiguration(Context context, RawNciSession session,
            PollingControl pollingControl, RawOperationReport.Operation operation,
            RawOperationReport report, boolean allowUnverified,
            Map<Integer, byte[]> originalConfiguration) throws Exception {
        if (allowUnverified || originalConfiguration != null) {
            restoreExperimentalConfiguration(session, pollingControl, report, operation,
                    originalConfiguration, () -> Thread.sleep(ROUTING_SETTLE_MILLIS));
            activeCandidate = null;
            uidOnlyBaseline = null;
            return new ActivationResult(false, context.getString(
                    "ORIGINAL_CONFIG_ALREADY_PRESENT".equals(report.result)
                            ? R.string.legacy_reset_accepted
                            : R.string.legacy_standard_nfc_restored));
        }

        RawOperationReport.Candidate candidate = activeCandidate;
        if (candidate == null) {
            candidate = RawNfcDeviceCatalog.prefersUidOnly(Build.MANUFACTURER, Build.MODEL)
                    ? RawOperationReport.Candidate.UID_ONLY
                    : RawOperationReport.Candidate.LEGACY_PROFILE;
        }
        report.candidate = candidate;

        if (candidate == RawOperationReport.Candidate.UID_ONLY) {
            try {
                report.uidBefore = session.readNfcid1(
                        report, operation, candidate, "UID_BEFORE_RESTORE");
            } catch (Throwable readFailure) {
                report.notes.add("UID before restore unavailable: "
                        + describeFailure(readFailure));
            }
            byte[] baseline = copy(uidOnlyBaseline);
            byte[] restoreValue = baseline == null ? new byte[0] : baseline;
            boolean paused = executeWithPollingPaused(pollingControl, report, () -> {
                report.stage = "RESTORE_NFCID1";
                session.setConfig(RawNciCodec.nfcid1Payload(restoreValue), report,
                        operation, RawOperationReport.Candidate.UID_ONLY,
                        baseline == null ? "RESET_NFCID1" : "RESTORE_ORIGINAL_NFCID1");
            });
            if (paused) Thread.sleep(ROUTING_SETTLE_MILLIS);

            if (baseline != null) {
                report.uidAfterResume = session.readNfcid1(
                        report, operation, candidate, "UID_AFTER_RESTORE");
                if (!Arrays.equals(baseline, report.uidAfterResume)) {
                    report.result = "UID_RESTORE_MISMATCH";
                    throw new IllegalStateException("Original UID was not restored");
                }
                report.result = "ORIGINAL_UID_RESTORED";
            } else {
                report.result = "UID_ONLY_RESET_ACCEPTED";
                report.notes.add("Original UID was unavailable after process restart; "
                        + "sent only LA_NFCID1 with an empty value");
            }
        } else {
            if (OnePlusLegacyRecovery.forDevice(Build.MODEL, Build.FINGERPRINT) != null
                    && operation == RawOperationReport.Operation.STARTUP_PENDING_RESTORE) {
                throw new IllegalStateException("Legacy recovery requires the read-only restart check.");
            }
            executeWithPollingPaused(pollingControl, report, () -> {
                report.stage = "RESTORE_DEFAULT_CONFIG";
                session.setConfig(defaultConfig(), report, operation,
                        RawOperationReport.Candidate.LEGACY_PROFILE,
                        "RESTORE_DEFAULT_CONFIG");
            });
            report.result = "LEGACY_DEFAULTS_ACCEPTED";
        }

        activeCandidate = null;
        uidOnlyBaseline = null;
        return new ActivationResult(false,
                context.getString(report.pauseSucceeded != null && report.pauseSucceeded
                        ? R.string.legacy_standard_nfc_restored
                        : R.string.legacy_reset_accepted));
    }

    static void restoreExperimentalConfiguration(ConfigurationIo session,
            PollingControl pollingControl, RawOperationReport report,
            RawOperationReport.Operation operation, Map<Integer, byte[]> originalConfiguration,
            CheckedAction settleAfterResume) throws Exception {
        if (!isCompleteExperimentalSnapshot(originalConfiguration)) {
            throw new IllegalStateException("Original NFC configuration snapshot is incomplete");
        }
        report.candidate = RawOperationReport.Candidate.LEGACY_PROFILE;
        report.stage = "CHECK_ORIGINAL_CONFIG";
        Exception checkFailure = null;
        try {
            Map<Integer, byte[]> current = session.readConfiguration(
                    EXPERIMENTAL_SNAPSHOT_PARAMETERS, report, operation,
                    report.candidate, "CHECK_ORIGINAL_CONFIG");
            if (configurationEquals(originalConfiguration, current)) {
                report.result = "ORIGINAL_CONFIG_ALREADY_PRESENT";
                report.notes.add("Every saved parameter already matches; no restore SET was sent.");
                return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception unavailable) {
            checkFailure = unavailable;
            report.notes.add("Optional pre-restore GET failed; restoring the saved configuration: "
                    + describeFailure(unavailable));
        }

        try {
            boolean paused = executeWithPollingPaused(pollingControl, report, () -> {
                report.stage = "RESTORE_ORIGINAL_CONFIG";
                session.setConfig(RawNciCodec.configPayload(
                                originalConfiguration, EXPERIMENTAL_SNAPSHOT_PARAMETERS),
                        report, operation, report.candidate, "RESTORE_ORIGINAL_CONFIG");
            });
            if (paused) settleAfterResume.run();
        } catch (Exception restoreFailure) {
            if (checkFailure != null) restoreFailure.addSuppressed(checkFailure);
            throw restoreFailure;
        }
        if (checkFailure != null) {
            // GET responses carry no request ID. A late pre-restore response could
            // masquerade as the verification GET, even after callback re-registration.
            // SET has a different OID, so restore now but retain recovery for a later check.
            report.result = "ORIGINAL_CONFIG_RESTORE_UNVERIFIED";
            throw new IllegalStateException(
                    "Original NFC configuration SET was accepted; retry recovery to verify it",
                    checkFailure);
        }
        report.stage = "VERIFY_ORIGINAL_CONFIG";
        Map<Integer, byte[]> restored = session.readConfiguration(
                EXPERIMENTAL_SNAPSHOT_PARAMETERS, report, operation,
                report.candidate, "VERIFY_ORIGINAL_CONFIG");
        if (!configurationEquals(originalConfiguration, restored)) {
            report.result = "ORIGINAL_CONFIG_RESTORE_MISMATCH";
            throw new IllegalStateException("Original NFC configuration was not restored exactly");
        }
        report.result = "ORIGINAL_CONFIG_RESTORED";
    }

    static void restoreUidSnapshot(ConfigurationIo session, PollingControl pollingControl,
            RawOperationReport report, Map<Integer, byte[]> original, CheckedAction settle,
            boolean checkBeforeRestore) throws Exception {
        int[] ids = {0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85};
        if (!isCompleteExperimentalSnapshot(original) || original.get(0x59) == null
                || pollingControl == null) throw new IllegalStateException("Full UID recovery baseline/pause required");
        report.candidate = RawOperationReport.Candidate.UID_ONLY;
        if (checkBeforeRestore) {
            report.stage = "CHECK_ORIGINAL_CONFIG";
            UidRetryGuard retry = session instanceof UidRetryGuard guard ? guard : null;
            Map<Integer, byte[]> current = retry == null
                    ? session.readConfiguration(ids, report, report.operation, report.candidate, report.stage)
                    : retry.readProfile(report);
            if (!isCompleteExperimentalSnapshot(current) || current.get(0x59) == null) {
                throw new IllegalStateException("The current NFC configuration could not be verified");
            }
            if (Arrays.equals(original.get(0x33), current.get(0x33))) {
                if (!uidSnapshotEquals(original, current)) {
                    if (retry != null) {
                        retry.confirmOriginalUid(current, report);
                        report.result = "ORIGINAL_UID_CONFIRMED_OTHER_SETTINGS_CHANGED";
                        return;
                    }
                    report.result = "UID_SNAPSHOT_RESTORE_MISMATCH";
                    throw new IllegalStateException("Original UID is present but other NFC settings differ");
                }
                report.result = "ORIGINAL_CONFIG_ALREADY_PRESENT";
                return;
            }
            if (retry != null && retry.archiveOrRequireTarget(current, report)) return;
        }
        executeWithPollingPaused(pollingControl, report, () -> {
            report.stage = "RESTORE_SAVED_NFCID1";
            session.setConfig(RawNciCodec.nfcid1Payload(original.get(0x33)), report,
                    report.operation, report.candidate, "RESTORE_SAVED_NFCID1");
        });
        settle.run();
        report.stage = "VERIFY_SAVED_NFC_CONFIG";
        Map<Integer, byte[]> actual = session.readConfiguration(ids, report, report.operation,
                report.candidate, "VERIFY_SAVED_NFC_CONFIG");
        for (int id : ids) {
            if (!Arrays.equals(original.get(id), actual.get(id))) {
                report.result = "UID_SNAPSHOT_RESTORE_MISMATCH";
                throw new IllegalStateException("Saved NFC configuration differs after UID restoration");
            }
        }
        report.result = "UID_SNAPSHOT_RESTORED";
    }

    static boolean executeWithPollingPaused(PollingControl pollingControl,
            RawOperationReport report, CheckedAction action) throws Exception {
        boolean paused = false;
        Throwable primaryFailure = null;
        try {
            if (pollingControl != null) {
                report.stage = "PAUSE_POLLING";
                try {
                    pollingControl.pause();
                    report.pauseSucceeded = true;
                    paused = true;
                } catch (Throwable pauseFailure) {
                    report.pauseSucceeded = false;
                    report.pauseFailure = describeFailure(pauseFailure);
                    throw pauseFailure;
                }
                report.stage = "WAIT_FOR_PAUSE";
                pollingControl.awaitPauseApplied();
            } else {
                AppLog.warning("Legacy raw UID test: polling pause API is unavailable; trying live");
            }
            action.run();
        } catch (Throwable failure) {
            primaryFailure = failure;
        }

        if (paused) {
            report.stage = "RESUME_POLLING";
            try {
                pollingControl.resume();
                report.resumeSucceeded = true;
            } catch (Throwable resumeFailure) {
                report.resumeSucceeded = false;
                report.resumeFailure = describeFailure(resumeFailure);
                if (primaryFailure == null) {
                    primaryFailure = resumeFailure;
                } else {
                    primaryFailure.addSuppressed(resumeFailure);
                }
            }
        }
        if (primaryFailure != null) throw asException(primaryFailure);
        return paused;
    }

    static RawNfcDeviceCatalog.Profile applyProfileOverride(
            RawNfcDeviceCatalog.Profile catalog, String override) {
        // A UID snapshot is a recovery requirement, not a selectable listen profile.
        if (catalog == RawNfcDeviceCatalog.Profile.UID_SNAPSHOT) return catalog;
        String normalized = NfcProfileOverride.normalize(override);
        if (NfcProfileOverride.MIFARE_ISO_DEP.equals(normalized)) {
            return RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP;
        }
        if (NfcProfileOverride.CTS_TYPE_4A.equals(normalized)) {
            return RawNfcDeviceCatalog.Profile.CTS_TYPE_4A;
        }
        return catalog;
    }

    static EmulationProfile resolveProfile(RawNfcDeviceCatalog.Profile profile, String firmware,
            Map<Integer, byte[]> original) {
        if (profile == RawNfcDeviceCatalog.Profile.UID_SNAPSHOT) {
            throw new IllegalStateException("Activation on this device requires a validated UID snapshot");
        }
        if (profile == RawNfcDeviceCatalog.Profile.PIXEL) {
            return new EmulationProfile((byte) 0x04, (byte) 0x00,
                    (byte) 0x00, (byte) 0x00);
        }
        if (profile == RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP) {
            return new EmulationProfile((byte) 0x04, (byte) 0x00,
                    (byte) 0x28, (byte) 0x40);
        }
        byte bitFrameSdd = OnePlusLegacyRecovery.isOnePlus12Android16(firmware)
                ? OnePlusLegacyRecovery.snapshotBitFrameSdd(original) : (byte) 0x06;
        return new EmulationProfile(bitFrameSdd, (byte) 0x0C,
                (byte) 0x20, (byte) 0x40);
    }

    private static byte[] defaultConfig() {
        return new byte[] {
                4,
                (byte) 0x85, 1, 1,
                0x33, 0,
                0x58, 1, 0,
                0x59, 0
        };
    }

    static final class ActivationResult {
        final boolean enabled;
        final String summary;

        ActivationResult(boolean enabled, String summary) {
            this.enabled = enabled;
            this.summary = summary;
        }
    }

    private static final class Verification {
        final boolean uidMatches;
        final boolean exactProfile;
        final boolean sakMatches;

        Verification(boolean uidMatches, boolean exactProfile, boolean sakMatches) {
            this.uidMatches = uidMatches;
            this.exactProfile = exactProfile;
            this.sakMatches = sakMatches;
        }
    }

    static final class EmulationProfile {
        final byte bitFrameSdd;
        final byte platformConfig;
        final byte selInfo;
        final byte rats;
        final boolean customSak;

        EmulationProfile(byte bitFrameSdd, byte platformConfig, byte selInfo, byte rats) {
            this(bitFrameSdd, platformConfig, selInfo, rats, false);
        }

        private EmulationProfile(byte bitFrameSdd, byte platformConfig, byte selInfo, byte rats, boolean customSak) {
            this.bitFrameSdd = bitFrameSdd;
            this.platformConfig = platformConfig;
            this.selInfo = selInfo;
            this.rats = rats;
            this.customSak = customSak;
        }

        EmulationProfile withSak(int sak) {
            if (!CardSak.INSTANCE.isByte(sak)) throw new IllegalArgumentException("SAK must fit in one byte");
            return new EmulationProfile(bitFrameSdd, platformConfig, (byte) sak, rats, true);
        }

        boolean matchesSak(Map<Integer, byte[]> values) {
            return valueEquals(values, 0x32, selInfo);
        }

        byte[] enabledConfig(byte[] uid) {
            return RawNciCodec.legacyPayload(uid, bitFrameSdd, platformConfig, selInfo, rats);
        }

        boolean matches(Map<Integer, byte[]> values) {
            return valueEquals(values, 0x30, bitFrameSdd) && valueEquals(values, 0x31, platformConfig)
                    && matchesSak(values) && valueEquals(values, 0x58, rats);
        }

        private static boolean valueEquals(Map<Integer, byte[]> values, int id, byte expected) {
            byte[] value = values.get(id);
            return value != null && value.length == 1 && value[0] == expected;
        }
    }

    interface CheckedAction {
        void run() throws Exception;
    }

    interface ConfigurationIo {
        default byte[] readNfcid1(RawOperationReport report,
                RawOperationReport.Operation operation,
                RawOperationReport.Candidate candidate, String stage) throws Exception {
            Map<Integer, byte[]> values = readConfiguration(
                    new int[] {0x33}, report, operation, candidate, stage);
            byte[] value = values.get(0x33);
            if (value == null) throw new IllegalStateException("GET_CONFIG omitted LA_NFCID1");
            return copy(value);
        }

        Map<Integer, byte[]> readConfiguration(int[] parameterIds, RawOperationReport report,
                RawOperationReport.Operation operation, RawOperationReport.Candidate candidate,
                String stage) throws Exception;

        void setConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation operation, RawOperationReport.Candidate candidate,
                String stage) throws Exception;
    }

    interface ProfileReader {
        Map<Integer, byte[]> read() throws Exception;
    }

    // A successful check retires a stale phone journal. The callback has no write access.
    interface UidStartupCheck {
        boolean archiveIfIdle(Map<Integer, byte[]> first, ProfileReader confirm, RawOperationReport report)
                throws Exception;
    }

    /** The transaction owns only this exact pair of original and active configurations. */
    static final class UidRetryGuard implements ConfigurationIo {
        private static final int[] IDS = {0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85};
        private final ConfigurationIo io;
        private final Map<Integer, byte[]> original;
        private final byte[] target;
        private final boolean activating;
        private final CheckedAction beforeWrite;
        private final boolean recheckOriginalUid;
        private final UidStartupCheck startupCheck;
        private boolean written;

        UidRetryGuard(ConfigurationIo io, Map<Integer, byte[]> original, byte[] target, boolean activating) {
            this(io, original, target, activating, () -> {});
        }

        UidRetryGuard(ConfigurationIo io, Map<Integer, byte[]> original, byte[] target, boolean activating,
                CheckedAction beforeWrite) {
            this(io, original, target, activating, beforeWrite, false);
        }

        UidRetryGuard(ConfigurationIo io, Map<Integer, byte[]> original, byte[] target, boolean activating,
                CheckedAction beforeWrite, boolean recheckOriginalUid) {
            this(io, original, target, activating, beforeWrite, recheckOriginalUid, null);
        }

        UidRetryGuard(ConfigurationIo io, Map<Integer, byte[]> original, byte[] target, boolean activating,
                CheckedAction beforeWrite, boolean recheckOriginalUid, UidStartupCheck startupCheck) {
            this.io = io;
            this.beforeWrite = beforeWrite;
            this.original = original;
            this.target = target;
            this.activating = activating;
            this.recheckOriginalUid = recheckOriginalUid;
            this.startupCheck = startupCheck;
        }

        private Map<Integer, byte[]> readProfile(RawOperationReport report) throws Exception {
            if (activating || written) throw new IllegalStateException("Invalid UID recovery session");
            return io.readConfiguration(IDS.clone(), report, report.operation, report.candidate, report.stage);
        }

        // A guarded transaction can only have written the UID. Never enter the write path
        // with a changed profile, even when it still contains the target UID.
        private boolean archiveOrRequireTarget(Map<Integer, byte[]> values, RawOperationReport report) throws Exception {
            if (startupCheck != null && recheckOriginalUid
                    && report.operation == RawOperationReport.Operation.STARTUP_PENDING_RESTORE
                    && !Arrays.equals(target, values.get(0x33))) {
                noteDifference(values, report);
                if (startupCheck.archiveIfIdle(values, () -> readProfile(report), report)) return true;
                throw conflict(report);
            }
            requireExpected(values, target, report);
            return false;
        }

        private void confirmOriginalUid(Map<Integer, byte[]> first, RawOperationReport report) throws Exception {
            noteDifference(first, report);
            if (!recheckOriginalUid || report.operation != RawOperationReport.Operation.STARTUP_PENDING_RESTORE
                    || validatedSnapshotUid(original) == null || validatedSnapshotUid(first) == null
                    || Arrays.equals(original.get(0x33), target)
                    || !Arrays.equals(original.get(0x33), first.get(0x33))) {
                throw conflict(report);
            }
            report.stage = "CONFIRM_ORIGINAL_UID";
            Map<Integer, byte[]> second = readProfile(report);
            if (validatedSnapshotUid(second) == null || !uidSnapshotEquals(first, second)) {
                report.notes.add("The second NFC snapshot differed or was incomplete.");
                noteDifference(second, report);
                throw conflict(report);
            }
            report.notes.add("Both reads match the saved original UID. Other settings left unchanged. No SET sent.");
        }

        private void noteDifference(Map<Integer, byte[]> values, RawOperationReport report) {
            byte[] uid = values.get(0x33);
            String state = uid == null ? "MISSING" : Arrays.equals(uid, original.get(0x33)) ? "ORIGINAL"
                    : Arrays.equals(uid, target) ? "TARGET" : "OTHER";
            StringBuilder changed = new StringBuilder();
            for (int id : IDS) {
                if (id == 0x33 || Arrays.equals(original.get(id), values.get(id))) continue;
                if (changed.length() > 0) changed.append(", ");
                changed.append(String.format(Locale.ROOT, "0x%02X", id));
            }
            report.notes.add(report.stage + " UID retry comparison: UID=" + state
                    + ", other fields differing from baseline=" + (changed.length() == 0 ? "none" : changed));
        }

        private static IllegalStateException conflict(RawOperationReport report) {
            report.result = "UID_RETRY_CONFIG_CHANGED";
            return new IllegalStateException("NFC configuration no longer matches this UID retry. Further writes blocked.");
        }

        private void requireExpected(Map<Integer, byte[]> values, byte[] uid, RawOperationReport report) {
            for (int id : IDS) {
                byte[] expected = id == 0x33 ? uid : original.get(id);
                if (values.size() != IDS.length || expected == null || !Arrays.equals(expected, values.get(id))) {
                    noteDifference(values, report);
                    throw conflict(report);
                }
            }
        }

        @Override public Map<Integer, byte[]> readConfiguration(int[] ids, RawOperationReport report,
                RawOperationReport.Operation operation, RawOperationReport.Candidate candidate,
                String stage) throws Exception {
            Map<Integer, byte[]> values = io.readConfiguration(IDS.clone(), report, operation, candidate, stage);
            if (activating && !written) report.uidBefore = copy(values.get(0x33));
            if (!activating && !written && uidSnapshotEquals(original, values)) return values;
            boolean expectActive = activating ? written : !written;
            requireExpected(values, expectActive ? target : original.get(0x33), report);
            return values;
        }

        @Override public void setConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation operation, RawOperationReport.Candidate candidate,
                String stage) throws Exception {
            byte[] desired = activating ? target : original.get(0x33);
            if (written || !Arrays.equals(payload, RawNciCodec.uidOnlyPayload(desired))) {
                throw new IllegalStateException("Unexpected UID retry payload");
            }
            // Polling suspension itself may reconfigure the controller.
            report.stage = "CHECK_PAUSED_CONFIG";
            Map<Integer, byte[]> paused = io.readConfiguration(IDS.clone(), report, operation, candidate, report.stage);
            requireExpected(paused, activating ? original.get(0x33) : target, report);
            beforeWrite.run();
            report.stage = stage;
            io.setConfig(payload, report, operation, candidate, stage);
            written = true;
        }
    }

    abstract static class PollingControl {
        final String method;

        PollingControl(String method) {
            this.method = method;
        }

        // The adapter's void pair is distinct from the numeric OEM extension. Resolve
        // both before starting a session. Never retry a failed call with another API.
        static PollingControl adapterPause(Object adapter, Activity foreground) {
            if (adapter == null) return null;
            try {
                Method pause = adapter.getClass().getMethod("pausePolling", int.class);
                Method resume = adapter.getClass().getMethod("resumePolling");
                if (pause.getReturnType() != void.class || resume.getReturnType() != void.class
                        || Modifier.isStatic(pause.getModifiers()) || Modifier.isStatic(resume.getModifiers())) {
                    return null;
                }
                return new MethodPollingControl("HIDDEN_ADAPTER_VOID", adapter, pause, resume, 10_000, foreground);
            } catch (NoSuchMethodException | SecurityException | LinkageError unavailable) {
                return null;
            }
        }

        // The adapter and OEM extension call the same service in AOSP. The reviewed vivo
        // service returns zero after disabling discovery and after scheduling its restart.
        // Limit this interpretation to the guarded PD2502 transaction above.
        static PollingControl vivoOem(Object adapter, Activity foreground, RawOperationReport report) {
            if (adapter == null) return null;
            try {
                Object extension = adapter.getClass().getMethod("getNfcOemExtension").invoke(adapter);
                if (extension == null) return null;
                Method pause = extension.getClass().getMethod("pausePolling", long.class);
                Method resume = extension.getClass().getMethod("resumePolling");
                if (pause.getReturnType() != int.class || resume.getReturnType() != int.class
                        || Modifier.isStatic(pause.getModifiers()) || Modifier.isStatic(resume.getModifiers())) {
                    return null;
                }
                return new PollingControl("VIVO_OEM_EXTENSION") {
                    private static final long TIMEOUT_MS = 10_000L;
                    private long started;

                    @Override void pause() throws Exception {
                        if (report == null) throw new IllegalStateException("Missing polling report");
                        if (foreground != null) DiscoveryTechnologyPollingControl.waitUntilResumed(foreground);
                        started = System.nanoTime();
                        check("pause", (int) pause.invoke(extension, TIMEOUT_MS));
                    }

                    @Override void beforeUidWrite() {
                        // A slow GET or focus loss must not turn a guarded SET into a live write.
                        long remaining = TIMEOUT_MS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                        if (remaining <= TimeUnit.SECONDS.toMillis(RESPONSE_TIMEOUT_SECONDS)
                                || (foreground != null && (!foreground.hasWindowFocus()
                                    || foreground.isFinishing() || foreground.isDestroyed()))) {
                            throw new IllegalStateException("vivo polling window expired or app left the foreground");
                        }
                    }

                    @Override void resume() throws Exception {
                        check("resume", (int) resume.invoke(extension));
                    }

                    private void check(String operation, int status) {
                        report.notes.add("vivo polling " + operation + " status: " + status
                                + (status == 0 ? " (experimental vendor result, RF state unverified)" : ""));
                        if (status != 0) MethodPollingControl.checkStateChangeResult(operation, status);
                    }
                };
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                return null;
            }
        }

        static PollingControl resolve(Context context, NfcAdapter adapter) {
            return resolve(context, adapter, false);
        }

        static PollingControl resolve(Context context, NfcAdapter adapter,
                boolean allowUnverified) {
            if (RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
                    Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL)) {
                return context instanceof Activity
                        ? new DiscoveryTechnologyPollingControl(adapter, (Activity) context) : null;
            }
            if (RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
                    Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL)
                    && context instanceof Activity) {
                return new DiscoveryTechnologyPollingControl(adapter, (Activity) context);
            }
            if (RawNfcDeviceCatalog.prefersWatchDiscoveryControl(Build.VERSION.SDK_INT,
                    context.getPackageManager().hasSystemFeature("android.hardware.type.watch"),
                    allowUnverified)
                    && context instanceof Activity) {
                return new DiscoveryTechnologyPollingControl(adapter, (Activity) context);
            }

            try {
                Method extensionMethod = findMethod(adapter.getClass(), "getNfcOemExtension");
                Object extension = invoke(adapter, extensionMethod);
                if (extension != null) {
                    Method pause = findMethod(extension.getClass(), "pausePolling", long.class);
                    Method resume = findMethod(extension.getClass(), "resumePolling");
                    return new MethodPollingControl("OEM_EXTENSION",
                            extension, pause, resume, 40_000L);
                }
            } catch (Throwable ignored) {
                // Continue to the public or legacy adapter fallback.
            }

            if (RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
                    Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL,
                    allowUnverified)
                    && context instanceof Activity) {
                return new DiscoveryTechnologyPollingControl(adapter, (Activity) context);
            }

            try {
                Method pause = findMethod(adapter.getClass(), "pausePolling", int.class);
                Method resume = findMethod(adapter.getClass(), "resumePolling");
                return new MethodPollingControl("HIDDEN_ADAPTER",
                        adapter, pause, resume, 40_000);
            } catch (Throwable ignored) {
                return null;
            }
        }

        abstract void pause() throws Exception;

        void awaitPauseApplied() throws Exception {}

        void beforeUidWrite() throws Exception {}

        abstract void resume() throws Exception;
    }

    private static final class MethodPollingControl extends PollingControl {
        final Object receiver;
        final Method pauseMethod;
        final Method resumeMethod;
        final Object pauseArgument;
        final Activity foreground;

        MethodPollingControl(String method, Object receiver, Method pauseMethod,
                Method resumeMethod, Object pauseArgument) {
            this(method, receiver, pauseMethod, resumeMethod, pauseArgument, null);
        }

        MethodPollingControl(String method, Object receiver, Method pauseMethod,
                Method resumeMethod, Object pauseArgument, Activity foreground) {
            super(method);
            this.foreground = foreground;
            this.receiver = receiver;
            this.pauseMethod = pauseMethod;
            this.resumeMethod = resumeMethod;
            this.pauseArgument = pauseArgument;
        }

        @Override
        void pause() throws Exception {
            if (foreground != null) DiscoveryTechnologyPollingControl.waitUntilResumed(foreground);
            Object result = invoke(receiver, pauseMethod, pauseArgument);
            checkStateChangeResult("pause", result);
        }

        @Override
        void resume() throws Exception {
            Object result = invoke(receiver, resumeMethod);
            checkStateChangeResult("resume", result);
        }

        private static void checkStateChangeResult(String operation, Object result) {
            if (result instanceof Integer && (Integer) result != 1 && (Integer) result != 2) {
                throw new IllegalStateException(
                        "Could not " + operation + " NFC polling: " + result);
            }
        }
    }

    private static final class DiscoveryTechnologyPollingControl extends PollingControl {
        final NfcAdapter adapter;
        final Activity activity;

        DiscoveryTechnologyPollingControl(NfcAdapter adapter, Activity activity) {
            super("DISCOVERY_TECHNOLOGY");
            this.adapter = adapter;
            this.activity = activity;
        }

        @Override
        void pause() throws Exception {
            waitUntilResumed(activity);
            adapter.setDiscoveryTechnology(activity,
                    NfcAdapter.FLAG_READER_DISABLE,
                    NfcAdapter.FLAG_LISTEN_DISABLE);
        }

        @Override
        void awaitPauseApplied() throws Exception {
            // updateDiscoveryTechnology applies routing asynchronously on some OEM stacks.
            // Do not race the following CORE_SET_CONFIG against that transition.
            Thread.sleep(ROUTING_SETTLE_MILLIS);
            AppLog.info("NFC polling paused with the Android 15 discovery API");
        }

        @Override
        void resume() {
            adapter.resetDiscoveryTechnology(activity);
            AppLog.info("NFC discovery restored with the Android 15 discovery API");
        }

        private static void waitUntilResumed(Activity activity) throws Exception {
            long deadlineNanos = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(ACTIVITY_RESUME_TIMEOUT_MILLIS);
            while (!activity.hasWindowFocus()) {
                if (activity.isFinishing() || activity.isDestroyed()
                        || System.nanoTime() >= deadlineNanos) {
                    throw new IllegalStateException(
                            "The app must be in the foreground to pause NFC discovery");
                }
                Thread.sleep(20);
            }
        }
    }

    static final class RawNciSession implements AutoCloseable, ConfigurationIo {
        final NfcAdapter adapter;
        final Method sendMethod;
        final Method unregisterMethod;
        final Object callback;

        volatile int expectedGid = -1;
        volatile int expectedOid = -1;
        volatile byte[] responsePayload;
        volatile CountDownLatch responseLatch;
        volatile RawOperationReport.RequestRecord activeRequest;

        private RawNciSession(NfcAdapter adapter, Method sendMethod,
                Method unregisterMethod, Object callback) {
            this.adapter = adapter;
            this.sendMethod = sendMethod;
            this.unregisterMethod = unregisterMethod;
            this.callback = callback;
        }

        static RawNciSession open(NfcAdapter adapter) throws Exception {
            Class<?> callbackClass = Class.forName(
                    "android.nfc.NfcAdapter$NfcVendorNciCallback");
            Method sendMethod = findMethod(adapter.getClass(), "sendVendorNciMessage",
                    int.class, int.class, int.class, byte[].class);
            Method registerMethod = findMethod(adapter.getClass(),
                    "registerNfcVendorNciCallback", Executor.class, callbackClass);
            Method unregisterMethod = findMethod(adapter.getClass(),
                    "unregisterNfcVendorNciCallback", callbackClass);

            RawNciSession[] holder = new RawNciSession[1];
            InvocationHandler handler = (proxy, method, arguments) -> {
                if (method.getDeclaringClass() == Object.class) {
                    if ("toString".equals(method.getName())) return "LegacyRawNciCallback";
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return arguments != null && arguments.length == 1
                                && proxy == arguments[0];
                    }
                }
                RawNciSession session = holder[0];
                if (session != null && "onVendorNciResponse".equals(method.getName())
                        && arguments != null && arguments.length == 3) {
                    int gid = (Integer) arguments[0];
                    int oid = (Integer) arguments[1];
                    byte[] payload = (byte[]) arguments[2];
                    CountDownLatch latch = session.responseLatch;
                    if (latch != null && gid == session.expectedGid && oid == session.expectedOid) {
                        session.responsePayload = payload == null
                                ? new byte[0] : Arrays.copyOf(payload, payload.length);
                        latch.countDown();
                    } else if (latch != null && session.activeRequest != null) {
                        session.activeRequest.unexpectedResponse = String.format(Locale.US,
                                "GID 0x%02X / OID 0x%02X / RX %s",
                                gid, oid, RawNciCodec.hex(payload));
                    }
                }
                return null;
            };
            Object callback = Proxy.newProxyInstance(callbackClass.getClassLoader(),
                    new Class<?>[] {callbackClass}, handler);
            RawNciSession session = new RawNciSession(
                    adapter, sendMethod, unregisterMethod, callback);
            holder[0] = session;
            invoke(adapter, registerMethod, (Executor) Runnable::run, callback);
            return session;
        }

        synchronized byte[] send(int oid, byte[] payload,
                RawOperationReport.RequestRecord request) throws Exception {
            expectedGid = CORE_GID;
            expectedOid = oid;
            responsePayload = null;
            responseLatch = new CountDownLatch(1);
            activeRequest = request;
            long startNanos = System.nanoTime();
            try {
                Object result = invoke(adapter, sendMethod,
                        MESSAGE_TYPE_COMMAND, CORE_GID, oid,
                        Arrays.copyOf(payload, payload.length));
                if (!(result instanceof Integer)) {
                    request.failure = "unexpected framework return: " + result;
                    throw new IllegalStateException(request.failure);
                }
                request.frameworkStatus = (Integer) result;
                if (request.frameworkStatus != TRANSPORT_OK) {
                    request.failure = "framework "
                            + RawNciCodec.frameworkStatusName(request.frameworkStatus);
                    throw new IllegalStateException(request.failure);
                }
                if (!responseLatch.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    request.failure = "timeout waiting for controller response";
                    throw new IllegalStateException(request.failure);
                }
                request.rx = responsePayload == null
                        ? new byte[0] : Arrays.copyOf(responsePayload, responsePayload.length);
                if (request.rx.length > 0) {
                    request.controllerStatus = request.rx[0] & 0xFF;
                    if (oid == CORE_SET_CONFIG_OID && request.controllerStatus != 0) {
                        request.reportedParameterIds =
                                RawNciCodec.parseRejectedParameterIds(request.rx);
                    }
                }
                return Arrays.copyOf(request.rx, request.rx.length);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (request.failure == null) request.failure = "interrupted";
                throw interrupted;
            } catch (Exception failure) {
                if (request.failure == null) request.failure = describeFailure(failure);
                throw failure;
            } finally {
                request.durationMillis = TimeUnit.NANOSECONDS.toMillis(
                        System.nanoTime() - startNanos);
                expectedGid = -1;
                expectedOid = -1;
                responseLatch = null;
                activeRequest = null;
            }
        }

        @Override
        public void setConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation operation,
                RawOperationReport.Candidate candidate, String stage) throws Exception {
            RawOperationReport.RequestRecord request = report.addRequest(
                    operation, candidate, stage, "SET_CONFIG", payload);
            byte[] response = send(CORE_SET_CONFIG_OID, payload, request);
            requireControllerSuccess("CORE_SET_CONFIG", response, request);
        }

        Verification verifyEnabled(byte[] uid, EmulationProfile profile,
                RawOperationReport report, RawOperationReport.Operation operation,
                RawOperationReport.Candidate candidate, String stage) throws Exception {
            Map<Integer, byte[]> values = getConfig(
                    new byte[] {5, 0x30, 0x31, 0x32, 0x33, 0x58},
                    report, operation, candidate, stage);
            boolean uidMatches = Arrays.equals(uid, values.get(0x33));
            boolean exactProfile = profile.matches(values);
            AppLog.info("Legacy raw UID verification: uidMatches=" + uidMatches
                    + ", exactProfile=" + exactProfile);
            return new Verification(uidMatches, exactProfile, profile.matchesSak(values));
        }

        @Override
        public Map<Integer, byte[]> readConfiguration(int[] parameterIds,
                RawOperationReport report, RawOperationReport.Operation operation,
                RawOperationReport.Candidate candidate, String stage) throws Exception {
            byte[] payload = new byte[parameterIds.length + 1];
            payload[0] = (byte) parameterIds.length;
            for (int i = 0; i < parameterIds.length; i++) {
                payload[i + 1] = (byte) parameterIds[i];
            }
            return getConfig(payload, report, operation, candidate, stage);
        }

        private Map<Integer, byte[]> getConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation operation,
                RawOperationReport.Candidate candidate, String stage) throws Exception {
            RawOperationReport.RequestRecord request = report.addRequest(
                    operation, candidate, stage, "GET_CONFIG", payload);
            byte[] response = send(CORE_GET_CONFIG_OID, payload, request);
            requireControllerSuccess("CORE_GET_CONFIG", response, request);
            try {
                return RawNciCodec.parseGetConfigResponse(response);
            } catch (IllegalArgumentException malformed) {
                request.failure = "malformed GET_CONFIG response: " + malformed.getMessage();
                throw new IllegalStateException(request.failure, malformed);
            }
        }

        @Override
        public void close() {
            try {
                invoke(adapter, unregisterMethod, callback);
            } catch (Throwable t) {
                AppLog.warning("Unable to unregister legacy raw NCI callback", t);
            }
        }

        private static void requireControllerSuccess(String operation, byte[] response,
                RawOperationReport.RequestRecord request) {
            if (response == null || response.length == 0) {
                request.failure = "empty controller response";
                throw new IllegalStateException(operation + ": " + request.failure);
            }
            int status = response[0] & 0xFF;
            if (status != 0) {
                request.failure = String.format(Locale.US, "%s (0x%02X)",
                        RawNciCodec.nciStatusName(status), status);
                throw new IllegalStateException(operation + " rejected by controller: "
                        + request.failure);
            }
        }

    }

    private static String classifyUidOnlyFailure(RawOperationReport report) {
        for (int i = report.requests.size() - 1; i >= 0; i--) {
            RawOperationReport.RequestRecord request = report.requests.get(i);
            if (request.candidate == RawOperationReport.Candidate.UID_ONLY
                    && "SET_CONFIG".equals(request.command) && request.failure != null) {
                return "SET_REJECTED";
            }
        }
        return "UID_READBACK_MISMATCH";
    }

    static byte[] validatedSnapshotUid(Map<Integer, byte[]> values) {
        if (!isCompleteExperimentalSnapshot(values) || values.get(0x59) == null
                || values.size() != 7 || values.get(0x59).length > 15) return null;
        for (int id : new int[] {0x30, 0x31, 0x32, 0x58, 0x85}) {
            if (values.get(id).length != 1) return null;
        }
        byte[] uid = values.get(0x33);
        return UidCodec.isSupportedLength(uid.length) ? uid : null;
    }

    static boolean uidSnapshotEquals(Map<Integer, byte[]> expected, Map<Integer, byte[]> actual) {
        return configurationEquals(expected, actual) && expected.get(0x59) != null
                && Arrays.equals(expected.get(0x59), actual.get(0x59));
    }

    static boolean configurationEquals(
            Map<Integer, byte[]> expected, Map<Integer, byte[]> actual) {
        if (!isCompleteExperimentalSnapshot(expected)
                || !isCompleteExperimentalSnapshot(actual)) return false;
        for (int id : EXPERIMENTAL_SNAPSHOT_PARAMETERS) {
            if (!Arrays.equals(expected.get(id), actual.get(id))) return false;
        }
        return true;
    }

    private static byte[] copy(byte[] value) {
        return value == null ? null : Arrays.copyOf(value, value.length);
    }

    private static Exception asException(Throwable failure) {
        return failure instanceof Exception
                ? (Exception) failure : new IllegalStateException(describeFailure(failure), failure);
    }

    private static String describeFailure(Throwable failure) {
        if (failure == null) return "unknown failure";
        String message = failure.getMessage();
        return message == null || message.trim().isEmpty()
                ? failure.getClass().getSimpleName() : message;
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        try {
            return owner.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException publicLookupFailed) {
            return owner.getDeclaredMethod(name, parameterTypes);
        }
    }

    private static Object invoke(Object receiver, Method method, Object... arguments)
            throws Exception {
        try {
            method.setAccessible(true);
        } catch (Throwable ignored) {
            // Public System APIs remain invokable even if hidden API policy rejects this call.
        }
        return method.invoke(receiver, arguments);
    }
}
