package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Test

class NfcProfileOverrideTest {
    @Test
    fun oemResolveProfileHonorsOverride() {
        val defaultSamsung = OemNfcController.resolveProfile("samsung", false, NfcProfileOverride.DEFAULT)
        assertEquals("cts-type-4a", defaultSamsung.name)
        assertEquals(0x06.toByte(), defaultSamsung.bitFrameSdd)
        assertEquals(0x0C.toByte(), defaultSamsung.platformConfig)
        assertEquals(0x20.toByte(), defaultSamsung.selInfo)

        val mifareSamsung = OemNfcController.resolveProfile("samsung", false, NfcProfileOverride.MIFARE_ISO_DEP)
        assertEquals("mifare-iso-dep", mifareSamsung.name)
        assertEquals(0x04.toByte(), mifareSamsung.bitFrameSdd)
        assertEquals(0x00.toByte(), mifareSamsung.platformConfig)
        assertEquals(0x28.toByte(), mifareSamsung.selInfo)
        assertEquals(0x40.toByte(), mifareSamsung.rats)

        val isoDepPixel = OemNfcController.resolveProfile("Google", false, NfcProfileOverride.CTS_TYPE_4A)
        assertEquals("cts-type-4a", isoDepPixel.name)
    }

    @Test
    fun legacyApplyProfileOverrideHonorsSelection() {
        assertEquals(
            RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP,
            LegacyNfcController.applyProfileOverride(
                RawNfcDeviceCatalog.Profile.CTS_TYPE_4A,
                NfcProfileOverride.MIFARE_ISO_DEP
            )
        )
        assertEquals(
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A,
            LegacyNfcController.applyProfileOverride(
                RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP,
                NfcProfileOverride.CTS_TYPE_4A
            )
        )
        assertEquals(
            RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP,
            LegacyNfcController.applyProfileOverride(
                RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP,
                NfcProfileOverride.DEFAULT
            )
        )
    }
}
