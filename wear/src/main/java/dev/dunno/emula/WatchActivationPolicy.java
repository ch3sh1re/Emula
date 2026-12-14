package dev.dunno.emula;

/** Watch-only activation eligibility. */
final class WatchActivationPolicy {
    private WatchActivationPolicy() {}

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl) {
        return select(sdk, watch, oem, rawApi, pollingControl, false, false);
    }

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl, boolean galaxyWatch7, boolean watchProfileSelected) {
        if (sdk < 35 || !watch) return null;
        if (galaxyWatch7 && watchProfileSelected) {
            return rawApi && pollingControl ? WatchNfcSession.Path.WATCH_NFC_A : null;
        }
        if (oem) return WatchNfcSession.Path.OEM;
        return rawApi && pollingControl ? WatchNfcSession.Path.RAW : null;
    }

    static boolean hasConsent(String firmware, String acceptedFirmware) {
        return firmware != null && !firmware.isBlank() && !"unknown".equals(firmware)
                && firmware.equals(acceptedFirmware);
    }
}
