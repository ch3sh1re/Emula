package dev.dunno.emula;

/** Watch-only activation eligibility. */
final class WatchActivationPolicy {
    private WatchActivationPolicy() {}

    static boolean cataloguedWatch7(String manufacturer, String model) {
        return RawNfcDeviceCatalog.isGalaxyWatch7(manufacturer, model)
                && RawNfcDeviceCatalog.isSupported(manufacturer, model);
    }

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl) {
        return select(sdk, watch, oem, rawApi, pollingControl, false, false);
    }

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl, boolean galaxyWatch7) {
        return select(sdk, watch, oem, rawApi, pollingControl, galaxyWatch7, false);
    }

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl, boolean galaxyWatch7, boolean rawForced) {
        if (sdk < 35 || !watch) return null;
        if (galaxyWatch7 && rawApi && pollingControl) return WatchNfcSession.Path.WATCH_NFC_A;
        // A tile cannot substitute OEM for an explicit Raw selection that needs the app.
        if (rawForced && rawApi && !galaxyWatch7) return pollingControl ? WatchNfcSession.Path.RAW : null;
        if (oem) return WatchNfcSession.Path.OEM;
        return rawApi && pollingControl ? WatchNfcSession.Path.RAW : null;
    }

    static boolean knownFirmware(String firmware) {
        return firmware != null && !firmware.isBlank() && !"unknown".equals(firmware);
    }

    static boolean hasConsent(String firmware, String acceptedFirmware) {
        return knownFirmware(firmware) && firmware.equals(acceptedFirmware);
    }
}
