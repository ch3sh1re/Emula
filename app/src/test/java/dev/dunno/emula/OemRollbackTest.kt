package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OemRollbackTest {
    private val recovery = InMemorySharedPreferences()
    private val cause = IllegalStateException("routing")
    private val report = OemOperationReport(OemOperationReport.Operation.ACTIVATE).apply {
        path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
        androidStatus = 0
        result = "SUCCESS"
    }

    private fun pending() = recovery.getBoolean("pending_deactivation", false)

    @Test
    fun failedDeactivationStaysPendingAfterTheRoutesAreRestored() {
        var routesRestored = false
        OemNfcController.rollBackActivation(recovery, report, cause,
            { throw IllegalStateException("rejected") }, { routesRestored = true })

        assertTrue(routesRestored)
        assertTrue(pending())
        assertEquals("FAILED", report.rollbackProfile)
        assertEquals("OK", report.rollbackRoutes)
        assertEquals(false, report.rollbackSucceeded)
        assertNull(report.result)
        assertEquals("rejected", cause.suppressed.single().message)
        assertEquals("OEM_RECOVERY_FAILED", NfcDiagnosticAssessment.assessOem(report, true).code)
    }

    @Test
    fun failedRouteRestorationDoesNotKeepADisabledProfilePending() {
        var savedBeforeAttempt = false
        OemNfcController.rollBackActivation(recovery, report, cause,
            { savedBeforeAttempt = pending() }, { throw IllegalStateException("commit") })

        assertTrue(savedBeforeAttempt)
        assertFalse(pending())
        assertEquals("OK", report.rollbackProfile)
        assertEquals("FAILED", report.rollbackRoutes)
        assertEquals(false, report.rollbackSucceeded)
        assertTrue(report.rollbackFailure.contains("commit"))
    }

    @Test
    fun bothRollbackFailuresAreReported() {
        OemNfcController.rollBackActivation(recovery, report, cause,
            { throw IllegalStateException("rejected") }, { throw IllegalStateException("commit") })

        assertTrue(pending())
        assertTrue(report.rollbackFailure.contains("rejected") && report.rollbackFailure.contains("commit"))
        assertEquals(2, cause.suppressed.size)
    }

    @Test
    fun aRolledBackSwitchEndsThePreviousCard() {
        recovery.edit().putBoolean("other_recovery", true).commit()
        assertFalse(report.endedAndroidProfile())
        OemNfcController.rollBackActivation(recovery, report, cause, {}, {})
        assertEquals(true, report.rollbackSucceeded)
        assertFalse(pending())
        assertTrue(recovery.getBoolean("other_recovery", false))
        assertTrue(report.endedAndroidProfile())
    }

    @Test
    fun stopEndsTheCardOnceTheServiceAcceptsItEvenIfRoutesFail() {
        val stop = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        stop.path = OemOperationReport.Path.ANDROID_OEM_EXTENSION
        for (status in listOf(null, 1, 2)) {
            stop.androidStatus = status
            assertFalse(stop.endedAndroidProfile())
        }
        stop.androidStatus = 0
        stop.failure = "route"
        assertTrue(stop.endedAndroidProfile())
    }
}
