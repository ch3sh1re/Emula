package dev.dunno.emula;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.os.Build;

import dev.dunno.emula.LegacyNfcController.UidPolling;

import java.util.List;
import java.util.function.Function;
import java.util.Map;

/** Existing phone OEM/raw transactions, independent of an Activity lifetime. */
final class PhoneNfcBackend implements PhoneNfcSession.Backend {
    private final Context context;
    private final SharedPreferences legacy;
    private final SharedPreferences settings;
    private final NfcUiContext<Activity> pollingUi;

    private final PocoTmsController pocoTms;
    private final CardSakSession manualSak;
    private final Function<Context, PhoneNfcSession.Reason> adapterReadiness;
    private PhoneActivationEvidence lastActivation;
    private record OppoRetry(String cardId, OnePlusVendorNfcController.UnchangedRejection rejection) {}
    private OppoRetry pendingOppoRetry;

    PhoneNfcBackend(Context context, NfcUiContext<Activity> pollingUi, PocoTmsController pocoTms) {
        this(context, pollingUi, pocoTms, PhoneNfcBackend::checkAdapter);
    }

    PhoneNfcBackend(Context context, NfcUiContext<Activity> pollingUi, PocoTmsController pocoTms,
            Function<Context, PhoneNfcSession.Reason> adapterReadiness) {
        this.pocoTms = pocoTms;
        this.adapterReadiness = adapterReadiness;
        this.context = context.getApplicationContext();
        manualSak = new CardSakSession(this.context);
        this.pollingUi = pollingUi;
        legacy = context.getSharedPreferences("legacy_nfc", Context.MODE_PRIVATE);
        settings = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE);
    }

    @Override public List<SavedCard> cards() { return CardStore.getCards(context); }
    @Override public String activeId() { return CardSession.getActiveCardId(); }

    PhoneActivationEvidence lastActivation() { return lastActivation; }

    // Called at an idle queue boundary. A manual SAK has its own saved profile and restore.
    PhoneActivationEvidence listenActivation() {
        if (lastActivation == null || (manualSak.pending() && !manualSak.onLock())) return null;
        return lastActivation.canListen(activeId() != null, OemNfcController.getLastOperationReport(),
                LegacyNfcController.getLastOperationReport()) ? lastActivation : null;
    }

    @Override public String pendingUidRetryId() { return UidRetrySession.pendingId(legacy); }

    @Override public String lastCardId() { return QuickAccess.tileCardId(context); }
    @Override public void remember(SavedCard card) { QuickAccess.remember(context, card); }
    @Override public void forgetActive() { CardSession.clearActiveCard(); }
    @Override public boolean recoveryPending() {
        return manualSak.pending() || (pocoTms != null && pocoTms.hasOriginal())
                || legacy.getBoolean("pending_restore", false)
                || SamsungHostRouting.hasPendingRestore(context)
                || OemNfcController.hasPendingDeactivation(context)
                || MotorolaStNfcController.hasPendingRestore(context)
                || OppoNxpRawController.hasPendingRestore(context)
                || OnePlusRawRecovery.hasPendingRestore(context)
                || OnePlusVendorNfcController.hasPendingRestore(context)
                || XiaomiNfcController.hasPendingRestore(context)
                || StPhoneNfcController.hasPendingRestore(context)
                || HonorStNfcController.hasPendingRestore(context);
    }

    private NfcActivationPolicy.Path path(boolean activating) { return path(activating, false); }

    private NfcActivationPolicy.Path path(boolean activating, boolean confirmedRawFallback) {
        // Changing Force Raw while checking a vivo card must not redirect its Android Stop.
        if (!activating && NfcFirmwareProfiles.vivoX300ProTrial() && lastActivation != null
                && lastActivation.currentAndroid(activeId() != null, OemNfcController.getLastOperationReport())
                && !recoveryPending()) return NfcActivationPolicy.Path.OEM;
        // In normal mode a missing ST baseline must end the attempt before any writes.
        if (StPhoneNfcController.hasPendingRestore(context)
                || (StPhoneNfcController.targets() && !settings.getBoolean("force_raw_mode", false))
                || HonorStNfcController.hasPendingRestore(context)
                || MotorolaStNfcController.hasPendingRestore(context)
                || OnePlusVendorNfcController.hasPendingRestore(context)) {
            return NfcActivationPolicy.Path.OEM;
        }
        boolean reviewedOemNoOp = NfcStackDiagnostics.reviewedOemIsNoOp(context);
        boolean modernApi = !NfcActivationPolicy.requiresRawTrial(reviewedOemNoOp)
                && OemNfcController.isUidEmulationSupported(context, !confirmedRawFallback);
        return NfcActivationPolicy.choose(activating, modernApi,
                LegacyNfcDiagnostics.isRawNciApiAvailable(context),
                LegacyNfcController.isExperimentalAvailable(context),
                settings.getBoolean("force_raw_mode", false),
                Build.FINGERPRINT.equals(settings.getString("experimental_raw_fingerprint", null)),
                NfcActivationPolicy.usesAutomaticRawTrial(reviewedOemNoOp,
                        NfcStackDiagnostics.targetsVivoX200ProTrial(), modernApi));
    }

    static boolean requiresRawTrial(Context context) {
        return NfcActivationPolicy.requiresRawTrial(NfcStackDiagnostics.reviewedOemIsNoOp(context));
    }

    private boolean tryPocoTms() {
        return pocoTms != null && !pocoTms.keepRaw() && !settings.getBoolean("force_raw_mode", false)
                && !OemNfcController.isUidEmulationSupported(context);
    }

    private boolean useXiaomi() {
        return XiaomiNfcController.hasPendingRestore(context)
                || (XiaomiNfcController.isTargetDevice()
                        && (settings.getBoolean("force_raw_mode", false)
                            || !OemNfcController.isUidEmulationSupported(context)));
    }

    private boolean useMotorolaRaw() {
        if (OnePlusVendorNfcController.hasPendingRestore(context)) return false;
        boolean pending = MotorolaStNfcController.hasPendingRestore(context);
        boolean targeted = MotorolaStNfcController.isRawModeTarget();
        if (!pending && !targeted) return false;
        boolean forced = settings.getBoolean("force_raw_mode", false);
        return MotorolaStNfcController.useRawMode(targeted, forced,
                !pending && !forced && OemNfcController.isUidEmulationSupported(context), pending);
    }

    private boolean useOnePlusRawRecovery() {
        if (!OnePlusRawRecovery.isTarget()) return false;
        if (legacy.getBoolean("pending_restore", false) || XiaomiNfcController.hasPendingRestore(context)
                || MotorolaStNfcController.hasPendingRestore(context)
                || HonorStNfcController.hasPendingRestore(context)) return false;
        return OnePlusRawRecovery.selected(context, settings.getBoolean("force_raw_mode", false));
    }

    @Override public boolean stopNeedsScreen() {
        return OnePlusRawRecovery.hasPendingRestore(context)
                || (legacy.getBoolean("pending_restore", false)
                    && (legacy.getBoolean("uid_only_session", false)
                        || (legacy.getBoolean("pending_unverified", false)
                            && "UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context)))));
    }

    @Override public boolean canStopNow() {
        return !stopNeedsScreen() || pollingUi.hasFocus();
    }

    @Override public PhoneNfcSession.Reason preflight(SavedCard card) {
        PhoneNfcSession.Reason unavailable = readiness();
        if (unavailable != null) return unavailable;
        if (card == null && manualSak.pending()) return null;
        if (useOnePlusRawRecovery() || OnePlusRawRecovery.hasPendingRestore(context)) {
            return pollingUi.isResumed() ? null : PhoneNfcSession.Reason.FOREGROUND_REQUIRED;
        }
        if (card == null && recoveryPending()) {
            boolean foregroundRequired = (legacy.getBoolean("uid_only_session", false) && !pollingUi.isResumed())
                    || (legacy.getBoolean("pending_unverified", false) && needsForeground());
            return foregroundRequired ? PhoneNfcSession.Reason.FOREGROUND_REQUIRED : null;
        }
        if (card != null && tryPocoTms()) return null;
        if (useXiaomi()) return null;
        if (useMotorolaRaw()) return null;
        NfcActivationPolicy.Path path = path(card != null);
        if (path == NfcActivationPolicy.Path.UNSUPPORTED) return PhoneNfcSession.Reason.UNSUPPORTED;
        if (path == NfcActivationPolicy.Path.CATALOG_RAW && !pollingUi.isResumed()
                && (supportsCatalogUidSnapshot() || useOnePlusUidSnapshot(legacy))) {
            return PhoneNfcSession.Reason.FOREGROUND_REQUIRED;
        }
        if ((path == NfcActivationPolicy.Path.EXPERIMENTAL_RAW
                || path == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW)
                && (needsForeground() || ((NfcFirmwareProfiles.foregroundUidTrial()
                        || NfcFirmwareProfiles.aristotleUidTrial()) && !pollingUi.isResumed()))) {
            return PhoneNfcSession.Reason.FOREGROUND_REQUIRED;
        }
        // Check for a known NFC service stub before asking for raw consent.
        if (path == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW
                && NfcFirmwareProfiles.rawServiceApkBytes(NfcStackDiagnostics.rawServiceDevice()) == 0) {
            return PhoneNfcSession.Reason.CONSENT;
        }
        return null;
    }

    static boolean useOnePlusUidSnapshot(SharedPreferences legacy) {
        return OnePlusLegacyRecovery.useUidSnapshot(Build.VERSION.SDK_INT, Build.FINGERPRINT,
                legacy.getBoolean("pending_restore", false), legacy.getBoolean("uid_only_session", false));
    }

    private static boolean supportsCatalogUidSnapshot() {
        return RawNfcDeviceCatalog.supportsUidSnapshotTrial(
                Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL);
    }

    private boolean needsForeground() {
        return !pollingUi.isResumed()
                && "UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context));
    }

    private static final String UID_ADAPTER_PAUSE = "uid_adapter_pause";
    private static final String UID_VIVO_OEM_PAUSE = "uid_vivo_oem_pause";

    static UidPolling uidPolling(Context context, SharedPreferences legacy) {
        // A saved session owns its polling method, even if a different one now resolves.
        if (legacy.getBoolean("pending_restore", false)) {
            if (legacy.getBoolean(UID_VIVO_OEM_PAUSE, false)) return UidPolling.VIVO_OEM;
            if (legacy.getBoolean(UID_ADAPTER_PAUSE, false)) return UidPolling.ADAPTER;
            return UidPolling.DEFAULT;
        }
        return NfcFirmwareProfiles.vivoX300ProTrial() ? UidPolling.forVivo(context) : UidPolling.DEFAULT;
    }

    private Context pollingContext(boolean unverified, boolean uidOnly) throws Exception {
        Activity activity = pollingUi.acquire(2_000);
        if (uidOnly && activity == null) throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FOREGROUND_REQUIRED);
        Context selected = activity == null ? context : activity;
        if (unverified && !(uidOnly && NfcFirmwareProfiles.foregroundUidTrial())
                && "UNAVAILABLE".equals(LegacyNfcController.pollingMethod(selected))) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FOREGROUND_REQUIRED);
        }
        return selected;
    }

    @Override public boolean initialize() throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        try { return initializeController(); }
        finally { AppLog.info("NFC initialization duration_ms="
                + (android.os.SystemClock.elapsedRealtime() - started)); }
    }

    private boolean initializeController() throws Exception {
        CardSession.clearActiveCard();
        if (manualSak.pending()) {
            requireReady();
            manualSak.change(null, OemOperationReport.Operation.STARTUP_RESTORE);
            if (!recoveryPending()) return true;
        }
        if (pocoTms != null && pocoTms.hasOriginal()) {
            requireReady();
            pocoChange(null, OemOperationReport.Operation.STARTUP_RESTORE);
            if (!recoveryPending()) return true;
        }
        boolean rawPending = legacy.getBoolean("pending_restore", false);
        boolean samsungRoutingPending = SamsungHostRouting.hasPendingRestore(context);
        // Only the OEM interface can retry its own deactivation, even if Raw mode is selected now.
        boolean oemDeactivationPending = OemNfcController.hasPendingDeactivation(context);
        if (rawPending || (samsungRoutingPending && !oemDeactivationPending && (settings.getBoolean("force_raw_mode", false)
                || !OemNfcController.isUidEmulationSupported(context)))) {
            requireReady();
            boolean unverified = legacy.getBoolean("pending_unverified", false);
            if (rawPending && (!LegacyNfcDiagnostics.isRawNciApiAvailable(context) || (!unverified
                    && !RawNfcDeviceCatalog.isSupported(Build.MANUFACTURER, Build.MODEL)))) {
                throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.UNSUPPORTED);
            }
            rawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE, unverified, false);
            return true;
        }
        if (samsungRoutingPending || oemDeactivationPending) {
            requireReady();
            try {
                OemNfcController.restoreDefaults(context, OemOperationReport.Operation.STARTUP_RESTORE);
                saveLegacy(false, false, null, false, false);
                return true;
            } catch (Throwable error) {
                throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, error);
            }
        }
        if (OppoNxpRawController.hasPendingRestore(context)) {
            requireReady();
            oppoRawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE);
            return true;
        }
        if (OnePlusRawRecovery.hasPendingRestore(context)) {
            requireReady();
            onePlusRawChange(null);
            return true;
        }
        if (useOnePlusRawRecovery()) {
            requireReady();
            OnePlusRawRecovery.prepare(new OnePlusRawRecovery.AndroidPlatform(context, context));
            return true;
        }
        if (XiaomiNfcController.hasPendingRestore(context)) {
            requireReady();
            xiaomiChange(null, OemOperationReport.Operation.STARTUP_RESTORE);
            return true;
        }
        if (useXiaomi()) {
            // No startup reset without our own marker; another app may own a transit override.
            return readiness() == null;
        }
        if (OnePlusAndroidRecovery.selected(context)) {
            requireReady();
            OnePlusAndroidRecovery.prepare(context);
            // Archiving sends no NFC writes. The next card action selects its normal route.
            return true;
        }
        boolean vendorPending = StPhoneNfcController.hasPendingRestore(context)
                || OnePlusVendorNfcController.hasPendingRestore(context)
                || MotorolaStNfcController.hasPendingRestore(context)
                || HonorStNfcController.hasPendingRestore(context);
        if (vendorPending) requireReady();
        if (readiness() != null) return false;
        if (!NfcActivationPolicy.shouldRestoreOemAtStartup(vendorPending,
                OemNfcController.isUidEmulationSupported(context), requiresRawTrial(context))) {
            // A ready raw-only session needs no OEM reset. Completing initialization
            // prevents the next toggle from clearing its live active-card state.
            return true;
        }
        try {
            OemNfcController.restoreDefaults(context, OemOperationReport.Operation.STARTUP_RESTORE);
            saveLegacy(false, false, null, false, false);
            return true;
        } catch (Throwable error) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, error);
        }
    }

    private PhoneNfcSession.Reason readiness() { return adapterReadiness.apply(context); }

    private static PhoneNfcSession.Reason checkAdapter(Context context) {
        // The process can start before the NFC service returns an adapter after boot.
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        if (adapter == null) return PhoneNfcSession.Reason.NO_NFC;
        if (!adapter.isEnabled()) return PhoneNfcSession.Reason.DISABLED;
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
                ? null : PhoneNfcSession.Reason.PERMISSION;
    }

    private void requireReady() throws PhoneNfcSession.Failure {
        PhoneNfcSession.Reason unavailable = readiness();
        if (unavailable != null) throw new PhoneNfcSession.Failure(unavailable);
    }

    @Override public void change(SavedCard card, boolean confirmed) throws Exception {
        change(card, confirmed, LockCardProfile.NONE);
    }

    static LockCardProfile lockRoute(Context context) {
        return LockCardProfile.choose(LegacyNfcDiagnostics.isRawNciApiAvailable(context),
                requiresRawTrial(context), OnePlusVendorNfcController.lockApiAvailable(context),
                OemNfcController.androidApiAvailable(context), LockCardProfile.preferVendor(
                        Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL, Build.DEVICE),
                NfcProfileOverride.read(context));
    }

    static void reconcileFailedOemChange(OemOperationReport report) {
        if (report == null) return;
        // A rejected switch can leave the Auto card live. Only a verified rollback ended it.
        boolean restoredAuto = report.path == OemOperationReport.Path.ONEPLUS_VENDOR_HCE
                && Boolean.TRUE.equals(report.rollbackSucceeded)
                && "RESTORED_VERIFIED".equals(report.snapshotState);
        if (report.endedAndroidProfile() || restoredAuto) CardSession.clearActiveCard();
    }

    @Override public boolean restoreBeforeManualSwitch() {
        return OnePlusVendorNfcController.autoRestorePending(context);
    }

    @Override public void checkLockCard(SavedCard card) throws Exception {
        requireLockCardProfile(card);
    }

    private LockCardProfile requireLockCardProfile(SavedCard card) throws Exception {
        requireReady();
        LockCardProfile route = lockRoute(context);
        if (route == LockCardProfile.NONE || card.sak != null || settings.getBoolean("force_raw_mode", false)
                || NfcStackDiagnostics.rawCommandsUnsupported(context)) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.UNSUPPORTED);
        }
        return route;
    }

    @Override public void activateLockCard(SavedCard card) throws Exception {
        change(card, false, requireLockCardProfile(card));
    }

    private void change(SavedCard card, boolean confirmed, LockCardProfile lockRoute) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        PhoneActivationEvidence.Attempt attempt = new PhoneActivationEvidence.Attempt();
        boolean completed = false;
        try {
            OppoRetry offer = pendingOppoRetry;
            pendingOppoRetry = null;
            if (lockRoute != LockCardProfile.NONE) {
                // Never fall through to a second writer on an automatic activation.
                if (activeId() != null || recoveryPending()) throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.BUSY);
                if (lockRoute == LockCardProfile.VENDOR) OemNfcController.activateLockCard(context, card.uid);
                else manualSak.activateOnLock(card, OemNfcController.selectedAndroidProfile(context, true, card.uid.length));
                CardSession.setActiveCardId(card.id);
            } else if (confirmed && offer != null && card != null) {
                // Consume only the rejection which opened this consent prompt. Never repeat the setter.
                requireReady();
                retryOppoUid(card, offer, true);
            } else {
                changeController(card, confirmed, attempt);
            }
            completed = true;
        } finally {
            if (card != null) {
                PhoneActivationEvidence evidence = attempt.finish(completed && card.id.equals(activeId()));
                if (evidence != null) lastActivation = evidence;
            }
            AppLog.info("NFC change activating=" + (card != null) + " duration_ms="
                    + (android.os.SystemClock.elapsedRealtime() - started));
        }
    }

    private void changeController(SavedCard card, boolean confirmed,
            PhoneActivationEvidence.Attempt attempt) throws Exception {
        requireReady();
        if (manualSak.pending()) {
            try { manualSak.change(null, OemOperationReport.Operation.DEACTIVATE); }
            finally { CardSession.clearActiveCard(); }
            if (card == null) return;
        }
        boolean customSak = card != null && card.sak != null;
        if (card != null && (legacy.getBoolean("manual_sak", false)
                || (customSak && (activeId() != null || recoveryPending())))) {
            changeController(null, false, attempt);
            if (recoveryPending()) throw new IllegalStateException("Restore the previous NFC session first.");
        }
        boolean transit = useXiaomi();
        if (transit && card != null && XiaomiNfcController.isGarnet()) {
            boolean known = confirmed || XiaomiNfcController.archivedGarnetReset(context)
                    || Build.FINGERPRINT.equals(settings.getString("experimental_raw_fingerprint", null));
            transit = !GarnetNfc.preferRaw(XiaomiNfcController.hasPendingRestore(context),
                    legacy.getBoolean("pending_restore", false), known,
                    LegacyNfcDiagnostics.isRawNciApiAvailable(context),
                    NfcStackDiagnostics.rawCommandsUnsupported(context));
        }
        if (customSak && (useOnePlusRawRecovery() || (tryPocoTms() && !PocoTmsClient.lapis())
                || transit || useMotorolaRaw())) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.SAK_UNAVAILABLE);
        }
        if (pocoTms != null && pocoTms.hasOriginal()) {
            pocoChange(null, OemOperationReport.Operation.DEACTIVATE);
            if (card == null) return;
        }
        // Restoration remains available even when an initial experimental activation failed
        // before firmware consent could be remembered.
        if (card == null && (legacy.getBoolean("pending_restore", false)
                || (SamsungHostRouting.hasPendingRestore(context)
                        && (settings.getBoolean("force_raw_mode", false)
                                || !OemNfcController.isUidEmulationSupported(context))))) {
            rawChange(null, RawOperationReport.Operation.DEACTIVATE,
                    legacy.getBoolean("pending_unverified", false), false);
            return;
        }
        if (OppoNxpRawController.hasPendingRestore(context)
                && (card == null || !OppoNxpRawController.targets())) {
            oppoRawChange(null, RawOperationReport.Operation.DEACTIVATE);
            if (card == null) return;
        }
        if (OnePlusRawRecovery.hasPendingRestore(context) && !useOnePlusRawRecovery()) {
            onePlusRawChange(null);
            if (card == null) return;
        }
        if (useOnePlusRawRecovery()) {
            onePlusRawChange(card);
            return;
        }
        // An existing generic session always owns its restore. Only the initial service lookup
        // can decline the TMS path. No second writer follows a TMS activation or recovery error.
        if (card != null && !customSak && !confirmed && tryPocoTms() && !recoveryPending()
                && pocoChange(card, OemOperationReport.Operation.ACTIVATE)) return;
        if (transit) {
            if (xiaomiChange(card, card == null ? OemOperationReport.Operation.DEACTIVATE
                    : OemOperationReport.Operation.ACTIVATE)) return;
        }
        // A confirmed generic-raw fallback must not repeat the ST write/rollback
        // that led to its consent dialog. A pending ST snapshot always wins.
        if (MotorolaStNfcController.attemptRawMode(useMotorolaRaw(), confirmed,
                MotorolaStNfcController.hasPendingRestore(context))) {
            if (legacy.getBoolean("pending_restore", false)
                || SamsungHostRouting.hasPendingRestore(context)) {
                rawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE,
                        legacy.getBoolean("pending_unverified", false), false);
            }
            if (motorolaRawChange(card)) return;
        }
        NfcActivationPolicy.Path path = path(card != null, confirmed);
        if (customSak && path == NfcActivationPolicy.Path.OEM) {
            // The Android extension accepts a SAK even when the vendor's Auto path has a fixed profile.
            if (!OemNfcController.inspectCapabilities(context).androidOemExtension) {
                throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.SAK_UNAVAILABLE);
            }
            manualSak.change(card, OemOperationReport.Operation.ACTIVATE);
            CardSession.setActiveCardId(card.id);
            return;
        }
        if (card != null && (path == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW
                || path == NfcActivationPolicy.Path.EXPERIMENTAL_RAW)
                && NfcStackDiagnostics.rawCommandsUnsupported(context)) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.RAW_SERVICE_UNSUPPORTED);
        }
        if (path == NfcActivationPolicy.Path.OEM && OppoNxpRawController.hasPendingRestore(context)) {
            oppoRawChange(null, RawOperationReport.Operation.DEACTIVATE);
        }
        if (path == NfcActivationPolicy.Path.UNSUPPORTED) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.UNSUPPORTED);
        }
        if (path == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW && !confirmed) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.CONSENT);
        }
        if (path == NfcActivationPolicy.Path.OEM && legacy.getBoolean("pending_restore", false)) {
            rawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE,
                    legacy.getBoolean("pending_unverified", false), false);
        }
        if (path == NfcActivationPolicy.Path.CATALOG_RAW
                || path == NfcActivationPolicy.Path.EXPERIMENTAL_RAW
                || path == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW) {
            boolean unverified = path != NfcActivationPolicy.Path.CATALOG_RAW;
            if (card != null && (supportsCatalogUidSnapshot() || NfcFirmwareProfiles.vivoMiniUidTrial()
                    || NfcFirmwareProfiles.foregroundUidTrial()
                    || OnePlusLegacyRecovery.isNord5Stock(Build.FINGERPRINT))
                    && legacy.getBoolean("pending_restore", false)
                    && !legacy.getBoolean("uid_only_session", false)) {
                rawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE,
                        legacy.getBoolean("pending_unverified", false), false);
            }
            if (card != null && unverified && NfcStackDiagnostics.targetsVivoX200ProTrial()
                    && legacy.getBoolean("pending_restore", false) && activeId() == null) {
                rawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE,
                        legacy.getBoolean("pending_unverified", false), false);
            }
            if (card != null && unverified && legacy.getBoolean("pending_restore", false)) {
                SavedCard active = QuickCardPolicy.find(cards(), activeId());
                if (active == null || active.sak != null || legacy.getBoolean(UID_VIVO_OEM_PAUSE, false)
                        || NfcFirmwareProfiles.aristotleUidTrial()) {
                    rawChange(null, RawOperationReport.Operation.DEACTIVATE,
                            legacy.getBoolean("pending_unverified", false), false);
                }
            }
            rawChange(card, card == null ? RawOperationReport.Operation.DEACTIVATE
                    : RawOperationReport.Operation.ACTIVATE, unverified, unverified && card != null);
            return;
        }
        try {
            if (card == null) {
                OemNfcController.restoreDefaults(context);
                CardSession.clearActiveCard();
            } else {
                OemNfcController.setCardEnabled(context, card.uid, true);
                CardSession.setActiveCardId(card.id);
            }
            OemOperationReport current = OemNfcController.getLastOperationReport();
            if (card != null && NfcFirmwareProfiles.vivoMiniUidTrial()) {
                NfcActivationPolicy.Path retry = miniUidPath(card, current, confirmed);
                if (retry != NfcActivationPolicy.Path.OEM) {
                    attempt.retainBeforeStop(current);
                    OemNfcController.restoreDefaults(context);
                    CardSession.clearActiveCard();
                    if (retry == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW) {
                        // Confirmation re-enters activation and rechecks the UID before any Raw write.
                        throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.CONSENT);
                    }
                    rawChange(card, RawOperationReport.Operation.ACTIVATE, true, true);
                    return;
                }
            } else {
                OnePlusAndroidRecovery.observe(context, current);
            }
            saveLegacy(false, false, null, false, false);
        } catch (OnePlusVendorNfcController.UnchangedRejection rejected) {
            if (card == null) throw rejected;
            retryOppoUid(card, new OppoRetry(card.id, rejected), confirmed);
        } catch (PhoneNfcSession.Failure failure) {
            throw failure;
        } catch (Throwable error) {
            OemOperationReport report = OemNfcController.getLastOperationReport();
            OemOperationReport st = report == null ? null : report.stAttempt == null ? report : report.stAttempt;
            reconcileFailedOemChange(report);
            if (st != null && st.path == OemOperationReport.Path.ST_VENDOR_HCE) CardSession.clearActiveCard();
            if (st != null && (st.path == OemOperationReport.Path.MOTOROLA_ST_VENDOR_HCE
                    || st.path == OemOperationReport.Path.HONOR_ST_VENDOR_HCE)
                    && Boolean.TRUE.equals(st.rollbackAttempted)) CardSession.clearActiveCard();
            if (card != null && (error instanceof OemNfcController.MotorolaFallbackException
                    || error instanceof OemNfcController.HonorFallbackException
                    || error instanceof OemNfcController.OnePlusFallbackException)) {
                NfcActivationPolicy.Path fallback = NfcActivationPolicy.choose(true, false,
                        LegacyNfcDiagnostics.isRawNciApiAvailable(context),
                        LegacyNfcController.isExperimentalAvailable(context), false,
                        Build.FINGERPRINT.equals(settings.getString("experimental_raw_fingerprint", null)));
                if (fallback == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW && !confirmed) {
                    throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.CONSENT, false, error);
                }
                if (fallback == NfcActivationPolicy.Path.CATALOG_RAW
                        || fallback == NfcActivationPolicy.Path.EXPERIMENTAL_RAW
                        || (fallback == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW && confirmed)) {
                    boolean unverified = fallback != NfcActivationPolicy.Path.CATALOG_RAW;
                    rawChange(card, RawOperationReport.Operation.ACTIVATE, unverified, unverified);
                    return;
                }
            }
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, error);
        }
    }

    private void retryOppoUid(SavedCard card, OppoRetry offer, boolean confirmed) throws Exception {
        OnePlusVendorNfcController.UnchangedRejection rejected = offer.rejection();
        if (!offer.cardId().equals(card.id) || card.sak != null || activeId() != null || recoveryPending()
                || rejected.report != OemNfcController.getLastOperationReport()
                || !java.util.Arrays.equals(rejected.report.uid, card.uid)
                || !NfcFirmwareProfiles.findX6ProUidTrial(Build.MANUFACTURER, Build.MODEL,
                        Build.DEVICE, Build.VERSION.SDK_INT)
                || !Build.FINGERPRINT.equals(rejected.settings.fingerprint)
                || Build.FINGERPRINT.isBlank() || "unknown".equalsIgnoreCase(Build.FINGERPRINT)
                || !OemUidRetry.validBaseline(rejected.original, card.uid)
                || !pollingUi.isResumed() || settings.getBoolean("force_raw_mode", false)
                || NfcStackDiagnostics.rawCommandsUnsupported(context)
                || !LegacyNfcDiagnostics.isRawNciApiAvailable(context)) {
            rejected.report.notes.add("No eligible foreground UID retry. No Raw write.");
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, rejected);
        }
        pollingContext(true, true);
        if (!confirmed && !Build.FINGERPRINT.equals(settings.getString("experimental_raw_fingerprint", null))) {
            pendingOppoRetry = offer;
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.CONSENT, false, rejected);
        }
        rejected.report.notes.add("Approved foreground UID-only trial after OPlus returned false.");
        rawChange(card, RawOperationReport.Operation.ACTIVATE, true, true, true, rejected);
        settings.edit().putString("experimental_raw_fingerprint", Build.FINGERPRINT).apply();
    }

    private boolean pocoChange(SavedCard card, OemOperationReport.Operation operation) throws Exception {
        try {
            if (!pocoTms.change(card == null ? null : card.uid, operation)) return false;
            CardSession.setActiveCardId(card == null ? null : card.id);
            return true;
        } catch (PocoTmsSession.TrialConsentRequired trial) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.POCO_TRIAL_CONSENT, false, trial);
        } catch (Exception | LinkageError failure) {
            CardSession.clearActiveCard();
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, failure);
        }
    }

    private void onePlusRawChange(SavedCard card) throws Exception {
        Activity foreground = pollingUi.acquire(2_000);
        if (foreground == null) throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FOREGROUND_REQUIRED);
        OnePlusRawRecovery.AndroidPlatform platform = new OnePlusRawRecovery.AndroidPlatform(context, foreground);
        try {
            OnePlusRawRecovery.change(platform, card == null ? null : card.uid);
            CardSession.setActiveCardId(card == null ? null : card.id);
        } catch (Throwable error) {
            if (platform.writeAttempted) CardSession.clearActiveCard();
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, true, error);
        }
    }

    private boolean optionalReadUnavailable;

    private boolean canOfferUidRetry() {
        return pollingUi.isResumed() && !recoveryPending()
                && !settings.getBoolean("force_raw_mode", false)
                && !RawNfcDeviceCatalog.isSupported(Build.MANUFACTURER, Build.MODEL)
                && !NfcFirmwareProfiles.vivoMiniUidTrial() && !NfcStackDiagnostics.targetsVivoX200ProTrial()
                && !NfcStackDiagnostics.xiaomiRawCandidate() && !XiaomiNfcController.isTargetDevice()
                && !OnePlusVendorNfcController.isTargetDevice() && !OnePlusAndroidRecovery.reviewedStack(context)
                && !OppoNxpRawController.targets() && !StPhoneNfcController.targets()
                && !MotorolaStNfcController.isTargetDevice() && !MotorolaStNfcController.isRawModeTarget()
                && !HonorStNfcController.isTargetDevice() && (pocoTms == null || PocoTmsClient.lapis())
                && !NfcStackDiagnostics.rawCommandsUnsupported(context)
                && LegacyNfcDiagnostics.isRawNciApiAvailable(context);
    }

    // Called only by the foreground card action, after a successful transaction.
    OemUidRetry checkAndroidUid(SavedCard card, OemOperationReport previous) throws Exception {
        OemUidRetry offer = observeAndroidUid(card, previous);
        // Keep retry and recovery failures outside the optional read's exception handler.
        return offer == null ? null : offer.retryOrRequestConsent(settings, Build.FINGERPRINT,
                false, () -> retryAndroidUid(card, offer));
    }

    void confirmAndroidUidRetry(SavedCard card, OemUidRetry offer) throws Exception {
        offer.retryOrRequestConsent(settings, Build.FINGERPRINT, true, () -> retryAndroidUid(card, offer));
    }

    private OemUidRetry observeAndroidUid(SavedCard card, OemOperationReport previous) {
        OemOperationReport current = OemNfcController.getLastOperationReport();
        if (optionalReadUnavailable || previous == current || !OemUidRetry.eligible(card, activeId(), current)
                || current.androidReadback != null) return null;
        try {
            if (!canOfferUidRetry()) return null;
            OnePlusAndroidRecovery.observe(current, () -> LegacyNfcDiagnostics.runReadOnlyProbe(
                    context, LegacyNfcDiagnostics.ProbeMode.OPTIONAL));
            optionalReadUnavailable = OemUidRetry.completeUid(current.androidReadback) == null;
            OemUidRetry offer = OemUidRetry.offer(card, activeId(), current);
            if (offer != null) current.notes.add("Android UID differs. Reader result unknown.");
            return pollingUi.isResumed() ? offer : null;
        } catch (RuntimeException | LinkageError unavailable) {
            optionalReadUnavailable = true;
            return null;
        }
    }

    // Opting to keep Android never enters the consent, Stop or Raw write paths.
    void keepAndroidForReader(OemUidRetry offer) {
        if (!NfcFirmwareProfiles.vivoX300ProTrial() || readiness() != null
                || !offer.isCurrent(QuickCardPolicy.find(cards(), offer.cardId), activeId(),
                        OemNfcController.getLastOperationReport()) || !canOfferUidRetry()) return;
        offer.recordRecheck(readAndroidUidAgain(), true);
    }

    private LegacyNfcDiagnostics.ProbeResult readAndroidUidAgain() {
        try {
            return LegacyNfcDiagnostics.runReadOnlyProbe(context, LegacyNfcDiagnostics.ProbeMode.OPTIONAL);
        } catch (Exception | LinkageError unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    private boolean retryAndroidUid(SavedCard card, OemUidRetry offer) throws Exception {
        requireReady();
        if (!offer.isCurrent(card, activeId(), OemNfcController.getLastOperationReport())
                || !canOfferUidRetry()) return false;
        LegacyNfcDiagnostics.ProbeResult second = readAndroidUidAgain();
        if (NfcFirmwareProfiles.vivoX300ProTrial()) offer.recordRecheck(second, false);
        optionalReadUnavailable = OemUidRetry.completeUid(second) == null;
        if (second == null) {
            offer.activation.notes.add("UID recheck unavailable. Kept Android activation.");
            return false;
        }
        if (!offer.stillApplies(card, activeId(), OemNfcController.getLastOperationReport(), second)
                || !pollingUi.isResumed()) {
            offer.activation.notes.add("UID mismatch not confirmed. Kept Android activation.");
            return false;
        }
        // Avoid stopping a potentially working session if polling control is unavailable.
        pollingContext(true, true);
        offer.activation.notes.add("Repeated UID mismatch. Approved foreground UID-only trial.");
        OemNfcController.restoreDefaults(context);
        CardSession.clearActiveCard();
        // Keep the original Android activation as evidence across the internal Stop.
        RawOperationReport before = LegacyNfcController.getLastOperationReport();
        boolean completed = false;
        try {
            rawChange(card, RawOperationReport.Operation.ACTIVATE, true, true, true);
            completed = true;
            return true;
        } finally {
            lastActivation = PhoneActivationEvidence.capture(null, before, offer.activation,
                    LegacyNfcController.getLastOperationReport(), completed);
        }
    }

    private NfcActivationPolicy.Path miniUidPath(SavedCard card, OemOperationReport current, boolean confirmed) {
        OnePlusAndroidRecovery.observe(current, () -> LegacyNfcDiagnostics.runReadOnlyProbe(context));
        if (current == null || current.androidReadback == null) return NfcActivationPolicy.Path.OEM;
        LegacyNfcDiagnostics.ProbeResult probe = current.androidReadback;
        if (probe.report == null || !"OK".equals(probe.report.result)) return NfcActivationPolicy.Path.OEM;
        byte[] observed = probe.configuration.get(0x33);
        if (observed == null) return NfcActivationPolicy.Path.OEM;
        boolean mismatch = !java.util.Arrays.equals(card.uid, observed);
        current.notes.add(mismatch ? "Immediate UID mismatch" : "Immediate UID match");
        return NfcActivationPolicy.miniUidPath(mismatch, pollingUi.isResumed(),
                confirmed || Build.FINGERPRINT.equals(settings.getString("experimental_raw_fingerprint", null)),
                LegacyNfcController.isCompleteExperimentalSnapshot(probe.configuration)
                        && probe.configuration.get(0x59) != null);
    }

    private boolean xiaomiChange(SavedCard card, OemOperationReport.Operation operation) throws Exception {
        try {
            XiaomiNfcController.change(context, card == null ? null : card.uid, operation);
            CardSession.setActiveCardId(card == null ? null : card.id);
            return true;
        } catch (Throwable error) {
            OemOperationReport report = OemNfcController.getLastOperationReport();
            if (XiaomiNfcController.permitsRawFallback(context, card != null, report)) {
                report.notes.add("Tanzanite NXP candidate unavailable before any setter; normal raw consent policy applies.");
                return false;
            }
            CardSession.clearActiveCard();
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, error);
        }
    }

    private boolean motorolaRawChange(SavedCard card) throws Exception {
        OemOperationReport report = new OemOperationReport(card == null
                ? OemOperationReport.Operation.DEACTIVATE : OemOperationReport.Operation.ACTIVATE);
        report.notes.add("Model-scoped ST raw compatibility selected; chip identity and reader behavior unverified.");
        OemNfcController.recordOperation(report);
        try {
            boolean applied = MotorolaStNfcController.tryFirst(card != null,
                    () -> MotorolaStNfcController.setRawCardEnabled(context,
                            card == null ? new byte[UidCodec.DEFAULT_UID_LENGTH] : card.uid,
                            card != null, report),
                    () -> MotorolaStNfcController.hasPendingRestore(context), report);
            if (applied) {
                saveLegacy(false, false, null, false, false);
                CardSession.setActiveCardId(card == null ? null : card.id);
            } else if (Boolean.TRUE.equals(report.rollbackAttempted)) {
                CardSession.clearActiveCard();
            }
            return applied;
        } catch (Throwable error) {
            if (report.vendorCallSucceeded != null || Boolean.TRUE.equals(report.rollbackAttempted)) {
                CardSession.clearActiveCard();
            }
            report.failure = error.getClass().getSimpleName() + ": " + error.getMessage();
            report.stage = "FAILED";
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, false, error);
        }
    }

    private void rawChange(SavedCard card, RawOperationReport.Operation operation,
            boolean unverified, boolean probeBeforeWrite) throws Exception {
        rawChange(card, operation, unverified, probeBeforeWrite, false);
    }

    private void rawChange(SavedCard card, RawOperationReport.Operation operation,
            boolean unverified, boolean probeBeforeWrite, boolean approvedUidRetry) throws Exception {
        rawChange(card, operation, unverified, probeBeforeWrite, approvedUidRetry, null);
    }

    private void rawChange(SavedCard card, RawOperationReport.Operation operation,
            boolean unverified, boolean probeBeforeWrite, boolean approvedUidRetry,
            OnePlusVendorNfcController.UnchangedRejection oppo) throws Exception {
        if (card == null && !legacy.getBoolean("pending_restore", false)
                && SamsungHostRouting.hasPendingRestore(context)) {
            // Only the route journal survived. No controller reset belongs to this recovery.
            RawOperationReport report = new RawOperationReport(operation);
            try {
                SamsungHostRouting.restore(context, NfcAdapter.getDefaultAdapter(context), report, () -> null);
                report.result = "SAMSUNG_ROUTES_RESTORED";
                report.stage = "COMPLETE";
                CardSession.clearActiveCard();
            } catch (Exception failure) {
                report.notes.add("Failed stage: " + report.stage);
                report.stage = "FAILED";
                report.primaryFailure = failure.toString();
                throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, true, failure);
            } finally {
                LegacyNfcController.recordOperation(report);
            }
            return;
        }
        if (card == null && OnePlusLegacyRecovery.oldRecord(Build.MODEL, Build.FINGERPRINT,
                legacy.getBoolean("pending_restore", false), unverified,
                legacy.contains("catalog_snapshot_firmware"))) {
            recoverOnePlusLegacyRecord(operation);
            return;
        }
        if (card != null && unverified && OppoNxpRawController.targets()
                && (OppoNxpRawController.hasPendingRestore(context) || OppoNxpRawController.available(context))) {
            // The existing per-firmware raw consent has already been checked by changeController.
            // Finish any older generic transaction before creating a separate RF recovery record.
            if (legacy.getBoolean("pending_restore", false)
                || SamsungHostRouting.hasPendingRestore(context)) {
                rawChange(null, RawOperationReport.Operation.STARTUP_PENDING_RESTORE,
                        legacy.getBoolean("pending_unverified", false), false);
            }
            if (card.sak != null) throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.SAK_UNAVAILABLE);
            oppoRawChange(card, operation);
            return;
        }
        boolean onePlusUid = !unverified && useOnePlusUidSnapshot(legacy);
        boolean aristotle = unverified && NfcFirmwareProfiles.aristotleUidTrial();
        boolean uidTrial = unverified && (approvedUidRetry || aristotle || NfcFirmwareProfiles.vivoMiniUidTrial()
                || NfcFirmwareProfiles.foregroundUidTrial());
        boolean pending = legacy.getBoolean("pending_restore", false);
        // An OTA can change device identification. Never downgrade a saved UID-only session.
        boolean experimentalUid = pending ? unverified && legacy.getBoolean("uid_only_session", false)
                : uidTrial && card != null;
        UidPolling polling = experimentalUid ? uidPolling(context, legacy) : UidPolling.DEFAULT;
        boolean newGuardedSession = approvedUidRetry || (!pending && card != null
                && (aristotle || polling == UidPolling.VIVO_OEM));
        boolean uidOnly = experimentalUid || onePlusUid || (!unverified && RawNfcDeviceCatalog.useUidSnapshotTrial(
                Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL,
                pending, legacy.getBoolean("uid_only_session", false)));
        if (uidOnly && card == null && !pending) return;
        boolean sakSnapshot = card == null ? legacy.getBoolean("manual_sak", false) : card.sak != null;
        if (card != null && sakSnapshot && (uidOnly
                || RawNfcDeviceCatalog.prefersUidOnly(Build.MANUFACTURER, Build.MODEL))) {
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.SAK_UNAVAILABLE);
        }
        String previousId = activeId();
        SavedCard previous = QuickCardPolicy.find(cards(), previousId);
        Map<Integer, byte[]> original = null;
        Map<Integer, byte[]> sessionOriginal = null;
        boolean writeAttempted = false;
        UidRetrySession retry = null;
        try {
            if (approvedUidRetry && (pending || card == null || !experimentalUid)) {
                throw new IllegalStateException("UID retry requires a fresh session");
            }
            retry = newGuardedSession ? new UidRetrySession(card.uid) : pending ? UidRetrySession.load(legacy) : null;
            if (polling == UidPolling.VIVO_OEM && retry == null) {
                throw new IllegalStateException("Missing vivo recovery target. No NFC write attempted.");
            }
            if (!unverified) {
                try {
                    original = OnePlusLegacyRecovery.baseline(Build.MODEL, Build.FINGERPRINT,
                            legacy.getString("catalog_snapshot_firmware", null),
                            pending, card != null, uidOnly || sakSnapshot, this::loadOriginal,
                            () -> LegacyNfcDiagnostics.runReadOnlyProbe(context).configuration);
                    if (uidOnly) {
                        if (original == null || original.get(0x59) == null) {
                            throw new IllegalStateException("The complete seven-field NFC snapshot is required");
                        }
                        if (card != null && onePlusUid) OnePlusVendorNfcController.requireIdleAccessCard(context);
                    } else if (card != null && OnePlusLegacyRecovery.isOnePlus12Android16(Build.FINGERPRINT)) {
                        OnePlusLegacyRecovery.snapshotBitFrameSdd(original);
                    }
                } catch (Exception failure) {
                    RawOperationReport report = new RawOperationReport(operation);
                    if (uidOnly) report.candidate = RawOperationReport.Candidate.UID_ONLY;
                    report.stage = "CHECK_RECOVERY_SNAPSHOT";
                    LegacyNfcController.recordPreparationFailure(report, failure);
                    throw failure;
                }
                sessionOriginal = original;
            } else {
                if (card != null && probeBeforeWrite) {
                    boolean garnet = XiaomiNfcController.isGarnet();
                    LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context,
                            newGuardedSession || garnet ? LegacyNfcDiagnostics.ProbeMode.SNAPSHOT
                                    : LegacyNfcDiagnostics.ProbeMode.DIAGNOSTIC);
                    original = probe.configuration;
                    boolean sameUid = newGuardedSession && java.util.Arrays.equals(card.uid, original.get(0x33));
                    boolean changed = oppo != null && (!LegacyNfcController.uidSnapshotEquals(oppo.original, original)
                            || !OnePlusVendorNfcController.sameSettings(oppo.settings,
                                    OnePlusVendorNfcController.currentSnapshot(context)));
                    if (!LegacyNfcController.isCompleteExperimentalSnapshot(original)
                            || (experimentalUid && original.get(0x59) == null)
                            || changed || sameUid || ((newGuardedSession || garnet) && OemUidRetry.completeUid(probe) == null)) {
                        IllegalStateException failure = new IllegalStateException(changed
                                ? "Cannot confirm the original OPlus settings and NFC parameters. Raw write skipped."
                                : sameUid
                                ? "Requested UID already present. Raw write skipped."
                                : "Could not snapshot every NFC parameter before writing");
                        RawOperationReport report = new RawOperationReport(operation);
                        report.stage = "CHECK_RECOVERY_SNAPSHOT";
                        if (probe.report != null) {
                            report.requests.addAll(probe.report.requests);
                            report.notes.addAll(probe.report.notes);
                        }
                        LegacyNfcController.recordPreparationFailure(report, failure);
                        throw failure;
                    }
                    sessionOriginal = experimentalUid ? (pending ? loadOriginal() : original)
                            : (previous == null ? original : loadOriginal());
                } else {
                    original = loadOriginal();
                    sessionOriginal = original;
                }
            }
            if (retry != null && pending && !OemUidRetry.validBaseline(sessionOriginal, retry.target)) {
                throw new IllegalStateException("Invalid UID retry recovery snapshot. No NFC write attempted.");
            }
            if (experimentalUid && sessionOriginal.get(0x59) == null) {
                throw new IllegalStateException("A complete UID recovery snapshot is required");
            }
            // A 13T UID journal without a target cannot establish ownership of a different live UID.
            boolean missingTarget = aristotle && pending && experimentalUid && retry == null;
            boolean canWrite = !unverified || (!missingTarget && (!experimentalUid || uidTrial || (pending && card == null))
                    && NfcActivationPolicy.canWriteWithSavedSnapshot(pending,
                            legacy.getString("catalog_snapshot_firmware", null), Build.FINGERPRINT, experimentalUid));
            boolean alreadyRestored = false;
            // Same-build UID restoration already checks all seven fields in restoreUidSnapshot.
            if (card == null && unverified && (!experimentalUid || !canWrite)
                    && !SamsungHostRouting.hasPendingRestore(context)
                    && operation == RawOperationReport.Operation.STARTUP_PENDING_RESTORE) {
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context,
                        retry == null && !missingTarget ? LegacyNfcDiagnostics.ProbeMode.DIAGNOSTIC
                                : LegacyNfcDiagnostics.ProbeMode.SNAPSHOT);
                alreadyRestored = experimentalUid
                        ? LegacyNfcController.uidSnapshotEquals(original, probe.configuration)
                        : LegacyNfcController.configurationEquals(original, probe.configuration);
                if (alreadyRestored) LegacyNfcController.recordAlreadyRestored(operation, probe,
                        experimentalUid ? RawOperationReport.Candidate.UID_ONLY : RawOperationReport.Candidate.LEGACY_PROFILE);
            }
            if (!alreadyRestored) {
                if (!canWrite) {
                    IllegalStateException failure = new IllegalStateException(missingTarget
                            ? "Saved Xiaomi 13T UID target is missing. Recovery remains pending."
                            : "Saved NFC recovery belongs to a different firmware build");
                    RawOperationReport report = new RawOperationReport(operation);
                    if (experimentalUid) report.candidate = RawOperationReport.Candidate.UID_ONLY;
                    report.stage = "CHECK_RECOVERY_SNAPSHOT";
                    LegacyNfcController.recordPreparationFailure(report, failure);
                    throw failure;
                }
                Context pollingContext = pollingContext(unverified, uidOnly);
                AristotleUidRecovery stale = aristotle && card == null && pending && experimentalUid
                        && retry != null && previousId == null && polling == UidPolling.DEFAULT
                        && operation == RawOperationReport.Operation.STARTUP_PENDING_RESTORE
                        && !SamsungHostRouting.hasPendingRestore(context)
                        ? new AristotleUidRecovery(legacy, Build.FINGERPRINT, retry, original,
                                () -> android.provider.Settings.Global.getInt(context.getContentResolver(),
                                        android.provider.Settings.Global.BOOT_COUNT, -1))
                        : null;
                if (card != null) saveLegacy(true, unverified, sessionOriginal, uidOnly, sakSnapshot, retry, polling);
                writeAttempted = true;
                LegacyNfcController.setCardEnabled(pollingContext,
                        card == null ? new byte[UidCodec.DEFAULT_UID_LENGTH] : card.uid,
                        card != null, operation, unverified, original, uidOnly,
                        card == null ? null : card.sak, retry == null ? null : retry.target, polling, stale);
                if (stale != null && stale.archived()) return;
            }
            if (card == null || !uidOnly) {
                saveLegacy(card != null, unverified, sessionOriginal, uidOnly, sakSnapshot, retry, polling);
            }
            CardSession.setActiveCardId(card == null ? null : card.id);
            if (card != null && unverified && !approvedUidRetry && (!NfcStackDiagnostics.targetsVivoX200ProTrial()
                    || (!NfcStackDiagnostics.reviewedOemIsNoOp(context)
                        && OemNfcController.isUidEmulationSupported(context)))) {
                settings.edit().putString("experimental_raw_fingerprint", Build.FINGERPRINT).apply();
            }
        } catch (Throwable primary) {
            if (!writeAttempted && primary instanceof PhoneNfcSession.Failure) {
                throw (PhoneNfcSession.Failure) primary;
            }
            // A failed write has no confirmed active UID until rollback/readback succeeds.
            if (writeAttempted) CardSession.clearActiveCard();
            RawOperationReport primaryReport = writeAttempted ? LegacyNfcController.getLastOperationReport() : null;
            RawOperationReport rollbackReport = null;
            Throwable rollbackFailure = null;
            if (newGuardedSession && writeAttempted && !UidRetrySession.attemptedSet(primaryReport)) {
                // Refused before the first SET. A compensating write could overwrite a foreign change.
                try { saveLegacy(false, unverified, sessionOriginal, uidOnly, sakSnapshot, retry, polling); }
                catch (Throwable persistence) { primary.addSuppressed(persistence); }
            } else if (card != null && writeAttempted) {
                try {
                    boolean restorePrevious = !uidOnly && !unverified && previous != null;
                    LegacyNfcController.setCardEnabled(pollingContext(unverified, uidOnly),
                            restorePrevious ? previous.uid : new byte[UidCodec.DEFAULT_UID_LENGTH],
                            restorePrevious, RawOperationReport.Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE,
                            unverified, experimentalUid ? sessionOriginal : original, uidOnly, null,
                            retry == null ? null : retry.target, polling, null);
                    rollbackReport = LegacyNfcController.getLastOperationReport();
                    String restoredId = uidOnly ? null : previousId;
                    saveLegacy(restoredId != null, unverified, sessionOriginal, uidOnly, sakSnapshot, retry, polling);
                    CardSession.setActiveCardId(restoredId);
                } catch (Throwable rollback) {
                    rollbackFailure = rollback;
                    rollbackReport = LegacyNfcController.getLastOperationReport();
                    AppLog.error("Raw NFC activation rollback failed", rollback);
                    try { saveLegacy(true, unverified, sessionOriginal, uidOnly, sakSnapshot, retry, polling); }
                    catch (Throwable persistence) { rollback.addSuppressed(persistence); }
                }
            }
            // Context acquisition can fail before a new controller report is created.
            if (rollbackReport == primaryReport) rollbackReport = null;
            LegacyNfcController.attachRollback(primaryReport, rollbackReport, rollbackFailure);
            String message = writeAttempted ? LegacyNfcController.lastFailureSummary(primary) : primary.getMessage();
            if (aristotle && primaryReport != null && "RESTART_REQUIRED".equals(primaryReport.result)) {
                throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.UID_RESTART_REQUIRED, true, primary);
            }
            boolean uidRejected = primaryReport != null && NfcDiagnosticAssessment.originalUidSnapshotConfirmed(primaryReport)
                    && "RAW_UID_REJECTED".equals(NfcDiagnosticAssessment.assessRaw(primaryReport).code)
                    && !recoveryPending();
            throw new PhoneNfcSession.Failure(uidRejected ? PhoneNfcSession.Reason.UID_REJECTED
                    : PhoneNfcSession.Reason.FAILED, true,
                    new IllegalStateException(message, primary));
        }
    }

    @Override public boolean flagOnlyBootCheckPending() {
        return OnePlusLegacyRecovery.oldRecord(Build.MODEL, Build.FINGERPRINT,
                legacy.getBoolean("pending_restore", false), legacy.getBoolean("pending_unverified", false),
                legacy.contains("catalog_snapshot_firmware")) && !legacy.contains("original_configuration");
    }

    @Override public void checkFlagOnlyBootRecord() throws Exception {
        try {
            requireReady();
        } catch (PhoneNfcSession.Failure failure) {
            RawOperationReport report = new RawOperationReport(RawOperationReport.Operation.STARTUP_PENDING_RESTORE);
            report.stage = "CHECK_FOREGROUND_PREREQUISITES";
            LegacyNfcController.recordPreparationFailure(report, failure);
            throw failure;
        }
        recoverOnePlusLegacyRecord(RawOperationReport.Operation.STARTUP_PENDING_RESTORE);
    }

    private void recoverOnePlusLegacyRecord(RawOperationReport.Operation operation) throws Exception {
        RawOperationReport report = new RawOperationReport(operation);
        report.candidate = RawOperationReport.Candidate.LEGACY_PROFILE;
        report.stage = "CHECK_LEGACY_RECORD";
        try {
            if (legacy.contains("original_configuration")) {
                throw new IllegalStateException("Unidentified saved NFC configuration. Recovery was left pending.");
            }
            OnePlusLegacyRecovery profile = OnePlusLegacyRecovery.forDevice(Build.MODEL, Build.FINGERPRINT);
            if (profile == null) throw new IllegalStateException("Unrecognized recovery firmware");
            int boot = android.provider.Settings.Global.getInt(context.getContentResolver(),
                    android.provider.Settings.Global.BOOT_COUNT, -1);
            int firstBoot = legacy.getInt(profile.checkpointKey, -1);
            if (firstBoot == -1 && boot >= 0) {
                if (!legacy.edit().putInt(profile.checkpointKey, boot).commit()) {
                    throw new IllegalStateException("Could not save the restart checkpoint.");
                }
                firstBoot = boot;
            }
            OnePlusLegacyRecovery.checkAfterRestart(firstBoot, boot, report, () -> {
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
                if (probe.report != null) report.requests.addAll(probe.report.requests);
                if (probe.report == null || !"OK".equals(probe.report.result)) {
                    throw new IllegalStateException("Could not read every NFC setting. Recovery was left pending.");
                }
                return probe.configuration;
            });
            // The old format stored only the pending flag. Preserve it as an archive and
            // retire it atomically. It cannot establish the user's pre-activation values.
            if (!legacy.edit().putString(profile.archiveKey, Build.FINGERPRINT)
                    .putBoolean("pending_restore", false).remove(profile.checkpointKey).commit()) {
                legacy.edit().putBoolean("pending_restore", true)
                        .putInt(profile.checkpointKey, firstBoot).apply();
                throw new IllegalStateException("Could not archive the pending NFC record.");
            }
            report.result = "OLD_RECORD_ARCHIVED_AFTER_RESTART";
            report.stage = "COMPLETE";
            report.notes.add("The seven observed settings match the reviewed post-restart check. "
                    + "Original pre-activation values were unavailable. No controller write was issued.");
            CardSession.clearActiveCard();
        } catch (Exception failure) {
            report.primaryFailure = failure.getMessage();
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, true, failure);
        } finally {
            LegacyNfcController.recordOperation(report);
        }
    }

    private void saveLegacy(boolean pending, boolean unverified, Map<Integer, byte[]> original, boolean uidOnly, boolean sakSnapshot) {
        saveLegacy(pending, unverified, original, uidOnly, sakSnapshot, null, UidPolling.DEFAULT);
    }

    private void saveLegacy(boolean pending, boolean unverified, Map<Integer, byte[]> original,
            boolean uidOnly, boolean sakSnapshot, UidRetrySession retry, UidPolling polling) {
        SharedPreferences.Editor edit = legacy.edit()
                .putBoolean("pending_restore", pending)
                .putBoolean("pending_unverified", pending && unverified);
        UidRetrySession.store(edit, pending ? retry : null);
        if (pending && sakSnapshot) edit.putBoolean("manual_sak", true);
        else edit.remove("manual_sak");
        if (pending && uidOnly) edit.putBoolean("uid_only_session", true);
        else edit.remove("uid_only_session");
        if (pending && uidOnly && polling == UidPolling.ADAPTER) edit.putBoolean(UID_ADAPTER_PAUSE, true);
        else edit.remove(UID_ADAPTER_PAUSE);
        if (pending && uidOnly && polling == UidPolling.VIVO_OEM) edit.putBoolean(UID_VIVO_OEM_PAUSE, true);
        else edit.remove(UID_VIVO_OEM_PAUSE);
        OnePlusLegacyRecovery profile = OnePlusLegacyRecovery.forDevice(Build.MODEL, Build.FINGERPRINT);
        if (profile != null) edit.remove(profile.checkpointKey);
        if (pending && original != null) {
            edit.putString("original_configuration", RawNciCodec.encodeConfiguration(original));
        } else edit.remove("original_configuration");
        // The existing on-disk firmware key also identifies snapshots taken on raw-only builds.
        if (pending && original != null && (!unverified || uidOnly || sakSnapshot || NfcStackDiagnostics.xiaomiRawCandidate()
                || XiaomiNfcController.isGarnet() || requiresRawTrial(context)
                || NfcStackDiagnostics.targetsVivoX200ProTrial())) {
            edit.putString("catalog_snapshot_firmware", Build.FINGERPRINT);
        } else edit.remove("catalog_snapshot_firmware");
        if (!edit.commit()) {
            // SharedPreferences can change its in-memory map even when a disk commit fails.
            if (!pending && (uidOnly || sakSnapshot) && original != null) {
                saveLegacy(true, unverified, original, uidOnly, sakSnapshot, retry, polling);
            }
            throw new IllegalStateException("Could not retain NFC recovery state");
        }
    }

    private void oppoRawChange(SavedCard card, RawOperationReport.Operation operation) throws Exception {
        try {
            OppoNxpRawController.change(context, card == null ? null : card.uid, operation);
            CardSession.setActiveCardId(card == null ? null : card.id);
            if (card != null) settings.edit().putString("experimental_raw_fingerprint", Build.FINGERPRINT).apply();
        } catch (Exception failure) {
            RawOperationReport report = LegacyNfcController.getLastOperationReport();
            if (report != null && report.requests.stream().anyMatch(r -> "SET_CONFIG".equals(r.command))) {
                CardSession.clearActiveCard();
            }
            throw new PhoneNfcSession.Failure(PhoneNfcSession.Reason.FAILED, true, failure);
        }
    }

    private Map<Integer, byte[]> loadOriginal() {
        Map<Integer, byte[]> original = RawNciCodec.decodeConfiguration(
                legacy.getString("original_configuration", null));
        if (!LegacyNfcController.isCompleteExperimentalSnapshot(original)) {
            throw new IllegalStateException("Original NFC configuration snapshot is incomplete");
        }
        return original;
    }
}
