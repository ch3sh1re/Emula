package dev.dunno.emula;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/** Model-scoped access to the shared OnePlus and OPPO HCE Type-A configuration API. */
@SuppressLint("PrivateApi")
final class OnePlusVendorNfcController {
    private static final String VENDOR_ADAPTER_CLASS = "com.vendor.nfc.VendorNfcAdapter";
    static final String PREFS = "oneplus_vendor_hce_restore";
    static final String PREF_PENDING = "pending";
    private static final String PREF_VERSION = "version";
    private static final String PREF_FINGERPRINT = "fingerprint";
    private static final String PREF_MODE = "mode";
    private static final String PREF_ATQA = "atqa";
    private static final String PREF_SAK = "sak";
    private static final String PREF_UID = "uid";
    private static final String PREF_AUTO_BASELINE = "auto_baseline";
    private static final String PREF_AUTO_UID = "auto_uid";
    private static final String PREF_AUTO_PROFILE = "auto_profile";
    private static final int SNAPSHOT_VERSION = 1;
    private static final String NULL_VALUE = "\u0000";
    private static final String SAFE_NFC_PERMISSION = "com.oplus.permission.safe.NFC";
    private static volatile String deniedFingerprint;

    private static final String SETTING_MODE = "hce_access_card_mode";
    private static final String SETTING_ATQA = "hce_access_card_atqa";
    private static final String SETTING_SAK = "hce_access_card_sak";
    private static final String SETTING_UID = "hce_access_card_uid";

    private static final byte[] CTS_ATQA = {(byte) 0x06, (byte) 0x0C};
    private static final byte[] CTS_SAK = {(byte) 0x20};

    private OnePlusVendorNfcController() {}

    static boolean isTargetDevice() {
        return prefersVendor(Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL)
                || vendorFallback();
    }

    static boolean prefersVendor(int sdk, String manufacturer, String model) {
        return sdk >= 36
                && "oneplus".equalsIgnoreCase(manufacturer)
                && ("cph2747".equalsIgnoreCase(model)
                        || "cph2707".equalsIgnoreCase(model));
    }

    // Eligibility for probing only. Manual vendor routing stays model-specific.
    static boolean lockCandidate(int sdk, String manufacturer) {
        return sdk >= 35 && ("OnePlus".equalsIgnoreCase(manufacturer)
                || "OPPO".equalsIgnoreCase(manufacturer) || "realme".equalsIgnoreCase(manufacturer));
    }

    static boolean lockApiAvailable(Context context) {
        if (!lockCandidate(Build.VERSION.SDK_INT, Build.MANUFACTURER)) return false;
        try {
            resolveApi(context, null);
            return true;
        } catch (ResolutionException unavailable) {
            return false;
        }
    }

    static boolean vendorFallback() {
        return vendorFallback(Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL, Build.DEVICE);
    }

    // On Android 16 the OnePlus 15 rejected the grouped Raw profile and the
    // Nord 5 also rejected UID alone. Keep Android 17 routing unchanged.
    static boolean vendorFallback(int sdk, String manufacturer, String model, String device) {
        // Both OPPO builds expose the OPlus adapter. Raw failed at GET on the Reno
        // and grouped SET on the Find. Neither failure proves the setter works.
        if ("OPPO".equalsIgnoreCase(manufacturer)) {
            return (sdk == 35 && "CPH2505".equalsIgnoreCase(model) && "OP56EDL1".equalsIgnoreCase(device))
                    || (sdk == 36 && NfcFirmwareProfiles.findX6ProUidTrial(manufacturer, model, device, sdk));
        }
        if (sdk != 36 || !"OnePlus".equalsIgnoreCase(manufacturer)) return false;
        return ("CPH2745".equalsIgnoreCase(model) && "OP611FL1".equalsIgnoreCase(device))
                || ("CPH2709".equalsIgnoreCase(model) && "OP6131L1".equalsIgnoreCase(device));
    }

    static Probe probe(Context context, boolean androidAvailable) {
        if (!isTargetDevice() || (vendorFallback() && androidAvailable && !hasPendingRestore(context))) {
            return Probe.notTargeted();
        }
        try {
            Api api = resolveApi(context, null);
            return new Probe(true, true, true, true, null, api);
        } catch (ResolutionException failure) {
            return failure.probe;
        } catch (Throwable failure) {
            return new Probe(true, false, false, false, describe(failure), null);
        }
    }

    static boolean hasPendingRestore(Context context) {
        return preferences(context).getBoolean(PREF_PENDING, false);
    }

    static boolean autoRestorePending(Context context) {
        return hasPendingRestore(context) && preferences(context).contains(PREF_AUTO_BASELINE);
    }

    static boolean isPermissionBlocked(Context context) {
        boolean granted = context.checkSelfPermission(SAFE_NFC_PERMISSION) == PackageManager.PERMISSION_GRANTED;
        return !granted && (isPermissionBlocked(Build.FINGERPRINT, false) || reviewedAndroidService(context));
    }

    static boolean reviewedAndroidPhone(int sdk, String manufacturer, String model, String device) {
        return sdk == 37 && "OnePlus".equalsIgnoreCase(manufacturer)
                && "CPH2747".equalsIgnoreCase(model) && "OP611FL1".equalsIgnoreCase(device);
    }

    static boolean matchesAndroidService(long code, String name) {
        return (code == 170000014L && "17.0.0.260114".equals(name))
                || (code == 170000015L && "17.0.0.260904".equals(name));
    }

    static boolean reviewedAndroidService(Context context) {
        if (!reviewedAndroidPhone(Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL, Build.DEVICE)) return false;
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo("com.android.nfc", 0);
            return matchesAndroidService(info.getLongVersionCode(), info.versionName);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean isPermissionBlocked(String fingerprint, boolean permissionGranted) {
        return !permissionGranted && fingerprint != null
                && (fingerprint.equals(deniedFingerprint)
                    || ("OnePlus/CPH2747/OP611FL1:17/CP2A.260605.016/"
                    + "B.R4T3.55357f5-2eb9868-2eda512:user/release-keys").equals(fingerprint));
    }

    static boolean isPermissionDenied(Throwable failure) {
        Throwable root = unwrap(failure);
        return root instanceof SecurityException && root.getMessage() != null
                && root.getMessage().contains(SAFE_NFC_PERMISSION);
    }

    static Api resolveApi(Context context, OemOperationReport report)
            throws ResolutionException {
        // The lock-only candidate does not change manual routing on regional builds.
        if (!isTargetDevice() && !lockCandidate(Build.VERSION.SDK_INT, Build.MANUFACTURER)
                && !hasPendingRestore(context)) {
            throw new ResolutionException(Probe.notTargeted(),
                    "OnePlus vendor HCE is not enabled for this device");
        }
        if (!hasPendingRestore(context) && isPermissionBlocked(context)) {
            String failure = "OnePlus vendor HCE requires " + SAFE_NFC_PERMISSION
                    + " on this firmware; trying the Android OEM API instead";
            throw new ResolutionException(new Probe(true, false, false, false, failure, null), failure);
        }

        Class<?> adapterClass;
        try {
            adapterClass = Class.forName(
                    VENDOR_ADAPTER_CLASS, false, context.getClassLoader());
            if (report != null) report.vendorLibraryAvailable = true;
        } catch (Throwable failure) {
            if (report != null) {
                report.vendorLibraryAvailable = false;
                report.vendorResolutionFailure = describe(failure);
            }
            throw new ResolutionException(
                    new Probe(true, false, false, false, describe(failure), null),
                    "nfcvendorlib is unavailable", failure);
        }

        Method getter;
        Method setter;
        try {
            getter = adapterClass.getMethod("getVendorNfcAdapter");
            setter = adapterClass.getMethod("setHceTypeAConfig",
                    boolean.class, byte[].class, byte[].class, byte[].class);
            if (!Modifier.isStatic(getter.getModifiers())) {
                throw new NoSuchMethodException("getVendorNfcAdapter is not static");
            }
            if (setter.getReturnType() != boolean.class && setter.getReturnType() != Boolean.class) {
                throw new NoSuchMethodException("setHceTypeAConfig must return a boolean");
            }
            if (report != null) report.vendorMethodResolved = true;
        } catch (Throwable failure) {
            if (report != null) {
                report.vendorMethodResolved = false;
                report.vendorResolutionFailure = describe(failure);
            }
            throw new ResolutionException(
                    new Probe(true, true, false, false, describe(failure), null),
                    "OnePlus vendor HCE method is unavailable", failure);
        }

        Object adapter;
        try {
            adapter = getter.invoke(null);
            if (adapter == null) throw new IllegalStateException("Vendor NFC adapter is null");
            if (report != null) report.vendorAdapterResolved = true;
        } catch (Throwable failure) {
            Throwable root = unwrap(failure);
            if (report != null) {
                report.vendorAdapterResolved = false;
                report.vendorResolutionFailure = describe(root);
            }
            throw new ResolutionException(
                    new Probe(true, true, true, false, describe(root), null),
                    "OnePlus vendor NFC service is unavailable", root);
        }
        return new Api(adapter, setter);
    }

    static void setCardEnabled(Context context, Api api, byte[] uid, boolean enable,
            OemOperationReport report, boolean lockCard) throws Exception {
        setCardEnabled(new AndroidPlatform(context, api), uid, enable, report, lockCard);
    }

    static void setCardEnabled(Platform platform, byte[] uid, boolean enable,
            OemOperationReport report) throws Exception {
        setCardEnabled(platform, uid, enable, report, false);
    }

    static void setCardEnabled(Platform platform, byte[] uid, boolean enable,
            OemOperationReport report, boolean lockCard) throws Exception {
        report.path = OemOperationReport.Path.ONEPLUS_VENDOR_HCE;
        report.profile = "OPPO".equalsIgnoreCase(Build.MANUFACTURER)
                ? "cts-type-4a / OPPO vendor HCE (trial)" : "cts-type-4a / OnePlus vendor HCE";
        report.atqa = OemOperationReport.copy(CTS_ATQA);
        report.sak = OemOperationReport.copy(CTS_SAK);
        report.uid = OemOperationReport.copy(uid);
        report.vendorLibraryAvailable = true;
        report.vendorAdapterResolved = true;
        report.vendorMethodResolved = true;

        if (enable) {
            activate(platform, uid, report, lockCard);
        } else {
            restore(platform, report, false);
        }
    }

    private static void activate(Platform platform, byte[] uid,
            OemOperationReport report, boolean lockCard) throws Exception {
        report.stage = "SNAPSHOT_ORIGINAL_STATE";
        Snapshot existing = platform.load();
        boolean capturedNow = existing == null;
        Snapshot snapshot = capturedNow ? captureSnapshot(platform) : existing;
        report.snapshotState = capturedNow ? "CAPTURED_NOT_PERSISTED" : "REUSED_PENDING";
        report.originalGuardMode = printable(snapshot.mode);
        addSnapshotFirmwareEvidence(report, snapshot, platform.fingerprint());
        validateSnapshot(snapshot);
        if (!Objects.equals(snapshot.fingerprint, platform.fingerprint())) {
            throw new IllegalStateException("Pending OnePlus state belongs to another firmware; snapshot retained");
        }
        if (lockCard) {
            report.stage = "CAPTURE_LOCK_CARD_BASELINE";
            if (!capturedNow || (snapshot.mode != null && !"0".equals(snapshot.mode))) {
                throw new IllegalStateException("Restore the previous OnePlus session first");
            }
            String baseline = captureLockBaseline(platform, report);
            if (!sameSettings(snapshot, captureSnapshot(platform))) {
                throw new IllegalStateException("OnePlus settings changed during idle NFC verification");
            }
            snapshot = new Snapshot(snapshot.mode, snapshot.atqa, snapshot.sak, snapshot.uid,
                    snapshot.fingerprint, baseline, Hex.bytes(uid));
        }
        if (capturedNow) {
            platform.save(snapshot);
            report.snapshotState = "CAPTURED";
        }

        // The OPPO client may also return false on a Binder error. A retry needs
        // independent evidence that the controller and access-card settings stayed idle.
        boolean checkIdle = !lockCard && capturedNow && (snapshot.mode == null || "0".equals(snapshot.mode))
                && platform.checkIdleRejection();
        Map<Integer, byte[]> before = checkIdle ? platform.trialConfiguration() : null;
        boolean invocationStarted = false;
        try {
            report.stage = "VENDOR_SET_HCE_TYPE_A";
            invocationStarted = true;
            boolean accepted = platform.invoke(true, CTS_ATQA, CTS_SAK, uid);
            report.vendorCallSucceeded = accepted;
            report.guardModeAfterVendorCall = printable(platform.read(SETTING_MODE));
            if (!accepted) {
                throw new IllegalStateException("OPlus setHceTypeAConfig returned false");
            }

            report.stage = "NEUTRALIZE_RF_GUARD";
            boolean guardUpdated = platform.write(SETTING_MODE, "0");
            report.guardModeAfterNeutralize = printable(platform.read(SETTING_MODE));
            report.guardNeutralized = guardUpdated
                    && "0".equals(platform.read(SETTING_MODE));
            if (!Boolean.TRUE.equals(report.guardNeutralized)) {
                throw new IllegalStateException(
                        "Could not neutralize OnePlus HCE access-card RF guard");
            }

            report.stage = "RESTORE_ORIGINAL_METADATA";
            report.originalMetadataRestored = restoreMetadata(platform, snapshot);
            if (!Boolean.TRUE.equals(report.originalMetadataRestored)) {
                throw new IllegalStateException(
                        "Could not restore original OnePlus access-card metadata");
            }
            if (lockCard) {
                report.stage = "VERIFY_LOCK_CARD_ACTIVATION";
                String active = verifyLockActivation(platform, snapshot, report);
                platform.save(new Snapshot(snapshot.mode, snapshot.atqa, snapshot.sak, snapshot.uid,
                        snapshot.fingerprint, snapshot.autoBaseline, snapshot.autoUid, active));
            }
            report.result = "SUCCESS";
            report.stage = "COMPLETE";
        } catch (Throwable failure) {
            if (report.vendorCallSucceeded == null && isPermissionDenied(failure)) {
                deniedFingerprint = snapshot.fingerprint;
                report.notes.add("Vendor permission denied before any HCE/settings change.");
                if (capturedNow) {
                    if (!platform.clear()) throw new IllegalStateException(
                            "Vendor access was denied but the recovery marker could not be cleared", failure);
                    report.snapshotState = "CLEARED_AFTER_PERMISSION_DENIAL";
                }
            } else if (!invocationStarted) {
                if (capturedNow) platform.clear();
            } else if (Boolean.FALSE.equals(report.vendorCallSucceeded)) {
                if (lockCard) checkRejectedAuto(platform, report, snapshot);
                else if (checkIdle) checkRejectedCall(platform, report, snapshot, before, failure);
                else if (capturedNow) platform.clear();
            } else {
                String failedStage = report.stage;
                try {
                    restore(platform, report, true);
                } catch (Throwable rollbackFailure) {
                    report.rollbackFailure = describe(rollbackFailure);
                } finally {
                    if (lockCard) report.stage = failedStage;
                }
            }
            throw asException(failure);
        }
    }

    private static void checkRejectedAuto(Platform platform, OemOperationReport report, Snapshot snapshot) {
        // A false return alone cannot prove that the controller stayed idle.
        report.snapshotState = "RETAINED_AFTER_VENDOR_FAILURE";
        if (!report.originalGuardMode.equals(report.guardModeAfterVendorCall)
                || !snapshot.autoBaseline.equals(profile(platform.trialConfiguration()))
                || !sameSettings(snapshot, captureSnapshot(platform))) {
            report.notes.add("Could not verify the original OnePlus Auto state. Recovery retained.");
            return;
        }
        if (platform.clear()) report.snapshotState = "CLEARED_AFTER_VENDOR_FAILURE";
        else report.notes.add("Could not clear the OnePlus Auto recovery record.");
    }

    private static void checkRejectedCall(Platform platform, OemOperationReport report, Snapshot snapshot,
            Map<Integer, byte[]> before, Throwable failure) {
        report.snapshotState = "RETAINED_AFTER_VENDOR_FAILURE";
        Map<Integer, byte[]> after = before == null ? null : platform.trialConfiguration();
        if (!report.originalGuardMode.equals(report.guardModeAfterVendorCall)
                || !sameSettings(snapshot, captureSnapshot(platform))
                || (before != null && !LegacyNfcController.uidSnapshotEquals(before, after))) {
            report.notes.add("Could not confirm unchanged OPlus state. Retained recovery. No Raw retry.");
            return;
        }
        if (!platform.clear()) {
            report.notes.add("Could not clear the vendor recovery marker. No Raw retry.");
            return;
        }
        report.snapshotState = "CLEARED_AFTER_VENDOR_FAILURE";
        if (before == null) {
            report.notes.add("No complete pre-call NFC sample. No Raw retry.");
            return;
        }
        report.notes.add("Idle OPlus settings and all seven NFC fields matched before and after the call.");
        throw new UnchangedRejection(report, snapshot, before, failure);
    }

    private static void restore(Platform platform, OemOperationReport report,
            boolean rollback) throws Exception {
        report.stage = "LOAD_ORIGINAL_STATE";
        Snapshot snapshot = platform.load();
        if (snapshot == null) {
            if (rollback) {
                report.rollbackAttempted = false;
                report.rollbackSucceeded = false;
                throw new IllegalStateException("Original OnePlus HCE snapshot is missing");
            }
            report.snapshotState = "NONE_PENDING";
            report.result = "NO_PENDING_VENDOR_STATE";
            report.stage = "COMPLETE";
            report.notes.add("Vendor defaults were left untouched because Emula has no snapshot");
            return;
        }
        validateSnapshot(snapshot);
        report.snapshotState = rollback ? "ROLLBACK_PENDING" : "RESTORE_PENDING";
        report.originalGuardMode = printable(snapshot.mode);
        addSnapshotFirmwareEvidence(report, snapshot, platform.fingerprint());
        if (!Objects.equals(snapshot.fingerprint, platform.fingerprint())) {
            throw new IllegalStateException("Pending OnePlus state belongs to another firmware; snapshot retained");
        }
        if (rollback) report.rollbackAttempted = true;

        try {
            // Old versions persisted a marker before the vendor permission check. Clear it
            // only with matching firmware, settings AND independent controller readback.
            if (originalSettingsMatch(snapshot, captureSnapshot(platform))) {
                report.stage = "CHECK_ORIGINAL_VENDOR_STATE";
                Map<Integer, byte[]> current = null;
                try {
                    current = platform.configuration(report);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                } catch (Exception unavailable) {
                    report.notes.add("Could not prove original state read-only; vendor restore remains required: "
                            + describe(unavailable));
                }
                if (originalConfigurationMatches(snapshot, current)) {
                    if (!platform.clear()) throw new IllegalStateException("Could not clear OnePlus recovery marker");
                    report.snapshotState = "ORIGINAL_STATE_ALREADY_PRESENT";
                    report.notes.add("Original settings and Listen-A values match; no vendor setter was called.");
                    if (rollback) report.rollbackSucceeded = true;
                    else {
                        report.result = "ORIGINAL_STATE_ALREADY_PRESENT";
                        report.stage = "COMPLETE";
                    }
                    return;
                }
            }
            report.stage = rollback ? "ROLLBACK_VENDOR_STATE" : "RESTORE_VENDOR_STATE";
            boolean originalEnabled = "1".equals(snapshot.mode);
            boolean accepted;
            if (originalEnabled) {
                accepted = platform.invoke(true,
                        parseHexSetting(snapshot.atqa, 2),
                        parseHexSetting(snapshot.sak, 1),
                        parseHexSetting(snapshot.uid, 4, 7, 10));
            } else {
                accepted = platform.invoke(false, null, null, null);
            }
            if (!rollback) {
                report.vendorCallSucceeded = accepted;
                report.guardModeAfterVendorCall =
                        printable(platform.read(SETTING_MODE));
            }
            if (!accepted) {
                throw new IllegalStateException(
                        "OnePlus rejected restoration of the original HCE state");
            }
            if (!restoreAllSettings(platform, snapshot)) {
                throw new IllegalStateException(
                        "Could not restore original OnePlus HCE settings");
            }
            if (snapshot.autoBaseline != null) {
                verifyLockRestore(platform, snapshot, report, rollback);
            }
            if (!platform.clear()) {
                throw new IllegalStateException(
                        "Original HCE state was restored but the pending marker remains");
            }
            if (snapshot.autoBaseline != null) report.snapshotState = "RESTORED_VERIFIED";
            if (rollback) {
                report.rollbackSucceeded = true;
            } else {
                report.vendorCallSucceeded = true;
                report.result = "SUCCESS";
                report.stage = "COMPLETE";
            }
        } catch (Throwable failure) {
            if (rollback) report.rollbackSucceeded = false;
            throw asException(failure);
        }
    }

    private static String captureLockBaseline(Platform platform, OemOperationReport report) throws Exception {
        int consecutive = 0;
        for (int attempt = 0; attempt < 5; attempt++) {
            if (attempt > 0) platform.waitForController();
            Map<Integer, byte[]> current = platform.configuration(report);
            boolean idle = OnePlusLegacyRecovery.matchesPostBootProfile(current);
            report.notes.add("Lock baseline GET " + (attempt + 1) + ": " + (idle ? "idle" : "not idle"));
            consecutive = idle ? consecutive + 1 : 0;
            if (consecutive == 2) return profile(current);
        }
        throw new IllegalStateException("Idle NFC profile not confirmed twice. Automatic activation stopped.");
    }

    // Compare the validated GET fields, including empty historical bytes. Never replay as SET.
    private static String profile(Map<Integer, byte[]> config) {
        if (config == null) return null;
        StringBuilder result = new StringBuilder();
        for (int id : new int[] {0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85}) {
            byte[] value = config.get(id);
            if (value == null) return null;
            result.append(Hex.bytes(value)).append('/');
        }
        return result.toString();
    }

    private static String verifyLockActivation(Platform platform, Snapshot snapshot,
            OemOperationReport report) throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            if (attempt > 0) platform.waitForController();
            Map<Integer, byte[]> current = platform.configuration(report);
            String active = profile(current);
            boolean matched = active != null && snapshot.autoUid.equals(Hex.bytes(current.get(0x33)))
                    && !active.equals(snapshot.autoBaseline);
            report.notes.add("Lock activation GET " + (attempt + 1) + ": " + (matched ? "matched" : "not matched"));
            if (matched) return active;
        }
        throw new IllegalStateException("Requested OnePlus Auto UID was not confirmed after activation");
    }

    private static boolean ownsLockProfile(Snapshot snapshot, String observed, Map<Integer, byte[]> current) {
        // A pre-upgrade snapshot or an interrupted activation has no confirmed active profile.
        return observed != null && observed.equals(snapshot.autoProfile)
                && Hex.bytes(current.get(0x33)).equals(snapshot.autoUid)
                && Arrays.equals(current.get(0x30), new byte[] {CTS_ATQA[0]})
                && Arrays.equals(current.get(0x31), new byte[] {CTS_ATQA[1]})
                && Arrays.equals(current.get(0x32), CTS_SAK);
    }

    private static void verifyLockRestore(Platform platform, Snapshot snapshot,
            OemOperationReport report, boolean rollback) throws Exception {
        if (!rollback) report.stage = "VERIFY_LOCK_CARD_RESTORE";
        int consecutive = 0;
        boolean stalePass = !rollback;
        for (int attempt = 0; attempt < 5; attempt++) {
            if (attempt > 0) platform.waitForController();
            Map<Integer, byte[]> current = platform.configuration(report);
            String observed = profile(current);
            boolean match = snapshot.autoBaseline.equals(observed);
            report.notes.add("Lock restore GET " + (attempt + 1) + ": " + (match ? "matched" : "not matched"));
            consecutive = match ? consecutive + 1 : 0;
            if (consecutive == 2) return;
            // Only retry a stale, positively identified pass. Never write on ambiguous GETs.
            stalePass = stalePass && !match && ownsLockProfile(snapshot, observed, current);
            if (attempt == 2 && stalePass && sameSettings(snapshot, captureSnapshot(platform))) {
                report.notes.add("Lock card still active, retrying OnePlus disable once");
                report.vendorCallSucceeded = platform.invoke(false, null, null, null);
                if (!report.vendorCallSucceeded || !restoreAllSettings(platform, snapshot)) {
                    throw new IllegalStateException("OnePlus restore retry failed");
                }
            }
        }
        throw new IllegalStateException("NFC profile not verified after unlock. Use Deactivate to retry.");
    }

    private static boolean invoke(Api api, boolean enable, byte[] atqa, byte[] sak,
            byte[] uid) throws Exception {
        Object result;
        try {
            result = api.setHceTypeAConfig.invoke(api.adapter,
                    enable,
                    copy(atqa),
                    copy(sak),
                    copy(uid));
        } catch (InvocationTargetException failure) {
            throw asException(unwrap(failure));
        }
        if (!(result instanceof Boolean)) {
            throw new IllegalStateException("Unexpected OnePlus NFC response: " + result);
        }
        return (Boolean) result;
    }

    private static Snapshot captureSnapshot(Platform platform) {
        return new Snapshot(
                platform.read(SETTING_MODE),
                platform.read(SETTING_ATQA),
                platform.read(SETTING_SAK),
                platform.read(SETTING_UID),
                platform.fingerprint());
    }

    private static void validateSnapshot(Snapshot snapshot) {
        if (snapshot == null) throw new IllegalStateException("HCE snapshot is missing");
        if (!"1".equals(snapshot.mode)) return;
        parseHexSetting(snapshot.atqa, 2);
        parseHexSetting(snapshot.sak, 1);
        parseHexSetting(snapshot.uid, 4, 7, 10);
    }

    static final class UnchangedRejection extends IllegalStateException {
        final OemOperationReport report;
        final Snapshot settings;
        final Map<Integer, byte[]> original;

        UnchangedRejection(OemOperationReport report, Snapshot settings,
                Map<Integer, byte[]> original, Throwable cause) {
            super(cause.getMessage(), cause);
            this.report = report;
            this.settings = settings;
            this.original = original;
        }
    }

    private static boolean originalSettingsMatch(Snapshot saved, Snapshot current) {
        return "1".equals(saved.mode) && sameSettings(saved, current);
    }

    static boolean sameSettings(Snapshot saved, Snapshot current) {
        return saved.fingerprint != null
                && saved.fingerprint.equals(current.fingerprint)
                && Objects.equals(saved.mode, current.mode)
                && Objects.equals(saved.atqa, current.atqa)
                && Objects.equals(saved.sak, current.sak)
                && Objects.equals(saved.uid, current.uid);
    }

    private static boolean originalConfigurationMatches(Snapshot saved, Map<Integer, byte[]> config) {
        if (config == null) return false;
        byte[] atqa = parseHexSetting(saved.atqa, 2);
        return Arrays.equals(new byte[] {atqa[0]}, config.get(0x30))
                && Arrays.equals(new byte[] {atqa[1]}, config.get(0x31))
                && Arrays.equals(parseHexSetting(saved.sak, 1), config.get(0x32))
                && Arrays.equals(parseHexSetting(saved.uid, 4, 7, 10), config.get(0x33));
    }

    private static boolean restoreMetadata(Platform platform, Snapshot snapshot) {
        boolean atqa = platform.write(SETTING_ATQA, snapshot.atqa);
        boolean sak = platform.write(SETTING_SAK, snapshot.sak);
        boolean uid = platform.write(SETTING_UID, snapshot.uid);
        return atqa && sak && uid;
    }

    private static boolean restoreAllSettings(Platform platform, Snapshot snapshot) {
        boolean atqa = platform.write(SETTING_ATQA, snapshot.atqa);
        boolean sak = platform.write(SETTING_SAK, snapshot.sak);
        boolean uid = platform.write(SETTING_UID, snapshot.uid);
        boolean mode = platform.write(SETTING_MODE, snapshot.mode);
        return atqa && sak && uid && mode;
    }

    private static String readSetting(Context context, String name) {
        return Settings.Global.getString(context.getContentResolver(), name);
    }

    private static boolean writeSetting(Context context, String name, String value) {
        return Settings.Global.putString(context.getContentResolver(), name, value);
    }

    private static void persistSnapshot(Context context, Snapshot snapshot) {
        boolean committed = preferences(context).edit()
                .clear()
                .putInt(PREF_VERSION, SNAPSHOT_VERSION)
                .putBoolean(PREF_PENDING, true)
                .putString(PREF_FINGERPRINT, encode(snapshot.fingerprint))
                .putString(PREF_MODE, encode(snapshot.mode))
                .putString(PREF_ATQA, encode(snapshot.atqa))
                .putString(PREF_SAK, encode(snapshot.sak))
                .putString(PREF_UID, encode(snapshot.uid))
                .putString(PREF_AUTO_BASELINE, snapshot.autoBaseline)
                .putString(PREF_AUTO_UID, snapshot.autoUid)
                .putString(PREF_AUTO_PROFILE, snapshot.autoProfile)
                .commit();
        if (!committed) {
            throw new IllegalStateException("Could not persist original OnePlus HCE state");
        }
    }

    static Snapshot loadSnapshot(Context context) {
        return loadSnapshot(preferences(context));
    }

    static void requireIdleAccessCard(Context context) {
        // The OnePlus 12 service reads an absent mode setting as zero.
        String mode = readSetting(context, SETTING_MODE);
        if (mode != null && !"0".equals(mode)) {
            throw new IllegalStateException("OnePlus access-card mode is active or unknown");
        }
    }

    static Snapshot currentSnapshot(Context context) {
        return captureSnapshot(new AndroidPlatform(context, null));
    }

    static Snapshot loadSnapshot(SharedPreferences preferences) {
        if (!preferences.getBoolean(PREF_PENDING, false)) return null;
        if (preferences.getInt(PREF_VERSION, 0) != SNAPSHOT_VERSION) {
            throw new IllegalStateException("Unsupported OnePlus HCE snapshot version");
        }
        return new Snapshot(
                decode(preferences.getString(PREF_MODE, NULL_VALUE)),
                decode(preferences.getString(PREF_ATQA, NULL_VALUE)),
                decode(preferences.getString(PREF_SAK, NULL_VALUE)),
                decode(preferences.getString(PREF_UID, NULL_VALUE)),
                decode(preferences.getString(PREF_FINGERPRINT, NULL_VALUE)),
                preferences.getString(PREF_AUTO_BASELINE, null),
                preferences.getString(PREF_AUTO_UID, null),
                preferences.getString(PREF_AUTO_PROFILE, null));
    }

    private static boolean clearSnapshot(Context context) {
        return preferences(context).edit().clear().commit();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String encode(String value) {
        return value == null ? NULL_VALUE : value;
    }

    private static String decode(String value) {
        return NULL_VALUE.equals(value) ? null : value;
    }

    static byte[] parseHexSetting(String value, int... allowedLengths) {
        if (value == null) throw new IllegalArgumentException("Missing hex setting");
        String compact = value.trim()
                .replace("0x", "")
                .replace("0X", "")
                .replaceAll("[\\s:-]", "");
        if (!compact.matches("[0-9A-Fa-f]+") || (compact.length() & 1) != 0) {
            throw new IllegalArgumentException("Invalid hex setting: " + value);
        }
        byte[] result = new byte[compact.length() / 2];
        boolean lengthAllowed = false;
        for (int allowed : allowedLengths) {
            if (result.length == allowed) lengthAllowed = true;
        }
        if (!lengthAllowed) {
            throw new IllegalArgumentException(
                    "Unexpected hex setting length " + result.length);
        }
        for (int i = 0; i < result.length; i++) {
            int high = Character.digit(compact.charAt(i * 2), 16);
            int low = Character.digit(compact.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("Invalid hex setting: " + value);
            }
            result[i] = (byte) ((high << 4) | low);
        }
        return result;
    }

    private static byte[] copy(byte[] value) {
        return value == null ? null : Arrays.copyOf(value, value.length);
    }

    private static String printable(String value) {
        return value == null ? "<unset>" : value;
    }

    private static void addSnapshotFirmwareEvidence(
            OemOperationReport report, Snapshot snapshot, String fingerprint) {
        if (snapshot.fingerprint == null) return;
        report.notes.add("Snapshot firmware: " + snapshot.fingerprint);
        if (!snapshot.fingerprint.equals(fingerprint)) {
            report.notes.add("Snapshot firmware differs from the current Build.FINGERPRINT");
        }
    }

    private static String describe(Throwable failure) {
        Throwable root = unwrap(failure);
        String message = root.getMessage();
        return root.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current instanceof InvocationTargetException
                && ((InvocationTargetException) current).getCause() != null) {
            current = ((InvocationTargetException) current).getCause();
        }
        return current;
    }

    private static Exception asException(Throwable failure) {
        if (failure instanceof Exception) return (Exception) failure;
        return new IllegalStateException(describe(failure), failure);
    }

    static final class Api {
        final Object adapter;
        final Method setHceTypeAConfig;

        Api(Object adapter, Method setHceTypeAConfig) {
            this.adapter = adapter;
            this.setHceTypeAConfig = setHceTypeAConfig;
        }
    }

    static final class Probe {
        final boolean targeted;
        final boolean libraryAvailable;
        final boolean methodResolved;
        final boolean adapterResolved;
        final String failure;
        final Api api;

        Probe(boolean targeted, boolean libraryAvailable, boolean methodResolved,
                boolean adapterResolved, String failure, Api api) {
            this.targeted = targeted;
            this.libraryAvailable = libraryAvailable;
            this.methodResolved = methodResolved;
            this.adapterResolved = adapterResolved;
            this.failure = failure;
            this.api = api;
        }

        boolean isAvailable() {
            return targeted && libraryAvailable && methodResolved && adapterResolved;
        }

        static Probe notTargeted() {
            return new Probe(false, false, false, false, null, null);
        }
    }

    static final class ResolutionException extends Exception {
        final Probe probe;

        ResolutionException(Probe probe, String message) {
            super(message);
            this.probe = probe;
        }

        ResolutionException(Probe probe, String message, Throwable cause) {
            super(message, cause);
            this.probe = probe;
        }
    }

    interface Platform {
        default void waitForController() throws InterruptedException { Thread.sleep(100); }
        String fingerprint();
        String read(String name);
        boolean write(String name, String value);
        Snapshot load();
        void save(Snapshot snapshot);
        boolean clear();
        boolean invoke(boolean enable, byte[] atqa, byte[] sak, byte[] uid) throws Exception;
        Map<Integer, byte[]> configuration(OemOperationReport report) throws Exception;
        boolean checkIdleRejection();
        Map<Integer, byte[]> trialConfiguration();
    }

    private static final class AndroidPlatform implements Platform {
        final Context context;
        final Api api;

        AndroidPlatform(Context context, Api api) { this.context = context; this.api = api; }
        public String fingerprint() { return Build.FINGERPRINT; }
        public String read(String name) { return readSetting(context, name); }
        public boolean write(String name, String value) { return writeSetting(context, name, value); }
        public Snapshot load() { return loadSnapshot(context); }
        public void save(Snapshot snapshot) { persistSnapshot(context, snapshot); }
        public boolean clear() { return clearSnapshot(context); }
        public boolean invoke(boolean enable, byte[] atqa, byte[] sak, byte[] uid) throws Exception {
            return OnePlusVendorNfcController.invoke(api, enable, atqa, sak, uid);
        }
        public boolean checkIdleRejection() {
            return NfcFirmwareProfiles.findX6ProUidTrial(Build.MANUFACTURER, Build.MODEL,
                    Build.DEVICE, Build.VERSION.SDK_INT);
        }
        public Map<Integer, byte[]> trialConfiguration() {
            try {
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(
                        context, LegacyNfcDiagnostics.ProbeMode.OPTIONAL);
                return "OK".equals(probe.report.result) ? probe.configuration : null;
            } catch (Exception | LinkageError unavailable) {
                if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
                return null;
            }
        }
        public Map<Integer, byte[]> configuration(OemOperationReport report) throws Exception {
            LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
            report.notes.add(probe.detailedSummary);
            return probe.configuration;
        }
    }

    static final class Snapshot {
        final String mode;
        final String atqa;
        final String sak;
        final String uid;
        final String fingerprint;
        final String autoBaseline;
        final String autoUid;
        final String autoProfile;

        Snapshot(String mode, String atqa, String sak, String uid, String fingerprint) {
            this(mode, atqa, sak, uid, fingerprint, null, null);
        }

        Snapshot(String mode, String atqa, String sak, String uid, String fingerprint,
                String autoBaseline, String autoUid) {
            this(mode, atqa, sak, uid, fingerprint, autoBaseline, autoUid, null);
        }

        Snapshot(String mode, String atqa, String sak, String uid, String fingerprint,
                String autoBaseline, String autoUid, String autoProfile) {
            this.autoProfile = autoProfile;
            this.autoBaseline = autoBaseline;
            this.autoUid = autoUid;
            this.mode = mode;
            this.atqa = atqa;
            this.sak = sak;
            this.uid = uid;
            this.fingerprint = fingerprint;
        }
    }
}
