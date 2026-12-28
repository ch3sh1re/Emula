package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NfcProfileOverrideTest {
    @Test
    fun oemResolveProfileHonorsOverride() {
        val samsung = OemNfcController.resolveProfile("samsung", false)
        val defaultSamsung = OemNfcController.applyProfileOverride(samsung, NfcProfileOverride.DEFAULT)
        assertEquals("cts-type-4a", defaultSamsung.name)
        assertEquals(0x06.toByte(), defaultSamsung.bitFrameSdd)
        assertEquals(0x0C.toByte(), defaultSamsung.platformConfig)
        assertEquals(0x20.toByte(), defaultSamsung.selInfo)

        val mifareSamsung = OemNfcController.applyProfileOverride(samsung, NfcProfileOverride.MIFARE_ISO_DEP)
        assertEquals("mifare-iso-dep", mifareSamsung.name)
        assertEquals(0x04.toByte(), mifareSamsung.bitFrameSdd)
        assertEquals(0x00.toByte(), mifareSamsung.platformConfig)
        assertEquals(0x28.toByte(), mifareSamsung.selInfo)
        assertEquals(0x40.toByte(), mifareSamsung.rats)

        val isoDepPixel = OemNfcController.applyProfileOverride(
            OemNfcController.resolveProfile("Google", false), NfcProfileOverride.CTS_TYPE_4A
        )
        assertEquals("cts-type-4a", isoDepPixel.name)
    }

    @Test
    fun defaultKeepsTheFirmwareSpecificAutomaticProfile() {
        val automatic = OemNfcController.automaticProfile("Nothing", "A059P", "Asteroids", 37, false, true, 4)
        assertSame(automatic, OemNfcController.applyProfileOverride(automatic, NfcProfileOverride.DEFAULT))
        assertSame(automatic, OemNfcController.applyProfileOverride(automatic, "unknown"))
    }

    @Test
    fun profileSelectionPreservesUidSnapshotRequirement() {
        val snapshot = RawNfcDeviceCatalog.Profile.UID_SNAPSHOT
        for (choice in listOf(NfcProfileOverride.MIFARE_ISO_DEP, NfcProfileOverride.CTS_TYPE_4A)) {
            assertSame(snapshot, LegacyNfcController.applyProfileOverride(snapshot, choice))
        }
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
