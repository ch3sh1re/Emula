package dev.dunno.emula;

/** Watch-only activation eligibility. */
final class WatchActivationPolicy {
    private WatchActivationPolicy() {}

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl) {
        return select(sdk, watch, oem, rawApi, pollingControl, false, 4);
    }

    static WatchNfcSession.Path select(int sdk, boolean watch, boolean oem,
            boolean rawApi, boolean pollingControl, boolean galaxyWatch7, int uidLength) {
        if (sdk < 35 || !watch) return null;
        if (galaxyWatch7) {
            if (uidLength == 4 && rawApi && pollingControl) return WatchNfcSession.Path.WATCH_NFC_A;
            return oem ? WatchNfcSession.Path.OEM : null;
        }
        if (oem) return WatchNfcSession.Path.OEM;
        return rawApi && pollingControl ? WatchNfcSession.Path.RAW : null;
    }

    static boolean hasConsent(String firmware, String acceptedFirmware) {
        return firmware != null && !firmware.isBlank() && !"unknown".equals(firmware)
                && firmware.equals(acceptedFirmware);
    }
}
