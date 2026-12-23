package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class OnePlusListenTest {
    private val ui = NfcUiContext<String>()
    private val calls = mutableListOf<String>()
    private var failRequest = false
    private var failReset = false
    private val trial = OnePlusListen(object : OnePlusListen.Port<String> {
        override fun request(owner: String?) {
            calls += "request $owner"
            if (failRequest) throw SecurityException("unavailable")
        }
        override fun reset(owner: String?) {
            calls += "reset $owner"
            if (failReset) throw IllegalStateException("adapter off")
        }
    })

    private fun activation() = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
        path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
        uid = byteArrayOf(0x45, 0x4D, 0x55, 0x4C)
        androidStatus = 0
        androidReadbackStatus = "MATCH"
        stage = "COMPLETE"
        result = "SUCCESS"
    }

    private fun foreground(name: String) {
        ui.attach(name)
        ui.resume(name)
        ui.focus(name, true)
    }

    @Test fun requiresTheReviewedHardwareAndAndroidVersion() {
        fun matches(sdk: Int = 37, brand: String = "OnePlus", model: String = "CPH2747",
                    device: String = "OP611FL1") =
            OnePlusVendorNfcController.reviewedAndroidPhone(sdk, brand, model, device)
        assertTrue(matches())
        assertTrue(matches(brand = "ONEPLUS", model = "cph2747", device = "op611fl1"))
        assertFalse(matches(sdk = 36))
        assertFalse(matches(brand = "other"))
        assertFalse(matches(model = "CPH2745"))
        assertFalse(matches(device = "OP6131L1"))
    }

    @Test fun requiresTheCurrentCompletedMatchingAndroidActivationWithoutRawFallback() {
        val op = activation()
        val raw = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
        val current = PhoneActivationEvidence.capture(null, null, op, null, true)!!
        assertSame(op, current.matchedAndroid(true, op))
        assertNull(current.matchedAndroid(false, op))
        assertNull(current.matchedAndroid(true, activation()))
        assertNull(current.matchedAndroid(true, OemOperationReport(OemOperationReport.Operation.DEACTIVATE)))
        assertNull(PhoneActivationEvidence.capture(null, null, op, raw, true)!!.matchedAndroid(true, op))
        assertNull(PhoneActivationEvidence.capture(null, null, null, raw, true)!!.matchedAndroid(true, op))
        assertNull(PhoneActivationEvidence.capture(null, null, op, null, false)!!.matchedAndroid(true, op))
        for (status in listOf(null, "UNAVAILABLE", "INCOMPLETE", "MISMATCH")) {
            op.androidReadbackStatus = status
            assertNull(current.matchedAndroid(true, op))
        }
        op.androidReadbackStatus = "MATCH"
        op.androidStatus = 1
        assertNull(current.matchedAndroid(true, op))
        op.androidStatus = 0
        op.path = OemOperationReport.Path.ONEPLUS_VENDOR_HCE
        assertNull(current.matchedAndroid(true, op))
    }

    private fun evidence(op: OemOperationReport = activation()) =
        PhoneActivationEvidence.capture(null, null, op, null, true)!!

    @Test fun backgroundActivationSurvivesAttachUntilFocusThenHandsOffBetweenOwners() {
        val op = activation()
        val current = evidence(op)
        trial.update(ui, current)
        ui.attach("a")
        ui.resume("a")
        trial.update(ui, current)
        assertEquals(listOf("request null"), calls)
        ui.focus("a", true)
        trial.update(ui, current)
        ui.focus("a", false)
        trial.update(ui, current)
        ui.focus("a", true)
        trial.update(ui, current)
        assertEquals(listOf("request null", "reset null", "request a"), calls)
        assertTrue(op.formatDetailed().contains("Foreground NFC-A listen trial: REQUESTED (reader unverified)"))
        ui.pause("a")
        trial.releaseActivity()
        trial.update(ui, current)
        ui.detach("a")
        trial.update(ui, current)
        trial.update(ui, null)
        trial.release()
        assertEquals(listOf("reset a", "request null", "reset null"), calls.drop(3))
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        val retained = current.formatRetained(stop, null, false)
        assertTrue(retained.contains("Background NFC-A listen trial: REQUESTED (reader unverified) / RESET_REQUESTED"))
        assertFalse(stop.formatDetailed().contains("NFC-A listen trial"))
    }

    @Test fun rawNeedsTheCurrentCompletedVerifiedUidOnlyActivation() {
        val raw = RawOperationReport(RawOperationReport.Operation.ACTIVATE).apply {
            candidate = RawOperationReport.Candidate.UID_ONLY
            stage = "COMPLETE"
            result = "UID_ONLY_VERIFIED"
            uidAfterSet = byteArrayOf(1, 2, 3, 4)
            uidAfterResume = uidAfterSet.clone()
        }
        val current = PhoneActivationEvidence.capture(null, null, null, raw, true)!!
        assertTrue(current.canListen(true, null, raw))
        assertFalse(current.canListen(false, null, raw))
        assertFalse(current.canListen(true, null, RawOperationReport(RawOperationReport.Operation.DEACTIVATE)))
        assertFalse(PhoneActivationEvidence.capture(null, null, null, raw, false)!!.canListen(true, null, raw))
        val op = activation()
        assertFalse(PhoneActivationEvidence.capture(null, null, op, raw, true)!!.canListen(true, op, raw))
        foreground("a")
        trial.update(ui, current)
        ui.pause("a")
        trial.update(ui, current)
        trial.release()
        assertEquals(listOf("request a", "reset a", "request null", "reset null"), calls)
        assertTrue(raw.formatDetailed().contains("Background NFC-A listen trial: REQUESTED"))
        assertTrue(raw.formatForDisplay().contains("Foreground NFC-A listen trial: REQUESTED"))
        raw.uidAfterResume = byteArrayOf(8, 0, 0, 0)
        assertFalse(current.canListen(true, null, raw))
        raw.uidAfterResume = raw.uidAfterSet
        raw.candidate = RawOperationReport.Candidate.LEGACY_PROFILE
        assertFalse(current.canListen(true, null, raw))
        raw.candidate = RawOperationReport.Candidate.UID_ONLY
        raw.stage = "FAILED"
        assertFalse(current.canListen(true, null, raw))
    }

    @Test fun deniedBackgroundRequestIsNeverResetOrRetriedButScreenStillWorks() {
        val op = activation()
        val current = evidence(op)
        failRequest = true
        trial.update(ui, current)
        trial.update(ui, current)
        trial.release()
        failRequest = false
        foreground("a")
        trial.update(ui, current)
        ui.pause("a")
        trial.releaseActivity()
        trial.update(ui, current)
        assertEquals(listOf("request null", "request a", "reset a"), calls)
        assertEquals("REQUEST_FAILED SecurityException", op.backgroundListenStatus)
        assertTrue(op.foregroundListenStatus.contains("RESET_REQUESTED"))
        trial.update(ui, evidence())
        trial.adapterOff()
        trial.release()
        assertEquals("request null", calls.last())
        assertEquals(4, calls.size)
    }

    @Test fun aNewScreenOrActivationReleasesThePreviousOwner() {
        val first = evidence()
        foreground("old")
        trial.update(ui, first)
        foreground("new")
        trial.update(ui, first)
        ui.pause("old")
        ui.detach("old")
        trial.update(ui, first)
        val second = evidence()
        trial.update(ui, second)
        ui.detach("new")
        trial.update(ui, second)
        assertEquals(listOf("request old", "reset old", "request new", "reset new",
            "request new", "reset new", "request null"), calls)
    }

    @Test fun failedRequestIsCleanedUpOnceAndDoesNotMaskTheServiceResult() {
        foreground("a")
        val op = activation()
        val current = evidence(op)
        failRequest = true
        failReset = true
        trial.update(ui, current)
        trial.update(ui, current)
        trial.release()
        assertEquals(listOf("request a", "reset a"), calls)
        assertEquals("REQUEST_FAILED SecurityException / RESET_FAILED IllegalStateException",
            op.foregroundListenStatus)
        assertEquals("SUCCESS", op.result)
        assertEquals("MATCH", op.androidReadbackStatus)
        assertNull(op.failure)
        failRequest = false
        failReset = false
        trial.update(ui, evidence())
        trial.release()
        assertEquals(listOf("request a", "reset a", "request a", "reset a"), calls)
    }
}
