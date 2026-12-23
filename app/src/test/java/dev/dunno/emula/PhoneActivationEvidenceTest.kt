package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneActivationEvidenceTest {
    private val uid = byteArrayOf(0x04, 0x11, 0x22, 0x33)

    @Test
    fun stopKeepsActivationEvidenceInBothReportFormats() {
        val oem = androidActivation()
        val raw = RawOperationReport(RawOperationReport.Operation.ACTIVATE).apply {
            result = "LEGACY_PROFILE_VERIFIED"
        }
        val evidence = PhoneActivationEvidence.capture(null, null, oem, raw, true)!!
        val disable = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        val restore = RawOperationReport(RawOperationReport.Operation.DEACTIVATE)

        assertEquals("", evidence.formatRetained(oem, raw, true))
        for (detailed in listOf(false, true)) {
            val retained = evidence.formatRetained(disable, restore, detailed)
            assertTrue(retained.contains("MOST RECENT CARD ACTIVATION (OEM)"))
            assertTrue(retained.contains("MOST RECENT CARD ACTIVATION (RAW)"))
            assertTrue(retained.contains("LEGACY_PROFILE_VERIFIED"))
            assertFalse(retained.contains("DEACTIVATE"))
        }
    }

    @Test
    fun internalStopPreservesTheOemMismatchAlongsideTheRawRetryOrConsentRequest() {
        val previousOem = OemNfcController.getLastOperationReport()
        val previousRaw = LegacyNfcController.getLastOperationReport()
        try {
            for (retry in listOf(false, true)) {
                val attempt = PhoneActivationEvidence.Attempt()
                val activation = androidActivation().apply {
                    androidReadbackStatus = "MISMATCH"
                    notes.add("Immediate UID mismatch")
                }
                OemNfcController.recordOperation(activation)
                attempt.retainBeforeStop(activation)
                val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
                OemNfcController.recordOperation(stop)
                if (retry) LegacyNfcController.recordOperation(
                    RawOperationReport(RawOperationReport.Operation.ACTIVATE).apply { result = "UID_ONLY_VERIFIED" })

                val history = attempt.finish(retry)!!
                assertEquals(stop, OemNfcController.getLastOperationReport())
                assertEquals(activation, history.retainedOem(stop))
                assertNull(history.currentOemUidFinding(true, stop, mapOf(0x33 to uid)))
                for (detailed in listOf(false, true)) {
                    val retained = history.formatRetained(stop, null, detailed)
                    assertTrue(retained.contains("Immediate Android API readback: MISMATCH"))
                    if (detailed) assertTrue(retained.contains("Immediate UID mismatch"))
                    assertEquals(retry, retained.contains("UID_ONLY_VERIFIED"))
                }
                assertNull(PhoneActivationEvidence.Attempt().finish(false))
            }
        } finally {
            OemNfcController.recordOperation(previousOem)
            LegacyNfcController.recordOperation(previousRaw)
        }
    }

    @Test
    fun reportFromAnEarlierAttemptAndRestoreDoNotCountAsNewActivation() {
        val oldOem = androidActivation()
        val oldRaw = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
        val restore = RawOperationReport(RawOperationReport.Operation.STARTUP_PENDING_RESTORE)

        assertNull(PhoneActivationEvidence.capture(oldOem, oldRaw, oldOem, restore, false))
        val newOem = androidActivation()
        val evidence = PhoneActivationEvidence.capture(oldOem, oldRaw, newOem, oldRaw, true)!!
        assertEquals("OEM_UID_MATCH_READER_REQUIRED",
            evidence.currentOemUidFinding(true, newOem, mapOf(0x33 to uid)))
        assertFalse(evidence.formatRetained(null, null, true).contains("(RAW)"))
    }

    @Test
    fun comparesOnlyValidatedUidForTheCurrentCompletedAndroidActivation() {
        val oem = androidActivation()
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        val raw = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
        val evidence = PhoneActivationEvidence.capture(null, null, oem, null, true)!!

        assertEquals("OEM_UID_MATCH_READER_REQUIRED",
            evidence.currentOemUidFinding(true, oem, mapOf(0x33 to uid.copyOf())))
        assertEquals("OEM_UID_MISMATCH",
            evidence.currentOemUidFinding(true, oem, mapOf(0x33 to byteArrayOf(0x08, 0, 0, 0))))
        assertEquals("OEM_UID_READBACK_UNAVAILABLE",
            evidence.currentOemUidFinding(true, oem, mapOf(0x85 to byteArrayOf(1))))
        assertNull(evidence.currentOemUidFinding(false, oem, mapOf(0x33 to uid)))
        assertNull(evidence.currentOemUidFinding(true, stop, mapOf(0x33 to uid)))
        assertNull(PhoneActivationEvidence.capture(null, null, oem, raw, true)!!
            .currentOemUidFinding(true, oem, mapOf(0x33 to uid)))
        assertNull(PhoneActivationEvidence.capture(null, null, oem, null, false)!!
            .currentOemUidFinding(true, oem, mapOf(0x33 to uid)))
    }

    private fun androidActivation() = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
        path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
        stage = "COMPLETE"
        androidStatus = 0
        uid = this@PhoneActivationEvidenceTest.uid
    }
}
