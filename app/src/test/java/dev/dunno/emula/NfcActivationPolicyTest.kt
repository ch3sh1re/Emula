package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class NfcActivationPolicyTest {
    @Test fun zornTrialIsIndependentOfRegionalProduct() {
        fun trial(api: Int, hardware: String = "qcom", device: String = "zorn") =
            NfcFirmwareProfiles.zornTrial("Xiaomi", "24117RK2CG", device, hardware, api)
        for (api in 35..37) assertTrue(trial(api))
        assertFalse(trial(34))
        assertFalse(trial(37, "mt6991"))
        assertFalse(trial(37, device = "warhol"))
        assertEquals(NfcActivationPolicy.Path.UNSUPPORTED,
            NfcActivationPolicy.choose(true, false, false, false, false, true))
        assertEquals(NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, false, true, false, false, false))
    }

    @Test fun rawModeControlRemainsVisibleWhenRawIsAvailableAndSelectionIsManual() {
        assertTrue(NfcActivationPolicy.showRawModeControl(true, false))
        assertFalse(NfcActivationPolicy.showRawModeControl(true, true))
        assertFalse(NfcActivationPolicy.showRawModeControl(false, false))
        assertFalse(NfcActivationPolicy.showRawModeControl(false, true))
    }

    @Test fun vivoAutomaticTrialKeepsOemPriorityUnlessTheServiceIsAKnownStub() {
        assertTrue(NfcActivationPolicy.usesAutomaticRawTrial(false, true, false))
        assertFalse(NfcActivationPolicy.usesAutomaticRawTrial(false, true, true))
        assertTrue(NfcActivationPolicy.usesAutomaticRawTrial(true, true, true))
        assertFalse(NfcActivationPolicy.usesAutomaticRawTrial(false, false, false))
    }

    @Test fun reviewedSnapshotTrialStartsFromACardTapWithoutGenericConsent() {
        assertEquals(NfcActivationPolicy.Path.EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, true, true, false, false, false, true))
        assertEquals(NfcActivationPolicy.Path.UNSUPPORTED,
            NfcActivationPolicy.choose(true, true, false, false, false, false, true))
        assertEquals(NfcActivationPolicy.Path.UNSUPPORTED,
            NfcActivationPolicy.choose(false, true, true, false, false, false, true))
        assertEquals(NfcActivationPolicy.Path.OEM,
            NfcActivationPolicy.choose(true, true, true, false, false, false, false))
        assertEquals(NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, false, true, false, false, false, false))
    }

    @Test
    fun startupSkipsBrokenOrAbsentOemButNeverSkipsPendingVendorRecovery() {
        assertFalse(NfcActivationPolicy.shouldRestoreOemAtStartup(false, false, false))
        assertFalse(NfcActivationPolicy.shouldRestoreOemAtStartup(false, true, true))
        assertTrue(NfcActivationPolicy.shouldRestoreOemAtStartup(false, true, false))
        for (modern in listOf(false, true)) {
            for (rawTrial in listOf(false, true)) {
                assertTrue(NfcActivationPolicy.shouldRestoreOemAtStartup(true, modern, rawTrial))
            }
        }
    }

    @Test
    fun xiaomiChecksServiceBehaviorWithoutFilteringRegionalProducts() {
        for ((model, device) in listOf("2506BPN68G" to "klimt", "2602EPTC0G" to "warhol")) {
            for (api in 35..37) assertTrue(NfcFirmwareProfiles.xiaomiServiceBytes("Xiaomi", model, device, api) > 0)
            assertEquals(0L, NfcFirmwareProfiles.xiaomiServiceBytes("Xiaomi", model, "other", 37))
            assertEquals(0L, NfcFirmwareProfiles.xiaomiServiceBytes("Xiaomi", "other", device, 37))
            assertEquals(0L, NfcFirmwareProfiles.xiaomiServiceBytes("other", model, device, 37))
            assertEquals(0L, NfcFirmwareProfiles.xiaomiServiceBytes("Xiaomi", model, device, 34))
            for (region in listOf("eea", "ru", "global", "other")) {
                val build = "Xiaomi/${device}_$region/$device:17/test/test:user/release-keys"
                val stub = NfcActivationPolicy.requiresRawTrial("Xiaomi", build, true)
                assertTrue(stub)
                assertFalse(NfcActivationPolicy.usesAutomaticRawTrial(stub, false, false))
                assertFalse(NfcActivationPolicy.shouldRestoreOemAtStartup(false, true, stub))
                assertEquals(NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
                    NfcActivationPolicy.choose(true, !stub, true, false, false, false))
                assertEquals(NfcActivationPolicy.Path.EXPERIMENTAL_RAW,
                    NfcActivationPolicy.choose(true, !stub, true, false, false, true))
                assertEquals(NfcActivationPolicy.Path.UNSUPPORTED,
                    NfcActivationPolicy.choose(true, !stub, false, false, false, false))
                val unknownService = NfcActivationPolicy.requiresRawTrial("Xiaomi", build, false)
                assertFalse(unknownService)
                assertTrue(NfcActivationPolicy.shouldRestoreOemAtStartup(false, true, unknownService))
                for (raw in listOf(false, true)) {
                    assertEquals(NfcActivationPolicy.Path.OEM,
                        NfcActivationPolicy.choose(true, !unknownService, raw, false, false, false))
                }
            }
        }
        assertFalse(NfcActivationPolicy.requiresRawTrial(null, null, false))
    }

    @Test
    fun pocoF8ProUsesRawAcrossStockAndroid17RegionsAndRetainsFirmwareConsent() {
        val global = "POCO/annibale_global/annibale:17/CP2A.260605.016/17OS4.0.261112.101621176.QCPEGL.S:user/release-keys"
        for (fingerprint in listOf(global, global.replace("annibale_global", "annibale_eea"),
                global.replace("annibale_global", "annibale_ru"))) {
            val rawOnly = NfcActivationPolicy.requiresRawTrial("Xiaomi", fingerprint, false)
            assertTrue(rawOnly)
            assertTrue(NfcActivationPolicy.requiresRawTrial("POCO", fingerprint, false))
            assertFalse(NfcActivationPolicy.shouldRestoreOemAtStartup(false, true, rawOnly))
            assertEquals(NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
                NfcActivationPolicy.choose(true, !rawOnly, true, false, false, false))
            assertEquals(NfcActivationPolicy.Path.EXPERIMENTAL_RAW,
                NfcActivationPolicy.choose(true, !rawOnly, true, false, false, true))
            assertEquals(NfcActivationPolicy.Path.UNSUPPORTED,
                NfcActivationPolicy.choose(true, !rawOnly, false, false, false, true))
        }
        for (other in listOf(global.replace(":17/", ":16/"), global.replace(":17/", ":18/"),
                global.replace("/annibale:", "/other:"), global.replace("POCO/", "Redmi/"),
                global.replace("user/release-keys", "userdebug/test-keys"))) {
            assertFalse(NfcActivationPolicy.requiresRawTrial("Xiaomi", other, false))
        }
    }

    @Test
    fun experimentalRecoveryKeepsItsFirmwareOwnerAndReadsOlderRecords() {
        for (uidOnly in listOf(false, true)) {
            assertTrue(NfcActivationPolicy.canWriteWithSavedSnapshot(true, "first", "first", uidOnly))
            assertFalse(NfcActivationPolicy.canWriteWithSavedSnapshot(true, "first", "second", uidOnly))
            assertTrue(NfcActivationPolicy.canWriteWithSavedSnapshot(false, "first", "second", uidOnly))
        }
        assertTrue(NfcActivationPolicy.canWriteWithSavedSnapshot(true, null, "second", false))
        assertFalse(NfcActivationPolicy.canWriteWithSavedSnapshot(true, null, "second", true))
    }

    @Test
    fun oemRemainsPrimaryForCataloguedDevicesUnlessRawIsForced() {
        assertEquals(
            NfcActivationPolicy.Path.OEM,
            NfcActivationPolicy.choose(true, true, true, true, false, false),
        )
        assertEquals(
            NfcActivationPolicy.Path.CATALOG_RAW,
            NfcActivationPolicy.choose(true, true, true, true, true, false),
        )
    }

    @Test
    fun cataloguedRawRemainsAutomaticWhenOemApiIsUnavailable() {
        assertEquals(
            NfcActivationPolicy.Path.CATALOG_RAW,
            NfcActivationPolicy.choose(true, false, true, true, false, false),
        )
    }

    @Test
    fun unknownRawDeviceRequiresConfirmationThenUsesFingerprintOptIn() {
        assertEquals(
            NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, false, true, false, false, false),
        )
        assertEquals(
            NfcActivationPolicy.Path.EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, false, true, false, false, true),
        )
    }

    @Test
    fun missingInterfacesAndUnconfirmedDeactivationAreUnsupported() {
        assertEquals(
            NfcActivationPolicy.Path.UNSUPPORTED,
            NfcActivationPolicy.choose(true, false, false, false, false, false),
        )
        assertEquals(
            NfcActivationPolicy.Path.UNSUPPORTED,
            NfcActivationPolicy.choose(false, false, true, false, false, false),
        )
    }

    @Test
    fun forcedRawOnUncataloguedVendorDeviceStillRequiresFirmwareConsent() {
        assertEquals(
            NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, true, true, false, true, false),
        )
        assertEquals(
            NfcActivationPolicy.Path.EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, true, true, false, true, true),
        )
        assertEquals(
            NfcActivationPolicy.Path.OEM,
            NfcActivationPolicy.choose(true, true, true, false, false, true),
        )
        assertEquals(
            NfcActivationPolicy.Path.UNSUPPORTED,
            NfcActivationPolicy.choose(false, true, true, false, true, false),
        )
    }
}
