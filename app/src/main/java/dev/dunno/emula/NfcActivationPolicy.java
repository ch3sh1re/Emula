package dev.dunno.emula;

import java.util.regex.Pattern;

/** Pure routing policy kept separate from Android reflection and UI side effects. */
final class NfcActivationPolicy {
    private static final Pattern POCO_F8_PRO_ANDROID_17 = Pattern.compile(
            "POCO/[^/:]+/annibale:17/[^/:]+/[^/:]+:user/release-keys");

    enum Path {
        OEM,
        CATALOG_RAW,
        EXPERIMENTAL_RAW,
        CONFIRM_EXPERIMENTAL_RAW,
        UNSUPPORTED
    }

    private NfcActivationPolicy() {}

    static boolean requiresRawTrial(boolean reviewedOemNoOp) {
        // Android 17 NQNfcNci logs the flag and ignores the UID. Keep OEM priority
        // on other platform versions with a usable OEM interface.
        if (android.os.Build.VERSION.SDK_INT == 37 && NfcFirmwareProfiles.zornTrial()) return true;
        return requiresRawTrial(android.os.Build.MANUFACTURER, android.os.Build.FINGERPRINT, reviewedOemNoOp);
    }

    static boolean requiresRawTrial(String manufacturer, String fingerprint, boolean reviewedOemNoOp) {
        return reviewedOemNoOp || (("Xiaomi".equalsIgnoreCase(manufacturer) || "POCO".equalsIgnoreCase(manufacturer))
                && fingerprint != null && POCO_F8_PRO_ANDROID_17.matcher(fingerprint).matches());
    }

    static boolean shouldRestoreOemAtStartup(boolean vendorPending, boolean modernApi,
            boolean rawTrialRequired) {
        return vendorPending || (modernApi && !rawTrialRequired);
    }

    static boolean canWriteWithSavedSnapshot(boolean pending, String savedFirmware, String currentFirmware,
            boolean uidOnly) {
        // Only older full-profile sessions predate firmware binding.
        return !pending || (savedFirmware == null ? !uidOnly : savedFirmware.equals(currentFirmware));
    }

    static boolean usesAutomaticRawTrial(boolean reviewedOemNoOp, boolean vivoX200ProTrial, boolean modernApi) {
        return vivoX200ProTrial && (reviewedOemNoOp || !modernApi);
    }

    static Path miniUidPath(boolean mismatch, boolean foreground, boolean consent, boolean complete) {
        if (!mismatch || !foreground || !complete) return Path.OEM;
        return consent ? Path.EXPERIMENTAL_RAW : Path.CONFIRM_EXPERIMENTAL_RAW;
    }

    static boolean showRawModeControl(boolean rawAvailable, boolean automaticRawTrial) {
        return rawAvailable && !automaticRawTrial;
    }

    static Path choose(boolean activating, boolean modernApi, boolean rawApi,
            boolean cataloguedRawAvailable, boolean rawForced,
            boolean experimentalAcceptedForBuild) {
        return choose(activating, modernApi, rawApi, cataloguedRawAvailable, rawForced,
                experimentalAcceptedForBuild, false);
    }

    static Path choose(boolean activating, boolean modernApi, boolean rawApi,
            boolean cataloguedRawAvailable, boolean rawForced,
            boolean experimentalAcceptedForBuild, boolean reviewedSnapshotTrial) {
        if (reviewedSnapshotTrial) {
            return activating && rawApi ? Path.EXPERIMENTAL_RAW : Path.UNSUPPORTED;
        }
        if (cataloguedRawAvailable && (!modernApi || rawForced)) {
            return Path.CATALOG_RAW;
        }
        if (modernApi && !(rawForced && rawApi)) return Path.OEM;
        if (!rawApi) return Path.UNSUPPORTED;
        if (experimentalAcceptedForBuild) return Path.EXPERIMENTAL_RAW;
        return activating ? Path.CONFIRM_EXPERIMENTAL_RAW : Path.UNSUPPORTED;
    }
}
