package dev.dunno.emula;

/** Findings from NFC service APKs whose complete hashes match a reviewed firmware. */
final class NfcFirmwareProfiles {
    private NfcFirmwareProfiles() {}

    private static final String ZIYI_NFC_APK =
            "f95e9cd1be48f3089bfad4f30694b0c54f0ccdccbc5020582b22f4c6cf36191c";
    private static final String MARBLE_NFC_APK =
            "7d836b3c3577a61fa16766247e854a8dc6f08502fa63c1653c7ed5796e34d3b4";
    private static final String GARNET_RAW_STUB =
            "88e2ce39489eb22aed46631b92b9f27b97c5fbe8e513919409f66cb1eecc9854";
    private static final String GARNET_RESTART_MISMATCH =
            "442fde25180981309209f6251a5c6ce71fc9e5c0e1b6ebf595e945368025e7a3";
    private static final String DITING_RESTART_MISMATCH =
            "ec3dbb4e1be4e96199e05ab2d68578c3a5680bd19ae86788a4fe2270d62db3a1";
    private static final String WARHOL_NFC_APK =
            "397f86a5ef335355cd7d4b7bd0725599b3751f4c030810b5c81d45adeca196e6";
    private static final String WARHOL_RU_NFC_APK =
            "c676a8ff66607498e3d64a76044e8f482484048c3aeb6ef66675988fabff16b5";
    private static final String KLIMT_NFC_APK =
            "76fe9301e5d6bb35e4a4cef31804c27a4fa473fe0ff89951e21ebb196a300ced";
    private static final String ARISTOTLE_NFC_APK =
            "ce3dbef06706ecca1277e4e98e6905ec5aa307425d2cac4c841bf707b20926b4";
    static final long ARISTOTLE_NFC_APK_BYTES = 18_400_448L;
    private static final String VIVO_X200_PRO_NFC_APK =
            "219808a699ff84e51ff347eaa4795d1533c42df5556daea1c68290e91b11d315";
    static final long VIVO_X200_PRO_NFC_APK_BYTES = 26_337_300L;

    static long rawServiceApkBytes(String device) {
        if ("garnet".equals(device)) return 33_032_551L;
        if ("diting".equals(device)) return 33_879_468L;
        if ("ziyi".equals(device)) return 33_875_268L;
        if ("marble".equals(device)) return 33_994_626L;
        return 0;
    }

    static boolean rawCommandsUnsupported(String device, String hash, String[] splitPaths) {
        return (splitPaths == null || splitPaths.length == 0)
                && (("ziyi".equals(device) && ZIYI_NFC_APK.equals(hash))
                    || ("marble".equals(device) && MARBLE_NFC_APK.equals(hash))
                    || ("garnet".equals(device) && GARNET_RAW_STUB.equals(hash))
                    || ("diting".equals(device) && DITING_RESTART_MISMATCH.equals(hash)));
    }

    // Both reviewed services mutate the file before checking an invalid caller/package pair.
    static boolean transitRestartBlocked(String device, String hash, String[] splitPaths) {
        return (splitPaths == null || splitPaths.length == 0)
                && (("garnet".equals(device) && GARNET_RESTART_MISMATCH.equals(hash))
                    || ("diting".equals(device) && DITING_RESTART_MISMATCH.equals(hash)));
    }

    static boolean warholOemIsNoOp(String hash) {
        return WARHOL_NFC_APK.equals(hash) || WARHOL_RU_NFC_APK.equals(hash);
    }

    // Identify known no-op implementations only. Other service builds keep OEM priority.
    static long xiaomiServiceBytes(String manufacturer, String model, String device, int api) {
        if (api < 35 || !"Xiaomi".equalsIgnoreCase(manufacturer)) return 0;
        if ("2506BPN68G".equalsIgnoreCase(model) && "klimt".equals(device)) return 21_619_330L;
        if ("2602EPTC0G".equalsIgnoreCase(model) && "warhol".equals(device)) return 12_312_790L;
        return 0;
    }

    static boolean xiaomiOemIsNoOp(String device, String hash) {
        return ("warhol".equals(device) && warholOemIsNoOp(hash))
                || ("aristotle".equalsIgnoreCase(device) && ARISTOTLE_NFC_APK.equals(hash))
                || ("klimt".equals(device) && KLIMT_NFC_APK.equals(hash));
    }

    static boolean aristotleUidTrial() {
        return aristotleUidTrial(android.os.Build.MANUFACTURER, android.os.Build.DEVICE,
                android.os.Build.HARDWARE, android.os.Build.VERSION.SDK_INT);
    }

    static boolean aristotleUidTrial(String manufacturer, String device, String hardware, int api) {
        return api >= 35 && "Xiaomi".equalsIgnoreCase(manufacturer)
                && "aristotle".equalsIgnoreCase(device) && "mt6895".equalsIgnoreCase(hardware);
    }

    static boolean zornTrial(String manufacturer, String model, String device, String hardware, int api) {
        return api >= 35 && "Xiaomi".equalsIgnoreCase(manufacturer)
                && "24117RK2CG".equalsIgnoreCase(model) && "zorn".equals(device)
                && "qcom".equalsIgnoreCase(hardware);
    }

    static boolean zornTrial() {
        return zornTrial(android.os.Build.MANUFACTURER, android.os.Build.MODEL,
                android.os.Build.DEVICE, android.os.Build.HARDWARE, android.os.Build.VERSION.SDK_INT);
    }

    // Both trials require the foreground. PD2502 has its own guarded polling selection.
    static boolean foregroundUidTrial() {
        return foregroundUidTrial(android.os.Build.MANUFACTURER, android.os.Build.MODEL,
                android.os.Build.DEVICE, android.os.Build.HARDWARE, android.os.Build.VERSION.SDK_INT);
    }

    static boolean foregroundUidTrial(String manufacturer, String model, String device,
            String hardware, int api) {
        return findX6ProUidTrial(manufacturer, model, device, api)
                || vivoX300ProTrial(manufacturer, device, hardware, api);
    }

    static boolean vivoX300ProTrial() {
        return vivoX300ProTrial(android.os.Build.MANUFACTURER, android.os.Build.DEVICE,
                android.os.Build.HARDWARE, android.os.Build.VERSION.SDK_INT);
    }

    static boolean vivoX300ProTrial(String manufacturer, String device, String hardware, int api) {
        return api >= 35 && "vivo".equalsIgnoreCase(manufacturer)
                && "mt6993".equalsIgnoreCase(hardware)
                && device != null && device.matches("(?i)PD2502[A-Z]*");
    }

    static boolean findX6ProUidTrial(String manufacturer, String model, String device, int api) {
        return api >= 35 && "OPPO".equalsIgnoreCase(manufacturer)
                && "PGEM10".equalsIgnoreCase(model) && "OP528BL1".equalsIgnoreCase(device);
    }

    static boolean vivoMiniUidTrial() {
        return vivoMiniUidTrial(android.os.Build.MANUFACTURER, android.os.Build.DEVICE,
                android.os.Build.HARDWARE, android.os.Build.VERSION.SDK_INT);
    }

    static boolean vivoMiniUidTrial(String manufacturer, String device, String hardware, int api) {
        return api >= 35 && "vivo".equalsIgnoreCase(manufacturer)
                && device != null && device.matches("(?i)PD2419[A-Z]*")
                && "mt6991".equalsIgnoreCase(hardware);
    }

    static boolean targetsVivoX200ProTrial(String manufacturer, String model, String device, int api) {
        return api >= 35 && "vivo".equalsIgnoreCase(manufacturer)
                && ("V2405A".equalsIgnoreCase(model) || "V2413".equalsIgnoreCase(model)
                    || "PD2405".equalsIgnoreCase(device) || "PD2405F".equalsIgnoreCase(device));
    }

    static boolean vivoX200ProOemIsNoOp(String hash) { return VIVO_X200_PRO_NFC_APK.equals(hash); }

    static String describe(String sha256) {
        String source;
        String finding;
        if (DITING_RESTART_MISMATCH.equals(sha256)) {
            source = "Xiaomi 12T Pro (diting) OS3.0.6.0.VLFEUXM and OS3.0.7.0.VLFMIXM / NQNfcNci-v1";
            finding = "NXP restarts NFC with an empty package name. The package check can fail after "
                    + "the file changes. Raw sends and callback registration are stubs.";
        } else if (GARNET_RAW_STUB.equals(sha256)) {
            source = "Redmi Note 13 Pro 5G (garnet) OS2.0.206.0.VNRMIXM / NQNfcNci";
            finding = "Raw sends and callback registration are stubs. NXP transit emulation is unverified.";
        } else if (GARNET_RESTART_MISMATCH.equals(sha256)) {
            source = "Redmi Note 13 Pro 5G (garnet) OS3.0.303.0.WNREUXM and OS3.0.304.0.WNRMIXM / NQNfcNci";
            finding = "NXP setConfig can return 255 after a file change. Restart checks the caller UID "
                    + "against the NFC service package. Raw commands are forwarded. Reader result unverified.";
        } else if (ARISTOTLE_NFC_APK.equals(sha256)) {
            source = "Xiaomi 13T (aristotle) OS4.0.2.0.XMFEUXM / NQNfcNci";
            finding = "ANDROID_OEM_NO_OP: emulateNfcATag checks permission and returns 0 without applying the UID. "
                    + "The service forwards Raw commands. UID writes and reader behavior need verification.";
        } else if ("6888e64fdde8c0cd5bd84d8f27c9e1b60c14c4c693f56a9c93d5dd7b434a37e4".equals(sha256)) {
            source = "POCO F7 Pro (zorn) OS4.0.4.0.XOKMIXM / NQNfcNci";
            finding = "ANDROID_OEM_NO_OP: emulateNfcATag only logs and returns 0. Raw controller behavior unverified.";
        } else if (ZIYI_NFC_APK.equals(sha256)) {
            source = "Xiaomi 13 Lite (ziyi) OS3.0.8.0.VLLEUXM / NQNfcNci-v1";
            finding = "The raw NFC service returns 0 without sending the command. Callback registration is empty.";
        } else if (MARBLE_NFC_APK.equals(sha256)) {
            source = "POCO F5 (marble) OS3.0.3.0.VMRIDXM / NQNfcNci";
            finding = "The raw NFC service returns 0 without sending the command. Callback registration is empty.";
        } else if (warholOemIsNoOp(sha256)) {
            source = "Xiaomi 17T Pro (warhol) OS4.0.1.0."
                    + (WARHOL_RU_NFC_APK.equals(sha256) ? "XPSRUXM" : "XPSEUXM") + " / XMNfcNci";
            finding = "ANDROID_OEM_NO_OP: emulateNfcATag returns 0 without applying the UID. "
                    + "The reported controller accepted GET_CONFIG. Raw writes and reader behavior are unverified.";
        } else if (vivoX200ProOemIsNoOp(sha256)) {
            source = "vivo X200 Pro (PD2405) 17.2.12.5.W10.V000L1 / NfcNci";
            finding = "ANDROID_OEM_NO_OP: emulateNfcATag returns 0 without applying the UID. "
                    + "The raw transport queues callback delivery. Controller and reader behavior are unverified.";
        } else if ("c149f57ce81415adc81df7775555fb7454d147ce7c308830e83efb7f374580a8".equals(sha256)) {
            source = "vivo X200 Pro (PD2405) 16.0.4.2.W10.V000L1 Preview / NfcNci";
            finding = "The raw transport can time out after 3000 ms while callback delivery waits for its lock. "
                    + "A response delivered after framework FAILED remains diagnostic evidence only.";
        } else if (KLIMT_NFC_APK.equals(sha256)) {
            source = "Xiaomi klimt OS3.0.336.0.XOSEUXM / NQNfcNci";
            finding = "ANDROID_OEM_NO_OP: emulateNfcATag logs, checks admin permission and returns 0 without configuring NFC. "
                    + "The legacy NXP vendor interface returns null. "
                    + "Raw command/callback methods are implemented; writes and reader behavior still require separate evidence.";
        } else if ("70bf5408aa9f02a558b65e2516b59090e03c68ef2b67644e6ec1596ea34658aa".equals(sha256)) {
            source = "POCO F8 Pro (annibale) OS4.0.6.0.XPKMIXM / NQNfcNci";
            finding = "ANDROID_OEM_NO_OP: emulateNfcATag returns 0 without applying the UID. "
                    + "NXP setConfig checks the caller UID against the NFC service package during restart.";
        } else if ("016b97a36a6366af7881c287ae6c11712525f7cae24d13483c0b37fae06d882a".equals(sha256)) {
            source = "OPPO PLE110 16.0.10.600(CN01) / NfcNci";
            finding = oplusGates();
        } else if ("e9c72611e850a8f323a7f47252b6360c91370573ed509b9476c80f95013a8b20".equals(sha256)) {
            source = "OPPO CPH2865 EEA 16.0.10.501(EX01) / NfcNci";
            finding = oplusGates();
        } else if ("2c2d091f1c1fe26f5a52764caf110f28990cafe72c02adf4bd5a547701562830".equals(sha256)) {
            source = "HONOR NLA-L31 9.0.0.290(C430E6R2P2) / NfcNci_45_oversea";
            finding = "The service can time out after 3000 ms while callback delivery waits for its lock. "
                    + "A response delivered after framework FAILED remains diagnostic evidence only.";
        } else if ("0c92a11302dfe4e25c4472b156c823c2ddc67f724279cded22b07dd102ad6af9".equals(sha256)) {
            source = "OnePlus 11 CPH2447 India 16.0.5.1301(EX01) / NfcNci";
            finding = "The service forwards raw configuration requests to the device host. "
                    + "For a failed startup restore, check the controller response in LAST NFC OPERATION.";
        } else if ("6ee7ee7be94d8faf681e2ea46501c5c6f5f320921ade2cf6cea5eedb4ba953cc".equals(sha256)) {
            source = "OnePlus 15 CPH2745 16.0.10.601(EX01) / NfcNci";
            finding = "The OnePlus HCE service checks feature availability and forwards the Type A profile "
                    + "to the device host. Check the vendor result and compare the UID with an external reader.";
        } else if ("60046a4fec2325a27f30de731fbbe713e943acbb9cb5cf37a07fd59290dbc3ca".equals(sha256)) {
            source = "OnePlus 15 CPH2747 17.0.1.201(EX01) / NfcNci";
            finding = androidOemReadback();
        } else if ("f23dfaf598ba23e20c67f09518b019fd8ea593e0659ca01b24beb20f625e5985".equals(sha256)) {
            source = "OnePlus 12 CPH2573 India 17.0.0.100(EX01) / NfcNci";
            finding = androidOemReadback();
        } else if ("5a28b40259ca5469ab2d85254c3d0676b30b7e46ebefbaef4df7996b0d88c5ed".equals(sha256)) {
            source = "Nothing Phone (3a) Pro A059P C5.0-261106-1007 / NfcNciApex";
            finding = androidOemReadback();
        } else if ("98f4b26ef2dbf8b33edb17cca5400dd2061cbe907f3fd2ae2443584ff14a423b".equals(sha256)) {
            source = "LineageOS 24.0 astonc 20261113 / NfcNciApex";
            finding = androidOemReadback();
        } else {
            return "Public NFC APK match: none established\n";
        }
        return "Public NFC APK match: " + source + "\n"
                + "Reviewed service behavior: " + finding + "\n"
                + "Match covers APK bytes only, not the whole firmware, loaded native libraries or hardware.\n";
    }

    private static String androidOemReadback() {
        return "Android OEM activation calls the device host and reapplies routing. "
                + "Status 0 does not report individual controller writes. "
                + "Compare the activation readback with an external reader result.";
    }

    private static String oplusGates() {
        return "OPLUS_HCE_GATES: vendor setHceTypeAConfig rejects CN-region devices and a disabled "
                + "ro.oplus.nfc.hce_accesscard property (default true). See the read-only region/property values. "
                + "Raw requests reach the native device host; SET rejection is not explained by API presence.";
    }
}
