package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyNfcControllerTest {

    class VivoExtension(var pauseStatus: Int, var resumeStatus: Int) {
        val calls = mutableListOf<String>()
        fun pausePolling(timeout: Long): Int {
            calls += "pause $timeout"
            return pauseStatus
        }
        fun resumePolling(): Int {
            calls += "resume"
            return resumeStatus
        }
    }

    class VivoAdapter(private val extension: Any?) {
        fun getNfcOemExtension() = extension
    }

    @Test
    fun vivoExtensionRequiresAnIntPairAndDoesNotInvokeItDuringInspection() {
        for (incompatible in listOf(
            null, VoidAdapter(), object { fun pausePolling(timeout: Long) = 0 },
            object { fun pausePolling(timeout: Long) = Unit
                     fun resumePolling() = 0 },
            object { fun pausePolling(timeout: Long) = 0
                     fun resumePolling() = Unit }
        )) {
            assertEquals(null, LegacyNfcController.PollingControl.vivoOem(VivoAdapter(incompatible), null, null))
        }
        val extension = VivoExtension(0, 0)
        val control = LegacyNfcController.PollingControl.vivoOem(VivoAdapter(extension), null, null)
        assertEquals("VIVO_OEM_EXTENSION", control.method)
        assertThrows(IllegalStateException::class.java) { control.pause() }
        assertTrue(extension.calls.isEmpty())
    }

    @Test
    fun vivoServiceRecordsBothResponsesAndResumesAfterAnActionFails() {
        for (status in listOf(0, 1, 2)) {
            val report = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
            val extension = VivoExtension(status, status)
            val control = LegacyNfcController.PollingControl.vivoOem(VivoAdapter(extension), null, report)
            val failure = assertThrows(IllegalStateException::class.java) {
                LegacyNfcController.executeWithPollingPaused(control, report) {
                    control.beforeUidWrite()
                    error("simulated failure")
                }
            }
            assertEquals("simulated failure", failure.message)
            assertEquals(listOf("pause 10000", "resume"), extension.calls)
            assertTrue(report.formatDetailed().contains("vivo polling pause status: $status"))
            assertTrue(report.formatDetailed().contains("vivo polling resume status: $status"))
            assertEquals(true, report.pauseSucceeded)
            assertEquals(true, report.resumeSucceeded)
        }
    }

    @Test
    fun vivoDoesNotHideUnknownPauseAndResumeFailures() {
        for (rejectPause in listOf(true, false)) {
            val report = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
            val extension = VivoExtension(if (rejectPause) -1 else 0, 3)
            val control = LegacyNfcController.PollingControl.vivoOem(VivoAdapter(extension), null, report)
            var ran = false
            assertThrows(IllegalStateException::class.java) {
                LegacyNfcController.executeWithPollingPaused(control, report) { ran = true }
            }
            assertEquals(!rejectPause, ran)
            assertEquals(!rejectPause, report.pauseSucceeded)
            if (rejectPause) assertEquals(null, report.resumeSucceeded)
            else assertEquals(false, report.resumeSucceeded)
        }
    }

    class VoidAdapter {
        val calls = mutableListOf<String>()
        fun pausePolling(timeout: Int) { calls += "pause $timeout" }
        fun resumePolling() { calls += "resume" }
    }

    @Test
    fun adapterPauseResolvesBothVoidMethodsWithoutCallingEither() {
        val adapter = VoidAdapter()
        val control = LegacyNfcController.PollingControl.adapterPause(adapter, null)
        assertEquals("HIDDEN_ADAPTER_VOID", control.method)
        assertTrue(adapter.calls.isEmpty())
        control.pause()
        control.resume()
        assertEquals(listOf("pause 10000", "resume"), adapter.calls)
    }

    @Test
    fun adapterPauseRejectsMissingWrongAndNumericSignatures() {
        for (adapter in listOf(
            null,
            object { fun pausePolling(timeout: Int) = Unit },
            object { fun pausePolling(timeout: Long) = Unit
                     fun resumePolling() = Unit },
            object { fun pausePolling(timeout: Int) = 0
                     fun resumePolling() = Unit },
            object { fun pausePolling(timeout: Int) = Unit
                     fun resumePolling() = 0 }
        )) {
            assertEquals(null, LegacyNfcController.PollingControl.adapterPause(adapter, null))
        }
    }

    @Test
    fun customSakReplacesOnlyTheSelInfoByteAndChecksItsReadback() {
        val catalog = RawNfcDeviceCatalog.profileForExperimental("Xiaomi", "2602EPTC0G")
        val auto = LegacyNfcController.resolveProfile(catalog, "", null)
        assertFalse(auto.customSak)
        assertEquals(0x20.toByte(), auto.selInfo)
        for (size in listOf(4, 7, 10)) {
            val uid = ByteArray(size) { it.toByte() }
            val custom = auto.withSak(0x08)
            val arguments = auto.enabledConfig(uid).also {
                val sakIndex = it.indices.first { index -> it[index] == 0x32.toByte() }
                it[sakIndex + 2] = 0x08
            }
            org.junit.Assert.assertArrayEquals(arguments, custom.enabledConfig(uid))
            assertTrue(custom.matchesSak(mapOf(0x32 to byteArrayOf(0x08))))
            assertFalse(custom.matchesSak(mapOf(0x32 to byteArrayOf(0x20))))
            assertFalse(custom.matchesSak(emptyMap()))
        }
        assertTrue(auto.withSak(0).matchesSak(mapOf(0x32 to byteArrayOf(0))))
        assertThrows(IllegalArgumentException::class.java) { auto.withSak(256) }
    }

    @Test
    fun realmeGtNeo6UsesUidSnapshotAndKeepsOlderRecoveryOnItsOriginalPath() {
        val profile = RawNfcDeviceCatalog.profileFor("realme", "RMX3852")
        assertEquals(RawNfcDeviceCatalog.Profile.UID_SNAPSHOT, profile)
        assertEquals("trial (UID_SNAPSHOT)", RawNfcDeviceCatalog.profileDescription("realme", "RMX3852"))
        for (sdk in 35..37) {
            assertTrue(RawNfcDeviceCatalog.useUidSnapshotTrial(sdk, "realme", "RMX3852", false, false))
            assertTrue(RawNfcDeviceCatalog.useUidSnapshotTrial(sdk, "realme", "RMX3852", true, true))
            assertFalse(RawNfcDeviceCatalog.useUidSnapshotTrial(sdk, "realme", "RMX3852", true, false))
        }
        assertFalse(RawNfcDeviceCatalog.supportsUidSnapshotTrial(34, "realme", "RMX3852"))
        assertFalse(RawNfcDeviceCatalog.supportsUidSnapshotTrial(36, "realme", "RMX3850"))
        assertFalse(RawNfcDeviceCatalog.supportsUidSnapshotTrial(36, "oneplus", "RMX3852"))
        assertFalse(RawNfcDeviceCatalog.isSupported("realme", "RMX3850"))
        assertThrows(IllegalStateException::class.java) {
            LegacyNfcController.resolveProfile(profile, "", null)
        }
    }

    @Test
    fun phy110UsesForegroundDiscoveryFromAndroid15AndRemainsExperimental() {
        for (sdk in listOf(35, 36, 37)) {
            assertTrue(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(sdk, "OPPO", "PHY110"))
        }
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(34, "OPPO", "PHY110"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(36, "OPPO", "PHY120"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(36, "OnePlus", "PHY110"))
        assertFalse(RawNfcDeviceCatalog.isSupported("OPPO", "PHY110"))
        assertFalse(RawNfcDeviceCatalog.prefersUidOnly("OPPO", "PHY110"))
    }

    @Test
    fun oppoReportedModelRequiresExplicitForegroundPollAndListenDisable() {
        for (sdk in listOf(36, 37)) {
            assertTrue(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(sdk, "OPPO", "CPH2865"))
        }
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(35, "OPPO", "CPH2865"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(36, "OPPO", "CPH2866"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(36, "OnePlus", "CPH2865"))
        assertFalse(RawNfcDeviceCatalog.isSupported("OPPO", "CPH2865"))
        assertFalse(RawNfcDeviceCatalog.prefersUidOnly("OPPO", "CPH2865"))
        assertTrue(NfcActivationPolicy.choose(true, false, true, false, false, false) ==
                NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW)
    }

    @Test
    fun rawModeIsLimitedToExplicitDeviceFamilies() {
        assertTrue(RawNfcDeviceCatalog.isSupported("Google", "Pixel 9"))
        assertTrue(RawNfcDeviceCatalog.isSupported("SAMSUNG", "SM-S928B"))
        assertTrue(RawNfcDeviceCatalog.isSupported("OnePlus", "CPH2745"))
        assertTrue(RawNfcDeviceCatalog.isSupported("Sony", "XQ-EC72"))
        assertTrue(RawNfcDeviceCatalog.isSupported("SONY", "xq-ec72"))

        assertFalse(RawNfcDeviceCatalog.isSupported("Sony", "XQ-CT72"))
        assertFalse(RawNfcDeviceCatalog.isSupported("OPPO", "CPH2669"))
        assertFalse(RawNfcDeviceCatalog.isSupported(null, null))
    }

    @Test
    fun rawProfilesComeFromTheDeviceCatalog() {
        assertTrue(RawNfcDeviceCatalog.profileFor("Google", "Pixel 9") ==
            RawNfcDeviceCatalog.Profile.PIXEL)
        assertTrue(RawNfcDeviceCatalog.profileFor("Samsung", "SM-S926U1") ==
            RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP)
        assertTrue(RawNfcDeviceCatalog.profileFor("Samsung", "sm-s9310") ==
            RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP)
        assertTrue(RawNfcDeviceCatalog.profileFor("Samsung", "SM-S931B") ==
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A)
        val s24PlusProfile = LegacyNfcController.resolveProfile(
            RawNfcDeviceCatalog.Profile.MIFARE_ISO_DEP, "samsung/e2quew/e2q:16", null)
        assertTrue(s24PlusProfile.bitFrameSdd == 0x04.toByte()
            && s24PlusProfile.platformConfig == 0x00.toByte()
            && s24PlusProfile.selInfo == 0x28.toByte()
            && s24PlusProfile.rats == 0x40.toByte())
        assertTrue(RawNfcDeviceCatalog.profileFor("Samsung", "SM-S928B") ==
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A)
        assertTrue(RawNfcDeviceCatalog.profileFor("OnePlus", "CPH2745") ==
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A)
        assertTrue(RawNfcDeviceCatalog.profileFor("Sony", "XQ-EC72") ==
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A)
    }

    @Test
    fun discoveryTechnologyFallbackStaysFamilyAndVersionSpecific() {
        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            35, "Samsung", "SM-S928B"))
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            36, "Samsung", "SM-S928B"))

        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            35, "OnePlus", "CPH2745"))
        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            36, "OnePlus", "CPH2745"))
        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            37, "OnePlus", "CPH2745"))
        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            36, "Sony", "XQ-EC72"))

        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            34, "Sony", "XQ-EC72"))
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            36, "Sony", "XQ-CT72"))
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            34, "OnePlus", "CPH2745"))
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            36, "Google", "Pixel 9"))
    }

    @Test
    fun uidOnlyIsLimitedToTheProblematicOnePlus15Model() {
        assertTrue(RawNfcDeviceCatalog.prefersUidOnly("OnePlus", "CPH2747"))
        assertTrue(RawNfcDeviceCatalog.prefersUidOnly("oneplus", "cph2747"))

        assertFalse(RawNfcDeviceCatalog.prefersUidOnly("OnePlus", "CPH2745"))
        assertFalse(RawNfcDeviceCatalog.prefersUidOnly("Samsung", "CPH2747"))
        assertFalse(RawNfcDeviceCatalog.prefersUidOnly(null, null))
    }

    @Test
    fun onePlus15PrefersExplicitPollAndListenDisable() {
        assertTrue(RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
            36, "OnePlus", "CPH2747"))
        assertTrue(RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
            35, "oneplus", "cph2747"))

        assertFalse(RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
            34, "OnePlus", "CPH2747"))
        assertFalse(RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
            36, "OnePlus", "CPH2745"))
        assertFalse(RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
            36, "Samsung", "CPH2747"))
        assertFalse(RawNfcDeviceCatalog.prefersDiscoveryTechnologyControl(
            36, null, null))
    }

    @Test
    fun vivoV2536aRequiresForegroundDiscoveryInsteadOfTheFailingOemPollingApi() {
        assertTrue(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            35, "vivo", "V2536A"))
        assertTrue(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            36, "vivo", "V2536A"))
        assertTrue(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            37, "VIVO", "v2536a"))

        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            34, "vivo", "V2536A"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            36, "vivo", "V2536"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            36, "OnePlus", "V2536A"))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            36, null, null))
        assertFalse(RawNfcDeviceCatalog.requiresForegroundDiscoveryControl(
            36, "OnePlus", "CPH2747"))
    }

    @Test
    fun vivoPollingWorkaroundKeepsRawActivationUncataloguedAndRequiresFirmwareConsent() {
        assertFalse(RawNfcDeviceCatalog.isSupported("vivo", "V2536A"))
        assertFalse(RawNfcDeviceCatalog.prefersUidOnly("vivo", "V2536A"))
        assertTrue(RawNfcDeviceCatalog.profileForExperimental("vivo", "V2536A") ==
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A)
        assertTrue(NfcActivationPolicy.choose(true, false, true,
            RawNfcDeviceCatalog.isSupported("vivo", "V2536A"), false, false) ==
            NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW)
        assertTrue(NfcActivationPolicy.choose(true, false, true,
            RawNfcDeviceCatalog.isSupported("vivo", "V2536A"), false, true) ==
            NfcActivationPolicy.Path.EXPERIMENTAL_RAW)
    }

    @Test
    fun unverifiedOptInUsesCtsProfileAndPublicDiscoveryOnAndroid15Plus() {
        assertTrue(RawNfcDeviceCatalog.profileForExperimental("OPPO", "CPH2669") ==
            RawNfcDeviceCatalog.Profile.CTS_TYPE_4A)
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            36, "OPPO", "CPH2669"))
        assertFalse(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            34, "OPPO", "CPH2669", true))
        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            35, "OPPO", "CPH2669", true))
        assertTrue(RawNfcDeviceCatalog.shouldUseDiscoveryTechnologyFallback(
            37, "OPPO", "CPH2669", true))
    }

    @Test
    fun experimentalWriteRequiresEveryParameterItMayChange() {
        val complete = linkedMapOf(
            0x85 to byteArrayOf(0x01),
            0x30 to byteArrayOf(0x04),
            0x31 to byteArrayOf(0x00),
            0x32 to byteArrayOf(0x20),
            0x33 to byteArrayOf(0x01, 0x02, 0x03, 0x04),
            0x58 to byteArrayOf(0x00),
        )

        assertTrue(LegacyNfcController.isCompleteExperimentalSnapshot(complete))
        assertFalse(LegacyNfcController.isCompleteExperimentalSnapshot(
            complete.filterKeys { it != 0x33 },
        ))
    }

    @Test
    fun clearingPendingRawRestoreRequiresExactReadbackOfEverySavedParameter() {
        val original = linkedMapOf(
            0x85 to byteArrayOf(1), 0x30 to byteArrayOf(4), 0x31 to byteArrayOf(0),
            0x32 to byteArrayOf(0x20), 0x33 to byteArrayOf(8, 0, 0, 0),
            0x58 to byteArrayOf(0x70),
        )
        val readback = original.mapValues { it.value.copyOf() }
        assertTrue(LegacyNfcController.configurationEquals(original, readback))
        assertFalse(LegacyNfcController.configurationEquals(original,
            readback + (0x33 to byteArrayOf(1, 2, 3, 4))))
        assertFalse(LegacyNfcController.configurationEquals(original,
            readback.filterKeys { it != 0x85 }))
        assertFalse(LegacyNfcController.configurationEquals(emptyMap(), emptyMap()))
        assertFalse(LegacyNfcController.configurationEquals(null, readback))
    }

    @Test
    fun uidRecoveryAfterFirmwareChangeRequiresAllSevenFieldsIncludingEmptyHistoricalBytes() {
        val saved = RawNciCodec.decodeConfiguration("85=01;30=04;31=00;32=20;33=08000000;58=40;59=")
        val current = saved.mapValues { it.value.copyOf() }
        assertTrue(LegacyNfcController.uidSnapshotEquals(saved, current))
        for (id in saved.keys) {
            assertFalse(LegacyNfcController.uidSnapshotEquals(saved, current - id))
            assertFalse(LegacyNfcController.uidSnapshotEquals(saved - id, current - id))
            assertFalse(LegacyNfcController.uidSnapshotEquals(saved, current + (id to byteArrayOf(2))))
        }
    }

    @Test
    fun nothingReadOnlyReportAlreadyMatchesThePendingRestoreSnapshot() {
        // The six parameters in the 1.0.11 STARTUP_PENDING_RESTORE request.
        val saved = RawNciCodec.decodeConfiguration(
            "85=01;30=04;31=00;32=20;33=01020304;58=40",
        )
        // The user's subsequent GET_CONFIG response includes the unchanged 0x59.
        val response = ("00 07 30 01 04 31 01 00 32 01 20 33 04 01 02 03 04 " +
            "58 01 40 59 00 85 01 01").split(" ").map { it.toInt(16).toByte() }.toByteArray()
        val readback = RawNciCodec.parseGetConfigResponse(response)
        assertTrue(LegacyNfcController.configurationEquals(saved, readback))

        // No changed or missing controlled parameter may clear recovery.
        for ((parameter, value) in saved) {
            val changed = value.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            assertFalse("Changed parameter 0x${parameter.toString(16)}",
                LegacyNfcController.configurationEquals(saved, readback + (parameter to changed)))
            assertFalse("Missing parameter 0x${parameter.toString(16)}",
                LegacyNfcController.configurationEquals(saved, readback.filterKeys { it != parameter }))
        }
    }
}
