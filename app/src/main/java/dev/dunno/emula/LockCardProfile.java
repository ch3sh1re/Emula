package dev.dunno.emula;

import java.util.Arrays;
import java.util.Map;

/** Background activation is restricted to methods that can verify and undo their own changes. */
enum LockCardProfile {
    NONE, VENDOR, ANDROID;

    static LockCardProfile choose(boolean canRead, boolean rawOnly, boolean vendor, boolean android,
            boolean preferVendor, String override) {
        if (!canRead || rawOnly) return NONE;
        // The vendor method has a fixed Type 4A profile. Never silently replace a chosen profile.
        boolean vendorUsable = vendor && !NfcProfileOverride.MIFARE_ISO_DEP.equals(override);
        if (vendorUsable && (preferVendor || !android)) return VENDOR;
        return android ? ANDROID : NONE;
    }

    static boolean preferVendor(int sdk, String manufacturer, String model, String device) {
        return OnePlusVendorNfcController.prefersVendor(sdk, manufacturer, model)
                || onePlus15(sdk, manufacturer, device);
    }

    static boolean onePlus15(int sdk, String manufacturer, String device) {
        return sdk == 36 && "OnePlus".equalsIgnoreCase(manufacturer)
                && "OP611FL1".equalsIgnoreCase(device);
    }

    // Only called on a complete, validated Android snapshot. Firmware owns TB1 while idle.
    // Preserve it byte-for-byte, including on the second read and during restoration.
    static boolean androidIdle(Map<Integer, byte[]> fields, boolean pixel) {
        byte[] uid = fields.get(0x33);
        int sak = fields.get(0x32)[0] & 255;
        return fields.get(0x85)[0] == 1 && fields.get(0x30)[0] == 4 && fields.get(0x31)[0] == 0
                && (sak == 0x20 || (pixel && sak == 0)) && fields.get(0x59).length == 0
                && (Arrays.equals(uid, new byte[]{8, 0, 0, 0})
                    // Android disable clears NFCID1, TB1 and historical bytes together.
                    || (uid.length == 0 && fields.get(0x58)[0] == 0));
    }
}
