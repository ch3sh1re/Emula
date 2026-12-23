package dev.dunno.emula

import dev.dunno.emula.RawOperationReport.Candidate
import dev.dunno.emula.RawOperationReport.Operation
import org.junit.Assert.*
import org.junit.Test

class UidRetrySessionTest {
    private val baseline = linkedMapOf(
        0x30 to byteArrayOf(4), 0x31 to byteArrayOf(0), 0x32 to byteArrayOf(0x20),
        0x33 to byteArrayOf(8, 0, 0, 0), 0x58 to byteArrayOf(0x41),
        0x59 to byteArrayOf(), 0x85 to byteArrayOf(1)
    )
    private val target = byteArrayOf(1, 2, 3, 4)
    private val foreign = byteArrayOf(4, 3, 2, 1)
    private val active = baseline + (0x33 to target)
    private val report = RawOperationReport(Operation.ACTIVATE)
    private val stop = RawOperationReport(Operation.DEACTIVATE)
    private var paused = false
    private var live: Map<Int, ByteArray> = baseline
    private var changeOnPause: Map<Int, ByteArray>? = null
    private var secondRead: Map<Int, ByteArray>? = null
    private val reads = mutableListOf<String>()
    private val writes = mutableListOf<ByteArray>()
    private val polling = object : LegacyNfcController.PollingControl("test") {
        override fun pause() {
            paused = true
            changeOnPause?.let { live = it }
        }
        override fun resume() { paused = false }
    }
    private val io = object : LegacyNfcController.ConfigurationIo {
        override fun readConfiguration(ids: IntArray, r: RawOperationReport, op: Operation,
                candidate: Candidate, stage: String): Map<Int, ByteArray> {
            assertEquals(baseline.keys, ids.toSet())
            reads.add(stage)
            if (stage == "CONFIRM_ORIGINAL_UID") return secondRead ?: live
            return live
        }
        override fun setConfig(payload: ByteArray, r: RawOperationReport, op: Operation,
                candidate: Candidate, stage: String) {
            assertTrue(paused)
            r.addRequest(op, candidate, stage, "SET_CONFIG", payload)
            writes.add(payload)
            live = live + (0x33 to payload.copyOfRange(3, payload.size))
        }
    }

    private fun activate() = LegacyNfcController.applyUidOnly(
        LegacyNfcController.UidRetryGuard(io, baseline, target, true), polling, target, report, false)

    private fun restore(r: RawOperationReport = stop, expected: ByteArray = target) =
        LegacyNfcController.restoreUidSnapshot(
            LegacyNfcController.UidRetryGuard(io, baseline, expected, false), polling, r, baseline, {}, true)

    @Test fun changingUidBetweenSnapshotAndFirstReadAbortsWithoutRollbackWrite() {
        live = baseline + (0x33 to foreign)
        assertThrows(IllegalStateException::class.java) { activate() }
        assertFalse(UidRetrySession.attemptedSet(report))
        assertTrue(writes.isEmpty())
        assertFalse(paused)
    }

    private fun recover(r: RawOperationReport, original: Map<Int, ByteArray> = baseline) =
        LegacyNfcController.restoreUidSnapshot(
            LegacyNfcController.UidRetryGuard(io, original, target, false, {}, true),
            polling, r, original, { fail("unexpected SET") }, true)

    @Test fun startupCanRetireOnlyTheUidAfterTwoIdenticalCompleteReads() {
        val r = RawOperationReport(Operation.STARTUP_PENDING_RESTORE)
        val original = baseline + (0x33 to byteArrayOf(4, 5, 6, 7, 8, 9, 10))
        live = original + (0x58 to byteArrayOf(0x40)) + (0x59 to byteArrayOf(1))
        recover(r, original)
        assertEquals(listOf("CHECK_ORIGINAL_CONFIG", "CONFIRM_ORIGINAL_UID"), reads)
        assertEquals("ORIGINAL_UID_CONFIRMED_OTHER_SETTINGS_CHANGED", r.result)
        assertTrue(r.notes.first().contains("UID=ORIGINAL, other fields differing from baseline=0x58, 0x59"))
        assertFalse(r.notes.joinToString().contains("04 05 06 07"))
        assertTrue(writes.isEmpty())
        assertNull(r.pauseSucceeded)
        assertNull(r.resumeSucceeded)
    }

    @Test fun driftDuringRecheckOrInvalidReadKeepsTheGuardInPlace() {
        live = baseline + (0x58 to byteArrayOf(0x40))
        for (next in listOf(baseline, live - 0x59, live + (0x33 to foreign), live + (0x33 to target),
                live + (0x59 to ByteArray(16)), live + (0x31 to ByteArray(0)))) {
            secondRead = next
            val r = RawOperationReport(Operation.STARTUP_PENDING_RESTORE)
            assertThrows(IllegalStateException::class.java) { recover(r) }
            assertEquals("UID_RETRY_CONFIG_CHANGED", r.result)
            assertNull(r.pauseSucceeded)
        }
        assertTrue(writes.isEmpty())
    }

    @Test fun exactOriginalUidRequiredAndStopRollbackAndOtherDevicesStayStrict() {
        val startup = Operation.STARTUP_PENDING_RESTORE
        live = baseline + (0x58 to byteArrayOf(0x40))
        for (op in listOf(Operation.DEACTIVATE, Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE))
            assertThrows(IllegalStateException::class.java) { recover(RawOperationReport(op)) }
        assertThrows(IllegalStateException::class.java) { restore(RawOperationReport(startup)) }
        val other = RawOperationReport(startup)
        assertThrows(IllegalStateException::class.java) { recover(other, baseline + (0x33 to foreign)) }
        assertTrue(other.notes.single().contains("UID=OTHER"))
        live = active + (0x32 to byteArrayOf(8))
        val selected = RawOperationReport(startup)
        assertThrows(IllegalStateException::class.java) { recover(selected) }
        assertTrue(selected.notes.single().contains("UID=TARGET, other fields differing from baseline=0x32"))
        assertFalse("CONFIRM_ORIGINAL_UID" in reads)
        assertTrue(writes.isEmpty())
    }

    @Test fun driftDuringPauseAbortsBothDirectionsAndResumesPolling() {
        changeOnPause = active + (0x32 to byteArrayOf(8))
        assertThrows(IllegalStateException::class.java) { activate() }
        assertFalse(paused)
        live = active
        changeOnPause = active + (0x33 to foreign)
        assertThrows(IllegalStateException::class.java) { restore() }
        assertFalse(paused)
        assertTrue(writes.isEmpty())
    }

    @Test fun stopRollbackAndStartupNeverOverwriteForeignState() {
        for (op in listOf(Operation.DEACTIVATE, Operation.ROLLBACK_AFTER_ACTIVATION_FAILURE,
                Operation.STARTUP_PENDING_RESTORE)) {
            for (other in listOf(active + (0x33 to foreign), active + (0x32 to byteArrayOf(8)),
                    active + (0x33 to foreign) + (0x59 to byteArrayOf(3)), active - 0x31)) {
                live = other
                assertThrows(IllegalStateException::class.java) { restore(RawOperationReport(op)) }
                assertTrue(writes.isEmpty())
                assertFalse(paused)
            }
        }
    }

    @Test fun verifiedActivationAndRestartRestoreOnlyTheUidOnce() {
        val prefs = InMemorySharedPreferences()
        val retry = UidRetrySession(target)
        val edit = prefs.edit().putBoolean("pending_restore", true)
            .putBoolean("uid_only_session", true).putBoolean("pending_unverified", true)
        UidRetrySession.store(edit, retry)
        edit.commit()
        activate()
        assertTrue(UidRetrySession.attemptedSet(report))
        assertEquals("UID_ONLY_VERIFIED", report.result)
        val saved = UidRetrySession.load(prefs)!!
        assertEquals(retry.id, saved.id)
        assertArrayEquals(target, saved.target)
        restore(RawOperationReport(Operation.STARTUP_PENDING_RESTORE), saved.target)
        restore()
        assertEquals("ORIGINAL_CONFIG_ALREADY_PRESENT", stop.result)
        assertEquals(2, writes.size)
        assertArrayEquals(RawNciCodec.uidOnlyPayload(target), writes[0])
        assertArrayEquals(RawNciCodec.uidOnlyPayload(baseline.getValue(0x33)), writes[1])
        assertFalse(paused)
        val clear = prefs.edit()
        UidRetrySession.store(clear, null)
        clear.commit()
        assertNull(UidRetrySession.load(prefs))
    }

    @Test fun oldUidOnlySnapshotsKeepTheirExistingRecoveryPathWithoutInferringATarget() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putBoolean("pending_restore", true).putBoolean("uid_only_session", true)
            .putBoolean("pending_unverified", true).putString("catalog_snapshot_firmware", "old")
            .putString("original_configuration", RawNciCodec.encodeConfiguration(baseline)).commit()
        assertNull(UidRetrySession.load(prefs))
        assertNull(UidRetrySession.pendingId(prefs))
        assertTrue(prefs.contains("original_configuration"))
        assertFalse(NfcActivationPolicy.canWriteWithSavedSnapshot(true, "old", "new", true))
    }

    @Test fun partialRetryRecordsCannotFallBackToUnguardedRestore() {
        val prefs = InMemorySharedPreferences()
        assertNull(UidRetrySession.load(prefs))
        val edit = prefs.edit().putBoolean("pending_restore", true)
            .putBoolean("uid_only_session", true).putBoolean("pending_unverified", true)
        UidRetrySession.store(edit, UidRetrySession(target))
        edit.commit()
        prefs.edit().remove("uid_retry_target").commit()
        assertThrows(IllegalStateException::class.java) { UidRetrySession.load(prefs) }
    }
}
