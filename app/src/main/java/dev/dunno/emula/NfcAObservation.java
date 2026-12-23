package dev.dunno.emula;

import java.util.Locale;

/** What Android reported on the reader. These fields do not select an emulation profile. */
final class NfcAObservation {
    private NfcAObservation() {}

    static boolean randomId(byte[] uid) {
        return uid != null && uid.length == 4 && uid[0] == 0x08;
    }

    static String details(byte[] atqa, short sak) {
        if (atqa == null || atqa.length != 2) return "";
        return String.format(Locale.ROOT, "\nATQA %s · SAK 0x%02X", Hex.bytes(atqa), sak & 0xFFFF);
    }
}
