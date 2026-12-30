package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;

final class OemNfcController {
    private static final Class<?>[] EMULATE_NFC_A_TAG_PARAMETERS = new Class<?>[] {
            boolean.class, byte.class, byte.class, byte.class,
            byte[].class, byte.class, byte[].class
    };
    private static final EmulationProfile PIXEL_PROFILE = new EmulationProfile(
            "pixel-minimal", (byte) 0x04, (byte) 0x00, (byte) 0x00, (byte) 0x00);
    private static final EmulationProfile PIXEL_WATCH_PROFILE = new EmulationProfile(
            "pixel-watch-iso-dep", PIXEL_PROFILE.bitFrameSdd, PIXEL_PROFILE.platformConfig,
            (byte) 0x20, PIXEL_PROFILE.rats);
    private static final EmulationProfile CTS_TYPE_4A_PROFILE = new EmulationProfile(
            "cts-type-4a", (byte) 0x06, (byte) 0x0C, (byte) 0x20, (byte) 0x40);
    private static final EmulationProfile MIFARE_ISO_DEP_PROFILE = new EmulationProfile(
            "mifare-iso-dep", (byte) 0x04, (byte) 0x00, (byte) 0x28, (byte) 0x40);
    // The Dell CV3 stopped reporting a card despite two matching readbacks. Use
    // single-bit SDD for the four-byte trial, keeping ISO-DEP and RATS unchanged.
    private static final EmulationProfile NOTHING_TYPE_4A_PROFILE = new EmulationProfile(
            "nothing-type-4a (trial)", (byte) 0x04, (byte) 0x00,
            CTS_TYPE_4A_PROFILE.selInfo, CTS_TYPE_4A_PROFILE.rats);

    private static final String PENDING_DEACTIVATION = "pending_deactivation";

    private static volatile OemOperationReport lastOperationReport;

    private OemNfcController() {}

    /** A failed rollback can leave the new profile in the controller with its routes restored. */
    static boolean hasPendingDeactivation(Context context) {
        return recovery(context).getBoolean(PENDING_DEACTIVATION, false);
    }

    private static SharedPreferences recovery(Context context) {
        return context.getSharedPreferences("android_oem_recovery", Context.MODE_PRIVATE);
    }

    /**
     * Checks the API itself rather than SDK_INT: Android 16 QPR2 still reports API level 36,
     * and an OEM may backport the NFC module independently from the platform release.
     */
    static boolean isUidEmulationSupported(Context context) {
        return isUidEmulationSupported(context, true);
    }

    static boolean isUidEmulationSupported(Context context, boolean includeHonor) {
        return inspectCapabilities(context).isSupported(includeHonor);
    }

    static Capabilities inspectCapabilities(Context context) {
        boolean androidOemExtension;
        String androidFailure = null;
        try {
            resolveAndroidApi(context);
            androidOemExtension = true;
        } catch (Throwable failure) {
            androidOemExtension = false;
            androidFailure = describe(failure);
        }
        return new Capabilities(androidOemExtension, androidFailure,
                OnePlusVendorNfcController.probe(context, androidOemExtension),
                OnePlusVendorNfcController.hasPendingRestore(context),
                MotorolaStNfcController.probe(context),
                MotorolaStNfcController.hasPendingRestore(context),
                HonorStNfcController.probe(context), HonorStNfcController.hasPendingRestore(context),
                StPhoneNfcController.probe(context), StPhoneNfcController.hasPendingRestore(context));
    }

    static String lastOperationForDisplay() {
        OemOperationReport report = lastOperationReport;
        return report == null
                ? "LAST OEM NFC OPERATION\n\nNone yet"
                : report.formatForDisplay();
    }

    static String lastOperationDetailed() {
        OemOperationReport report = lastOperationReport;
        return report == null
                ? "LAST OEM NFC OPERATION\n\nNone yet"
                : report.formatDetailed();
    }

    static OemOperationReport getLastOperationReport() {
        return lastOperationReport;
    }

    static void recordOperation(OemOperationReport report) {
        lastOperationReport = report;
    }

    static void restoreDefaults(Context context) throws Exception {
        restoreDefaults(context, OemOperationReport.Operation.DEACTIVATE);
    }

    static void restoreDefaults(Context context, OemOperationReport.Operation operation)
            throws Exception {
        setCardEnabled(context, new byte[UidCodec.DEFAULT_UID_LENGTH], false, operation);
    }

    static void setCardEnabled(Context context, byte[] uid, boolean enable) throws Exception {
        setCardEnabled(context, uid, enable,
                enable ? OemOperationReport.Operation.ACTIVATE
                        : OemOperationReport.Operation.DEACTIVATE);
    }

    private static void setCardEnabled(Context context, byte[] uid, boolean enable,
            OemOperationReport.Operation operation) throws Exception {
        setCardEnabled(context, uid, enable, operation, false);
    }

    static void activateLockCard(Context context, byte[] uid) throws Exception {
        setCardEnabled(context, uid, true, OemOperationReport.Operation.ACTIVATE, true);
    }

    private static void setCardEnabled(Context context, byte[] uid, boolean enable,
            OemOperationReport.Operation operation, boolean lockCard) throws Exception {
        OemOperationReport report = new OemOperationReport(operation);
        lastOperationReport = report;
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            report.failure = "UID must contain 4, 7, or 10 bytes";
            report.stage = "FAILED";
            throw new IllegalArgumentException(report.failure);
        }

        try {
            report.stage = "CHECK_NFC";
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
            if (adapter == null) throw new IllegalStateException("NFC adapter is unavailable");
            if (!adapter.isEnabled()) throw new IllegalStateException("NFC is disabled");

            if (StPhoneNfcController.hasPendingRestore(context)
                    || (StPhoneNfcController.targets() && !inspectCapabilities(context).androidOemExtension)) {
                StPhoneNfcController.setCardEnabled(context, uid, enable, report);
                return;
            }

            if (MotorolaStNfcController.isTargetDevice() || MotorolaStNfcController.hasPendingRestore(context)) {
                boolean pending = MotorolaStNfcController.hasPendingRestore(context);
                if (enable || pending) {
                    OemOperationReport st = report;
                    if (MotorolaStNfcController.tryFirst(enable,
                            () -> MotorolaStNfcController.setCardEnabled(context, uid, enable, st),
                            () -> MotorolaStNfcController.hasPendingRestore(context), st)) return;
                    report = new OemOperationReport(operation);
                    report.stAttempt = st;
                    lastOperationReport = report;
                    if (!inspectCapabilities(context).androidOemExtension) {
                        throw new MotorolaFallbackException(st.failure);
                    }
                } else if (!inspectCapabilities(context).androidOemExtension) {
                    // Startup/deactivation must not call ST setters without our own snapshot.
                    report.path = OemOperationReport.Path.MOTOROLA_ST_VENDOR_HCE;
                    report.result = "NO_PENDING_ST_RESTORE";
                    report.stage = "COMPLETE";
                    return;
                }
            }

            boolean honorPending = HonorStNfcController.hasPendingRestore(context);
            if (honorPending || (HonorStNfcController.isTargetDevice()
                    && !inspectCapabilities(context).androidOemExtension)) {
                OemOperationReport st = report;
                if (MotorolaStNfcController.tryFirst(enable,
                        () -> HonorStNfcController.setCardEnabled(context, uid, enable, st),
                        () -> HonorStNfcController.hasPendingRestore(context), st)) return;
                report = new OemOperationReport(operation);
                report.stAttempt = st;
                lastOperationReport = report;
                throw new HonorFallbackException(st.failure);
            }

            // Prefer a backported Android API on fallback models unless a
            // previous vendor session still owns restoration.
            EmulationApi api = null;
            if (!lockCard && OnePlusVendorNfcController.vendorFallback()
                    && !OnePlusVendorNfcController.hasPendingRestore(context)) {
                report.stage = "RESOLVE_ANDROID_OEM_EXTENSION";
                try {
                    api = resolveAndroidApi(context);
                } catch (UnsupportedOperationException unavailable) {
                    report.notes.add("Android NFC-A API unavailable. Trying OPlus vendor HCE.");
                }
            }

            boolean onePlusAccessDenied = false;
            if (api == null && (lockCard || OnePlusVendorNfcController.isTargetDevice()
                    || OnePlusVendorNfcController.hasPendingRestore(context))) {
                try {
                    report.stage = "RESOLVE_ONEPLUS_VENDOR_HCE";
                    OnePlusVendorNfcController.Api vendorApi =
                            OnePlusVendorNfcController.resolveApi(context, report);
                    AppLog.info("NFC-A path=OnePlus vendor HCE, enabled=" + enable
                            + ", device=" + Build.MANUFACTURER + " " + Build.MODEL);
                    OnePlusVendorNfcController.setCardEnabled(
                            context, vendorApi, Arrays.copyOf(uid, uid.length), enable, report, lockCard);
                    return;
                } catch (OnePlusVendorNfcController.ResolutionException unavailable) {
                    if (lockCard) throw unavailable;
                    if (OnePlusVendorNfcController.hasPendingRestore(context)) {
                        report.path = OemOperationReport.Path.ONEPLUS_VENDOR_HCE;
                        report.notes.add("OnePlus vendor HCE unavailable; pending state kept: "
                                + describe(unavailable));
                        throw new IllegalStateException(
                                "A pending OnePlus HCE state requires the vendor API",
                                unavailable);
                    }
                    report.notes.add("OnePlus vendor HCE unavailable; trying Android OEM API: "
                            + describe(unavailable));
                    onePlusAccessDenied = OnePlusVendorNfcController.isPermissionBlocked(context);
                } catch (Exception failure) {
                    if (lockCard || !OnePlusVendorNfcController.isPermissionDenied(failure)
                            || OnePlusVendorNfcController.hasPendingRestore(context)) throw failure;
                    onePlusAccessDenied = true;
                    report.vendorResolutionFailure = describe(failure);
                    report.notes.add("OnePlus vendor access denied before changes; trying Android OEM API: "
                            + describe(failure));
                }
            }

            report.stage = "RESOLVE_ANDROID_OEM_EXTENSION";
            report.path = OemOperationReport.Path.ANDROID_OEM_EXTENSION;
            try {
                if (api == null) api = resolveAndroidApi(context);
            } catch (Exception unavailable) {
                if (onePlusAccessDenied) throw new OnePlusFallbackException(describe(unavailable));
                throw unavailable;
            }
            EmulationProfile profile = selectedAndroidProfile(context, enable, uid.length);
            if (enable) {
                applyAndroidProfile(api, uid, true, profile, null, report);
                try {
                    SamsungHostRouting.activate(context, adapter, report);
                } catch (Throwable routingFailure) {
                    final EmulationApi activeApi = api;
                    OemOperationReport rollback = new OemOperationReport(OemOperationReport.Operation.DEACTIVATE);
                    rollBackActivation(recovery(context), report, routingFailure,
                            () -> applyAndroidProfile(activeApi, uid, false, profile, null, rollback),
                            () -> SamsungHostRouting.restore(context, adapter, rollback, () -> null));
                    report.notes.addAll(rollback.notes);
                    throw routingFailure;
                }
            } else {
                final EmulationApi activeApi = api;
                final OemOperationReport activeReport = report;
                SamsungHostRouting.restore(context, adapter, activeReport, () -> {
                    applyAndroidProfile(activeApi, uid, false, profile, null, activeReport);
                    clearPendingDeactivation(recovery(context), activeReport);
                    return null;
                });
            }
        } catch (Throwable failure) {
            report.failure = describe(failure);
            if (report.path == OemOperationReport.Path.ST_VENDOR_HCE && !"FAILED".equals(report.stage)) {
                report.notes.add("Failed stage: " + report.stage);
            }
            report.stage = "FAILED";
            throw asException(failure);
        }
    }

    interface RollbackStep { void run() throws Exception; }

    /** Runs both steps even if one fails. Each keeps its own recovery record until it succeeds. */
    static void rollBackActivation(SharedPreferences recovery, OemOperationReport report,
            Throwable cause, RollbackStep disableProfile, RollbackStep restoreRoutes) {
        report.rollbackAttempted = true;
        report.result = null;
        // Record the attempt first so that a retry also survives the end of the process.
        if (!recovery.edit().putBoolean(PENDING_DEACTIVATION, true).commit()) {
            report.notes.add("Could not save the pending NFC-A deactivation.");
        }
        String profileFailure = rollBack(disableProfile, cause);
        if (profileFailure == null) clearPendingDeactivation(recovery, report);
        String routeFailure = rollBack(restoreRoutes, cause);
        report.rollbackProfile = profileFailure == null ? "OK" : "FAILED";
        report.rollbackRoutes = routeFailure == null ? "OK" : "FAILED";
        report.rollbackSucceeded = profileFailure == null && routeFailure == null;
        if (profileFailure != null && routeFailure != null) {
            report.rollbackFailure = profileFailure + "; " + routeFailure;
        } else {
            report.rollbackFailure = profileFailure != null ? profileFailure : routeFailure;
        }
    }

    private static String rollBack(RollbackStep step, Throwable cause) {
        try {
            step.run();
            return null;
        } catch (Throwable failure) {
            cause.addSuppressed(failure);
            return describe(failure);
        }
    }

    private static void clearPendingDeactivation(SharedPreferences recovery, OemOperationReport report) {
        if (recovery.contains(PENDING_DEACTIVATION)
                && !recovery.edit().remove(PENDING_DEACTIVATION).commit()) {
            report.notes.add("Could not clear the NFC-A recovery flag. Deactivation may repeat on restart.");
        }
    }

    static void applyAndroidProfile(Context context, byte[] uid, boolean enable,
            EmulationProfile profile, byte[] historicalBytes, OemOperationReport report) throws Exception {
        report.path = OemOperationReport.Path.ANDROID_OEM_EXTENSION;
        report.stage = "RESOLVE_ANDROID_OEM_EXTENSION";
        applyAndroidProfile(resolveAndroidApi(context), uid, enable, profile, historicalBytes, report);
    }

    private static void applyAndroidProfile(EmulationApi api, byte[] uid, boolean enable,
            EmulationProfile profile, byte[] historicalBytes, OemOperationReport report) throws Exception {
        report.profile = profile.name;
        report.atqa = new byte[] {profile.bitFrameSdd, profile.platformConfig};
        report.sak = new byte[] {profile.selInfo};
        report.rats = new byte[] {profile.rats};
        report.uid = Arrays.copyOf(uid, uid.length);
        AppLog.info("NFC-A profile=" + profile.name
                + ", enabled=" + enable
                + ", device=" + Build.MANUFACTURER + " " + Build.MODEL);

        report.stage = "ANDROID_EMULATE_NFC_A_TAG";
        Object result = invoke(api.extension, api.emulateMethod,
                enable,
                profile.bitFrameSdd,
                profile.platformConfig,
                profile.selInfo,
                Arrays.copyOf(uid, uid.length),
                profile.rats,
                historicalBytes);

        if (!(result instanceof Integer)) {
            throw new IllegalStateException("Unexpected NFC response: " + result);
        }
        int status = (Integer) result;
        report.androidStatus = status;
        if (status == 1) {
            throw new IllegalStateException("NFC is disabled");
        }
        if (status == 2) {
            throw new IllegalStateException("NFC controller rejected the configuration");
        }
        if (status != 0) {
            throw new IllegalStateException("Unknown NFC OEM status " + status);
        }
        report.result = "SUCCESS";
        report.stage = "COMPLETE";
    }

    /** ST failed safely and the Android OEM API is absent; phone raw policy may decide next. */
    static final class MotorolaFallbackException extends Exception {
        MotorolaFallbackException(String stFailure) {
            super("Motorola ST candidate failed; no Android OEM extension: " + stFailure);
        }
    }

    static final class HonorFallbackException extends Exception {
        HonorFallbackException(String failure) {
            super("HONOR ST candidate failed safely: " + failure);
        }
    }

    static final class OnePlusFallbackException extends Exception {
        OnePlusFallbackException(String failure) {
            super("OnePlus vendor permission denied and Android OEM API unavailable: " + failure);
        }
    }

    static EmulationProfile selectedAndroidProfile(Context context, boolean enable, int uidLength) {
        EmulationProfile automatic = automaticProfile(Build.MANUFACTURER, Build.MODEL, Build.DEVICE,
                Build.VERSION.SDK_INT, context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH),
                enable, uidLength);
        return applyProfileOverride(automatic, NfcProfileOverride.read(context));
    }

    static EmulationProfile automaticProfile(String manufacturer, String model, String device,
            int sdk, boolean watch, boolean enable, int uidLength) {
        if (enable && !watch && uidLength == 4 && sdk == 37
                && "Nothing".equalsIgnoreCase(manufacturer) && "A059P".equalsIgnoreCase(model)
                && "Asteroids".equalsIgnoreCase(device)) {
            return NOTHING_TYPE_4A_PROFILE;
        }
        return resolveProfile(manufacturer, watch);
    }

    static EmulationProfile applyProfileOverride(EmulationProfile automatic, String override) {
        String normalized = NfcProfileOverride.normalize(override);
        if (NfcProfileOverride.MIFARE_ISO_DEP.equals(normalized)) {
            return MIFARE_ISO_DEP_PROFILE;
        }
        if (NfcProfileOverride.CTS_TYPE_4A.equals(normalized)) {
            return CTS_TYPE_4A_PROFILE;
        }
        return automatic;
    }

    static EmulationProfile resolveProfile(String manufacturer, boolean watch) {
        if (!"google".equalsIgnoreCase(manufacturer)) {
            return CTS_TYPE_4A_PROFILE;
        }
        return watch ? PIXEL_WATCH_PROFILE : PIXEL_PROFILE;
    }

    static boolean androidApiAvailable(Context context) {
        try {
            resolveAndroidApi(context);
            return true;
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    private static EmulationApi resolveAndroidApi(Context context) throws Exception {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        if (adapter == null) throw new IllegalStateException("NFC adapter is unavailable");

        Method extensionMethod;
        try {
            extensionMethod = findMethod(adapter.getClass(),
                    "getNfcOemExtension", new Class<?>[0]);
        } catch (NoSuchMethodException e) {
            throw unsupportedApi(e);
        }

        Object extension = invoke(adapter, extensionMethod);
        if (extension == null) throw unsupportedApi(null);

        Method emulateMethod;
        try {
            emulateMethod = findMethod(extension.getClass(),
                    "emulateNfcTechnologyATag", EMULATE_NFC_A_TAG_PARAMETERS);
        } catch (NoSuchMethodException e) {
            throw unsupportedApi(e);
        }
        return new EmulationApi(adapter, extension, emulateMethod);
    }

    private static UnsupportedOperationException unsupportedApi(Throwable cause) {
        return new UnsupportedOperationException(
                "Android NFC-A tag emulation API is unavailable on this firmware", cause);
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>[] parameterTypes)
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
            // These methods are public System APIs; hidden API policy may reject setAccessible().
        }
        return method.invoke(receiver, arguments);
    }

    static Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof InvocationTargetException
                && ((InvocationTargetException) current).getCause() != null) {
            current = ((InvocationTargetException) current).getCause();
        }
        return current;
    }

    private static String describe(Throwable throwable) {
        Throwable root = unwrap(throwable);
        String message = root.getMessage();
        return root.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static Exception asException(Throwable throwable) {
        Throwable root = unwrap(throwable);
        if (root instanceof Exception) return (Exception) root;
        return new IllegalStateException(describe(root), root);
    }

    static final class Capabilities {
        final boolean androidOemExtension;
        final String androidFailure;
        final OnePlusVendorNfcController.Probe onePlusVendor;
        final boolean pendingOnePlusRestore;
        final MotorolaStNfcController.Probe motorolaSt;
        final boolean pendingMotorolaStRestore;
        final MotorolaStNfcController.Probe honorSt;
        final boolean pendingHonorStRestore;
        final MotorolaStNfcController.Probe phoneSt;
        final boolean pendingPhoneStRestore;

        Capabilities(boolean androidOemExtension, String androidFailure,
                OnePlusVendorNfcController.Probe onePlusVendor,
                boolean pendingOnePlusRestore, MotorolaStNfcController.Probe motorolaSt,
                boolean pendingMotorolaStRestore, MotorolaStNfcController.Probe honorSt,
                boolean pendingHonorStRestore, MotorolaStNfcController.Probe phoneSt,
                boolean pendingPhoneStRestore) {
            this.androidOemExtension = androidOemExtension;
            this.androidFailure = androidFailure;
            this.onePlusVendor = onePlusVendor;
            this.pendingOnePlusRestore = pendingOnePlusRestore;
            this.motorolaSt = motorolaSt;
            this.pendingMotorolaStRestore = pendingMotorolaStRestore;
            this.honorSt = honorSt;
            this.pendingHonorStRestore = pendingHonorStRestore;
            this.phoneSt = phoneSt;
            this.pendingPhoneStRestore = pendingPhoneStRestore;
        }

        boolean isSupported() { return isSupported(true); }

        boolean isSupported(boolean includeHonor) {
            return motorolaSt.available || androidOemExtension || onePlusVendor.isAvailable()
                    || phoneSt.available || (includeHonor && honorSt.available);
        }

        String preferredPath() { return preferredPath(false, false); }

        private String preferredPath(boolean automaticRawTrial, boolean rawTrialRequired) {
            if (pendingPhoneStRestore) return "ST_VENDOR_RESTORE_REQUIRED";
            if (pendingHonorStRestore) return "HONOR_ST_RESTORE_REQUIRED";
            if (pendingOnePlusRestore) return "ONEPLUS_VENDOR_RESTORE_REQUIRED";
            if (pendingMotorolaStRestore) return "MOTOROLA_ST_RESTORE_REQUIRED";
            if (automaticRawTrial) {
                return "EXPERIMENTAL_RAW_TRIAL (automatic; requires raw transport and a complete NFC snapshot)";
            }
            if (rawTrialRequired) {
                return "EXPERIMENTAL_RAW_TRIAL (firmware-specific consent required)";
            }
            if (motorolaSt.available) return "MOTOROLA_ST_VENDOR_HCE";
            if (onePlusVendor.isAvailable()) return "ONEPLUS_VENDOR_HCE";
            if (androidOemExtension) return "ANDROID_OEM_EXTENSION";
            if (phoneSt.available) return "ST_VENDOR_HCE";
            if (honorSt.available) return "HONOR_ST_VENDOR_HCE";
            return "UNAVAILABLE";
        }

        String format(boolean detailed) { return format(detailed, null, false, false); }

        String format(boolean detailed, String phoneRoute, boolean automaticRawTrial, boolean rawTrialRequired) {
            String preferred = preferredPath(automaticRawTrial, rawTrialRequired);
            boolean extraRoute = phoneRoute != null && "UNAVAILABLE".equals(preferred);
            boolean oppoTrial = onePlusVendor.targeted && "OPPO".equalsIgnoreCase(Build.MANUFACTURER);
            String vendor = oppoTrial ? "OPPO" : "OnePlus";
            StringBuilder text = new StringBuilder()
                    .append("OEM UID API: ")
                    .append(isSupported() ? "available" : extraRoute ? "candidate" : "unavailable")
                    .append('\n')
                    .append("Android OEM extension: ")
                    .append(androidOemExtension ? "available" : "unavailable")
                    .append('\n')
                    .append(vendor).append(" vendor HCE: ");
            if (!onePlusVendor.targeted) {
                text.append("not targeted");
            } else {
                text.append(onePlusVendor.isAvailable() ? "available" : "unavailable");
                if (oppoTrial) text.append(" (experimental, shared ONEPLUS_VENDOR_HCE path)");
            }
            text.append('\n')
                    .append("Motorola ST vendor HCE: ")
                    .append(!motorolaSt.targeted ? "not targeted"
                            : motorolaSt.available ? "available (experimental)" : "unavailable")
                    .append('\n')
                    .append("Pending Motorola ST restore: ")
                    .append(pendingMotorolaStRestore ? "yes" : "no")
                    .append('\n')
                    .append("HONOR ST vendor HCE: ")
                    .append(!honorSt.targeted ? "not targeted"
                            : honorSt.available ? "available (candidate; reader unverified)" : "unavailable")
                    .append('\n').append("Pending HONOR ST restore: ")
                    .append(pendingHonorStRestore ? "yes" : "no").append('\n')
                    .append("Preferred OEM path: ").append(extraRoute ? phoneRoute : preferred).append('\n')
                    .append("Pending ").append(vendor).append(" restore: ")
                    .append(pendingOnePlusRestore ? "yes" : "no");
            if (phoneSt.targeted || pendingPhoneStRestore) {
                text.append("\nST phone service: ").append(phoneSt.available ? "available" : "unavailable")
                        .append("\nPending ST phone restore: ").append(pendingPhoneStRestore ? "yes" : "no");
                if (detailed && phoneSt.failure != null) text.append("\nST service probe: ").append(phoneSt.failure);
            }
            if (detailed && onePlusVendor.targeted) {
                text.append('\n')
                        .append(vendor).append(" library: ")
                        .append(onePlusVendor.libraryAvailable ? "available" : "unavailable")
                        .append('\n')
                        .append(vendor).append(" method: ")
                        .append(onePlusVendor.methodResolved ? "resolved" : "unavailable")
                        .append('\n')
                        .append(vendor).append(" adapter: ")
                        .append(onePlusVendor.adapterResolved ? "resolved" : "unavailable");
                if (onePlusVendor.failure != null) {
                    text.append('\n').append(vendor).append(" probe failure: ")
                            .append(onePlusVendor.failure);
                }
            }
            if (detailed && !androidOemExtension && androidFailure != null) {
                text.append('\n').append("Android OEM probe failure: ")
                        .append(androidFailure);
            }
            if (detailed && honorSt.targeted && honorSt.failure != null) {
                text.append('\n').append("HONOR ST probe failure: ").append(honorSt.failure);
            }
            if (detailed && motorolaSt.targeted && motorolaSt.failure != null) {
                text.append('\n').append("Motorola ST probe failure: ")
                        .append(motorolaSt.failure);
            }
            return text.toString();
        }
    }

    private static final class EmulationApi {
        final NfcAdapter adapter;
        final Object extension;
        final Method emulateMethod;

        EmulationApi(NfcAdapter adapter, Object extension, Method emulateMethod) {
            this.adapter = adapter;
            this.extension = extension;
            this.emulateMethod = emulateMethod;
        }
    }

    static final class EmulationProfile {
        final String name;
        final byte bitFrameSdd;
        final byte platformConfig;
        final byte selInfo;
        final byte rats;

        EmulationProfile(String name, byte bitFrameSdd, byte platformConfig,
                byte selInfo, byte rats) {
            this.name = name;
            this.bitFrameSdd = bitFrameSdd;
            this.platformConfig = platformConfig;
            this.selInfo = selInfo;
            this.rats = rats;
        }
    }
}
