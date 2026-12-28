package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class LockCardProfileTest {
    @Test fun preservesOnePlus15AutoAcrossRegionsAndHonorsOtherAndroidProfiles() {
        for (model in listOf("CPH2745", "CPH2747", "CPH2749", "unseen-region")) {
            val vendor = LockCardProfile.preferVendor(36, "OnePlus", model, "OP611FL1")
            assertTrue(vendor)
            assertEquals(LockCardProfile.VENDOR, LockCardProfile.choose(true, false, true, true, vendor,
                NfcProfileOverride.DEFAULT))
            assertEquals(LockCardProfile.ANDROID, LockCardProfile.choose(true, false, false, true, vendor,
                NfcProfileOverride.DEFAULT))
        }
        assertFalse(LockCardProfile.preferVendor(36, "Other", "CPH2745", "OP611FL1"))
        assertFalse(LockCardProfile.preferVendor(36, "OnePlus", "CPH2745", "other"))
        assertEquals(LockCardProfile.ANDROID, LockCardProfile.choose(true, false, true, true, false,
            NfcProfileOverride.DEFAULT))
    }

    @Test fun requiresVerificationAndAnApiThatCanApplyTheSelection() {
        val standard = NfcProfileOverride.DEFAULT
        val mifare = NfcProfileOverride.MIFARE_ISO_DEP
        assertEquals(LockCardProfile.NONE, LockCardProfile.choose(false, false, true, true, true, standard))
        assertEquals(LockCardProfile.NONE, LockCardProfile.choose(true, true, true, true, true, standard))
        assertEquals(LockCardProfile.NONE, LockCardProfile.choose(true, false, false, false, false, standard))
        assertEquals(LockCardProfile.NONE, LockCardProfile.choose(true, false, true, false, true, mifare))
        assertEquals(LockCardProfile.ANDROID, LockCardProfile.choose(true, false, true, true, true, mifare))
        assertEquals(LockCardProfile.VENDOR, LockCardProfile.choose(true, false, true, false, false, standard))
    }

    @Test fun pixelIdleAndAndroidClearedProfilesDoNotRelaxLegacyRecovery() {
        fun sample(sak: String = "20", uid: String = "08000000", timing: String = "00") =
            RawNciCodec.decodeConfiguration("30=04;31=00;32=$sak;33=$uid;58=$timing;59=;85=01")
        assertTrue(LockCardProfile.androidIdle(sample("00"), true))
        assertFalse(LockCardProfile.androidIdle(sample("00"), false))
        assertTrue(LockCardProfile.androidIdle(sample(uid = ""), true))
        assertFalse(LockCardProfile.androidIdle(sample(uid = "", timing = "74"), true))
        assertFalse(LockCardProfile.androidIdle(sample(uid = "01020304"), true))
        assertFalse(LockCardProfile.androidIdle(sample("28"), false))
        assertTrue(OnePlusLegacyRecovery.matchesPostBootProfile(sample(timing = "74")))
        assertFalse(OnePlusLegacyRecovery.matchesPostBootProfile(sample()))
        assertFalse(OnePlusLegacyRecovery.matchesPostBootProfile(sample(timing = "77")))
    }
}
