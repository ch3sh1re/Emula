package dev.dunno.emula;

import android.content.Context;
import android.content.SharedPreferences;

/** Optional user-selected NFC-A listen profile override for reader compatibility. */
final class NfcProfileOverride {
    static final String PREFS = "app_settings";
    static final String PREF_KEY = "nfc_profile_override";
    static final String DEFAULT = "default";
    static final String MIFARE_ISO_DEP = "mifare_iso_dep";
    static final String CTS_TYPE_4A = "cts_type_4a";

    private NfcProfileOverride() {}

    static String normalize(String value) {
        if (MIFARE_ISO_DEP.equals(value)) return MIFARE_ISO_DEP;
        if (CTS_TYPE_4A.equals(value)) return CTS_TYPE_4A;
        return DEFAULT;
    }

    static String read(Context context) {
        if (context == null) return DEFAULT;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return normalize(prefs.getString(PREF_KEY, DEFAULT));
    }

    static void write(Context context, String value) {
        String normalized = normalize(value);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_KEY, normalized)
                .apply();
    }

    static String describe(String value) {
        String normalized = normalize(value);
        if (MIFARE_ISO_DEP.equals(normalized)) return "MIFARE-compatible (04 00 / 28)";
        if (CTS_TYPE_4A.equals(normalized)) return "ISO-DEP Type 4A (06 0C / 20)";
        return "Default";
    }
}
