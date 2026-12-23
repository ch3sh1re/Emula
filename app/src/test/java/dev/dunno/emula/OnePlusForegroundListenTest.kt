package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class OnePlusForegroundListenTest {
    private val ui = NfcUiContext<String>()
    private val calls = mutableListOf<String>()
    private var failRequest = false
    private var failReset = false
    private val trial = OnePlusForegroundListen(object : OnePlusForegroundListen.Port<String> {
        override fun request(owner: String) {
            calls += "request $owner"
            if (failRequest) throw SecurityException("unavailable")
        }
        override fun reset(owner: String) {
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

    @Test fun noBackgroundRequestAndNoReplayForDialogOrDiagnostics() {
        val op = activation()
        trial.update(ui, op)
        ui.attach("a")
        ui.resume("a")
        trial.update(ui, op)
        assertTrue(calls.isEmpty())
        ui.focus("a", true)
        trial.update(ui, op)
        ui.focus("a", false)
        trial.update(ui, op)
        ui.focus("a", true)
        trial.update(ui, op)
        assertEquals(listOf("request a"), calls)
        assertTrue(op.formatDetailed().contains("Foreground NFC-A listen trial: REQUESTED (reader unverified)"))
        ui.pause("a")
        trial.update(ui, op)
        trial.release()
        assertEquals(listOf("request a", "reset a"), calls)
        ui.resume("a")
        ui.focus("a", true)
        trial.update(ui, op)
        trial.update(ui, null)
        assertEquals(listOf("request a", "reset a", "request a", "reset a"), calls)
        val evidence = PhoneActivationEvidence.capture(null, null, op, null, true)!!
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        assertTrue(evidence.formatRetained(stop, null, false).contains("RESET_REQUESTED"))
        assertFalse(stop.formatDetailed().contains("Foreground NFC-A listen trial"))
    }

    @Test fun aNewScreenOrActivationReleasesThePreviousOwner() {
        val first = activation()
        foreground("old")
        trial.update(ui, first)
        foreground("new")
        trial.update(ui, first)
        ui.pause("old")
        ui.detach("old")
        trial.update(ui, first)
        val second = activation()
        trial.update(ui, second)
        ui.detach("new")
        trial.update(ui, second)
        assertEquals(listOf("request old", "reset old", "request new", "reset new",
            "request new", "reset new"), calls)
    }

    @Test fun failedRequestIsCleanedUpOnceAndDoesNotMaskTheServiceResult() {
        foreground("a")
        val op = activation()
        failRequest = true
        failReset = true
        trial.update(ui, op)
        trial.update(ui, op)
        trial.release()
        assertEquals(listOf("request a", "reset a"), calls)
        assertEquals("REQUEST_FAILED SecurityException / RESET_FAILED IllegalStateException",
            op.foregroundListenStatus)
        assertEquals("SUCCESS", op.result)
        assertEquals("MATCH", op.androidReadbackStatus)
        assertNull(op.failure)
        failRequest = false
        failReset = false
        trial.update(ui, activation())
        trial.release()
        assertEquals(listOf("request a", "reset a", "request a", "reset a"), calls)
    }
}
