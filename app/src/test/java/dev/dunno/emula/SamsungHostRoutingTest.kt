package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungHostRoutingTest {
    companion object {
        private const val FINGERPRINT =
            "samsung/e2quew/e2q:16/BP2A.250605.031.A3/S926U1UES4CZA1:user/release-keys"
        private val UNIDENTIFIED = listOf(null, "", "   ", "unknown", "UNKNOWN", " unknown ")
    }

    private class FakeGateway(var routes: SamsungHostRouting.Routes) : SamsungHostRouting.Gateway {
        var writes = 0
        var commits = 0
        var commitStatus = SamsungHostRouting.COMMIT_STATUS_OK
        var writeReportsCommit = false
        var failWriteAfterStaging = false
        var failRestoreReadback = false

        override fun readRoutes(): SamsungHostRouting.Routes = routes

        override fun writeRoutes(protocol: Int, technology: Int, emptyAid: Int, systemCode: Int) {
            writes++
            if (!failRestoreReadback) {
                routes = SamsungHostRouting.Routes(emptyAid, protocol, technology)
            }
            // The service updates its own fields before it learns whether the commit worked.
            require(!failWriteAfterStaging) { "onRoutingOverridedOrRecovered() failed" }
        }

        override fun commitRouting(): Int {
            commits++
            return commitStatus
        }

        override fun writeReportsCommit(): Boolean = writeReportsCommit
    }

    private class MemoryStore : SamsungHostRouting.Store {
        var pending = false
        var saved: SamsungHostRouting.SavedRecord? = null

        override fun isPending(): Boolean = pending

        override fun loadRecord(): SamsungHostRouting.SavedRecord? = if (pending) saved else null

        override fun saveBaseline(routes: SamsungHostRouting.Routes, fingerprint: String) {
            pending = true
            saved = SamsungHostRouting.SavedRecord(
                fingerprint, routes.defaultRoute, routes.isoDepRoute, routes.offHostRoute
            )
        }

        override fun clear() {
            pending = false
            saved = null
        }
    }

    @Test
    fun targetsSamsungPhonesOnAndroid16Plus() {
        assertTrue(SamsungHostRouting.targets(36, "samsung", false))
        assertTrue(SamsungHostRouting.targets(37, "Samsung", false))
        assertFalse(SamsungHostRouting.targets(35, "samsung", false))
        assertFalse(SamsungHostRouting.targets(36, "samsung", true))
        for (otherManufacturer in listOf("Google", "OnePlus", "", null)) {
            assertFalse(SamsungHostRouting.targets(36, otherManufacturer, false))
        }
    }

    @Test
    fun activatesAndRestoresWithOemOperationReport() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
        val store = MemoryStore()
        val activateReport = OemOperationReport(OemOperationReport.Operation.ACTIVATE)

        SamsungHostRouting.activate(gateway, store, FINGERPRINT, activateReport)
        assertTrue(store.isPending())
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)

        val restoreReport = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        restoreReport.result = "SUCCESS"
        SamsungHostRouting.restore(gateway, store, FINGERPRINT, restoreReport) { null }
        assertFalse(store.isPending())
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
        assertEquals("SUCCESS", restoreReport.result)
    }

    @Test
    fun activatesDhAndRestoresSavedEseBaseline() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
        val store = MemoryStore()
        val report = RawOperationReport(RawOperationReport.Operation.ACTIVATE)

        SamsungHostRouting.activate(gateway, store, FINGERPRINT, report)

        assertTrue(store.isPending())
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), store.saved?.toRoutes())
        assertEquals(FINGERPRINT, store.saved?.fingerprint)
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)
        assertEquals(1, gateway.writes)
        assertEquals(1, gateway.commits)

        // Switching to a second card while DH is active must preserve the original eSE baseline.
        SamsungHostRouting.activate(gateway, store, FINGERPRINT, report)
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), store.saved?.toRoutes())
        assertEquals(1, gateway.writes)

        val stopReport = RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
        SamsungHostRouting.restore(gateway, store, FINGERPRINT, stopReport) {}
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
        assertFalse(store.isPending())
        assertNull(store.saved)
    }

    @Test
    fun failsActivationWhenCommitReturnsNonZero() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1)).apply {
            commitStatus = 3
        }
        val store = MemoryStore()

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.activate(
                gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.ACTIVATE)
            )
        }
        assertTrue(store.isPending())
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), store.saved?.toRoutes())
        assertEquals(1, gateway.writes)
        assertEquals(1, gateway.commits)
    }

    @Test
    fun onlyOneUi85AndLaterReportTheCommitThroughTheWrite() {
        for (platform in listOf(0, 160000, 170000)) {
            assertFalse(SamsungHostRouting.writeReportsCommit(platform))
        }
        for (platform in listOf(170500, 180000)) {
            assertTrue(SamsungHostRouting.writeReportsCommit(platform))
        }
    }

    @Test
    fun usesTheWriteAsCommitEvidenceWithoutAnotherForcedCommit() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1)).apply {
            writeReportsCommit = true
            commitStatus = 1
        }
        val store = MemoryStore()

        SamsungHostRouting.activate(
            gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.ACTIVATE)
        )
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)

        SamsungHostRouting.restore(
            gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
        ) {}
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
        assertFalse(store.isPending())
        assertEquals(2, gateway.writes)
        assertEquals(0, gateway.commits)
    }

    @Test
    fun statusOneKeepsRecoveryPendingWhenTheWriteDoesNotReportTheCommit() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1)).apply { commitStatus = 1 }
        val store = MemoryStore()
        val activation = RawOperationReport(RawOperationReport.Operation.ACTIVATE)
        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.activate(gateway, store, FINGERPRINT, activation)
        }
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)

        val stop = RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
        repeat(2) {
            assertThrows(IllegalStateException::class.java) {
                SamsungHostRouting.restore(gateway, store, FINGERPRINT, stop) {}
            }
            assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
            assertTrue(store.isPending())
        }
        assertFalse((activation.notes + stop.notes).any { it.contains("confirmed") })
    }

    @Test
    fun matchingReadbackAfterARejectedWriteNeedsAnotherWrite() {
        val baseline = SamsungHostRouting.Routes(1, 1, 1)
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0)).apply {
            writeReportsCommit = true
            failWriteAfterStaging = true
        }
        val store = MemoryStore().apply { saveBaseline(baseline, FINGERPRINT) }
        fun restore() = SamsungHostRouting.restore(
            gateway, store, FINGERPRINT, null as RawOperationReport?
        ) {}

        assertThrows(IllegalArgumentException::class.java) { restore() }
        assertEquals(baseline, gateway.routes)
        assertThrows(IllegalArgumentException::class.java) { restore() }
        assertTrue(store.isPending())
        gateway.failWriteAfterStaging = false
        restore()
        assertFalse(store.isPending())
        assertEquals(3, gateway.writes)
    }

    @Test
    fun verifiedStopIsReportedAsACompletedDeactivation() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0))
        val store = MemoryStore().apply { saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT) }
        val report = OemOperationReport(OemOperationReport.Operation.DEACTIVATE)
        report.path = OemOperationReport.Path.ANDROID_OEM_EXTENSION

        SamsungHostRouting.restore(gateway, store, FINGERPRINT, report) {
            report.androidStatus = 0
            report.result = "SUCCESS"
            report.stage = "COMPLETE"
        }

        assertEquals("COMPLETE", report.stage)
        assertEquals("OEM_DEACTIVATION_ACCEPTED", NfcDiagnosticAssessment.assessOem(report, true).code)
    }
    @Test
    fun failsVerifyAfterResumeWhenCommitReturnsNonZero() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1)).apply {
            commitStatus = 3
        }

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.verifyAfterResume(
                gateway, RawOperationReport(RawOperationReport.Operation.ACTIVATE)
            )
        }
        assertEquals(1, gateway.writes)
        assertEquals(1, gateway.commits)
    }

    @Test
    fun keepsRecoveryPendingWhenRestoreCommitFailsEvenIfReadbackMatches() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0)).apply {
            commitStatus = 3
        }
        val store = MemoryStore().apply {
            saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT)
        }

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.restore(
                gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
            ) {}
        }
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
        assertEquals(1, gateway.writes)
        assertEquals(1, gateway.commits)
        assertTrue(store.isPending())
        assertNotNull(store.saved)
    }

    @Test
    fun retryAfterRestartRequiresAConfirmedCommitBeforeClearingRecovery() {
        val prefs = InMemorySharedPreferences()
        val baseline = SamsungHostRouting.Routes(1, 1, 1)
        SamsungHostRouting.PrefsStore(prefs).saveBaseline(baseline, FINGERPRINT)
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0)).apply { commitStatus = 3 }

        fun restore() = SamsungHostRouting.restore(
            gateway, SamsungHostRouting.PrefsStore(prefs), FINGERPRINT, null as RawOperationReport?
        ) {}

        assertThrows(IllegalStateException::class.java) { restore() }
        assertEquals(baseline, gateway.routes)
        assertThrows(IllegalStateException::class.java) { restore() }
        assertTrue(SamsungHostRouting.PrefsStore(prefs).isPending())
        gateway.commitStatus = SamsungHostRouting.COMMIT_STATUS_OK
        restore()
        restore()
        assertFalse(SamsungHostRouting.PrefsStore(prefs).isPending())
        assertEquals(3, gateway.writes)
        assertEquals(3, gateway.commits)
    }

    @Test
    fun incompleteStopKeepsRecoveryAndDoesNotReportControllerSuccessAsOverallSuccess() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0)).apply { commitStatus = 3 }
        val store = MemoryStore().apply { saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT) }
        val report = RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.restore(gateway, store, FINGERPRINT, report) {
                report.result = "ORIGINAL_CONFIG_RESTORED"
            }
        }
        assertNull(report.result)
        assertTrue(store.isPending())
    }

    @Test
    fun retainsBaselineWhenRestoreVerificationDiffers() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0)).apply {
            failRestoreReadback = true
        }
        val store = MemoryStore().apply {
            saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT)
        }

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.restore(
                gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
            ) {}
        }
        assertTrue(store.isPending())
        assertNotNull(store.saved)
    }

    @Test
    fun clearsStaleFirmwareRecordWithoutWritingWhenRoutesAlreadyMatchBaseline() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
        val store = MemoryStore().apply {
            saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT)
        }
        val report = RawOperationReport(RawOperationReport.Operation.STARTUP_PENDING_RESTORE)
        var controllerRan = false

        SamsungHostRouting.restore(gateway, store, "$FINGERPRINT-ota", report) {
            controllerRan = true
        }

        assertTrue(controllerRan)
        assertEquals(0, gateway.writes)
        assertEquals(0, gateway.commits)
        assertFalse(store.isPending())
        assertNull(store.saved)
    }

    @Test
    fun keepsStaleFirmwareRecordWhenRoutesChangeDuringControllerRestore() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
        val store = MemoryStore().apply {
            saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT)
        }
        val report = OemOperationReport(OemOperationReport.Operation.STARTUP_RESTORE)

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.restore(gateway, store, "$FINGERPRINT-ota", report) {
                gateway.routes = SamsungHostRouting.Routes(0, 1, 1)
                report.result = "SUCCESS"
                report.stage = "COMPLETE"
            }
        }

        assertTrue(store.isPending())
        assertNull(report.result)
        assertEquals("VERIFY_SAMSUNG_ROUTES", report.stage)
        assertEquals(0, gateway.writes)
        assertEquals(0, gateway.commits)
    }

    @Test
    fun refusesToSaveOrSwitchRoutesWithoutAFirmwareIdentity() {
        for (fingerprint in UNIDENTIFIED) {
            val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
            val prefs = InMemorySharedPreferences()
            val store = SamsungHostRouting.PrefsStore(prefs)
            assertThrows("[$fingerprint]", IllegalStateException::class.java) {
                SamsungHostRouting.activate(gateway, store, fingerprint, null as OemOperationReport?)
            }
            assertTrue(prefs.all.isEmpty())
            assertEquals(0, gateway.writes)
            assertEquals(0, gateway.commits)
        }
    }

    @Test
    fun rejectsAnExistingBaselineEvenWhenUnidentifiedFingerprintsMatch() {
        for (fingerprint in UNIDENTIFIED) {
            val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
            val prefs = InMemorySharedPreferences()
            val store = SamsungHostRouting.PrefsStore(prefs)
            store.saveBaseline(gateway.routes, FINGERPRINT)
            // Simulate a record persisted by an older build.
            prefs.edit().putString("fingerprint", fingerprint).commit()
            val original = prefs.all.toMap()
            assertThrows("[$fingerprint]", IllegalStateException::class.java) {
                SamsungHostRouting.activate(gateway, store, fingerprint, null as OemOperationReport?)
            }
            assertEquals(original, prefs.all)
            assertEquals(0, gateway.writes)
            assertEquals(0, gateway.commits)
        }
    }

    @Test
    fun keepsRecoveryPendingIfEitherFirmwareIsUnidentified() {
        val baseline = SamsungHostRouting.Routes(1, 1, 1)
        val pairs = UNIDENTIFIED.flatMap { listOf(it to FINGERPRINT, FINGERPRINT to it, it to it) } +
            listOf(null to "unknown", "" to " ")
        for ((saved, current) in pairs) {
            val gateway = FakeGateway(baseline)
            val store = MemoryStore().apply {
                pending = true
                this.saved = SamsungHostRouting.SavedRecord(saved, 1, 1, 1)
            }
            assertThrows("$saved -> $current", IllegalStateException::class.java) {
                SamsungHostRouting.restore(gateway, store, current, null as RawOperationReport?) {
                    throw AssertionError("Controller restore ran for $saved -> $current")
                }
            }
            assertTrue("$saved -> $current", store.isPending())
            assertEquals(baseline, store.saved?.toRoutes())
            assertEquals(saved, store.saved?.fingerprint)
            assertEquals(0, gateway.writes)
            assertEquals(0, gateway.commits)
        }
    }

    @Test
    fun skipsWriteAndKeepsRecordWhenSavedFingerprintDiffers() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0))
        val store = MemoryStore().apply {
            saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT)
        }

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.restore(
                gateway, store, "$FINGERPRINT-ota",
                RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
            ) { throw AssertionError("Raw restore ran with a stale firmware record") }
        }
        assertEquals(0, gateway.writes)
        assertEquals(0, gateway.commits)
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)
        assertTrue(store.isPending())
        assertNotNull(store.saved)
    }

    @Test
    fun skipsWriteAndKeepsRecordWhenAnySavedRouteIsMissing() {
        val missingKeys = listOf("default_route", "isodep_route", "offhost_route")
        for (missingKey in missingKeys) {
            val prefs = InMemorySharedPreferences()
            val store = SamsungHostRouting.PrefsStore(prefs)
            store.saveBaseline(SamsungHostRouting.Routes(1, 1, 1), FINGERPRINT)
            prefs.edit().remove(missingKey).commit()

            val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0))
            assertThrows(IllegalStateException::class.java) {
                SamsungHostRouting.restore(
                    gateway, store, FINGERPRINT,
                    RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
                ) { throw AssertionError("Raw restore ran without the saved $missingKey") }
            }
            assertEquals("write should be skipped when $missingKey is missing", 0, gateway.writes)
            assertEquals("commit should be skipped when $missingKey is missing", 0, gateway.commits)
            assertTrue("record should remain pending when $missingKey is missing", store.isPending())
        }
    }
}
