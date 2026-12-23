package dev.dunno.emula

import android.content.SharedPreferences
import dev.dunno.emula.RawOperationReport.Operation
import org.junit.Assert.*
import org.junit.Test

class AristotleUidRecoveryTest {
    private val prefs = InMemorySharedPreferences()
    private val retry = UidRetrySession(byteArrayOf(1, 2, 3, 4))
    private val original = linkedMapOf(
        0x30 to byteArrayOf(6), 0x31 to byteArrayOf(12), 0x32 to byteArrayOf(32),
        0x33 to byteArrayOf(4, 5, 6, 7), 0x58 to byteArrayOf(0x40), 0x59 to byteArrayOf(),
        0x85 to byteArrayOf(1)
    )
    private val idle = original + mapOf(0x30 to byteArrayOf(4), 0x31 to byteArrayOf(0),
        0x33 to byteArrayOf(8, 0, 0, 0), 0x58 to byteArrayOf(0x41))
    private var boot = 20
    private var reads = 0
    private var first = idle
    private var second = idle
    private var report = RawOperationReport(Operation.STARTUP_PENDING_RESTORE)
    private val polling = object : LegacyNfcController.PollingControl("test") {
        override fun pause() = fail("unexpected pause")
        override fun resume() = fail("unexpected resume")
    }

    init {
        val edit = prefs.edit().putBoolean("pending_restore", true).putBoolean("pending_unverified", true)
            .putBoolean("uid_only_session", true).putString("catalog_snapshot_firmware", "build")
            .putString("original_configuration", RawNciCodec.encodeConfiguration(original))
        UidRetrySession.store(edit, retry)
        edit.commit()
    }

    private fun runCheck(op: Operation = Operation.STARTUP_PENDING_RESTORE,
            storage: SharedPreferences = prefs, firmware: String = "build") {
        reads = 0
        report = RawOperationReport(op)
        val check = AristotleUidRecovery(storage, firmware, retry, original) { boot }
        val io = object : LegacyNfcController.ConfigurationIo {
            override fun readConfiguration(ids: IntArray, r: RawOperationReport, operation: Operation,
                    c: RawOperationReport.Candidate, stage: String): Map<Int, ByteArray> {
                assertEquals(original.keys, ids.toSet())
                return if (++reads == 1) first else second
            }
            override fun setConfig(bytes: ByteArray, r: RawOperationReport, operation: Operation,
                    c: RawOperationReport.Candidate, stage: String) = fail("unexpected write")
        }
        val guard = LegacyNfcController.UidRetryGuard(io, original, retry.target, false, {}, true, check)
        LegacyNfcController.restoreUidSnapshot(guard, polling, report, original, {}, true)
        assertTrue(check.archived())
    }

    private fun pending() {
        assertEquals(retry.id, UidRetrySession.pendingId(prefs))
        assertArrayEquals(retry.target, UidRetrySession.load(prefs)!!.target)
        assertEquals(RawNciCodec.encodeConfiguration(original), prefs.getString("original_configuration", null))
        assertNull(report.pauseSucceeded)
        assertNull(report.resumeSucceeded)
    }

    private fun checkpoint() {
        assertThrows(IllegalStateException::class.java) { runCheck() }
        assertEquals("RESTART_REQUIRED", report.result)
        assertEquals("RAW_RESTART_REQUIRED", NfcDiagnosticAssessment.assessRaw(report).code)
        assertEquals(2, reads)
        pending()
    }

    @Test fun requiresLaterBootAndTwoStableReadsPerBootAndKeepsPrivateArchive() {
        checkpoint()
        assertThrows(IllegalStateException::class.java) { runCheck() }
        assertEquals(1, reads)
        assertEquals("RESTART_REQUIRED", report.result)
        pending()
        boot++
        first = idle + (0x58 to byteArrayOf(0x40))
        second = first
        runCheck()
        assertEquals(2, reads)
        assertEquals("STALE_UID_RECORD_ARCHIVED_AFTER_RESTART", report.result)
        assertEquals("RAW_OLD_RECORD_ARCHIVED", NfcDiagnosticAssessment.assessRaw(report).code)
        assertNull(UidRetrySession.pendingId(prefs))
        assertNull(UidRetrySession.load(prefs))
        assertFalse(prefs.getBoolean("pending_restore", true))
        assertFalse(prefs.contains("original_configuration"))
        val archive = prefs.getString("aristotle_archived_uid_record", "")!!
        assertTrue(archive.contains(retry.id))
        assertTrue(archive.contains(RawNciCodec.encodeConfiguration(original)))
        assertFalse(report.formatDetailed().contains(retry.id))
        assertFalse(report.formatDetailed().contains("04 05 06 07"))
    }

    @Test fun neitherUnknownCounterNorChangedJournalCanReleaseRecovery() {
        checkpoint()
        for (invalid in listOf(-1, 19)) {
            boot = invalid
            assertThrows(IllegalStateException::class.java) { runCheck() }
            assertEquals("RESTART_UNVERIFIED", report.result)
            pending()
        }
        boot = 21
        assertThrows(IllegalStateException::class.java) { runCheck(firmware = "other") }
        pending()
        prefs.edit().putString("aristotle_idle_record", "different").commit()
        assertThrows(IllegalStateException::class.java) { runCheck() }
        assertEquals("RESTART_UNVERIFIED", report.result)
        pending()
    }

    @Test fun neverRetireOnStopRollbackAnotherUidOrPartialIdleMatch() {
        for (op in listOf(Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE, Operation.DEACTIVATE)) {
            assertThrows(IllegalStateException::class.java) { runCheck(op) }
            assertEquals("UID_RETRY_CONFIG_CHANGED", report.result)
        }
        for ((key, bytes) in idle) {
            first = idle + (key to (if (bytes.isEmpty()) byteArrayOf(1) else ByteArray(bytes.size) { 2 }))
            assertThrows(IllegalStateException::class.java) { runCheck() }
            assertEquals("UID_RETRY_CONFIG_CHANGED", report.result)
            assertFalse(prefs.contains("aristotle_idle_boot"))
            pending()
        }
        first = idle + (0x33 to retry.target)
        assertThrows(IllegalStateException::class.java) { runCheck() }
        assertFalse(prefs.contains("aristotle_idle_boot"))
        pending()
    }

    @Test fun changingAndIncompleteSecondReadsBlockBothBeforeAndAfterRestart() {
        second = idle - 0x59
        assertThrows(IllegalStateException::class.java) { runCheck() }
        assertFalse(prefs.contains("aristotle_idle_boot"))
        second = idle
        checkpoint()
        boot++
        for (other in listOf(idle - 0x33, idle + (0x33 to retry.target), idle + (0x58 to byteArrayOf(0x40)))) {
            second = other
            assertThrows(IllegalStateException::class.java) { runCheck() }
            assertEquals("IDLE_PROFILE_UNVERIFIED", report.result)
            pending()
        }
    }

    @Test fun failedCommitsKeepLiveRecordEvenWhenPreferencesMutateInMemory() {
        val failing = object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                val edit = prefs.edit()
                return object : SharedPreferences.Editor by edit {
                    override fun putString(k: String?, value: String?) = apply { edit.putString(k, value) }
                    override fun putInt(k: String?, value: Int) = apply { edit.putInt(k, value) }
                    override fun putBoolean(k: String?, value: Boolean) = apply { edit.putBoolean(k, value) }
                    override fun remove(k: String?) = apply { edit.remove(k) }
                    override fun commit(): Boolean { edit.commit(); return false }
                }
            }
        }
        assertThrows(IllegalStateException::class.java) { runCheck(storage = failing) }
        assertFalse(prefs.contains("aristotle_idle_boot"))
        pending()
        checkpoint()
        boot++
        assertThrows(IllegalStateException::class.java) { runCheck(storage = failing) }
        assertFalse(prefs.contains("aristotle_archived_uid_record"))
        pending()
        runCheck()
    }
}
