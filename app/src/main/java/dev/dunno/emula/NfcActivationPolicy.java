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

    /** These stock services acknowledge Android NFC-A activation without applying a UID. */
    static boolean requiresRawTrial(String manufacturer, String model, String fingerprint) {
        if (("Xiaomi".equalsIgnoreCase(manufacturer) || "POCO".equalsIgnoreCase(manufacturer))
                && fingerprint != null && POCO_F8_PRO_ANDROID_17.matcher(fingerprint).matches()) {
            return true;
        }
        return "Xiaomi".equalsIgnoreCase(manufacturer)
                && "2506BPN68G".equalsIgnoreCase(model)
                && ("Xiaomi/klimt_eea/klimt:17/CP2A.260605.016/"
                + "OS3.0.336.0.XOSEUXM:user/release-keys").equals(fingerprint);
    }

    static boolean shouldRestoreOemAtStartup(boolean vendorPending, boolean modernApi,
            boolean rawTrialRequired) {
        return vendorPending || (modernApi && !rawTrialRequired);
    }

    static boolean canWriteWithSavedSnapshot(boolean pending, String savedFirmware, String currentFirmware) {
        // Older experimental sessions did not persist a firmware fingerprint.
        return !pending || savedFirmware == null || savedFirmware.equals(currentFirmware);
    }

    static Path choose(boolean activating, boolean modernApi, boolean rawApi,
            boolean cataloguedRawAvailable, boolean rawForced,
            boolean experimentalAcceptedForBuild) {
        if (cataloguedRawAvailable && (!modernApi || rawForced)) {
            return Path.CATALOG_RAW;
        }
        if (modernApi && !(rawForced && rawApi)) return Path.OEM;
        if (!rawApi) return Path.UNSUPPORTED;
        if (experimentalAcceptedForBuild) return Path.EXPERIMENTAL_RAW;
        return activating ? Path.CONFIRM_EXPERIMENTAL_RAW : Path.UNSUPPORTED;
    }
}
