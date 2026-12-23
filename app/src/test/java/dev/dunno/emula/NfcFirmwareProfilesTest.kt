package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class NfcFirmwareProfilesTest {
    @Test fun aristotleUidTrialIsHardwareScopedAndOnlyReviewedServiceSkipsOem() {
        for (api in 35..37) assertTrue(NfcFirmwareProfiles.aristotleUidTrial("Xiaomi", "aristotle", "MT6895", api))
        assertFalse(NfcFirmwareProfiles.aristotleUidTrial("Xiaomi", "aristotle", "mt6895", 34))
        assertFalse(NfcFirmwareProfiles.aristotleUidTrial("Xiaomi", "aristotle", "qcom", 37))
        assertFalse(NfcFirmwareProfiles.aristotleUidTrial("Xiaomi", "other", "mt6895", 37))
        assertFalse(NfcFirmwareProfiles.aristotleUidTrial("other", "aristotle", "mt6895", 37))
        val hash = "ce3dbef06706ecca1277e4e98e6905ec5aa307425d2cac4c841bf707b20926b4"
        assertTrue(NfcFirmwareProfiles.xiaomiOemIsNoOp("aristotle", hash))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("warhol", hash))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("aristotle", hash.dropLast(1) + "0"))
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("Xiaomi 13T"))
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("ANDROID_OEM_NO_OP"))
        assertFalse(RawNfcDeviceCatalog.isSupported("Xiaomi", "2306EPN60G"))
    }

    @Test fun nothingServiceIdentificationIsIndependentOfTrialEligibility() {
        val hash = "5a28b40259ca5469ab2d85254c3d0676b30b7e46ebefbaef4df7996b0d88c5ed"
        val description = NfcFirmwareProfiles.describe(hash)
        assertTrue(description.contains("A059P C5.0-261106-1007"))
        assertTrue(description.contains("reapplies routing"))
        assertFalse(NfcFirmwareProfiles.describe(hash.dropLast(1) + "0").contains("A059P"))
        assertFalse(RawNfcDeviceCatalog.isSupported("Nothing", "A059P"))
    }

    @Test fun onlyFourByteAutoActivationOnNothing3aProAndroid17ChangesAtqa() {
        fun profile(brand: String? = "Nothing", model: String? = "A059P", device: String? = "Asteroids",
                    sdk: Int = 37, watch: Boolean = false, enable: Boolean = true, length: Int = 4) =
            OemNfcController.automaticProfile(brand, model, device, sdk, watch, enable, length)

        val standard = OemNfcController.resolveProfile("Nothing", false)
        val trial = profile()
        assertSame(trial, profile(brand = "NOTHING", model = "a059p", device = "asteroids"))
        assertArrayEquals(byteArrayOf(4, 0), byteArrayOf(trial.bitFrameSdd, trial.platformConfig))
        assertEquals(standard.selInfo, trial.selInfo)
        assertEquals(standard.rats, trial.rats)
        for (other in listOf(profile(sdk = 36), profile(sdk = 38), profile(model = "A059"),
            profile(device = "other"), profile(brand = null), profile(model = null), profile(device = null),
            profile(watch = true), profile(enable = false), profile(length = 7), profile(length = 10))) {
            assertSame(standard, other)
        }
        assertSame(OemNfcController.resolveProfile("Google", true), profile(brand = "Google", watch = true))
        assertSame(OemNfcController.resolveProfile("Google", false), profile(brand = "Google"))
    }

    @Test fun miniOffersConsentOnlyForACompleteForegroundMismatch() {
        for (flags in 0..15) {
            val expected = when (flags) {
                11 -> NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW
                15 -> NfcActivationPolicy.Path.EXPERIMENTAL_RAW
                else -> NfcActivationPolicy.Path.OEM
            }
            assertEquals("flags=$flags", expected, NfcActivationPolicy.miniUidPath(
                flags and 1 != 0, flags and 2 != 0, flags and 4 != 0, flags and 8 != 0))
        }
    }

    @Test fun x300ProUsesForegroundDiscoveryWithoutChangingOemPriorityOrRawConsent() {
        for (api in 35..37) {
            for ((model, device) in listOf("V2502DA" to "PD2502", "V2502A" to "PD2502",
                    "V2514" to "PD2502F", "future" to "pd2502xy")) {
                assertTrue(NfcFirmwareProfiles.foregroundUidTrial("VIVO", model, device, "MT6993", api))
                assertTrue(NfcFirmwareProfiles.vivoX300ProTrial("VIVO", device, "MT6993", api))
                assertFalse(RawNfcDeviceCatalog.isSupported("vivo", model))
                assertFalse(NfcFirmwareProfiles.targetsVivoX200ProTrial("vivo", model, device, api))
            }
            assertTrue(NfcFirmwareProfiles.foregroundUidTrial("oppo", "PGEM10", "OP528BL1", "qcom", api))
            assertFalse(NfcFirmwareProfiles.vivoX300ProTrial("oppo", "OP528BL1", "qcom", api))
        }
        fun trial(brand: String? = "vivo", device: String? = "PD2502", hardware: String? = "mt6993",
                  api: Int = 37) = NfcFirmwareProfiles.foregroundUidTrial(brand, "V2502DA", device, hardware, api)
        assertFalse(trial(api = 34))
        assertFalse(trial(brand = "other"))
        assertFalse(trial(device = "PD2509"))
        assertFalse(trial(device = "PD25020"))
        assertFalse(trial(device = null))
        assertFalse(trial(hardware = "mt6991"))
        assertFalse(trial(hardware = null))
        assertEquals(NfcActivationPolicy.Path.OEM, NfcActivationPolicy.choose(true, true, true, false, false, false))
        assertEquals(NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, true, true, false, true, false))
    }

    @Test fun miniUidTrialRequiresMatchingHardwareAndExistingRawConsent() {
        for (device in listOf("PD2419", "PD2419F", "PD2419ZZ")) {
            for (api in 35..37) assertTrue(NfcFirmwareProfiles.vivoMiniUidTrial("vivo", device, "mt6991", api))
        }
        assertFalse(NfcFirmwareProfiles.vivoMiniUidTrial("vivo", "PD2419", "other", 37))
        assertFalse(NfcFirmwareProfiles.vivoMiniUidTrial("vivo", "PD2405", "mt6991", 37))
        assertFalse(NfcFirmwareProfiles.vivoMiniUidTrial("vivo", "PD2419", "mt6991", 34))
        assertFalse(RawNfcDeviceCatalog.isSupported("vivo", "V2419A"))
        assertEquals(NfcActivationPolicy.Path.CONFIRM_EXPERIMENTAL_RAW,
            NfcActivationPolicy.choose(true, true, true, false, true, false))
        assertEquals(NfcActivationPolicy.Path.OEM,
            NfcActivationPolicy.choose(true, true, false, false, true, true))
    }


    @Test fun warholRussianServiceMatchesTheReviewedApkOnly() {
        val hash = "c676a8ff66607498e3d64a76044e8f482484048c3aeb6ef66675988fabff16b5"
        assertTrue(NfcFirmwareProfiles.xiaomiOemIsNoOp("warhol", hash))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("klimt", hash))
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("XPSRUXM"))
        assertFalse(NfcFirmwareProfiles.warholOemIsNoOp(hash.dropLast(1) + "0"))
    }

    @Test fun warholServiceIdentificationRequiresExactHash() {
        val hash = "397f86a5ef335355cd7d4b7bd0725599b3751f4c030810b5c81d45adeca196e6"
        assertTrue(NfcFirmwareProfiles.xiaomiOemIsNoOp("warhol", hash))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("klimt", hash))
        assertFalse(NfcFirmwareProfiles.warholOemIsNoOp(hash.dropLast(1) + "0"))
        assertFalse(NfcFirmwareProfiles.warholOemIsNoOp(null))
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("ANDROID_OEM_NO_OP"))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("warhol", hash, null))
    }

    @Test fun xiaomiRawStubChecksStayOnTheReviewedHardware() {
        fun service(model: String, device: String, maker: String = "Xiaomi", sdk: Int = 36) =
            NfcStackDiagnostics.rawServiceDevice(sdk, maker, model, device)
        assertEquals("garnet", service("2312DRA50G", "garnet"))
        assertEquals("diting", service("22081212UG", "diting"))
        assertNull(service("23122PCD1G", "garnet"))
        assertNull(service("2312DRA50G", "garnet", "other"))
        assertNull(service("22081212UG", "diting", sdk = 34))
        assertNull(service("other", "diting"))
        assertEquals(0L, NfcFirmwareProfiles.rawServiceApkBytes(service("other", "garnet")))
        for (device in listOf("marble", "ziyi", "tanzanite", "unseen")) {
            assertEquals(device, service("other", device))
        }
    }

    @Test fun xiaomiRestartMismatchIsIndependentOfRawAndRestrictedToReviewedCode() {
        val garnet = "442fde25180981309209f6251a5c6ce71fc9e5c0e1b6ebf595e945368025e7a3"
        val diting = "ec3dbb4e1be4e96199e05ab2d68578c3a5680bd19ae86788a4fe2270d62db3a1"
        val earlier = "e3c0879e7e24a21816784726cd87688fd70c2cb0343e69a7ec514fdb95134807"
        for ((device, hash) in listOf("garnet" to garnet, "diting" to diting)) {
            assertTrue(NfcFirmwareProfiles.transitRestartBlocked(device, hash, null))
            assertFalse(NfcFirmwareProfiles.transitRestartBlocked(device, hash, arrayOf("split.apk")))
            assertFalse(NfcFirmwareProfiles.transitRestartBlocked(device, null, null))
            assertFalse(NfcFirmwareProfiles.transitRestartBlocked(device, earlier, null))
            assertFalse(NfcFirmwareProfiles.transitRestartBlocked("tanzanite", hash, null))
            assertTrue(NfcFirmwareProfiles.describe(hash).contains("NXP"))
        }
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("garnet", garnet, null))
        val oldGarnet = "88e2ce39489eb22aed46631b92b9f27b97c5fbe8e513919409f66cb1eecc9854"
        assertTrue(NfcFirmwareProfiles.rawCommandsUnsupported("garnet", oldGarnet, null))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("garnet", oldGarnet, arrayOf("split.apk")))
        assertFalse(NfcFirmwareProfiles.transitRestartBlocked("garnet", oldGarnet, null))
        assertEquals(33_032_551L, NfcFirmwareProfiles.rawServiceApkBytes("garnet"))
        assertEquals(33_879_468L, NfcFirmwareProfiles.rawServiceApkBytes("diting"))
        assertTrue(NfcFirmwareProfiles.rawCommandsUnsupported("diting", diting, null))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("diting", earlier, null))
    }

    @Test fun pocoF5RawBlockerRequiresTheReviewedUnsplitService() {
        val hash = "7d836b3c3577a61fa16766247e854a8dc6f08502fa63c1653c7ed5796e34d3b4"
        assertEquals(33_994_626L, NfcFirmwareProfiles.rawServiceApkBytes("marble"))
        assertTrue(NfcFirmwareProfiles.rawCommandsUnsupported("marble", hash, null))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("marble", hash, arrayOf("feature.apk")))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("marble", hash.dropLast(1) + "0", null))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("ziyi", hash, null))
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("POCO F5 (marble)"))
    }

    @Test fun ziyiRawBlockerRequiresTheReviewedUnsplitService() {
        val hash = "f95e9cd1be48f3089bfad4f30694b0c54f0ccdccbc5020582b22f4c6cf36191c"
        assertTrue(NfcFirmwareProfiles.rawCommandsUnsupported("ziyi", hash, null))
        assertTrue(NfcFirmwareProfiles.rawCommandsUnsupported("ziyi", hash, emptyArray()))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("ziyi", hash, arrayOf("feature.apk")))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("ziyi", hash.dropLast(1) + "0", null))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("ziyi", null, null))
        assertFalse(NfcFirmwareProfiles.rawCommandsUnsupported("sapphiren", hash, null))
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("NQNfcNci-v1"))
    }

    @Test fun vivoX200ProTrialCoversAndroid15AndLaterAcrossRegions() {
        for (api in 35..37) {
            assertTrue(NfcFirmwareProfiles.targetsVivoX200ProTrial("vivo", "V2405A", "PD2405", api))
            assertTrue(NfcFirmwareProfiles.targetsVivoX200ProTrial("vivo", "V2413", "unknown", api))
            assertTrue(NfcFirmwareProfiles.targetsVivoX200ProTrial("vivo", "unknown", "PD2405F", api))
        }
        assertFalse(NfcFirmwareProfiles.targetsVivoX200ProTrial("vivo", "V2405A", "PD2405", 34))
        assertFalse(NfcFirmwareProfiles.targetsVivoX200ProTrial("vivo", "V2536A", "PD2536", 37))
        assertFalse(NfcFirmwareProfiles.targetsVivoX200ProTrial("other", "V2405A", "PD2405", 37))
    }

    @Test fun vivoOemStubRequiresTheReviewedServiceHash() {
        val android17 = "219808a699ff84e51ff347eaa4795d1533c42df5556daea1c68290e91b11d315"
        val android16Preview = "c149f57ce81415adc81df7775555fb7454d147ce7c308830e83efb7f374580a8"
        assertTrue(NfcFirmwareProfiles.vivoX200ProOemIsNoOp(android17))
        assertTrue(NfcFirmwareProfiles.describe(android17).contains("ANDROID_OEM_NO_OP"))
        assertFalse(NfcFirmwareProfiles.vivoX200ProOemIsNoOp(android17.dropLast(1) + "0"))
        assertFalse(NfcFirmwareProfiles.vivoX200ProOemIsNoOp(android16Preview))
        assertTrue(NfcFirmwareProfiles.describe(android16Preview).contains("time out after 3000 ms"))
    }

    @Test fun onePlus15Android16ServiceIsIdentifiedByItsFullHash() {
        val hash = "6ee7ee7be94d8faf681e2ea46501c5c6f5f320921ade2cf6cea5eedb4ba953cc"
        val result = NfcFirmwareProfiles.describe(hash)
        assertTrue(result.contains("CPH2745 16.0.10.601"))
        assertTrue(result.contains("external reader"))
        assertEquals("Public NFC APK match: none established\n", NfcFirmwareProfiles.describe(hash.dropLast(1) + "0"))
    }

    @Test fun onePlusFirmwareMatchesDistinguishRawRestoreFromOemActivation() {
        val restore = NfcFirmwareProfiles.describe("0c92a11302dfe4e25c4472b156c823c2ddc67f724279cded22b07dd102ad6af9")
        assertTrue(restore.contains("CPH2447"))
        assertTrue(restore.contains("startup restore"))
        for ((hash, source) in mapOf(
            "60046a4fec2325a27f30de731fbbe713e943acbb9cb5cf37a07fd59290dbc3ca" to "CPH2747 17.0.1.201",
            "f23dfaf598ba23e20c67f09518b019fd8ea593e0659ca01b24beb20f625e5985" to "CPH2573",
            "98f4b26ef2dbf8b33edb17cca5400dd2061cbe907f3fd2ae2443584ff14a423b" to "astonc 20261113"
        )) {
            val result = NfcFirmwareProfiles.describe(hash)
            assertTrue(result.contains(source))
            assertTrue(result.contains("Status 0 does not report individual controller writes"))
            assertEquals("Public NFC APK match: none established\n", NfcFirmwareProfiles.describe(hash.drop(1)))
        }
    }

    @Test fun onlyTheCompleteReviewedApkHashEstablishesTheXiaomiStub() {
        val hash = "76fe9301e5d6bb35e4a4cef31804c27a4fa473fe0ff89951e21ebb196a300ced"
        assertTrue(NfcFirmwareProfiles.xiaomiOemIsNoOp("klimt", hash))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("warhol", hash))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("klimt", null))
        assertFalse(NfcFirmwareProfiles.xiaomiOemIsNoOp("klimt", hash.dropLast(1) + "0"))
        val result = NfcFirmwareProfiles.describe(hash)
        assertTrue(result.contains("ANDROID_OEM_NO_OP"))
        assertTrue(result.contains("Raw command/callback methods are implemented"))
        for (other in listOf(null, "", hash.dropLast(1), hash.dropLast(1) + "0", "37", "17")) {
            assertEquals("Public NFC APK match: none established\n", NfcFirmwareProfiles.describe(other))
        }
    }

    @Test fun pocoF8ProDistinguishesTheAndroid17ServiceFromTheEarlierService() {
        val reviewed = NfcFirmwareProfiles.describe("70bf5408aa9f02a558b65e2516b59090e03c68ef2b67644e6ec1596ea34658aa")
        assertTrue(reviewed.contains("POCO F8 Pro"))
        assertTrue(reviewed.contains("ANDROID_OEM_NO_OP"))
        assertTrue(reviewed.contains("caller UID"))
        val earlier = NfcFirmwareProfiles.describe("49d4f7cb7f25b4d00c8514fbf72021e4d691ebf58e9556b0561436c1971da5a7")
        assertFalse(earlier.contains("ANDROID_OEM_NO_OP"))
    }

    @Test fun oppoMatchesExplainRuntimeGatesWithoutDeclaringWorkingEmulation() {
        for (hash in listOf("016b97a36a6366af7881c287ae6c11712525f7cae24d13483c0b37fae06d882a",
            "e9c72611e850a8f323a7f47252b6360c91370573ed509b9476c80f95013a8b20")) {
            val result = NfcFirmwareProfiles.describe(hash)
            assertTrue(result.contains("OPLUS_HCE_GATES"))
            assertTrue(result.contains("Match covers APK bytes only"))
            assertFalse(result.contains("ANDROID_OEM_NO_OP"))
        }
    }

    @Test fun honorNlaMatchReportsTheReviewedCallbackBehavior() {
        val hash = "2c2d091f1c1fe26f5a52764caf110f28990cafe72c02adf4bd5a547701562830"
        assertTrue(NfcFirmwareProfiles.describe(hash).contains("3000 ms"))
        assertFalse(NfcFirmwareProfiles.describe(hash.dropLast(1)).contains("NLA-L31"))
    }
}
