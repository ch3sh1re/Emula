package dev.dunno.emula

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnePlusVendorNfcControllerTest {
    @Test
    fun regionalOnePlus15ModelsUseAutoAndVendorHceOnAndroid16() {
        for (model in listOf("CPH2745", "CPH2747", "CPH2749")) {
            assertTrue(OnePlusVendorNfcController.supportsLockCard(36, "OnePlus", model, "OP611FL1"))
            assertTrue(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", model, "OP611FL1"))
            assertTrue(OnePlusVendorNfcController.supportsLockCard(36, "oneplus", model.lowercase(), "op611fl1"))
            for (sdk in listOf(35, 37)) {
                assertFalse(OnePlusVendorNfcController.supportsLockCard(sdk, "OnePlus", model, "OP611FL1"))
            }
            assertFalse(OnePlusVendorNfcController.supportsLockCard(36, "OPPO", model, "OP611FL1"))
            assertFalse(OnePlusVendorNfcController.supportsLockCard(36, "OnePlus", model, "OP5D55L1"))
            assertFalse(OnePlusVendorNfcController.supportsLockCard(36, "OnePlus", model, null))
        }
    }

    @Test
    fun autoDoesNotExtendToOtherOnePlusModelsOrChineseFirmwareIdentity() {
        for (model in listOf("CPH2707", "CPH2767", "CPH2769", "PLK110", null)) {
            assertFalse(OnePlusVendorNfcController.supportsLockCard(36, "OnePlus", model, "OP611FL1"))
        }
        for (model in listOf("CPH2745", "CPH2749")) {
            assertFalse(OnePlusVendorNfcController.isTargetDevice(37, "OnePlus", model, "OP611FL1"))
            assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", model, "other"))
        }
    }

    @Test
    fun vendorPathPreservesCph2747Compatibility() {
        assertTrue(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", "CPH2747", null))
        assertTrue(OnePlusVendorNfcController.isTargetDevice(37, "oneplus", "cph2747", null))

        assertFalse(OnePlusVendorNfcController.isTargetDevice(35, "OnePlus", "CPH2747", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", "CPH2745", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "OPPO", "CPH2747", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, null, null, null))
    }

    @Test
    fun cph2707UsesVendorPathOnlyOnOnePlusAndroid16OrNewer() {
        assertTrue(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", "CPH2707", null))
        assertTrue(OnePlusVendorNfcController.isTargetDevice(37, "oneplus", "cph2707", null))

        assertFalse(OnePlusVendorNfcController.isTargetDevice(35, "OnePlus", "CPH2707", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "OPPO", "CPH2707", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "Google", "CPH2707", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, null, "CPH2707", null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", null, null))
        assertFalse(OnePlusVendorNfcController.isTargetDevice(36, "OnePlus", "CPH2709", null))
    }

    @Test
    fun firmwareSettingsAcceptExpectedUidLengthsAndSeparators() {
        assertArrayEquals(
            byteArrayOf(0x06, 0x0C),
            OnePlusVendorNfcController.parseHexSetting("06 0C", 2),
        )
        assertArrayEquals(
            byteArrayOf(0x01, 0x02, 0x03, 0x04),
            OnePlusVendorNfcController.parseHexSetting("0x01:0x02:0x03:0x04", 4, 7, 10),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun firmwareSettingsRejectInvalidText() {
        OnePlusVendorNfcController.parseHexSetting("not-a-uid", 4)
    }

    @Test(expected = IllegalArgumentException::class)
    fun firmwareSettingsRejectUnexpectedLength() {
        OnePlusVendorNfcController.parseHexSetting("01 02 03", 4, 7, 10)
    }
}
