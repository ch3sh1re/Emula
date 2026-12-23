package dev.dunno.emula;

/** Device-specific compatibility data for the experimental raw NCI path. */
final class RawNfcDeviceCatalog {
    enum Profile {
        PIXEL,
        CTS_TYPE_4A,
        MIFARE_ISO_DEP,
        UID_SNAPSHOT
    }

    private enum DiscoveryFallback {
        NEVER,
        ANDROID_15_ONLY,
        ANDROID_15_PLUS
    }

    // A null model matches the entire manufacturer family. Keep model-specific entries for
    // OEMs such as Sony until each controller generation and firmware path has been verified.
    private static final DeviceSpec[] SUPPORTED_DEVICES = new DeviceSpec[] {
            family("google", Profile.PIXEL, DiscoveryFallback.NEVER),
            device("samsung", "SM-S926U1", Profile.MIFARE_ISO_DEP,
                    DiscoveryFallback.ANDROID_15_ONLY),
            device("samsung", "SM-S9310", Profile.MIFARE_ISO_DEP,
                    DiscoveryFallback.ANDROID_15_ONLY),
            family("samsung", Profile.CTS_TYPE_4A, DiscoveryFallback.ANDROID_15_ONLY),
            family("oneplus", Profile.CTS_TYPE_4A, DiscoveryFallback.ANDROID_15_PLUS),
            device("sony", "XQ-EC72", Profile.CTS_TYPE_4A,
                    DiscoveryFallback.ANDROID_15_PLUS),
            device("realme", "RMX3852", Profile.UID_SNAPSHOT, DiscoveryFallback.NEVER)
    };

    private RawNfcDeviceCatalog() {}

    // Wear-only selection. Do not change the Samsung phone profile.
    static boolean isGalaxyWatch7(String manufacturer, String model) {
        return "samsung".equalsIgnoreCase(manufacturer) && model != null
                && model.matches("(?i)SM-L3(00|10|05|15)[A-Z]?");
    }

    /** Watch firmware is unverified even when its manufacturer matches a phone profile. */
    static boolean prefersWatchDiscoveryControl(int sdkInt, boolean watch,
            boolean allowUnverified) {
        return watch && allowUnverified && sdkInt >= 35;
    }

    static boolean isSupported(String manufacturer, String model) {
        return find(manufacturer, model) != null;
    }

    static Profile profileFor(String manufacturer, String model) {
        DeviceSpec device = find(manufacturer, model);
        if (device == null) {
            throw new IllegalArgumentException("Raw NCI device is not supported");
        }
        return device.profile;
    }

    static Profile profileForExperimental(String manufacturer, String model) {
        DeviceSpec device = find(manufacturer, model);
        return device == null ? Profile.CTS_TYPE_4A : device.profile;
    }

    /** Keep verified devices on legacy behavior; only the SN220T OnePlus 15 probes UID-only first. */
    static boolean prefersUidOnly(String manufacturer, String model) {
        return manufacturer != null && model != null
                && manufacturer.equalsIgnoreCase("oneplus")
                && model.equalsIgnoreCase("CPH2747");
    }

    static boolean supportsUidSnapshotTrial(int sdkInt, String manufacturer, String model) {
        DeviceSpec device = find(manufacturer, model);
        return sdkInt >= 35 && device != null && device.profile == Profile.UID_SNAPSHOT;
    }

    static boolean useUidSnapshotTrial(int sdkInt, String manufacturer, String model,
            boolean pending, boolean savedUidOnly) {
        return supportsUidSnapshotTrial(sdkInt, manufacturer, model) && (!pending || savedUidOnly);
    }

    static String profileDescription(String manufacturer, String model) {
        DeviceSpec device = find(manufacturer, model);
        if (device != null && device.profile == Profile.UID_SNAPSHOT) return "trial (UID_SNAPSHOT)";
        return device == null ? "unknown" : "known (" + device.profile + ")";
    }

    static boolean shouldUseDiscoveryTechnologyFallback(
            int sdkInt, String manufacturer, String model) {
        return shouldUseDiscoveryTechnologyFallback(
                sdkInt, manufacturer, model, false);
    }

    static boolean shouldUseDiscoveryTechnologyFallback(
            int sdkInt, String manufacturer, String model, boolean allowUnverified) {
        DeviceSpec device = find(manufacturer, model);
        if (device == null) return allowUnverified && sdkInt >= 35;
        if (device.discoveryFallback == DiscoveryFallback.ANDROID_15_ONLY) {
            return sdkInt == 35;
        }
        return device.discoveryFallback == DiscoveryFallback.ANDROID_15_PLUS
                && sdkInt >= 35;
    }

    /**
     * CPH2747 reports a successful OEM polling pause while its controller still rejects every
     * Listen-A parameter write. Prefer the public API that explicitly disables both polling and
     * listening on this model; keep the OEM extension first everywhere else.
     */
    static boolean prefersDiscoveryTechnologyControl(
            int sdkInt, String manufacturer, String model) {
        return sdkInt >= 35
                && manufacturer != null
                && model != null
                && manufacturer.equalsIgnoreCase("oneplus")
                && model.equalsIgnoreCase("CPH2747");
    }

    /**
     * V2536A on Android 16 exposes OEM polling methods but pause returns 0. Use public
     * discovery control (available since Android 15) with a foreground Activity; never
     * retry that OEM path in background.
     * OPPO CPH2865 and PHY110 reported a successful OEM pause followed by rejection
     * of all six configuration parameters. Try foreground poll/listen control on these
     * devices. They still require the uncatalogued raw opt-in.
     */
    static boolean requiresForegroundDiscoveryControl(
            int sdkInt, String manufacturer, String model) {
        if (sdkInt < 35) return false;
        if ("OPPO".equalsIgnoreCase(manufacturer)) {
            return "PHY110".equalsIgnoreCase(model)
                    || (sdkInt >= 36 && "CPH2865".equalsIgnoreCase(model));
        }
        return "vivo".equalsIgnoreCase(manufacturer) && "V2536A".equalsIgnoreCase(model);
    }

    private static DeviceSpec find(String manufacturer, String model) {
        for (DeviceSpec device : SUPPORTED_DEVICES) {
            if (device.matches(manufacturer, model)) return device;
        }
        return null;
    }

    private static DeviceSpec family(
            String manufacturer, Profile profile, DiscoveryFallback discoveryFallback) {
        return new DeviceSpec(manufacturer, null, profile, discoveryFallback);
    }

    private static DeviceSpec device(String manufacturer, String model,
            Profile profile, DiscoveryFallback discoveryFallback) {
        return new DeviceSpec(manufacturer, model, profile, discoveryFallback);
    }

    private static final class DeviceSpec {
        final String manufacturer;
        final String model;
        final Profile profile;
        final DiscoveryFallback discoveryFallback;

        DeviceSpec(String manufacturer, String model,
                Profile profile, DiscoveryFallback discoveryFallback) {
            this.manufacturer = manufacturer;
            this.model = model;
            this.profile = profile;
            this.discoveryFallback = discoveryFallback;
        }

        boolean matches(String candidateManufacturer, String candidateModel) {
            return manufacturer.equalsIgnoreCase(candidateManufacturer)
                    && (model == null || model.equalsIgnoreCase(candidateModel));
        }
    }
}
