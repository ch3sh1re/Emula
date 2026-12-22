package dev.dunno.emula

import org.junit.Assert.*
import org.junit.Test

class PhoneNfcSessionTest {
    @Test fun switchingActiveCardToAutoRestoresBeforeNextLock() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.change(first.id, false)
        session.armLockCard(first.id)
        assertNull(backend.active)
        assertEquals(listOf("restore", "change:first:false", "change:null:false"), backend.calls)
        session.syncLockCard(true)
        assertEquals("vendor:first", backend.calls.last())
    }

    @Test fun lockEventsAreIdempotentAndUnlockRestoresBeforeRearming() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        session.syncLockCard(false)
        assertNull(backend.active)
        repeat(2) { session.syncLockCard(true) }
        assertEquals(first.id, backend.active)
        repeat(2) { session.syncLockCard(false) }
        assertNull(backend.active)
        session.syncLockCard(true)
        session.change(null, false)
        session.syncLockCard(true)
        assertNull(session.lockCard())
        assertEquals(listOf("restore", "vendor:first", "change:null:false",
            "vendor:first", "change:null:false"), backend.calls)
    }

    @Test fun stopWhileWaitingAndManualChangesCancelAutomaticActivation() {
        val backend = Backend(listOf(first, second))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        session.change(null, false)
        session.syncLockCard(true)
        assertEquals(listOf("restore"), backend.calls)
        session.armLockCard(first.id)
        session.toggle(second.id)
        session.syncLockCard(false)
        assertEquals(second.id, backend.active)
        assertNull(session.lockCard())
    }

    @Test fun failedLockDoesNotRetryOrUseManualFallback() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        backend.changeFails = true
        assertThrows(IllegalStateException::class.java) { session.syncLockCard(true) }
        session.syncLockCard(true)
        assertNull(session.lockCard())
        assertEquals(listOf("restore", "vendor:first"), backend.calls)
    }

    @Test fun failedUnlockRetainsRecoveryAndStopsAutomaticRetries() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        session.syncLockCard(true)
        backend.pending = true
        backend.changeFails = true
        assertThrows(IllegalStateException::class.java) { session.syncLockCard(false) }
        assertTrue(backend.pending)
        assertNull(backend.active)
        assertNull(session.lockCard())
        session.syncLockCard(true)
        assertEquals(3, backend.calls.size)
        backend.initializationFails = true
        assertThrows(IllegalStateException::class.java) { session.retryRestore() }
        assertTrue(backend.pending)
        backend.initializationFails = false
        assertTrue(session.retryRestore())
        assertFalse(backend.pending)
        assertNull(session.lockCard())
        assertFalse(session.retryRestore())
        assertEquals(5, backend.calls.size)
    }

    @Test fun staleRetryDoesNotDeactivateANewerCardOrArmedSession() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        assertFalse(session.retryRestore())
        assertNotNull(session.lockCard())
        session.change(first.id, false)
        backend.pending = true
        assertFalse(session.retryRestore())
        assertEquals(first.id, backend.active)
        assertEquals(listOf("restore", "change:first:false"), backend.calls)
    }

    @Test fun retryCannotReportSuccessWhenInitializationIsUnavailable() {
        val backend = Backend(listOf(first)).apply { pending = true; initializationReady = false }
        val session = PhoneNfcSession(backend)
        assertThrows(PhoneNfcSession.Failure::class.java) { session.retryRestore() }
        assertTrue(backend.pending)
        assertEquals(listOf("restore"), backend.calls)
    }

    @Test fun editedOrDeletedCardCannotBeReactivatedOnLock() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.armLockCard(first.id)
        session.beforeSave(first.id, byteArrayOf(9, 8, 7, 6))
        session.syncLockCard(true)
        assertNull(backend.active)
        session.armLockCard(first.id)
        session.syncLockCard(true)
        session.beforeDelete(first.id)
        session.syncLockCard(true)
        assertNull(backend.active)
        assertNull(session.lockCard())
    }

    @Test fun automaticActivationRejectsCustomSakAndChangedUid() {
        val backend = Backend(listOf(first, SavedCard(second.id, second.name, second.uid, sak = 8)))
        val session = PhoneNfcSession(backend)
        assertThrows(PhoneNfcSession.Failure::class.java) { session.armLockCard(second.id) }
        session.armLockCard(first.id)
        backend.cards[0] = SavedCard(first.id, first.name, byteArrayOf(1, 1, 1, 1))
        assertThrows(PhoneNfcSession.Failure::class.java) { session.syncLockCard(true) }
        assertNull(session.lockCard())
        assertNull(backend.active)
    }

    @Test fun clearingAnActiveCustomSakRestoresNfcBeforeSaving() {
        val custom = SavedCard(first.id, first.name, first.uid, sak = 0x08)
        val backend = Backend(listOf(custom))
        val session = PhoneNfcSession(backend)
        session.toggle(custom.id)
        session.beforeSave(custom.id, custom.uid, custom.sak, true)
        assertEquals(custom.id, backend.active)
        session.beforeSave(custom.id, custom.uid, null, true)
        assertNull(backend.active)
    }

    private val first = SavedCard("first", "Home", byteArrayOf(1, 2, 3, 4))
    private val second = SavedCard("second", "Home", byteArrayOf(1, 2, 3, 4))

    private class Backend(initial: List<SavedCard>) : PhoneNfcSession.Backend {
        val cards = initial.toMutableList()
        val calls = mutableListOf<String>()
        var flagOnly = false
        override fun flagOnlyBootCheckPending() = flagOnly
        override fun checkFlagOnlyBootRecord() { calls += "check flag" }

        var active: String? = null
        var last: String? = null
        var initializationFails = false
        var initializationReady = true
        var changeFails = false
        var consent = false
        var pending = false
        override fun cards(): List<SavedCard> = cards.toList()
        override fun activeId(): String? = active
        override fun lastCardId(): String? = last
        override fun remember(card: SavedCard) { last = card.id }
        override fun forgetActive() { active = null }
        override fun recoveryPending(): Boolean = pending
        override fun checkLockCard(card: SavedCard) = Unit
        override fun activateLockCard(card: SavedCard) {
            calls += "vendor:${card.id}"
            if (changeFails) throw IllegalStateException("Vendor rejected activation")
            active = card.id
        }
        override fun preflight(card: SavedCard?): PhoneNfcSession.Reason? =
            if (consent && card != null) PhoneNfcSession.Reason.CONSENT else null
        override fun initialize(): Boolean {
            calls += "restore"
            if (initializationFails) throw IllegalStateException("Restore failed")
            if (!initializationReady) return false
            active = null
            pending = false
            return true
        }
        override fun change(card: SavedCard?, confirmed: Boolean) {
            calls += "change:${card?.id}:$confirmed"
            if (changeFails) throw IllegalStateException("NFC write failed")
            if (consent && card != null && !confirmed) {
                throw PhoneNfcSession.Failure(PhoneNfcSession.Reason.CONSENT)
            }
            active = card?.id
        }
    }

    @Test fun openingUiAfterBackgroundActivationDoesNotResetTheCard() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        session.initialize()
        assertEquals(first.id, backend.active)
        assertEquals(listOf("restore", "change:first:false"), backend.calls)
    }

    @Test fun delayedVendorRestartBroadcastDoesNotUndoActivationOrResetOnUiOpen() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.pending = true // Persistent vendor config belongs to this active session.
        session.adapterOff(true, true) // OFF is delivered after the setter enabled NFC again.
        session.initialize() // Opening the app must keep the activated card.
        assertEquals(first.id, backend.active)
        assertTrue(backend.pending)
        assertEquals(listOf("restore", "change:first:false"), backend.calls)
    }

    @Test fun finalOffDuringVendorRestartStillInvalidatesActiveCardAndKeepsRecovery() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.pending = true
        session.adapterOff(true, false)
        assertNull(backend.active)
        assertTrue(backend.pending)
        // Once NFC is enabled again, opening the app performs recovery.
        session.initialize()
        assertFalse(backend.pending)
        assertEquals(listOf("restore", "change:first:false", "restore"), backend.calls)
    }

    @Test fun coldStopRestoresThePendingSessionExactlyOnce() {
        val backend = Backend(listOf(first)).apply { pending = true }
        PhoneNfcSession(backend).change(null, false)
        assertEquals(listOf("restore"), backend.calls)
        assertFalse(backend.pending)
    }

    @Test fun repeatedTogglesResolveActiveStateWhenExecuted() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        session.toggle(first.id)
        assertNull(backend.active)
        assertEquals(listOf("restore", "change:first:false", "change:null:false"), backend.calls)
    }

    @Test fun rawOnlySessionFinishesInitializationWithoutOemResetAndCanToggleOff() {
        val backend = Backend(listOf(first)).apply {
            initializationReady = !NfcActivationPolicy.shouldRestoreOemAtStartup(false, false, false)
        }
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.pending = true
        session.initialize() // Reopening the UI must keep the raw session and its snapshot.
        assertEquals(first.id, backend.active)
        assertTrue(backend.pending)
        session.toggle(first.id)
        assertNull(backend.active)
        assertEquals(listOf("restore", "change:first:false", "change:null:false"), backend.calls)
    }

    @Test fun lastSelectedCardTakesPriorityOverAnotherActiveRecordWithTheSameUid() {
        val backend = Backend(listOf(first, second))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.last = second.id
        session.toggle(null)
        assertEquals(second.id, backend.active)
        assertEquals("change:second:false", backend.calls.last())
    }

    @Test fun staleShortcutDoesNotTriggerStartupWrites() {
        val backend = Backend(listOf(second))
        val failure = assertThrows(PhoneNfcSession.Failure::class.java) {
            PhoneNfcSession(backend).toggle(first.id)
        }
        assertEquals(PhoneNfcSession.Reason.MISSING, failure.reason)
        assertTrue(backend.calls.isEmpty())
    }

    @Test fun missingTileSelectionDoesNotGuessTheFirstCardOrTouchNfc() {
        val backend = Backend(listOf(first, second))
        val failure = assertThrows(PhoneNfcSession.Failure::class.java) {
            PhoneNfcSession(backend).toggle(null)
        }
        assertEquals(PhoneNfcSession.Reason.CHOOSE, failure.reason)
        assertTrue(backend.calls.isEmpty())
    }

    @Test fun failedStartupRestorationBlocksActivationAndIsRetried() {
        val backend = Backend(listOf(first)).apply { initializationFails = true; pending = true }
        val session = PhoneNfcSession(backend)
        repeat(2) { assertThrows(IllegalStateException::class.java) { session.toggle(first.id) } }
        assertEquals(listOf("restore", "restore"), backend.calls)
        assertTrue(backend.pending)
        backend.initializationFails = false
        session.toggle(first.id)
        assertEquals(first.id, backend.active)
    }

    @Test fun currentSavedContentIsUsedInsteadOfTheShortcutCopy() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        backend.cards[0] = SavedCard(first.id, "Renamed", ByteArray(7) { it.toByte() })
        assertSame(backend.cards[0], session.selected(first.id))
        session.toggle(first.id)
        assertEquals(first.id, backend.active)
    }

    @Test fun failedDeactivationPreventsDeletionAndReplacement() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.changeFails = true
        assertThrows(IllegalStateException::class.java) {
            session.beforeDelete(first.id)
            backend.cards.clear()
        }
        assertThrows(IllegalStateException::class.java) {
            session.beforeReplace()
            backend.cards.clear()
        }
        assertEquals(first.id, backend.active)
        assertEquals(listOf(first), backend.cards)
    }

    @Test fun changingAnActiveUidDeactivatesWhileRenamingKeepsItActive() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        session.beforeSave(first.id, first.uid)
        assertEquals(first.id, backend.active)
        session.beforeSave(first.id, byteArrayOf(4, 3, 2, 1))
        assertNull(backend.active)
    }

    @Test fun deletingAnInactiveDuplicateDoesNotDeactivateAnotherRecord() {
        val backend = Backend(listOf(first, second))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        session.beforeDelete(second.id)
        assertEquals(first.id, backend.active)
        assertEquals(2, backend.calls.size)
    }

    @Test fun explicitConfirmationIsNeverInferredByTheBackgroundSession() {
        val backend = Backend(listOf(first)).apply { consent = true }
        val session = PhoneNfcSession(backend)
        assertThrows(PhoneNfcSession.Failure::class.java) { session.toggle(first.id) }
        assertNull(backend.active)
        session.change(first.id, true)
        assertEquals(first.id, backend.active)
        assertEquals("change:first:true", backend.calls.last())
    }

    @Test fun aDeletedEditorRecordCannotBeResurrectedBySavingItsOldId() {
        val backend = Backend(emptyList())
        assertThrows(PhoneNfcSession.Failure::class.java) {
            PhoneNfcSession(backend).beforeSave(first.id, first.uid)
        }
        assertTrue(backend.calls.isEmpty())
    }

    @Test fun failedSwitchDoesNotClaimThatTheRequestedCardBecameActive() {
        val backend = Backend(listOf(first, second))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.changeFails = true
        assertThrows(IllegalStateException::class.java) { session.toggle(second.id) }
        assertEquals(first.id, backend.active)
    }

    @Test fun turningNfcOffPreservesRecoveryWithoutWritesAndNextCommandRestoresFirst() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.pending = true
        session.adapterOff()
        assertNull(backend.active)
        assertTrue(backend.pending)
        assertEquals(listOf("restore", "change:first:false"), backend.calls)
        session.toggle(first.id)
        assertEquals(listOf("restore", "change:first:false", "restore", "change:first:false"), backend.calls)
    }

    @Test fun unavailableNfcAtUiStartupDoesNotSkipRestorationAfterItBecomesReady() {
        val backend = Backend(listOf(first)).apply { initializationReady = false }
        val session = PhoneNfcSession(backend)
        session.initialize()
        backend.initializationReady = true
        session.toggle(first.id)
        assertEquals(listOf("restore", "restore", "change:first:false"), backend.calls)
    }

    @Test fun retryAfterAnUnknownControllerStateRestoresTheOriginalSnapshotBeforeActivation() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.toggle(first.id)
        backend.active = null
        backend.pending = true // Activation rollback could not confirm the previous UID.
        backend.initializationFails = true
        assertThrows(IllegalStateException::class.java) { session.toggle(first.id) }
        assertTrue(backend.pending)
        assertEquals(listOf("restore", "change:first:false", "restore"), backend.calls)
        backend.initializationFails = false
        session.toggle(first.id)
        assertEquals(listOf("restore", "change:first:false", "restore", "restore", "change:first:false"), backend.calls)
        assertFalse(backend.pending)
    }

    @Test fun foregroundRetryRechecksTheRecordAndNeverRunsGeneralInitialization() {
        val backend = Backend(listOf(first))
        val session = PhoneNfcSession(backend)
        session.checkForegroundBootRecord()
        backend.flagOnly = true
        assertTrue(session.needsForegroundBootCheck())
        backend.active = first.id
        session.checkForegroundBootRecord()
        backend.active = null
        backend.flagOnly = false
        session.checkForegroundBootRecord()
        assertTrue(backend.calls.isEmpty())
        backend.flagOnly = true
        session.checkForegroundBootRecord()
        assertEquals(listOf("check flag"), backend.calls)
    }
}
