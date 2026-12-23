package dev.dunno.emula;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** Reuse the default English strings in exported reports without overriding the UI locale. */
final class ReportLanguage {
    private ReportLanguage() {}

    static Context english(Context context) {
        Configuration override = new Configuration();
        override.setLocale(Locale.ENGLISH);
        return context.createConfigurationContext(override);
    }
}
