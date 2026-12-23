package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class OemUidRetryTest {
    private val marker = byteArrayOf(8, 0, 0, 0)
    private val card = SavedCard("a", "Test", byteArrayOf(1, 2, 3, 4))
    private fun probe(value: ByteArray = marker, missing: Int? = null, result: String = "OK"):
        LegacyNfcDiagnostics.ProbeResult {
        val fields = listOf(0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85)
            .filter { it != missing }.associateWith { if (it == 0x33) value else byteArrayOf(0) }
        return LegacyNfcDiagnostics.ProbeResult("", "", "", fields,
            RawOperationReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG).also { it.result = result })
    }
    private fun report(read: LegacyNfcDiagnostics.ProbeResult? = probe()) =
        OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
            path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
            stage = "COMPLETE"
            androidStatus = 0
            uid = card.uid
            androidReadback = read
        }

    @Test fun consentFollowsFirmwareAcrossCardsButNeverEnablesFullRaw() {
        val prefs = InMemorySharedPreferences()
        val offer = OemUidRetry.offer(card, card.id, report())!!
        assertSame(offer, offer.retryOrRequestConsent(prefs, "A", false) { error("must ask") })
        assertFalse(OemUidRetry.hasConsent(prefs, "A"))
        assertNull(offer.retryOrRequestConsent(prefs, "A", true) { true })
        assertTrue(OemUidRetry.hasConsent(prefs, "A"))
        assertFalse(prefs.contains("experimental_raw_fingerprint"))

        val other = SavedCard("b", "New", byteArrayOf(4, 3, 2, 1))
        val current = report().apply { uid = other.uid }
        val next = OemUidRetry.offer(other, other.id, current)!!
        var checks = 0
        assertNull(next.retryOrRequestConsent(prefs, "A", false) {
            checks++
            next.stillApplies(other, other.id, current, probe())
        })
        assertEquals(1, checks)
        assertSame(next, next.retryOrRequestConsent(prefs, "B", false) { error("new firmware") })
        val manual = SavedCard(other.id, other.name, other.uid, sak = 8)
        assertNull(OemUidRetry.offer(manual, other.id, current))
        assertFalse(next.stillApplies(manual, other.id, current, probe()))
        assertNotNull(OemUidRetry.offer(other, other.id, current))
        assertTrue(OemUidRetry.hasConsent(prefs, "A"))
        OemUidRetry.forgetConsent(prefs)
        assertSame(next, next.retryOrRequestConsent(prefs, "A", false) { error("revoked") })
    }

    @Test fun changingOnlyRegionalProductKeepsRetryAvailableButRequiresFreshConsent() {
        val prefs = InMemorySharedPreferences()
        for (region in listOf("global", "eea", "unseen")) {
            val firmware = "Example/phone_$region/phone:16/build/1:user/release-keys"
            val current = report()
            val offer = OemUidRetry.offer(card, card.id, current)!!
            assertSame(offer, offer.retryOrRequestConsent(prefs, firmware, false) { error("must ask") })
            assertNull(offer.retryOrRequestConsent(prefs, firmware, true) {
                offer.stillApplies(card, card.id, current, probe())
            })
            assertTrue(OemUidRetry.hasConsent(prefs, firmware))
            assertNull(OemUidRetry.offer(card, card.id, report(null)))
        }
    }

    @Test fun generalConsentAndUnsuccessfulRetriesCannotGrantUidRetry() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("experimental_raw_fingerprint", "A").apply()
        val offer = OemUidRetry.offer(card, card.id, report())!!
        assertSame(offer, offer.retryOrRequestConsent(prefs, "A", false) { error("full Raw only") })
        assertNull(offer.retryOrRequestConsent(prefs, "A", true) { false })
        assertFalse(OemUidRetry.hasConsent(prefs, "A"))
        assertThrows(IllegalStateException::class.java) {
            offer.retryOrRequestConsent(prefs, "A", true) { error("write failed") }
        }
        assertFalse(OemUidRetry.hasConsent(prefs, "A"))
        for (invalid in listOf("", "unknown")) {
            offer.retryOrRequestConsent(prefs, invalid, true) { true }
            assertFalse(OemUidRetry.hasConsent(prefs, invalid))
        }
        assertEquals("A", prefs.getString("experimental_raw_fingerprint", null))
    }

    @Test fun onlySuccessfulAndroidActivationOfActiveAutoCardCanOfferRetry() {
        assertNull(OemUidRetry.offer(card, null, report()))
        assertNull(OemUidRetry.offer(card, "b", report()))
        assertNull(OemUidRetry.offer(SavedCard("a", "Test", card.uid, sak = 8), "a", report()))
        assertNull(OemUidRetry.offer(card, "a", report().apply { path = OemOperationReport.Path.ST_VENDOR_HCE }))
        assertNull(OemUidRetry.offer(card, "a", report().apply { androidStatus = 1 }))
        assertNull(OemUidRetry.offer(card, "a", report().apply { stage = "FAILED" }))
        assertNull(OemUidRetry.offer(card, "a", report().apply { uid = marker }))
    }

    @Test fun uncertainOrMatchingReadsNeverJustifyAWrite() {
        val current = report()
        val offer = OemUidRetry.offer(card, card.id, current)!!
        val invalid = listOf(null, probe(card.uid), probe(byteArrayOf(1)), probe(result = "FAILED"),
            probe(result = "PARTIAL_RESULT")) +
            listOf(0x30, 0x31, 0x32, 0x33, 0x58, 0x59, 0x85).map { probe(missing = it) }
        for (read in invalid) {
            assertNull(OemUidRetry.offer(card, "a", report(read)))
            assertFalse(offer.stillApplies(card, "a", current, read))
        }
    }

    @Test fun rejectMalformedFieldsButAllowEmptyHistoricalBytes() {
        val fields = probe().configuration.toMutableMap()
        fun read() = LegacyNfcDiagnostics.ProbeResult("", "", "", fields, probe().report)
        fields[0x59] = byteArrayOf()
        assertNotNull(OemUidRetry.offer(card, "a", report(read())))
        fields[0x32] = byteArrayOf()
        assertNull(OemUidRetry.offer(card, "a", report(read())))
    }

    @Test fun changingProfileAndIndistinguishableBaselineCannotAuthorizeWrite() {
        val current = report()
        val offer = OemUidRetry.offer(card, card.id, current)!!
        val second = probe()
        second.configuration.getValue(0x32)[0] = 8
        assertFalse(offer.stillApplies(card, card.id, current, second))
        assertTrue(OemUidRetry.validBaseline(probe().configuration, card.uid))
        assertFalse(OemUidRetry.validBaseline(probe(card.uid).configuration, card.uid))
        assertFalse(OemUidRetry.validBaseline(probe(missing = 0x59).configuration, card.uid))
    }

    @Test fun recheckRequiresSameActivationAndSameMismatch() {
        val current = report()
        val offer = OemUidRetry.offer(card, "a", current)!!
        assertTrue(offer.stillApplies(card, "a", current, probe()))
        assertFalse(offer.stillApplies(card, "a", report(), probe()))
        assertFalse(offer.stillApplies(card, "a", current, probe(byteArrayOf(1, 1, 1, 1))))
        assertFalse(offer.stillApplies(card, null, current, probe()))
        assertFalse(offer.stillApplies(SavedCard("a", "Test", marker), "a", current, probe()))
    }

    @Test fun keepAndroidRecordsOnlyTheUidComparisonAndRetainsItAfterStop() {
        val current = report().apply { androidReadbackStatus = "MISMATCH" }
        val offer = OemUidRetry.offer(card, card.id, current)!!
        val history = PhoneActivationEvidence.capture(null, null, current, null, true)!!
        assertTrue(offer.isCurrent(card, card.id, current))
        assertFalse(offer.isCurrent(card, null, current))
        assertFalse(offer.isCurrent(card, card.id, report()))
        assertFalse(offer.isCurrent(SavedCard("a", "Changed", marker), card.id, current))
        assertFalse(offer.isCurrent(SavedCard("a", "Manual", card.uid, sak = 8), card.id, current))
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        offer.recordRecheck(probe(card.uid), true)
        val summary = current.androidUidRecheck
        assertTrue(summary.matches(Regex("UID_MATCH \\(KEEP_ANDROID, [0-9]+ ms after first read\\)")))
        assertTrue(history.formatRetained(stop, null, true).contains("Android UID recheck: $summary"))
        assertTrue(history.formatRetained(stop, null, false).contains(summary))
        assertEquals("MISMATCH", current.androidReadbackStatus)
        assertArrayEquals(marker, current.androidReadback.configuration[0x33])
        assertNull(history.currentOemUidFinding(false, stop, probe().configuration))
        val text = NfcDiagnosticAssessment.format(true, true, true, true, false, stop, null,
            probe().report, null, false, history)
        assertTrue(text.contains("External reader: not verified"))
        assertTrue(text.contains("initial mismatch, UID recheck=$summary"))
    }

    @Test fun repeatedMismatchAndUnavailableRechecksDoNotImplyAReaderResult() {
        for ((second, expected) in listOf(
            probe() to "UNCHANGED_MISMATCH",
            probe(byteArrayOf(5, 6, 7, 8)) to "CHANGED_MISMATCH",
            probe(missing = 0x59) to "UNAVAILABLE",
            probe(result = "FAILED") to "UNAVAILABLE",
            null to "UNAVAILABLE"
        )) {
            val current = report()
            val offer = OemUidRetry.offer(card, card.id, current)!!
            offer.recordRecheck(second, false)
            assertTrue(current.androidUidRecheck.startsWith("$expected (BEFORE_RAW_RETRY, "))
            assertEquals(expected == "UNCHANGED_MISMATCH", offer.stillApplies(card, card.id, current, second))
        }
    }
}
