package dev.dunno.emula

import android.content.SharedPreferences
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
    }

    private class FakeGateway(var routes: SamsungHostRouting.Routes) : SamsungHostRouting.Gateway {
        var writes = 0
        var commits = 0
        var commitStatus = SamsungHostRouting.COMMIT_STATUS_OK
        val queuedStatuses = ArrayDeque<Int>()
        var failRestoreReadback = false

        override fun readRoutes(): SamsungHostRouting.Routes = routes

        override fun writeRoutes(protocol: Int, technology: Int, emptyAid: Int, systemCode: Int) {
            writes++
            if (!failRestoreReadback) {
                routes = SamsungHostRouting.Routes(emptyAid, protocol, technology)
            }
        }

        override fun commitRouting(): Int {
            commits++
            return queuedStatuses.removeFirstOrNull() ?: commitStatus
        }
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

    private class InMemorySharedPreferences : SharedPreferences {
        val values = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String?, defValue: String?): String? =
            (values[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            defValues
        override fun getInt(key: String?, defValue: Int): Int =
            (values[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long =
            (values[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            (values[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (values[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {}
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private var clearAll = false
            private val updates = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()

            override fun putString(key: String?, value: String?) = apply {
                if (key != null) updates[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply {
                if (key != null) updates[key] = value
            }
            override fun putLong(key: String?, value: Long) = apply {
                if (key != null) updates[key] = value
            }
            override fun putFloat(key: String?, value: Float) = apply {
                if (key != null) updates[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean) = apply {
                if (key != null) updates[key] = value
            }
            override fun remove(key: String?) = apply {
                if (key != null) removals.add(key)
            }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) values.clear()
                removals.forEach { values.remove(it) }
                values.putAll(updates)
                return true
            }
            override fun apply() {
                commit()
            }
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
    fun acceptsUnattributedCommitStatusFromSynchronousRoutingService() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1)).apply {
            commitStatus = SamsungHostRouting.COMMIT_STATUS_UNATTRIBUTED
        }
        val store = MemoryStore()

        SamsungHostRouting.activate(
            gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.ACTIVATE)
        )
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)
        assertEquals(2, gateway.commits)

        SamsungHostRouting.restore(
            gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
        ) {}
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
        assertFalse(store.isPending())
        assertEquals(4, gateway.commits)
    }

    @Test
    fun keepsFailureWhenIdleCommitAfterStatusOneReportsAnotherError() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1)).apply {
            queuedStatuses.addAll(listOf(SamsungHostRouting.COMMIT_STATUS_UNATTRIBUTED, 3))
        }
        val store = MemoryStore()

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.activate(
                gateway, store, FINGERPRINT, RawOperationReport(RawOperationReport.Operation.ACTIVATE)
            )
        }
        assertTrue(store.isPending())
        assertEquals(2, gateway.commits)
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
        assertEquals(1, gateway.writes)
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
