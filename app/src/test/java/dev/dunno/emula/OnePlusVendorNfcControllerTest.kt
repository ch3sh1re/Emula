package dev.dunno.emula

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnePlusVendorNfcControllerTest {
    @Test
    fun oppoFallbackOnlyTargetsReportedModelHardwareAndPlatform() {
        for ((model, device, api) in listOf(
            Triple("CPH2505", "OP56EDL1", 35),
            Triple("PGEM10", "OP528BL1", 36),
        )) {
            fun fallback(sdk: Int = api, brand: String = "OPPO", hardware: String? = device) =
                OnePlusVendorNfcController.vendorFallback(sdk, brand, model, hardware)
            assertTrue(fallback())
            assertTrue(fallback(brand = "oppo", hardware = device.lowercase()))
            assertFalse(OnePlusVendorNfcController.prefersVendor(api, "OPPO", model))
            assertFalse(fallback(brand = "OnePlus"))
            assertFalse(fallback(hardware = "OP611FL1"))
            assertFalse(fallback(hardware = null))
            assertFalse(fallback(sdk = api - 1))
            assertFalse(fallback(sdk = api + 1))
            assertFalse(RawNfcDeviceCatalog.isSupported("OPPO", model))
        }
    }

    @Test
    fun findX6ProUsesUidOnlyWithRawConsentAndPreservesOemPriority() {
        for (api in 35..37) {
            assertTrue(NfcFirmwareProfiles.findX6ProUidTrial("oppo", "pgem10", "op528bl1", api))
            assertFalse(NfcFirmwareProfiles.findX6ProUidTrial("OPPO", "CPH2505", "OP56EDL1", api))
            assertFalse(NfcFirmwareProfiles.findX6ProUidTrial("OPPO", "PGEM10", "OP56EDL1", api))
            assertFalse(NfcFirmwareProfiles.findX6ProUidTrial("OnePlus", "PGEM10", "OP528BL1", api))
        }
        assertFalse(NfcFirmwareProfiles.findX6ProUidTrial("OPPO", "PGEM10", "OP528BL1", 34))
        for (oem in listOf(true, false)) {
            fun choose(raw: Boolean, consent: Boolean) =
                NfcActivationPolicy.choose(true, oem, true, false, raw, consent)
            assertTrue(choose(raw = true, consent = false) == NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW)
            assertTrue(choose(raw = true, consent = true) == NfcActivationPolicy.Path.EXPERIMENTAL_RAW)
            assertTrue(choose(raw = false, consent = true) ==
                if (oem) NfcActivationPolicy.Path.OEM else NfcActivationPolicy.Path.EXPERIMENTAL_RAW)
        }
    }

    @Test
    fun regionalOnePlus15ModelsOfferAutoOnlyOnAndroid16() {
        for (model in listOf("CPH2745", "CPH2747", "CPH2749")) {
            assertTrue(OnePlusVendorNfcController.supportsLockCard(36, "OnePlus", model, "OP611FL1"))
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
            assertFalse(OnePlusVendorNfcController.vendorFallback(37, "OnePlus", model, "OP611FL1"))
            assertFalse(OnePlusVendorNfcController.vendorFallback(36, "OnePlus", model, "other"))
        }
    }

    @Test
    fun vendorPathPreservesCph2747Compatibility() {
        assertTrue(OnePlusVendorNfcController.prefersVendor(36, "OnePlus", "CPH2747"))
        assertTrue(OnePlusVendorNfcController.prefersVendor(37, "oneplus", "cph2747"))

        assertFalse(OnePlusVendorNfcController.prefersVendor(35, "OnePlus", "CPH2747"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, "OnePlus", "CPH2745"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, "OPPO", "CPH2747"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, null, null))
    }

    @Test
    fun cph2745CanTryVendorOnlyOnTheAndroid16OnePlus15Hardware() {
        fun fallback(sdk: Int = 36, brand: String? = "OnePlus", model: String? = "CPH2745",
                     device: String? = "OP611FL1") =
            OnePlusVendorNfcController.vendorFallback(sdk, brand, model, device)

        assertTrue(fallback())
        assertTrue(fallback(brand = "ONEPLUS", model = "cph2745", device = "op611fl1"))
        for (sdk in listOf(35, 37, 38)) assertFalse(fallback(sdk))
        assertFalse(fallback(brand = "OPPO"))
        assertFalse(fallback(model = "CPH2747"))
        assertFalse(fallback(model = "CPH2655"))
        assertFalse(fallback(device = "OP6131L1"))
        assertFalse(fallback(device = null))
        assertFalse(fallback(model = null))
        assertFalse(fallback(brand = null))
    }

    @Test
    fun cph2709CanTryVendorAfterAndroidWithoutChangingNord5RawRecovery() {
        fun fallback(sdk: Int = 36, brand: String? = "OnePlus", model: String? = "CPH2709",
                     device: String? = "OP6131L1") =
            OnePlusVendorNfcController.vendorFallback(sdk, brand, model, device)

        assertTrue(fallback())
        assertTrue(fallback(brand = "ONEPLUS", model = "cph2709", device = "op6131l1"))
        for (sdk in listOf(35, 37, 38)) assertFalse(fallback(sdk))
        assertFalse(fallback(brand = "OPPO"))
        assertFalse(fallback(model = "CPH2707"))
        assertFalse(fallback(device = "OP611FL1"))
        assertFalse(fallback(device = null))
        assertFalse(fallback(model = null))

        for (product in listOf("CPH2709", "CPH2709EEA", "CPH2709Future")) {
            val firmware = "OnePlus/$product/OP6131L1:16/test/build:user/release-keys"
            assertTrue(OnePlusLegacyRecovery.useUidSnapshot(36, firmware, false, false))
            assertTrue(OnePlusLegacyRecovery.useUidSnapshot(36, firmware, true, true))
            assertFalse(OnePlusLegacyRecovery.useUidSnapshot(36, firmware, true, false))
        }
    }

    @Test
    fun cph2707UsesVendorPathOnlyOnOnePlusAndroid16OrNewer() {
        assertTrue(OnePlusVendorNfcController.prefersVendor(36, "OnePlus", "CPH2707"))
        assertTrue(OnePlusVendorNfcController.prefersVendor(37, "oneplus", "cph2707"))

        assertFalse(OnePlusVendorNfcController.prefersVendor(35, "OnePlus", "CPH2707"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, "OPPO", "CPH2707"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, "Google", "CPH2707"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, null, "CPH2707"))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, "OnePlus", null))
        assertFalse(OnePlusVendorNfcController.prefersVendor(36, "OnePlus", "CPH2709"))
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
